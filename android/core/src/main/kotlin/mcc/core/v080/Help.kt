package mcc.core.v080

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.MessageDigest

/** Each screen, component, menu and settings group has a help card in help.json. */
data class HelpEntry(val id: String, val route: String, val title: String, val what: String, val how: String,
                     val interactsWith: List<String>, val wiki: String, val sha256: String?, val appVersion: String?,
                     /**
                      * Service commands referenced by a help card. Include them in the checksum only when
                      * present.
                      */
                     val cmd: List<String> = emptyList())

data class HelpMapFile(val format: String, val appVersion: String, val lang: String, val entries: List<HelpEntry>) {
    fun byId(id: String) = entries.firstOrNull { it.id == id }
    fun byRoute(route: String) = entries.firstOrNull { it.route == route }
}

object Help {
    const val FORMAT = "mcc-help-map-1"
    val FIELDS = listOf("id", "route", "title", "what", "how", "interacts_with", "wiki")
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): HelpMapFile {
        val o = json.parseToJsonElement(text).jsonObject
        fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
        val es = (o["entries"] as? JsonArray ?: JsonArray(emptyList())).map { it.jsonObject }.map { e ->
            HelpEntry(e.s("id").orEmpty(), e.s("route").orEmpty(), e.s("title").orEmpty(), e.s("what").orEmpty(),
                e.s("how").orEmpty(), (e["interacts_with"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList(),
                e.s("wiki").orEmpty(), e.s("sha256"), e.s("app_version"),
                (e["cmd"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList())
        }
        return HelpMapFile(o.s("format").orEmpty(), o.s("app_version").orEmpty(), o.s("lang").orEmpty(), es)
    }

    /** Serialize entries with sorted keys, compact JSON separators and unescaped Unicode for the entry checksum. */
    fun canon(e: HelpEntry): String {
        val m = sortedMapOf<String, Any>("id" to e.id, "route" to e.route, "title" to e.title, "what" to e.what,
            "how" to e.how, "interacts_with" to e.interactsWith, "wiki" to e.wiki)
        if (e.cmd.isNotEmpty()) m["cmd"] = e.cmd
        return "{" + m.entries.joinToString(",") { (k, v) -> q(k) + ":" + (if (v is List<*>) "[" + v.joinToString(",") { q(it.toString()) } + "]" else q(v.toString())) } + "}"
    }

    fun sha(e: HelpEntry): String = MessageDigest.getInstance("SHA-256").digest(canon(e).toByteArray()).joinToString("") { "%02x".format(it) }

    private fun q(s: String): String = buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            '\b' -> append("\\b"); '\u000c' -> append("\\f")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }

    private val LATIN = Regex("[A-Za-z]")
    private val DASH = Regex("[\u2013\u2014]")

    /**
     * Check that each app route has a card and every card points to a valid route.
     * Report broken links, checksum errors and text format issues. An empty list means all checks passed.
     */
    fun gate(map: HelpMapFile, routes: Collection<String>): List<String> = buildList {
        if (map.format != FORMAT) add("expected format $FORMAT, got ${map.format}")
        if (map.lang != "en") add("expected help language en, got ${map.lang}")
        val ids = map.entries.map { it.id }
        ids.groupingBy { it }.eachCount().filter { it.value > 1 }.keys.forEach { add("duplicate ID $it") }
        val have = map.entries.map { it.route }.toSet()
        routes.filter { it !in have }.forEach { add("missing “?” help card for screen or section $it") }
        map.entries.filter { it.route !in routes }.forEach { add("orphan help card ${it.id} points to a missing screen or section ${it.route}") }
        map.entries.forEach { e ->
            e.interactsWith.filter { it !in ids }.forEach { add("card ${e.id} links to missing card $it") }
            if (e.sha256 != null && e.sha256 != sha(e)) add("card ${e.id} changed outside the help source")
            if (e.sha256 == null) add("missing checksum for ${e.id}")
            if (!LATIN.containsMatchIn(e.title) || !LATIN.containsMatchIn(e.what) || !LATIN.containsMatchIn(e.how)) add("card ${e.id} lacks English text")
            if (DASH.containsMatchIn(e.title + e.what + e.how)) add("use a hyphen instead of an em dash in ${e.id}")
        }
    }

    /** read-only traversal (help-walk on the phone side): breadth first over interacts_with; 0.8.4: no depth limit by default (the whole map) */
    fun walk(map: HelpMapFile, start: String, depth: Int = Int.MAX_VALUE): List<Pair<Int, HelpEntry>> {
        val out = mutableListOf<Pair<Int, HelpEntry>>(); val seen = mutableSetOf<String>()
        var level = listOfNotNull(map.byId(start)); var d = 0
        while (level.isNotEmpty() && d <= depth) {
            val next = mutableListOf<HelpEntry>()
            level.forEach { e -> if (seen.add(e.id)) { out += d to e; e.interactsWith.mapNotNullTo(next) { map.byId(it) } } }
            level = next; d++
        }
        return out
    }

    /** help-map export for MCC (`help-import`): the same file, entries only (blocks live on the MCC side) */
    fun export(map: HelpMapFile): String = buildString {
        append("{\"format\":\"").append(FORMAT).append("\",\"app_version\":\"").append(map.appVersion).append("\",\"lang\":\"en\",\"entries\":[")
        append(map.entries.joinToString(",") { e -> canon(e).dropLast(1) + ",\"sha256\":\"" + sha(e) + "\",\"app_version\":\"" + map.appVersion + "\"}" })
        append("]}")
    }

}

/**
 * Display help-check results including stale references to earlier file versions. Count stale references even if
 * ordinary checks passed.
 */
object HelpCheckView {
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun arr(o: JsonObject, k: String) = (o[k] as? JsonArray)?.toList().orEmpty()

    /** "id: file (state)" for each block file that is not ok */
    fun notOk(o: JsonObject): List<String> = arr(o, "block_files").mapNotNull { it as? JsonObject }
        .filter { (it.s("state") ?: "ok") != "ok" }
        .map { "${it.s("id") ?: "?"}: ${it.s("file") ?: "?"} (${it.s("state")}" + (it.s("cited")?.let { c -> ", cited ${c.take(12)}" } ?: "") + ")" }

    fun staleRefs(o: JsonObject) = arr(o, "block_files").mapNotNull { it as? JsonObject }.count { it.s("state") == "stale_ref" }

    fun summary(o: JsonObject): String =
        "cards ${o.s("entries") ?: "?"}, issues ${arr(o, "problems").size}, changed files ${arr(o, "block_files_changed").size}, " +
            "stale links (stale_ref) ${staleRefs(o)}"
}
