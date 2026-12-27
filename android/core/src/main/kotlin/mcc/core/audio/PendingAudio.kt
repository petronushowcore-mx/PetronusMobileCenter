package mcc.core.audio

import kotlinx.serialization.json.*
import java.io.File

/**
 * Track an in-progress recording across restarts. Store only path, URI and time. A late bridge response or the
 * next launch moves the recording to the vault.
 */
class PendingAudio(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    data class Entry(val path: String, val uri: String?, val at: Long)

    fun save(path: String, uri: String?) {
        val o = buildJsonObject { put("path", path); uri?.let { put("uri", it) }; put("at", now()) }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp"); tmp.writeText(o.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(file)) { file.writeText(o.toString(), Charsets.UTF_8); tmp.delete() }
    }

    fun load(): Entry? = runCatching {
        val o = Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
        Entry(o["path"]!!.jsonPrimitive.content, o["uri"]?.jsonPrimitive?.contentOrNull, o["at"]!!.jsonPrimitive.long)
    }.getOrNull()

    fun clear() { file.delete() }

    /** Require an unexpired matching path. Text-only replies cannot match. */
    fun matches(path: String, at: Long, replyAudio: String?): Boolean =
        replyAudio != null && replyAudio == path && now() - at <= MAX_AGE_MS

    fun stale(e: Entry): Boolean = now() - e.at > MAX_AGE_MS

    companion object { const val MAX_AGE_MS = 24L * 3600 * 1000 }
}
