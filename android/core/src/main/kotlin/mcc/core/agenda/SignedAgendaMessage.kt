package mcc.core.agenda

import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mcc.core.accept.UiSigner

/** The two fixed operator controls. Task thread text uses its existing format. */
object SignedAgendaMessage {
    const val FORMAT = "mcc-agenda-signed-message-1"
    const val REQUEST = "mcc-agenda-message-2"
    private const val LIMIT = 12_000
    private val hash = Regex("[0-9a-f]{64}")
    private val commit = Regex("[0-9a-f]{40}")
    private val anchor = Regex("[a-z0-9][a-z0-9-]{0,199}")
    private val step = Regex("none|s[1-9][0-9]*(/s[1-9][0-9]*)*")
    private val keys = setOf("format", "event_id", "by", "at", "device", "anchor", "step", "intent",
        "seen_item_sha256", "seen_source_commit", "message_binding")
    private val envelope = SignedAgendaEnvelope(FORMAT, "message", ::validate)

    data class Target(
        val anchor: String, val step: String, val seenItemSha256: String,
        val seenSourceCommit: String, val messageBinding: String
    )
    data class Stored(val wrapper: JsonObject, val request: JsonObject)

    fun validAudience(value: String) = envelope.validAudience(value)
    fun validKeyId(value: String) = envelope.validKeyId(value)

    fun request(eventId: String, at: String, device: String, target: Target, intent: String): JsonObject =
        validate(buildJsonObject {
            put("format", REQUEST)
            put("event_id", eventId)
            put("by", "user")
            put("at", at)
            put("device", device)
            put("anchor", target.anchor)
            put("step", target.step)
            put("intent", intent)
            put("seen_item_sha256", target.seenItemSha256)
            put("seen_source_commit", target.seenSourceCommit)
            put("message_binding", target.messageBinding)
        })

    fun sign(request: JsonObject, audience: String, signer: UiSigner): JsonObject =
        envelope.sign(request, audience, signer).also { require(OurAgendaRequests.bytes(it).size <= LIMIT) }

    fun restore(raw: ByteArray): Stored {
        require(raw.size <= LIMIT)
        val stored = envelope.restore(raw)
        return Stored(stored.wrapper, stored.request)
    }

    private fun validate(request: JsonObject): JsonObject {
        require(request.keys == keys)
        fun field(name: String): String =
            (request[name] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: error("message field")
        require(field("format") == REQUEST && field("by") == "user")
        require(validAudience(field("event_id")))
        OffsetDateTime.parse(field("at"))
        val device = field("device")
        require(device.startsWith("mcc-") && validAudience(device.removePrefix("mcc-")))
        require(anchor.matches(field("anchor")) && step.matches(field("step")))
        require(field("intent") in setOf("nudge", "where"))
        require(hash.matches(field("seen_item_sha256")) && commit.matches(field("seen_source_commit")))
        require(hash.matches(field("message_binding")))
        return request
    }
}
