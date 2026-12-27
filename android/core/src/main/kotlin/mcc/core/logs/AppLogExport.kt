package mcc.core.logs

import java.io.File

/** Export allowlisted app logs only. Exclude logcat because its content is unpredictable. */
object AppLogExport {
    /** Only these files from filesDir are eligible. */
    val ALLOWLIST: List<String> = listOf("errors.jsonl", "cloud-journal.jsonl", "files-journal.jsonl")
    /**
     * Export only these fields. Exclude free text such as error, URL, source and destination even without an
     * idea marker. Keep aligned with mcc_logs.APP_LOG_FIELDS.
     */
    val FIELDS: Map<String, List<String>> = mapOf(
        "errors.jsonl" to listOf("at", "stage"),
        "cloud-journal.jsonl" to listOf("at", "stage", "model", "chars_sent", "ok", "ms"),
        "files-journal.jsonl" to listOf("at", "plan_id", "op"),
    )
    const val FIELD_MAX = 64
    private val VALUE = Regex("^[A-Za-z0-9_.:+\\-]*$")
    const val TAIL = 500
    const val LOGCAT_NOTE = "== Logcat excluded because it may contain private idea text"
    private val IDEA = Regex("(?i)idea")
    private val IDEA_DIRS = setOf("ideas")

    fun ideaDenied(name: String): Boolean = IDEA.containsMatchIn(name) || name.lowercase().trim('/').split('/').any { it in IDEA_DIRS }

    /** Filter one JSONL record. Skip invalid JSON and rows without allowed fields. */
    fun fieldsOnly(line: String, keep: List<String>): String? {
        val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(line) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return null
        val r = kotlinx.serialization.json.buildJsonObject {
            for (k in keep) {
                val v = o[k] ?: continue
                when (v) {
                    is kotlinx.serialization.json.JsonPrimitive ->
                        if (!v.isString || (v.content.length <= FIELD_MAX && VALUE.matches(v.content))) put(k, v)
                        else put(k, kotlinx.serialization.json.JsonPrimitive("<hidden>"))
                    else -> {}
                }
            }
        }
        return r.toString()
    }

    fun build(filesDir: File): String {
        val sb = StringBuilder()
        for (n in ALLOWLIST) {
            if (ideaDenied(n)) continue
            val f = File(filesDir, n)
            if (!f.isFile || f.canonicalFile.parentFile != filesDir.canonicalFile) continue   // Reject links outside the expected folder, including idea storage.
            sb.append("== ").append(n).append('\n')
            val keep = FIELDS[n] ?: continue
            runCatching { f.readLines().takeLast(TAIL).mapNotNull { fieldsOnly(it, keep) }.filterNot { IDEA.containsMatchIn(it) }.forEach { sb.append(it).append('\n') } }
        }
        sb.append(LOGCAT_NOTE).append('\n')
        return sb.toString()
    }
}
