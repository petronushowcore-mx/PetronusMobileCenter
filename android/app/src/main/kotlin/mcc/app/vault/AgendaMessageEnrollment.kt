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
import mcc.app.AgendaInstallationId
import mcc.core.accept.UiSig
import mcc.core.accept.UiSigner
import mcc.core.agenda.OurAgendaTransport
import mcc.core.agenda.SignedAgendaMessage
import mcc.core.agenda.SignedMessageKeyPossession

data class AgendaMessageScope(val audience: String, val keyId: String)

/** The PC separately grants this local key access per task and device. */
class AgendaMessageEnrollment(
    context: Context,
    private val existingSigner: () -> UiSigner? = { existingAgendaSigner(ALIAS) },
    private val provisionSigner: () -> UiSigner = { KeystoreUiSigner(ALIAS) },
    private val existingInstallationId: () -> String? = { AgendaInstallationId.existing(context) },
) {
    data class PublicDetails(val sec1Hex: String, val keyId: String)

    private val file = AtomicFile(File(context.noBackupFilesDir, "agenda-message-enrollment-v1.json"))

    /** This is the sole path that may create the message key, on explicit user action. */
    fun publicDetails(): PublicDetails = synchronized(lock) {
        details(existingSigner() ?: provisionSigner())
    }

    fun confirm(audience: String, keyId: String): AgendaMessageScope = synchronized(lock) {
        require(SignedAgendaMessage.validAudience(audience)) { "Enter a lowercase computer UUID" }
        require(SignedAgendaMessage.validKeyId(keyId)) { "Enter the full message key fingerprint" }
        val signer = requireNotNull(existingSigner()) { "Open the public message key first" }
        require(details(signer).keyId == keyId) { "Fingerprint differs from message key" }
        val pair = AgendaMessageScope(audience, keyId)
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
        check(readPair() == pair) { "Could not save message pairing" }
        pair
    }

    fun confirmed(): AgendaMessageScope? = synchronized(lock) {
        runCatching {
            val pair = readPair() ?: return@synchronized null
            val current = existingSigner() ?: return@synchronized null
            pair.takeIf { details(current).keyId == it.keyId }
        }.getOrNull()
    }

    fun sign(request: JsonObject, expected: AgendaMessageScope): JsonObject = synchronized(lock) {
        check(readPair() == expected) { "Message pairing changed" }
        val signer = checkNotNull(existingSigner()) { "Message key unavailable" }
        check(details(signer).keyId == expected.keyId) { "Message key changed" }
        SignedAgendaMessage.sign(request, expected.audience, signer).also { envelope ->
            check(envelope.getValue("proof").jsonObject["key_id"] == JsonPrimitive(expected.keyId)) {
                "Message key changed"
            }
        }
    }

    /** Answer the PC's exact challenge with the already confirmed message key. */
    fun answerKeyChallenge(challengeBytes: ByteArray): ByteArray = synchronized(lock) {
        require(challengeBytes.size in 1..1024) { "Invalid key challenge size" }
        val challenge = challengeBytes.copyOf()
        val pair = checkNotNull(readPair()) { "Save the verified message pairing first" }
        val device = checkNotNull(existingInstallationId()) { "MCC installation ID missing" }
        val signer = checkNotNull(existingSigner()) { "Message key unavailable" }
        SignedMessageKeyPossession.sign(challenge, pair.audience, pair.keyId, device, signer)
    }

    private fun readPair(): AgendaMessageScope? {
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
        val audience = requireNotNull(string("audience")?.takeIf(SignedAgendaMessage::validAudience))
        val keyId = requireNotNull(string("key_id")?.takeIf(SignedAgendaMessage::validKeyId))
        return AgendaMessageScope(audience, keyId)
    }

    private fun details(signer: UiSigner): PublicDetails {
        val point = signer.publicPoint()
        require(point.size == 65 && point[0] == 4.toByte()) { "Invalid message key format" }
        return PublicDetails(UiSig.hex(point), OurAgendaTransport.digest(point))
    }

    private companion object {
        const val ALIAS = "mcc_agenda_message_authority_v1"
        const val PURPOSE = "agenda-message"
        // One AtomicFile per installation, even when Settings and the repository hold separate instances.
        val lock = Any()
    }
}
