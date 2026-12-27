package mcc.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import mcc.core.agenda.AgendaFinalization
import mcc.core.agenda.AgendaFinalVerdict
import mcc.core.agenda.AgendaWitnessStage
import mcc.core.agenda.OurAgendaItem

@Composable
internal fun BoardFinalization(row: OurAgendaItem) {
    if (!row.showsFinalization) return
    BoardTitledPanel("Completion", Modifier.testTag("board-finalization")) {
        val report = (row.finalization as? AgendaFinalization.Report)
            ?.takeIf { it.planRevision == row.plan?.revision }
        val unknown = if (row.finalization == null) "Status unavailable" else "Revision unconfirmed"
        val map = when (report?.mapRecorded) {
            true -> "Recorded"
            false -> "Awaiting entry"
            null -> unknown
        }
        FinalizationStage("Navigation map", map)
        HorizontalDivider()
        val witness = when (report?.witness) {
            null -> unknown
            AgendaWitnessStage.NOT_VIEWED -> "Unread"
            AgendaWitnessStage.VIEWED -> "Reviewed"
            AgendaWitnessStage.PREPARING_VERDICT -> "Preparing verdict"
            AgendaWitnessStage.VERDICT_AVAILABLE -> when (report.verdict) {
                null -> "Verdict ready"
                AgendaFinalVerdict.ACCEPTED -> "Verdict · Accepted"
                AgendaFinalVerdict.REWORK -> "Verdict · Needs revision"
                AgendaFinalVerdict.INCONCLUSIVE -> "Verdict · Inconclusive"
            }
        }
        FinalizationStage("Witness", witness)
        HorizontalDivider()
        val acceptance = when (report?.acceptanceCompleted) {
            true -> "Completed"
            false -> "Awaiting completion"
            null -> unknown
        }
        FinalizationStage("Acceptance", acceptance)
    }
}

@Composable
private fun FinalizationStage(label: String, status: String) {
    Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(status, style = MaterialTheme.typography.bodyMedium)
    }
}
