package mcc.core.agenda

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mcc.core.accept.UiSig
import mcc.core.accept.UiSigner

/** Proves possession of the review key without creating or authorizing a verdict. */
object SignedReviewKeyPossession {
    const val FORMAT = "mcc-agenda-review-key-possession-1"
    private val fields = setOf("format", "audience", "key_id", "nonce")
    private val nonceFormat = Regex("[0-9a-f]{64}")

    fun sign(challenge: JsonObject, confirmedAudience: String, confirmedKeyId: String, signer: UiSigner): JsonObject {
        require(challenge.keys == fields && challenge["format"] == JsonPrimitive(FORMAT)) {
            "Invalid key challenge format"
        }
        val audience = challenge.string("audience")
        val keyId = challenge.string("key_id")
        val nonce = challenge.string("nonce")
        require(SignedStepVerdict.validAudience(audience) && SignedStepVerdict.validKeyId(keyId) &&
            nonceFormat.matches(nonce)) { "Check the UUID, fingerprint and one-time code" }
        require(audience == confirmedAudience && keyId == confirmedKeyId) {
            "Challenge belongs to another pair"
        }
        val point = signer.publicPoint()
        require(point.size == 65 && point[0] == 4.toByte() && OurAgendaTransport.digest(point) == keyId) {
            "The review key changed"
        }
        val message = listOf(FORMAT, audience, keyId, nonce)
            .joinToString("\n", postfix = "\n").toByteArray(Charsets.US_ASCII)
        val signature = UiSig.sign(signer, message)
        return buildJsonObject {
            put("format", FORMAT)
            put("audience", audience)
            put("key_id", keyId)
            put("nonce", nonce)
            put("signature", signature)
        }
    }

    private fun JsonObject.string(field: String): String {
        val value = get(field) as? JsonPrimitive
        require(value != null && value.isString) { "Expected text field $field" }
        return value.content
    }
}
