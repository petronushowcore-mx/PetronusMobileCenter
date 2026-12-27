package mcc.app.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import mcc.app.MccApp
import mcc.core.ideas.VaultKeys
import org.json.JSONObject

internal fun personalObservationVault(
    app: MccApp,
    paired: PersonalCalendarRepository,
): PersonalObservationVault = PersonalObservationVault(
    File(app.noBackupFilesDir, "personal-observations.sqlite"),
    app.vault,
    { paired.profile()?.cacheIdentity },
    { VaultKeys.publicKey(app.vaultRecord()) },
)

/** One on-device WebView journal may be linked to one authenticated vault and paired profile. */
internal class VaultPlateJournal(private val app: MccApp) {
    data class Scope(val epoch: Long, val profile: String, val binding: String)

    private val paired = PersonalCalendarRepository(app)
    private val observations = personalObservationVault(app, paired)
    private val enrollment = app.getSharedPreferences("digital-plate-journal", Context.MODE_PRIVATE)

    fun firstProfileAvailable(): Boolean = paired.firstProfileAvailable()

    fun pairingOwner(epoch: Long): String? = app.vault.withOpenKey { key ->
        val public = VaultKeys.publicKey(app.vaultRecord())
        if (app.vault.accessEpoch.value != epoch || public == null || !VaultKeys.isPair(public, key)) {
            ""
        } else {
            MessageDigest.getInstance("SHA-256").digest(public.encoded).joinToString("") { "%02x".format(it) }
        }
    }?.takeIf { it.isNotEmpty() }

    fun installFirstPairing(uri: Uri, owner: String, epoch: Long): Boolean {
        if (pairingOwner(epoch) != owner) return false
        val raw = paired.readProfileDocument(uri)
        return app.vault.withOpenKey {
            pairingOwner(epoch) == owner && paired.installFirstProfile(raw)
        } ?: false
    }

    /** Only a confirmation from inside the unlocked Profile may link a new journal. */
    fun confirm(epoch: Long): Scope? = scope(epoch, enroll = true)

    fun reopen(epoch: Long): Scope? = scope(epoch, enroll = false)

    private fun scope(epoch: Long, enroll: Boolean): Scope? {
        var scope: Scope? = null
        app.vault.withOpenKey { key ->
            if (app.vault.accessEpoch.value != epoch) return@withOpenKey
            val profile = paired.profile()?.cacheIdentity ?: return@withOpenKey
            val public = VaultKeys.publicKey(app.vaultRecord()) ?: return@withOpenKey
            if (!VaultKeys.isPair(public, key)) return@withOpenKey
            val binding = binding(profile, public.encoded)
            val saved = enrollment.getString(OWNER, null)
            if (saved == binding || enroll && saved == null && enrollment.edit().putString(OWNER, binding).commit()) {
                scope = Scope(epoch, profile, binding)
            }
        }
        return scope
    }

    fun offer(scope: Scope, raw: JSONObject, now: Instant = Instant.now()): String =
        app.vault.withOpenKey { key ->
            if (app.vault.accessEpoch.value != scope.epoch ||
                paired.profile()?.cacheIdentity != scope.profile ||
                enrollment.getString(OWNER, null) != scope.binding
            ) return@withOpenKey "denied"
            val public = VaultKeys.publicKey(app.vaultRecord()) ?: return@withOpenKey "denied"
            if (!VaultKeys.isPair(public, key) || binding(scope.profile, public.encoded) != scope.binding) {
                return@withOpenKey "denied"
            }
            val row = LocalPlateJournalObservation.parse(raw, SOURCE) ?: return@withOpenKey "denied"
            if (row.endedAt.isAfter(now)) return@withOpenKey "retry"
            // A saved journal row is a snapshot of that event. Encoding the event time keeps replays byte-stable.
            val bytes = row.encode(row.endedAt)
            try {
                when (observations.commitJournal(scope.profile, row.source, row.id, bytes).status) {
                    PersonalObservationVault.Status.APPLIED -> "applied"
                    PersonalObservationVault.Status.UNCHANGED -> "unchanged"
                    PersonalObservationVault.Status.UNAVAILABLE -> "retry"
                    else -> "denied"
                }
            } finally {
                bytes.fill(0)
            }
        } ?: "denied"

    private fun binding(profile: String, key: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(profile.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        return digest.digest(key).joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val SOURCE = "digital-plate:mcc-local"
        const val OWNER = "owner"
    }
}
