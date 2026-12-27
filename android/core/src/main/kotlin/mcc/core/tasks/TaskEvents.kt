package mcc.core.tasks

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import mcc.core.mcc.CaptureItem
import mcc.core.mcc.TaskStatus
import java.io.File

/**
 * These rules list the statuses users can set manually and the fields each status requires.
 * Confirmation requires a Ledger receipt and witness verification. The local status picker cannot
 * create a confirmation or a completion record.
 */
object StatusRules {
    enum class Field(val key: String, val ru: String) {
        REASON("reason", "reason"),
        HOLDER("holder", "who is holding it"),
        ROOT_CAUSE("root_cause", "root cause"),
        NEED("need", "what is needed"),
        ESTIMATE("estimate", "expected resolution time"),
        QUESTION("question", "question for the user"),
        REVIEWER_KIND("reviewer_kind", "reviewer (user / agent / human)"),
        REVIEWER_ID("reviewer_id", "reviewer ID"),
        RETURNED_BY("returned_by", "who returned it"),
        WHY("why", "reason for return"),
    }

    /** what the user may pick in the sheet, in sheet order */
    val SETTABLE: List<TaskStatus> = listOf(
        TaskStatus.PLANNED, TaskStatus.WORKING, TaskStatus.PAUSED, TaskStatus.BLOCKED, TaskStatus.WAITING_USER,
        TaskStatus.REVIEW, TaskStatus.REWORK, TaskStatus.DONE_CLAIMED, TaskStatus.CANCELLED,
    )

    const val CONFIRMED_NOTE = "a Ledger receipt and witness verification are required. Ledger is not connected yet"

    val REQUIRED: Map<TaskStatus, List<Field>> = mapOf(
        TaskStatus.PAUSED to listOf(Field.REASON),
        TaskStatus.BLOCKED to listOf(Field.HOLDER, Field.ROOT_CAUSE, Field.NEED, Field.ESTIMATE),
        TaskStatus.WAITING_USER to listOf(Field.QUESTION),
        TaskStatus.REVIEW to listOf(Field.REVIEWER_KIND, Field.REVIEWER_ID),
        TaskStatus.REWORK to listOf(Field.RETURNED_BY, Field.WHY),
        TaskStatus.CANCELLED to listOf(Field.REASON),
    )

    fun required(s: TaskStatus): List<Field> = REQUIRED[s].orEmpty()

    /** Statuses reachable from [from] by the user. Same status: no. Cancelled: only back to planned. Confirmed: none. */
    fun allowedFrom(from: TaskStatus?): List<TaskStatus> = when (from) {
        TaskStatus.CONFIRMED -> emptyList()
        TaskStatus.CANCELLED -> listOf(TaskStatus.PLANNED)
        else -> SETTABLE.filter { it != from }
    }

    fun canSet(from: TaskStatus?, to: TaskStatus) = to != TaskStatus.CONFIRMED && to in allowedFrom(from)

    /** required fields that are blank */
    fun missing(to: TaskStatus, fields: Map<String, String>): List<Field> =
        required(to).filter { fields[it.key].isNullOrBlank() }

    /** error text or null when the change is valid */
    fun check(from: TaskStatus?, to: TaskStatus, fields: Map<String, String>): String? = when {
        to == TaskStatus.CONFIRMED -> "“${to.ru}”: $CONFIRMED_NOTE"
        !canSet(from, to) -> "Cannot move from “${from?.ru ?: "no status"}” to “${to.ru}”"
        missing(to, fields).isNotEmpty() -> "Required fields - " + missing(to, fields).joinToString(", ") { it.ru }
        else -> null
    }
}

data class TaskEvent(
    val seq: Int,
    val ts: String,
    val taskId: String,
    val revision: String?,
    /** "status" or "assignee" */
    val kind: String,
    val status: TaskStatus? = null,
    val fields: Map<String, String> = emptyMap(),
    val assignee: String? = null,
    /** id of the event this one follows (taskId#seq-1), null for the first */
    val causalRef: String? = null,
    val writer: String = "user",
    val authority: String = "user",
) {
    val id: String get() = "$taskId#$seq"
}

/** what the phone-local log says now (folded) */
data class TaskLocalState(val status: TaskStatus?, val fields: Map<String, String>, val assignee: String?,
                          val events: List<TaskEvent>)

/**
 * The phone keeps an append-only event log for each task in <dir>/<task>.jsonl.
 * These local events stay on the phone. Existing entries are never edited or removed.
 */
class TaskEventLog(private val dir: File, private val clock: () -> String) {
    private val json = Json { ignoreUnknownKeys = true }
    private val ID = Regex("^[A-Za-z0-9][A-Za-z0-9_.:-]{2,80}$")
    private val ASSIGNEE = Regex("^[^\\n\\r]{1,60}$")

    fun file(taskId: String): File {
        require(ID.matches(taskId)) { "invalid task ID" }
        return File(dir, taskId.replace(':', '_') + ".jsonl")
    }

    fun read(taskId: String): List<TaskEvent> {
        val f = file(taskId)
        if (!f.isFile) return emptyList()
        return f.readLines(Charsets.UTF_8).mapNotNull { l -> runCatching { decode(json.parseToJsonElement(l).jsonObject) }.getOrNull() }
    }

    fun state(taskId: String): TaskLocalState {
        val ev = read(taskId)
        var st: TaskStatus? = null; var fields = emptyMap<String, String>(); var who: String? = null
        ev.forEach { e ->
            when (e.kind) {
                "status" -> { st = e.status; fields = e.fields }
                "assignee" -> who = e.assignee
            }
        }
        return TaskLocalState(st, fields, who, ev)
    }

    /** validated status change; [from] = what the user sees now (local state, else MCC's) */
    fun setStatus(taskId: String, revision: String?, from: TaskStatus?, to: TaskStatus, fields: Map<String, String>): TaskEvent {
        StatusRules.check(from, to, fields)?.let { throw IllegalArgumentException(it) }
        val keep = StatusRules.required(to).associate { it.key to fields.getValue(it.key).trim() } +
            fields.filterKeys { k -> StatusRules.Field.entries.any { it.key == k } }.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() }
        return append(taskId) { seq, ref -> TaskEvent(seq, clock(), taskId, revision, "status", status = to, fields = keep, causalRef = ref) }
    }

    fun setAssignee(taskId: String, revision: String?, who: String?): TaskEvent {
        val w = who?.trim()?.takeIf { it.isNotEmpty() }
        require(w == null || ASSIGNEE.matches(w)) { "assignee name must be a single line of up to 60 characters" }
        return append(taskId) { seq, ref -> TaskEvent(seq, clock(), taskId, revision, "assignee", assignee = w, causalRef = ref) }
    }

    private fun append(taskId: String, make: (Int, String?) -> TaskEvent): TaskEvent {
        val last = read(taskId).lastOrNull()
        val e = make((last?.seq ?: 0) + 1, last?.id)
        dir.mkdirs()
        file(taskId).appendText(encode(e).toString() + "\n", Charsets.UTF_8)
        return e
    }

    private fun encode(e: TaskEvent): JsonObject = buildJsonObject {
        put("seq", e.seq); put("ts", e.ts); put("task_id", e.taskId); put("revision", e.revision)
        put("writer", e.writer); put("authority", e.authority); put("kind", e.kind)
        put("causal_ref", e.causalRef)
        e.status?.let { put("status", it.raw) }
        if (e.kind == "assignee") put("assignee", e.assignee)
        if (e.fields.isNotEmpty()) putJsonObject("fields") { e.fields.forEach { (k, v) -> put(k, v) } }
        put("pushed", false)
    }

    private fun decode(o: JsonObject): TaskEvent {
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        return TaskEvent(
            seq = o["seq"]!!.jsonPrimitive.intOrNull!!, ts = s("ts") ?: "", taskId = s("task_id")!!, revision = s("revision"),
            kind = s("kind")!!, status = s("status")?.let { TaskStatus.parse(it) },
            fields = (o["fields"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content }.orEmpty(),
            assignee = s("assignee"), causalRef = s("causal_ref"), writer = s("writer") ?: "user", authority = s("authority") ?: "user",
        )
    }
}

/** The two chips on a task card. */
object TaskChips {
    /** the status the app shows: the user's last phone-local event wins over MCC's field */
    fun status(item: CaptureItem, local: TaskLocalState?): TaskStatus? = local?.status ?: item.taskStatus

    /** "where it is / who has it": local assignee, else the reviewer, else where the record physically is */
    fun location(item: CaptureItem, local: TaskLocalState?): String {
        local?.assignee?.let { return "held by $it" }
        local?.takeIf { it.status == TaskStatus.REVIEW }?.fields?.get("reviewer_id")?.let { return "reviewed by $it" }
        return when {
            item.onPhoneOnly -> "on this phone"
            item.revision?.receipt != null -> "in Coura (on this phone)"
            item.status == "pushed" || item.pushedAt != null -> "in the repository"
            else -> "on this phone"
        }
    }

    /** v0.6.1: [time] turns the stored UTC ts into the chosen zone (the app passes MccTime.display) */
    fun historyLine(e: TaskEvent, time: (String) -> String = { it.take(16).replace('T', ' ') }): String = when (e.kind) {
        "status" -> "${time(e.ts)}  status → ${e.status?.ru ?: "?"}" +
            (if (e.fields.isNotEmpty()) " (" + e.fields.entries.joinToString("; ") { "${it.key}: ${it.value}" } + ")" else "")
        "assignee" -> "${time(e.ts)}  assignee → ${e.assignee ?: "unassigned"}"
        else -> "${time(e.ts)}  ${e.kind}"
    }
}
