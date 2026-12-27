package mcc.app.vault

import android.content.Context
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import mcc.app.data.AgendaCloseAuthority
import mcc.core.accept.UiSig
import mcc.core.accept.UiSigner
import mcc.core.agenda.AgendaCloseScope
import mcc.core.agenda.OurAgendaTransport
import mcc.core.agenda.SignedPlannedClose

/** This local identity is only for planned close. The PC separately grants it access per task. */
class AgendaCloseEnrollment(
    context: Context,
    private val existingSigner: () -> UiSigner? = { existingAgendaSigner(ALIAS) },
    private val provisionSigner: () -> UiSigner = { KeystoreUiSigner(ALIAS) },
) : AgendaCloseAuthority {
    data class PublicDetails(val sec1Hex: String, val keyId: String)

    private val file = AtomicFile(File(context.noBackupFilesDir, "agenda-close-enrollment-v1.json"))

    /** This is the sole path that may create the close key, on explicit user action. */
    fun publicDetails(): PublicDetails = synchronized(lock) {
        details(existingSigner() ?: provisionSigner())
    }

    fun confirm(audience: String, keyId: String): AgendaCloseScope = synchronized(lock) {
        require(SignedPlannedClose.validAudience(audience)) { "Enter a lowercase computer UUID" }
        require(SignedPlannedClose.validKeyId(keyId)) { "Enter the full closure key fingerprint" }
        val signer = requireNotNull(existingSigner()) { "Open the public closure key first" }
        require(details(signer).keyId == keyId) { "Fingerprint differs from closure key" }
        val pair = AgendaCloseScope(audience, keyId)
        val bytes = buildJsonObject {
            put("purpose", PURPOSE)
            put("audience", audience)
            put("key_id", keyId)
        }.toString().encodeToByteArray()
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Throwable) {
            file.failWrite(stream)
            throw e
        }
        check(readPair() == pair) { "Could not save closure pairing" }
        pair
    }

    override fun confirmed(): AgendaCloseScope? = synchronized(lock) {
        runCatching {
            val pair = readPair() ?: return@synchronized null
            val current = existingSigner() ?: return@synchronized null
            pair.takeIf { details(current).keyId == it.keyId }
        }.getOrNull()
    }

    override fun sign(request: JsonObject, expected: AgendaCloseScope): JsonObject = synchronized(lock) {
        check(readPair() == expected) { "Closure pairing changed" }
        val signer = checkNotNull(existingSigner()) { "Completion key unavailable" }
        check(details(signer).keyId == expected.keyId) { "Closure key changed" }
        SignedPlannedClose.sign(request, expected.audience, signer).also { envelope ->
            check(envelope.getValue("proof").jsonObject["key_id"] == JsonPrimitive(expected.keyId)) {
                "Closure key changed"
            }
        }
    }

    private fun readPair(): AgendaCloseScope? {
        val stream = try {
            file.openRead()
        } catch (_: FileNotFoundException) {
            return null
        }
        val bytes = stream.use {
            val length = it.channel.size()
            require(length in 1L..256L)
            ByteArray(length.toInt()).also { result ->
                DataInputStream(it).readFully(result)
                check(it.read() == -1)
            }
        }
        val record = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
        require(record.keys == setOf("purpose", "audience", "key_id") && record["purpose"] == JsonPrimitive(PURPOSE))
        fun string(key: String) = (record[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val audience = requireNotNull(string("audience")?.takeIf(SignedPlannedClose::validAudience))
        val keyId = requireNotNull(string("key_id")?.takeIf(SignedPlannedClose::validKeyId))
        return AgendaCloseScope(audience, keyId)
    }

    private fun details(signer: UiSigner): PublicDetails {
        val point = signer.publicPoint()
        require(point.size == 65 && point[0] == 4.toByte()) { "Invalid closure key format" }
        return PublicDetails(UiSig.hex(point), OurAgendaTransport.digest(point))
    }

    private companion object {
        const val ALIAS = "mcc_agenda_planned_close_authority_v1"
        const val PURPOSE = "planned_close"
        // One AtomicFile per installation, even when Settings and the repository hold separate instances.
        val lock = Any()
    }
}
