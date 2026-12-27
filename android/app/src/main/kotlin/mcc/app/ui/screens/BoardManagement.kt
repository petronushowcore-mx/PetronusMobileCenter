package mcc.app.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import java.time.ZoneId
import mcc.core.agenda.AgendaManagement
import mcc.core.agenda.OurAgendaItem

private fun fieldName(id: String): String = when (id) {
    "executor" -> "worker"
    "plan" -> "plan"
    "current_step" -> "current step"
    "next_action" -> "next action"
    "pulse" -> "heartbeat"
    "deadline" -> "due date"
    "blocked.reason", "impossible.reason" -> "reason for stopping"
    "blocked.unblocker", "impossible.unblocker" -> "who can unblock it"
    "outcome" -> "result"
    "revisit_at" -> "return time"
    "conflicting_status" -> "conflicting task states"
    else -> if (id.startsWith("step:") && '.' in id) {
        val step = id.substringAfter("step:").substringBeforeLast('.')
        when (id.substringAfterLast('.')) {
            "goal" -> "goal of step $step"
            "method" -> "method for step $step"
            else -> id
        }
    } else id
}

private fun AgendaManagement.lines(zone: ZoneId): List<String> = buildList {
    if (missing.isNotEmpty()) add("Missing · " + missing.joinToString { fieldName(it) })
    revisitAt.forEach { (field, time) -> add("Unknown until " + (whenWords(time, zone) ?: time) + " · " + fieldName(field)) }
    blocked?.let { add("Blocked · " + it.reason + " · can be unblocked by " + it.unblocker) }
    impossible?.let { add("Impossible · " + it.reason + " · can be unblocked by " + it.unblocker) }
    errors.forEach { add("Unreadable field · " + fieldName(it)) }
}

private fun verdictWord(verdict: String?): String = when (verdict) {
    "confirmed" -> "Confirmed by the architecture"
    "dismissed" -> "Rejected by the architecture"
    "partial" -> "Partly confirmed by the architecture"
    else -> "Awaiting architecture review"
}

@Composable
internal fun ManagementPreview(row: OurAgendaItem) {
    row.management.lines(ZoneId.systemDefault()).forEach { line ->
        Text(line, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    if (row.management.findings.isNotEmpty()) Text("Witness findings · " + row.management.findings.size,
        style = MaterialTheme.typography.labelSmall)
}

@Composable
internal fun ManagementDetails(row: OurAgendaItem, zone: ZoneId) {
    val report = row.management
    val lines = report.lines(zone)
    if (lines.isNotEmpty()) BoardTitledPanel("Task status", Modifier.testTag("board-task-completeness")) {
        lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
    if (report.findings.isNotEmpty()) BoardTitledPanel("Witness findings", Modifier.testTag("board-task-findings")) {
        report.findings.forEach { finding ->
            Text(finding.witness + " · " + finding.optics, style = MaterialTheme.typography.labelLarge)
            Text(finding.subject + " · " + finding.summary, style = MaterialTheme.typography.bodyMedium)
            Text(verdictWord(finding.verdict), style = MaterialTheme.typography.labelMedium)
            Text(listOf(finding.evidenceRef, whenWords(finding.observedAt, zone) ?: finding.observedAt).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
