package mcc.core.audio

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Read the recording settings bundled in core/src/main/resources/mcc/paths.json.
 * Reject missing or invalid values instead of embedding fallback settings.
 */
object PathsJson {
    const val RESOURCE = "/mcc/paths.json"
    /** Bounds supported by libopus. */
    val OPUS_KBPS_RANGE = 6..510

    fun load(): String = (PathsJson::class.java.getResourceAsStream(RESOURCE)
        ?: throw IllegalStateException("$RESOURCE missing from build")).use { it.readBytes().decodeToString() }

    fun opusBitrateKbps(text: String): Int {
        val audio = Json.parseToJsonElement(text) as? JsonObject
        val a = audio?.get("audio") as? JsonObject ?: throw IllegalArgumentException("Missing audio section in paths.json")
        val v = (a["opus_bitrate_kbps"] as? JsonPrimitive)?.intOrNull
            ?: throw IllegalArgumentException("Missing audio.opus_bitrate_kbps in paths.json")
        require(v in OPUS_KBPS_RANGE) { "audio.opus_bitrate_kbps=$v is outside $OPUS_KBPS_RANGE in paths.json" }
        return v
    }
}
