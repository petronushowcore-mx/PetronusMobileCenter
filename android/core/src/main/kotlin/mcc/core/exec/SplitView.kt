package mcc.core.exec

import mcc.core.mcc.CaptureItem
import mcc.core.mcc.SubTask

/**
 * Use the server split when tasks_source is mcc-split-1. Otherwise mark local guesses as drafts awaiting server
 * processing.
 */
data class SplitView(
    val final: Boolean,
    val header: String,
    val rawText: String?,
    val rawSha256: String?,
    val rows: List<Row>,
    val warnings: List<String>,
    val sourceLine: String?,
) {
    data class Row(val n: Int, val title: String, val quadrant: String?, val agent: String?, val after: String, val subtaskId: String?)

    companion object {
        fun of(item: CaptureItem): SplitView {
            val rows = item.tasks.mapIndexed { i, t -> Row(i + 1, t.title, t.quadrant, t.targetAgent, afterLabel(t, item.tasks), t.subtaskId) }
            return if (item.serverSplit) SplitView(true, "Server analysis complete", item.rawText, item.rawSha256, rows, item.afterWarnings,
                item.tasksSource?.let { s -> listOfNotNull(s.model?.let { "model $it" }, s.at?.let { "time $it UTC" }).joinToString(", ").ifBlank { null } })
            else SplitView(false, ExecLabels.SERVER_PENDING, item.rawText ?: item.text, item.rawSha256, rows, item.afterWarnings, null)
        }

        /** Null means dependencies were unspecified. An empty list means explicitly independent. */
        fun afterLabel(t: SubTask, all: List<SubTask>): String = when {
            t.after == null -> ExecLabels.AFTER_UNDECLARED
            t.after.isEmpty() -> ExecLabels.AFTER_NONE
            else -> "after " + t.after.joinToString(", ") { n -> all.getOrNull(n - 1)?.let { "$n “${it.title}”" } ?: "$n" }
        }

        /** One task-card line summarising actions and declared dependencies. */
        fun cardLine(item: CaptureItem): String? {
            if (item.tasks.isEmpty()) return null
            if (item.tasks.all { it.after == null }) return ExecLabels.AFTER_UNDECLARED
            val dep = item.tasks.mapIndexedNotNull { i, t -> t.after?.takeIf { it.isNotEmpty() }?.let { "${i + 1} after ${it.joinToString(", ")}" } }
            return if (dep.isEmpty()) ExecLabels.AFTER_NONE else dep.joinToString(", ")
        }
    }
}

/** one Android notification per new mcc-notify-1 item; key = question_id, else the file name */
object NotifyDedupe {
    fun fresh(all: List<Notice>, seen: Set<String>): List<Notice> {
        val out = LinkedHashMap<String, Notice>()
        all.forEach { n -> if (n.dedupeKey !in seen && n.dedupeKey !in out) out[n.dedupeKey] = n }
        return out.values.toList()
    }
    /** a stable Android notification id from the key */
    fun androidId(n: Notice): Int = NotifyIds.execId(n.dedupeKey)
}

/** v0.6: merge of the bridge record with what mcc-exec knows (by capture_id) */
data class ExecView(val row: AgendaRow?, val task: ExecTask?) {
    val execution: Execution? get() = task?.execution
    val closedByModel: Boolean get() = row?.closedByModel == true || execution?.closedByModel == true
    val closeMark: String? get() = row?.closeMarkRu ?: execution?.confirmation?.modeRu
    val route: String? get() = execution?.route ?: row?.route
    val execStatus: String? get() = execution?.status ?: row?.execStatus
}
