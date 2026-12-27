package mcc.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import mcc.core.agenda.AgendaStep
import mcc.core.board.PlanText

@Composable
internal fun AgendaMaterials(
    steps: List<AgendaStep>,
    labelSteps: Boolean = false,
    onStep: ((AgendaStep) -> Unit)? = null,
) {
    val visible = steps.filterNot { it.withheld }
    val results = visible.filter { it.results.isNotEmpty() }
    val attachments = visible.mapNotNull { step ->
        val shared = step.attachments.filter { it.privacy == "shared" }
        shared.takeIf { it.isNotEmpty() }?.let { step to it }
    }
    Column(Modifier.testTag("board-materials"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BoardTitledPanel("Results") {
            if (results.isEmpty()) MaterialNote("No results published yet.")
            results.forEach { step ->
                step.results.forEach { result ->
                    BoardPanel(Modifier.testTag("board-material-result-${step.id}"), inner = true) {
                        Text(result.title, style = MaterialTheme.typography.titleSmall)
                        MaterialNote(when (result.kind) {
                            "report" -> "Report"
                            "file" -> "File"
                            "commit" -> "Commit"
                            "link" -> "Link"
                            else -> "Material"
                        })
                        SelectionContainer { MaterialNote(result.ref) }
                        if (labelSteps) MaterialStep(step, onStep)
                    }
                }
            }
        }
        BoardTitledPanel("Attachments") {
            if (attachments.isEmpty()) MaterialNote("No attachments listed.")
            attachments.forEach { (step, files) ->
                files.forEach { file ->
                    BoardPanel(Modifier.testTag("board-material-attachment-${step.id}"), inner = true) {
                        Text(file.name, style = MaterialTheme.typography.titleSmall)
                        MaterialNote("${file.type} · ${file.size} B")
                        if (labelSteps) MaterialStep(step, onStep)
                    }
                }
            }
        }
    }
}

@Composable
private fun MaterialStep(step: AgendaStep, onStep: ((AgendaStep) -> Unit)?) {
    if (onStep == null) MaterialNote(PlanText.title(step))
    else TextButton(onClick = { onStep(step) }) { Text(PlanText.title(step)) }
}

@Composable
private fun MaterialNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
