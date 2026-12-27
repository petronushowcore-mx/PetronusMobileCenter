package mcc.core.agenda

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import mcc.core.accept.UiSig
import mcc.core.accept.UiSigner

/** A non-action proof. The enrollment adapter supplies its confirmed MESSAGE key and local installation ID. */
object SignedMessageKeyPossession {
    const val FORMAT = "mcc-agenda-message-key-possession-1"
    private val fields = setOf("format", "scope", "audience", "anchor", "device", "key_id", "recipient", "nonce")
    private val anchor = Regex("[a-z0-9][a-z0-9-]{0,199}")

    fun sign(challengeBytes: ByteArray, confirmedAudience: String, confirmedKeyId: String,
             localDevice: String, signer: UiSigner): ByteArray {
        require(challengeBytes.size in 1..1024) { "Invalid key challenge size" }
        val challenge = Json.parseToJsonElement(challengeBytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
        require(challenge.keys == fields && OurAgendaRequests.bytes(challenge).contentEquals(challengeBytes)) {
            "Invalid message key challenge format"
        }
        fun string(name: String) = (challenge[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IllegalArgumentException("Challenge contains an invalid field")
        val device = string("device")
        val recipient = string("recipient")
        require(string("format") == FORMAT && string("scope") == "agenda-message" && anchor.matches(string("anchor")))
        require(SignedAgendaMessage.validAudience(confirmedAudience) && string("audience") == confirmedAudience &&
            SignedAgendaMessage.validKeyId(confirmedKeyId) && string("key_id") == confirmedKeyId)
        require(device == localDevice && device.startsWith("mcc-") && SignedAgendaMessage.validAudience(device.removePrefix("mcc-")))
        require(recipient.startsWith("codex:") && SignedAgendaMessage.validAudience(recipient.removePrefix("codex:")))
        require(SignedAgendaMessage.validKeyId(string("nonce")))
        val point = signer.publicPoint()
        require(point.size == 65 && point[0] == 4.toByte() && OurAgendaTransport.digest(point) == confirmedKeyId) {
            "The message key changed"
        }
        val signature = UiSig.sign(signer, (FORMAT + "\n").encodeToByteArray() + challengeBytes)
        return OurAgendaRequests.bytes(JsonObject(challenge + ("signature" to JsonPrimitive(signature))))
    }
}
