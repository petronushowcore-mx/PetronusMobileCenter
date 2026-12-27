package mcc.app.data

import java.io.File
import java.time.Instant
import mcc.app.MccApp
import mcc.app.data.PersonalObservationVault.Status
import mcc.core.ideas.IdeaStore
import mcc.core.ideas.VaultKeys
import org.json.JSONObject

/** A local reference to an existing voice idea. The encrypted original remains in IdeaAudioVault. */
internal class LocalVoiceThoughtJournal(private val app: MccApp) {
    data class Entry(val ideaId: String, val capturedAt: Instant, val title: String?)

    private val source = LocalVoiceThoughtSource(app.vault, { VaultKeys.publicKey(app.vaultRecord()) }, app.ideas, app.ideaAudio)
    private val directory = directory(app)
    private val vault = PersonalObservationVault(
        File(directory, "observations.sqlite"), app.vault,
        { source.ownerAt(app.vault.accessEpoch.value)?.let { PROFILE_PREFIX + it } },
        { VaultKeys.publicKey(app.vaultRecord()) },
    )

    fun save(ideaId: String, epoch: Long): Status = runCatching {
        app.vault.withOpenKey {
            if (app.vault.accessEpoch.value != epoch) return@withOpenKey Status.LOCKED
            val reference = source.select(ideaId, epoch) ?: return@withOpenKey Status.INVALID
            if (!directory.isDirectory && !directory.mkdirs()) return@withOpenKey Status.UNAVAILABLE
            val bytes = encode(reference)
            try {
                vault.commitJournal(PROFILE_PREFIX + reference.owner, SOURCE, ideaId, bytes).status
            } finally {
                bytes.fill(0)
            }
        } ?: Status.LOCKED
    }.getOrDefault(Status.UNAVAILABLE)

    fun entries(epoch: Long): List<Entry> {
        val owner = source.ownerAt(epoch) ?: return emptyList()
        val entries = vault.readJournal(PROFILE_PREFIX + owner, epoch).mapNotNull { indexed ->
            if (app.vault.accessEpoch.value != epoch) return emptyList()
            if (indexed.source != SOURCE) return@mapNotNull null
            val reference = read(owner, indexed.observationId, epoch) ?: return@mapNotNull null
            source.withAvailable(reference, epoch) { title -> Entry(reference.ideaId, reference.capturedAt, title) }
        }
        if (source.ownerAt(epoch) != owner) return emptyList()
        return entries.sortedWith(compareByDescending<Entry> { it.capturedAt }.thenBy { it.ideaId })
    }

    fun original(ideaId: String, epoch: Long): ByteArray? = app.vault.withOpenKey {
        runCatching {
            val owner = source.ownerAt(epoch) ?: return@runCatching null
            val reference = read(owner, ideaId, epoch) ?: return@runCatching null
            source.withOriginal(reference, epoch) { it.copyOf() }
        }
    }?.getOrNull()

    private fun read(owner: String, id: String, epoch: Long): LocalVoiceThoughtSource.Reference? =
        app.vault.withOpenKey {
            runCatching {
                if (app.vault.accessEpoch.value != epoch) return@runCatching null
                val profile = PROFILE_PREFIX + owner
                val bytes = vault.readback(profile, id) ?: return@runCatching null
                try {
                    decode(JSONObject(bytes.toString(Charsets.UTF_8)), profile, id)
                } finally {
                    bytes.fill(0)
                }
            }
        }?.getOrNull()

    private fun encode(reference: LocalVoiceThoughtSource.Reference): ByteArray = JSONObject()
        .put("schema", SCHEMA)
        .put("kind", KIND)
        .put("id", reference.ideaId)
        .put("source", SOURCE)
        .put("time", JSONObject().put("startUtc", reference.capturedAt.toString()))
        .put("original", JSONObject().put("audioSha256", reference.audioSha256).put("audioBytes", reference.audioBytes))
        .toString().toByteArray(Charsets.UTF_8)

    companion object {
        const val SOURCE = "thought:local-voice"
        private const val PROFILE_PREFIX = "local-voice:"
        private const val SCHEMA = "operator.observation.v1"
        private const val KIND = "thought.voice"
        private val SHA256 = Regex("[0-9a-f]{64}")

        fun directory(app: MccApp): File = File(app.noBackupFilesDir, "local-voice-thoughts")

        fun isLocalProfile(profile: String): Boolean =
            profile.startsWith(PROFILE_PREFIX) && SHA256.matches(profile.removePrefix(PROFILE_PREFIX))

        fun decode(json: JSONObject, profile: String, id: String): LocalVoiceThoughtSource.Reference? {
            if (!isLocalProfile(profile) || !IdeaStore.isLocal(id) || json.optString("id") != id ||
                json.optString("schema") != SCHEMA || json.optString("kind") != KIND ||
                json.optString("source") != SOURCE) return null
            val captured = runCatching { Instant.parse(json.getJSONObject("time").getString("startUtc")) }
                .getOrNull() ?: return null
            val original = json.optJSONObject("original") ?: return null
            val sha256 = original.optString("audioSha256")
            val size = original.optInt("audioBytes")
            if (!SHA256.matches(sha256) || size <= 0) return null
            return LocalVoiceThoughtSource.Reference(profile.removePrefix(PROFILE_PREFIX), id, captured, sha256, size)
        }
    }
}
