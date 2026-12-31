package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import mcc.app.LocalApp
import mcc.core.mcc.CaptureItem
import mcc.core.mcc.RuText
import mcc.core.tasks.DeleteAsk

/** Provide deletion on task rows and detail screens. Restore reverses it. */
private data class DeleteAskState(val id: String, val summary: String, val requested: Boolean)

/** the Agenda side as far as the phone knows (MCC has the last word in its reply) */
fun deleteIsRequest(item: CaptureItem?): Boolean = item == null || !item.onPhoneOnly

/** returns the tap handler (id, summary, item); shows the question when the 24-hour window is closed */
@Composable
fun rememberTaskDelete(): (String, String, CaptureItem?) -> Unit {
    val app = LocalApp.current
    var ask by remember { mutableStateOf<DeleteAskState?>(null) }
    ask?.let { a ->
        var noAsk by remember(a) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { ask = null },
            title = { DialogTitle(DeleteAsk.TITLE, "task.delete") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(DeleteAsk.body(RuText.clean(a.summary), a.requested), style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.fillMaxWidth().clickable(onClickLabel = DeleteAsk.CHECKBOX) { noAsk = !noAsk },
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = noAsk, onCheckedChange = { noAsk = it })
                        Text(DeleteAsk.CHECKBOX, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (noAsk) app.settings.deleteNoAskUntil = DeleteAsk.skipUntil(System.currentTimeMillis())
                    app.exec.deleteTask(a.id, a.summary); ask = null
                }) { Text(stringResource(R.string.ui_98)) }
            },
            dismissButton = { TextButton(onClick = { ask = null; app.exec.messages.tryEmit("Deletion canceled. Nothing changed") }) { Text(stringResource(R.string.ui_66)) } })
    }
    return remember(app) {
        { id, summary, item ->
            if (DeleteAsk.needsConfirm(System.currentTimeMillis(), app.settings.deleteNoAskUntil)) ask = DeleteAskState(id, summary, deleteIsRequest(item))
            else app.exec.deleteTask(id, summary)
        }
    }
}

/** Allow re-enabling confirmation during the 24-hour suppression period. */
@Composable
fun DeleteNoAskHint() {
    val app = LocalApp.current
    val now = rememberNow()
    var until by remember { mutableLongStateOf(app.settings.deleteNoAskUntil) }
    LaunchedEffect(now) { until = app.settings.deleteNoAskUntil }
    val hint = DeleteAsk.hint(now.toEpochMilli(), until) ?: return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        TextButton(onClick = { app.settings.deleteNoAskUntil = 0L; until = 0L; app.exec.messages.tryEmit("You will see a confirmation prompt before deleting.") }) {
            Text(stringResource(R.string.ui_149))
        }
    }
}

/** “Task trash”: local deletes (user-set period, default from trash_period.json; the app never purges it) and delete requests sent to the reconciliation agent */
@Composable
fun TaskTrashScreen() {
    val app = LocalApp.current
    val trash by app.exec.taskTrash.collectAsState()
    LaunchedEffect(Unit) { app.exec.refreshTaskTrash() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mcc.app.programs.Language.text("Task trash"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = { app.exec.refreshTaskTrashByUser() }) { Icon(Icons.Filled.Refresh, "Refresh task trash") }
        }
        Small("Task trash keeps entries for ${mcc.core.v080.TrashPeriod.label(trash.value?.days ?: mcc.core.v080.TrashPeriod.days)} (configurable, default ${mcc.core.v080.TrashPeriod.DEFAULT}). Each task shows its expiry date. Use Clear expired items in Settings → Trash cleanup to remove them. Agenda tasks stay unchanged on the phone. " +
            "The reconciliation agent receives a deletion request for those tasks. Restore reverses either action.")
        DeleteNoAskHint()
        if (trash.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        trash.error?.let { ErrorText(it) }
        OpLine("task_trash")
        val rows = trash.value?.rows.orEmpty()
        if (rows.isEmpty() && trash.value != null) Small("Task trash is empty.")
        if (trash.value == null && !trash.loading && trash.error == null) Small("Trash not loaded yet. Tap Refresh.")
        rows.forEach { r ->
            SectionCard {
                Text(RuText.clean(r.summary), style = MaterialTheme.typography.bodyMedium)
                InfoChip(r.stateRu)
                Small((if (r.requested) "requested " else "deleted ") + (r.atDisplay ?: timeText(r.at)) +
                    (r.until?.let { ", kept until " + timeText(it) } ?: ""))
                if (r.requested) Small("recipient · " + (r.to ?: "reconciliation agent") + (r.handoffId?.let { " · handoff $it" } ?: ""))
                OutlinedButton(onClick = { mcc.app.ui.RestoreGate.request("task") { app.exec.restoreTask(r.captureId) } }) { Text(if (r.requested) "Restore (withdraw request)" else "Restore") }
            }
        }
    }
}

@Composable
private fun Small(text: String) = Text(RuText.clean(text), style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant)
