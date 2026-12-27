package mcc.core.exec

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

// Agent registry for service version 3.1.10.

/** one agent of ~/mcc/agents.json */
data class AgentRow(val id: String, val name: String, val channel: String, val channelPath: String?, val roles: List<String>,
                    val rolesRu: List<String>, val notes: String?) {
    /** the JSON sent with `agent-set --agent-json=...` (argv, never a shell string) */
    fun toJson(): String = buildJsonObject {
        put("id", id); put("name", name)
        put("channel", buildJsonObject { put("kind", channel); channelPath?.takeIf { it.isNotBlank() }?.let { put("path", it) } })
        put("roles", buildJsonArray { roles.forEach { add(JsonPrimitive(it)) } })
        notes?.takeIf { it.isNotBlank() }?.let { put("notes", it) }
    }.toString()
}
data class AgentTrashRow(val file: String, val id: String, val name: String, val at: String?, val until: String?, val roles: List<String>)
data class AgentRegistry(val agents: List<AgentRow>, val trash: List<AgentTrashRow>, val roles: List<String>, val rolesRu: Map<String, String>,
                  val channels: List<String>, val channelsRu: Map<String, String>, val trashDays: Int, val file: String?) {
    companion object {
        /** used before the first read (the same lists as MCC 3.1.10) */
        val ROLES = listOf("cutter", "executor", "reviewer", "witness", "reconciler")
        val ROLES_RU = mapOf("cutter" to "splitter", "executor" to "assignee", "reviewer" to "reviewer", "witness" to "witness",
            "reconciler" to "Agenda reviewer")
        val CHANNELS = listOf("bus", "outbox", "manual")
        val CHANNELS_RU = mapOf("bus" to "bus", "outbox" to "outbox (push / pull)", "manual" to "manual")
        val ID_RX = Regex("^[a-z0-9][a-z0-9._-]{0,39}$")
    }
}

data class WikiSectionRef(val id: String, val title: String)
data class WikiPage(val file: String, val title: String, val sections: List<WikiSectionRef>)
data class WikiIndex(val pages: List<WikiPage>, val sectionCount: Int, val release: String?)
data class WikiSection(val id: String, val file: String, val title: String, val text: String)
data class WikiAnswer(val query: String, val route: String?, val answer: String?, val cite: String?, val model: String?, val why: String?) {
    val routeRu: String get() = ROUTE_RU[route] ?: (route ?: "unknown")
    companion object {
        val ROUTE_RU = mapOf("data" to "MCC data (no model)", "light" to "lightweight help model",
            "current_model_strict" to "current model, help only", "snippet" to "verbatim help excerpt",
            "working_model" to "working model outside help", "no_model" to "no model")
    }
}

data class CtxItem(val id: String, val text: String, val by: String?, val at: String?, val tokens: Int?, val kind: String?)
data class CtxPending(val id: String, val op: String, val target: String?, val by: String?, val at: String?, val state: String)
data class ContextView(val version: Int, val sha256: String?, val model: String?, val modelSince: String?,
                       val pinned: List<CtxItem>, val sliding: List<CtxItem>, val pending: List<CtxPending>, val warnings: List<String>,
                       val usedTokens: Int, val pinnedTokens: Int, val cap: Int, val fill: Double, val soft: Double, val hard: Double,
                       val compressor: String?, val compressNote: String?, val evictedCount: Int) {
    fun textOf(id: String?): String? = (pinned + sliding).firstOrNull { it.id == id }?.text
}

/**
 * Card suggestions start as suggested. User actions determine acceptance or rejection. Read older from_bucket
 * and proposed fields as fromName and suggested.
 */
data class CardSuggestion(val id: String, val text: String, val from: String?, val spans: List<Span>, val status: String, val taskId: String?,
                          val alsoFrom: List<String> = emptyList(), val suggestedBy: List<String> = emptyList(), val because: String? = null,
                          val fromName: String? = null) {
    val accepted: Boolean get() = status == "accepted"
    val rejected: Boolean get() = status == "rejected"
    val open: Boolean get() = !accepted && !rejected
}
data class SuggestionRejected(val captureId: String?, val suggestionId: String?)
data class SuggestionAccepted(val captureId: String?, val taskId: String?)

object Parse071 {
    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.let { if (it is JsonNull) null else it.content }
    private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.dbl(k: String): Double? = (this[k] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
    private fun JsonObject.objs(k: String): List<JsonObject> = (this[k] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()
    private fun JsonObject.strs(k: String): List<String> = (this[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.content } ?: emptyList()
    private fun JsonObject.map(k: String): Map<String, String> = obj(k)?.mapNotNull { (a, v) -> (v as? JsonPrimitive)?.content?.let { a to it } }?.toMap() ?: emptyMap()

    fun agentsOf(a: JsonObject): AgentRegistry = AgentRegistry(
        a.objs("agents").mapNotNull { x -> x.str("id")?.let { id ->
            val ch = x.obj("channel")
            AgentRow(id, x.str("name") ?: id, ch?.str("kind") ?: x.str("channel") ?: "manual", ch?.str("path"), x.strs("roles"),
                x.strs("roles_ru"), x.str("notes")) } },
        a.objs("trash").mapNotNull { t -> t.str("file")?.let { AgentTrashRow(it, t.str("id") ?: "?", t.str("name") ?: (t.str("id") ?: "?"),
            t.str("at"), t.str("until"), t.strs("roles")) } },
        a.strs("roles").ifEmpty { AgentRegistry.ROLES }, a.map("roles_ru").ifEmpty { AgentRegistry.ROLES_RU },
        a.strs("channels").ifEmpty { AgentRegistry.CHANNELS }, a.map("channels_ru").ifEmpty { AgentRegistry.CHANNELS_RU },
        a.int("trash_days") ?: mcc.core.v080.TrashPeriod.DEFAULT, a.str("file"))

    /** `agents` -> envelope agents; agent-set / agent-remove / agent-restore -> result.registry (if MCC sent it) */
    fun agents(o: JsonObject): AgentRegistry? = (o.obj("agents") ?: o.obj("result")?.obj("registry"))?.let(::agentsOf)
    /** the mutating replies: the result itself (the screen reads the registry again) */
    fun agentResult(o: JsonObject): String? = o.obj("result")?.let { r -> r.obj("agent")?.str("name") ?: r.str("id") ?: "ok" }

    fun wiki(o: JsonObject): WikiIndex? = o.obj("wiki")?.let { w ->
        WikiIndex(w.objs("pages").map { p -> WikiPage(p.str("file") ?: "", p.str("title") ?: (p.str("file") ?: ""),
            p.objs("sections").mapNotNull { s -> s.str("id")?.let { WikiSectionRef(it, s.str("title") ?: it) } }) },
            w.int("section_count") ?: 0, w.str("release"))
    }
    fun section(o: JsonObject): WikiSection? = o.obj("section")?.let { s ->
        s.str("id")?.let { WikiSection(it, s.str("file") ?: "", s.str("title") ?: it, s.str("text") ?: "") } }
    fun answer(o: JsonObject): WikiAnswer? = o.obj("answer")?.let { a ->
        WikiAnswer(a.str("query") ?: "", a.str("route"), a.str("answer"), a.str("cite"), a.str("model"), a.str("why")) }

    private fun ctxItems(c: JsonObject, k: String) = c.objs(k).mapNotNull { x -> x.str("id")?.let {
        CtxItem(it, x.str("text") ?: "", x.str("by"), x.str("at"), x.int("tokens"), x.str("kind")) } }
    fun context(o: JsonObject): ContextView? = o.obj("context")?.let { c ->
        ContextView(c.int("version") ?: 0, c.str("sha256"), c.obj("model")?.str("current"), c.obj("model")?.str("since"),
            ctxItems(c, "pinned"), ctxItems(c, "sliding"),
            c.objs("pending").mapNotNull { p -> p.str("id")?.let { PendingOf(it, p) } },
            c.objs("warnings").mapNotNull { it.str("text") ?: it.str("code") } + c.strs("warnings"),
            c.int("used_tokens") ?: 0, c.int("pinned_tokens") ?: 0, c.int("cap") ?: 2000, c.dbl("fill") ?: 0.0,
            c.dbl("soft") ?: 0.60, c.dbl("hard") ?: 0.75, c.str("compressor"), c.str("compress_note"), c.int("evicted_count") ?: 0)
    }
    private fun PendingOf(id: String, p: JsonObject) = CtxPending(id, p.str("op") ?: "unpin", p.str("target"), p.str("by"), p.str("at"),
        p.str("state") ?: "waiting_user")
    fun contextResult(o: JsonObject): String? = o.obj("result")?.let { r -> r.str("state") ?: r.str("result") ?: "ok" }

    /** `suggest` / `suggest-set` -> "on" | "off" */
    fun suggest(o: JsonObject): String? = o.str("suggest")
    fun accepted(o: JsonObject): SuggestionAccepted? = o.obj("result")?.let { SuggestionAccepted(it.str("capture_id"), it.str("task_id")) }
    fun rejected(o: JsonObject): SuggestionRejected? = o.obj("result")?.let { SuggestionRejected(it.str("capture_id"), it.str("suggestion_id")) }
    private fun state(s: String?): String = when (s) { "accepted", "rejected" -> s; else -> "suggested" }

    /** card suggestions[] (tolerant: absent -> empty; a string item -> text; unknown fields ignored) */
    fun suggestions(c: JsonObject): List<CardSuggestion> = (c["suggestions"] as? JsonArray).orEmpty().mapIndexedNotNull { k, x ->
        when (x) {
            is JsonPrimitive -> x.takeIf { it !is JsonNull }?.content?.takeIf { it.isNotBlank() }?.let { CardSuggestion("s${k + 1}", it, null, emptyList(), "suggested", null) }
            is JsonObject -> x.str("text")?.takeIf { it.isNotBlank() }?.let { t ->
                CardSuggestion(x.str("id") ?: "s${k + 1}", t, x.str("from"),
                    x.objs("source_spans").map { Span(it.int("start"), it.int("end"), it.str("quote") ?: "") },
                    state(x.str("status")), x.str("task_id"), x.strs("also_from"), x.strs("suggested_by"), x.str("because"),
                    x.str("from_bucket")) }
            else -> null
        }
    }
    @Suppress("unused") private fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull
}
