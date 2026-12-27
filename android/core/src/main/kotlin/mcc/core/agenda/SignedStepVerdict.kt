package mcc.core.agenda

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import mcc.core.accept.UiSig
import mcc.core.accept.UiSigner

/** Exact wire for one phone verdict. The caller supplies the independently provisioned audience. */
object SignedStepVerdict {
    const val FORMAT = "mcc-agenda-signed-step-verdict-1"
    private val uuid = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
    private val digest = Regex("[0-9a-f]{64}")
    private val signature = Regex("[0-9a-f]{128}")
    private val base64url = Regex("[A-Za-z0-9_-]+")
    private val encoder = Base64.getUrlEncoder().withoutPadding()

    fun validAudience(value: String): Boolean = uuid.matches(value)
    fun validKeyId(value: String): Boolean = digest.matches(value)

    /** A structural readback. Authentication against the enrolled key is a separate check. */
    data class Stored(val wrapper: JsonObject, val request: JsonObject)

    fun sign(request: JsonObject, audience: String, signer: UiSigner): JsonObject {
        require(uuid.matches(audience)) { "Invalid verdict audience" }
        val checked = checkRework(request)
        val requestBytes = OurAgendaRequests.bytes(checked)
        val key = signer.publicPoint()
        require(key.size == 65 && key[0] == 4.toByte()) { "Expected an uncompressed P-256 point" }
        val keyId = OurAgendaTransport.digest(key)
        val signed = UiSig.sign(signer, preimage(audience, keyId, OurAgendaTransport.digest(requestBytes)))

        return buildJsonObject {
            put("format", FORMAT)
            put("event_id", checked.getValue("event_id"))
            put("request_b64", encoder.encodeToString(requestBytes))
            put("proof", buildJsonObject {
                put("audience", audience)
                put("key_id", keyId)
                put("signature", signed)
            })
        }
    }

    /** Validate exact persisted bytes and recover the request. No signing or verification key lookup. */
    fun restore(bytes: ByteArray): Stored {
        require(bytes.size in 1..OurAgendaRequests.PAYLOAD_LIMIT) { "Invalid signed verdict size" }
        val wrapper = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
        require(wrapper.keys == setOf("format", "event_id", "request_b64", "proof") &&
            wrapper["format"] == JsonPrimitive(FORMAT) &&
            bytes.contentEquals(OurAgendaRequests.bytes(wrapper))) { "Invalid signed verdict envelope" }
        val proof = wrapper["proof"] as? JsonObject ?: throw IllegalArgumentException("Missing verdict proof")
        require(proof.keys == setOf("audience", "key_id", "signature")) { "Invalid verdict proof fields" }
        require(uuid.matches(proof.string("audience")) && digest.matches(proof.string("key_id"))) {
            "Invalid verdict proof scope"
        }
        val hex = proof.string("signature")
        require(signature.matches(hex)) { "Invalid verdict signature encoding" }
        val raw = ByteArray(64) { index -> hex.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
        require(raw.contentEquals(UiSig.rawLowS(UiSig.der(raw)))) { "Expected a low-S P-256 signature" }

        val encoded = wrapper.string("request_b64")
        require(encoded.length in 1..OurAgendaRequests.PAYLOAD_LIMIT && base64url.matches(encoded)) {
            "Invalid verdict request encoding"
        }
        val requestBytes = Base64.getUrlDecoder().decode(encoded)
        val request = checkRework(Json.parseToJsonElement(requestBytes.decodeToString(throwOnInvalidSequence = true)).jsonObject)
        require(requestBytes.contentEquals(OurAgendaRequests.bytes(request)) &&
            encoder.encodeToString(requestBytes) == encoded &&
            wrapper["event_id"] == request["event_id"]) { "Signed verdict does not bind the exact request" }
        return Stored(wrapper, request)
    }

    internal fun preimage(audience: String, keyId: String, requestSha256: String): ByteArray {
        require(uuid.matches(audience) && digest.matches(keyId) && digest.matches(requestSha256))
        return listOf(FORMAT, audience, keyId, requestSha256).joinToString("\n", postfix = "\n")
            .toByteArray(Charsets.US_ASCII)
    }

    private fun checkRework(request: JsonObject): JsonObject {
        require(request["format"] == JsonPrimitive(OurAgendaRequests.STEP_VERDICT_V2) &&
            request["action"] == JsonPrimitive("rework")) { "Expected a v2 rework request" }
        return OurAgendaRequests.check(request)
    }

    private fun JsonObject.string(field: String): String {
        val value = get(field) as? JsonPrimitive
        require(value != null && value.isString) { "Expected a verdict string field" }
        return value.content
    }
}
