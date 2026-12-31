package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.Delete
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import mcc.app.LocalApp
import mcc.core.mcc.AnswerCard
import mcc.core.mcc.AnswerCard.Button as B
import mcc.core.mcc.AnswerCard.Effect
import mcc.core.mcc.CaptureItem
import mcc.core.mcc.MccResult
import mcc.core.mcc.WordDiff

/**
 * the user's answers for one record, driven by mcc.core.mcc.AnswerCard:
 * Yes / No / Correct text -> “no” is shown at once, “yes” can be taken back until the next push. Never "confirmed".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ItemActions(item: CaptureItem, onTrashed: () -> Unit = {}, showDelete: Boolean = true) {
    val app = LocalApp.current
    val c = app.capture
    val busy by c.busy.collectAsState()
    val tick by c.marksTick.collectAsState()
    val caps = app.settings.caps
    val bridge = app.settings.bridgeCmds
    val localIdea = c.isLocalIdea(item.id)
    var askCorrect by remember { mutableStateOf(false) }
    var askPromote by remember { mutableStateOf(false) }
    var askCancel by remember { mutableStateOf(false) }
    var askCoura by remember { mutableStateOf(false) }
    var fixWord by remember { mutableStateOf<String?>(null) }
    val isTask = item.isTask || item.taskId != null
    val taskDel = rememberTaskDelete()
    val saidNo = remember(item.id, tick) { c.saidNo(item) }
    val wordOk = remember(item.id) { mutableStateOf(app.settings.localMarks("word_ok")) }
    val phase = AnswerCard.phase(item, saidNo)
    val buttons = AnswerCard.buttons(phase, item, bridge).let { b ->
        // Only tasks receive approval questions. Ideas retain edit and quarantine controls.
        if (item.isOnPhoneIdea && phase == AnswerCard.Phase.ASK) listOfNotNull(B.FIX.takeIf { localIdea || "correct" in bridge }) else b
    }.filter { it != B.TRASH && it != B.RESTORE }   // one clear "Delete" button below (with a confirm) instead
    var askDelete by remember { mutableStateOf(false) }
    val localTrashed = remember(item.id, tick) { c.localTrashIds(listOf(item.id)).isNotEmpty() }
    val deletePlan = mcc.core.mcc.DeletePlan.choose(item, bridge)

    fun tap(b: B) {
        val step = AnswerCard.reduce(phase, item, b, bridge)
        when (step.effect) {
            is Effect.Ok -> c.answerYes(item)
            is Effect.MarkNo -> c.answerNo(item)
            is Effect.ClearNo -> c.reopen(item)
            is Effect.UndoYes -> c.undoYes(item)
            is Effect.OpenEditor -> askCorrect = true
            is Effect.Trash -> c.trash(item, onTrashed)
            is Effect.Restore -> mcc.app.ui.RestoreGate.request("entry") { c.restore(item) }
            Effect.None -> when (b) { // idea-only buttons (not part of the task read-back machine)
                B.FIX -> askCorrect = true
                B.TRASH -> c.trash(item, onTrashed)
                else -> {}
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (item.isTask || phase != AnswerCard.Phase.ASK) AnswerCard.banner(phase, item)?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium,
                color = if (phase == AnswerCard.Phase.SAID_NO) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
        if (phase == AnswerCard.Phase.SAID_NO) Text(mcc.core.mcc.Wording.NO_HINT,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (buttons.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            buttons.forEach { b ->
                when (b) {
                    B.YES -> Button(enabled = !busy, onClick = { tap(b) }) { Text(b.ru) }
                    B.FIX -> FilledTonalButton(enabled = !busy, onClick = { tap(b) }) { Text(b.ru) }
                    else -> OutlinedButton(enabled = !busy, onClick = { tap(b) }) { Text(b.ru) }
                }
            }
        }
        if (!showDelete) Unit
        // a task goes through MCC 3.1.10 task-delete (task trash: user-set period, default from trash_period.json / delete request for an Agenda task)
        else if (isTask && item.inTaskTrash) {
            Text(if (item.deleteRequested) "Deletion requested by reconciliation agent. Task is in Task trash" else "In Task trash (${mcc.core.v080.TrashPeriod.label()}, configurable)",
                style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(enabled = !busy, onClick = { mcc.app.ui.RestoreGate.request("task") { app.exec.restoreTask(item.id) } }) { Text(stringResource(R.string.ui_70)) }
            OpLine("task_trash")
        } else if (isTask && !item.isTrashed && !localTrashed) {
            OutlinedButton(enabled = !busy, onClick = { taskDel(item.id, item.summary ?: item.text, item) },
                colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.Delete, null)
                androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.width(6.dp)); Text(stringResource(R.string.ui_98))
            }
            DeleteNoAskHint()
            OpLine("task_trash")
        }
        else if (item.isTrashed || localTrashed) {
            if (!item.isTrashed) Text("In app quarantine (${mcc.core.v080.TrashPeriod.label()}, configurable)", style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(enabled = !busy, onClick = { mcc.app.ui.RestoreGate.request("entry") { c.restore(item) } }) { Text(stringResource(R.string.ui_2)) }
        } else {
            OutlinedButton(enabled = !busy, onClick = { askDelete = true },
                colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.Delete, null)
                androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.width(6.dp)); Text(stringResource(R.string.ui_98))
            }
        }
        if (!localIdea && "correct" !in bridge && phase in setOf(AnswerCard.Phase.ASK, AnswerCard.Phase.SAID_NO))
            Text(mcc.app.programs.Language.text("Edit becomes available after updating the bridge in Settings → Install bridge."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (item.isOnPhoneIdea && !item.isTrashed && !item.isSuperseded) {
            Text(mcc.app.programs.Language.text("This idea stays on the phone."), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(enabled = !busy, onClick = { askPromote = true }) { Text(stringResource(R.string.ui_150)) }
        }
        val words = item.unclearWords.filter { (item.id + "|" + it) !in wordOk.value }
        if (words.isNotEmpty()) {
            HorizontalDivider()
            Text(mcc.app.programs.Language.text("Uncertain words"), style = MaterialTheme.typography.bodyMedium)
            words.forEach { w ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("“$w”", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = { c.wordOk(item, w); wordOk.value = wordOk.value + (item.id + "|" + w) }) { Text(stringResource(R.string.ui_151)) }
                    TextButton(enabled = !busy, onClick = { fixWord = w }) { Text(stringResource(R.string.ui_152)) }
                }
            }
        }
        val rev = item.revision
        val couraAgain = item.isTask && item.approved && item.status in setOf("queued", "pushed") && "--coura" in caps &&
            rev != null && (rev.receipt?.retryable == true || rev.revisionHanded == false)
        if (couraAgain) {
            TextButton(enabled = !busy, onClick = { askCoura = true }) { Text(stringResource(R.string.ui_153)) }
        }
        if ("--cancel" in caps && item.status == "queued") {
            TextButton(enabled = !busy, onClick = { askCancel = true }) { Text(stringResource(R.string.ui_137)) }
        }
    }

    if (askCorrect) CorrectionDialog(item, onDismiss = { askCorrect = false })
    if (askDelete) DeleteConfirm(item, deletePlan, onConfirm = { c.trash(item, onTrashed) }, onDismiss = { askDelete = false })
    if (askPromote) ConfirmDialog("Start work?",
        "“${item.summary ?: item.text}” becomes a task (MCC --promote). MCC adds it immediately to Coura, an inbox on " +
            "your phone. Nothing leaves the phone. A Coura receipt confirms only local storage. The task reaches the repository " +
            "the next time you send.",
        "Start work", onConfirm = { c.promote(item) }, onDismiss = { askPromote = false }, help = "task.confirm")
    if (askCoura) ConfirmDialog("Send to Coura again?",
        "MCC retries delivery (--coura). It skips duplicate revisions and does not retry OUTCOME_UNKNOWN. " +
            "Coura is an inbox on your phone. Nothing leaves the device.",
        "Send", onConfirm = { c.couraRetry(item) }, onDismiss = { askCoura = false }, help = "task.confirm")
    if (askCancel) ConfirmDialog("Cancel recording?", "MCC marks the recording as canceled and keeps it.", "Cancel recording",
        onConfirm = { c.cancelItem(item) }, onDismiss = { askCancel = false }, help = "task.confirm")
    fixWord?.let { w ->
        val sug = item.suggestedFixes.firstOrNull { it.heard == w }?.correct ?: ""
        val hint = if ("--word-fix" in caps) "Corrects a word in this recording (MCC --word-fix)."
        else "Adds “$w = …” to the dictionary (MCC --vocab-add) for future recordings. This recording stays unchanged."
        TextInputDialog("Correct spelling of “$w”", "Correct word", initial = sug, singleLine = true, hint = hint,
            onConfirm = { c.fixWord(item, w, it) }, onDismiss = { fixWord = null }, help = "task.correct")
    }
}

/**
 * “Correct text” opens the original recognition result in the editor.
 * Saving a correction creates a new record that supersedes the original while preserving its raw text.
 * Suggested word pairs can be added to the dictionary.
 */
@Composable
fun CorrectionDialog(item: CaptureItem, onDismiss: () -> Unit, onSaved: (CaptureItem) -> Unit = {}) {
    val app = LocalApp.current
    val c = app.capture
    val busy by c.busy.collectAsState()
    var raw by remember(item.id) { mutableStateOf<String?>(null) }
    var text by remember(item.id) { mutableStateOf(item.text) }
    var loaded by remember(item.id) { mutableStateOf(false) }
    var pairs by remember(item.id) { mutableStateOf<List<Pair<String, String>>?>(null) }
    var added by remember(item.id) { mutableStateOf(setOf<String>()) }
    LaunchedEffect(item.id) {
        when (val r = c.fullItem(item)) {
            is MccResult.Ok -> { raw = r.value.rawText ?: r.value.text; text = r.value.text }
            is MccResult.Fail -> {}
        }
        loaded = true
    }
    val p = pairs
    if (p != null) {
        AlertDialog(onDismissRequest = onDismiss,
            title = { DialogTitle(stringResource(R.string.ui_154), "task.correct") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(mcc.app.programs.Language.text("Previous recording and original text preserved."), style = MaterialTheme.typography.bodySmall)
                    if (p.isEmpty()) Text(stringResource(R.string.ui_155))
                    else Text(mcc.app.programs.Language.text("Improve recognition in future recordings"), style = MaterialTheme.typography.bodyMedium)
                    p.forEach { (heard, correct) ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("“$heard” → “$correct”", Modifier.weight(1f))
                            val k = "$heard=$correct"
                            TextButton(enabled = !busy && k !in added, onClick = { c.vocabAdd(heard, correct); added = added + k }) {
                                Text(if (k in added) "Added" else "Add to dictionary")
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_156)) } })
        return
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(R.string.ui_157), "task.correct") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(mcc.app.programs.Language.text("Saves a new revision and keeps the original text."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                raw?.takeIf { it != text }?.let { Text("Recognized “$it”", style = MaterialTheme.typography.bodySmall) }
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), enabled = loaded, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_158)) })
            }
        },
        confirmButton = {
            TextButton(enabled = loaded && !busy && text.isNotBlank() && text.trim() != item.text.trim(), onClick = {
                val old = raw ?: item.text
                c.revise(item, text.trim(), onLocalSaved = onDismiss) { corr ->
                    corr.outcome.item?.let(onSaved)
                    pairs = WordDiff.replacements(old, text.trim())
                }
            }) { Text(stringResource(R.string.ui_105)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_66)) } })
}

/** the confirm before "Delete" (detail screen, long-press and swipe in lists). Never a hard delete. */
@Composable
fun DeleteConfirm(item: CaptureItem, plan: mcc.core.mcc.DeletePlan, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val what = if (item.kind.isIdeaLike) "idea" else "task"
    val body = "“${(item.summary ?: item.text).take(80)}”\n\n" + when (plan) {
        mcc.core.mcc.DeletePlan.Bridge -> "Moves to MCC quarantine for ${mcc.core.v080.TrashPeriod.label()} (configurable, default ${mcc.core.v080.TrashPeriod.DEFAULT}). You can restore the file."
        mcc.core.mcc.DeletePlan.Local -> "Moves to app quarantine for ${mcc.core.v080.TrashPeriod.label()} (configurable, default ${mcc.core.v080.TrashPeriod.DEFAULT}). Use Clear expired items in Settings → Trash cleanup to remove expired items. The MCC entry stays unchanged. You can restore it."
        is mcc.core.mcc.DeletePlan.Refuse -> "Cannot delete now · ${plan.reason}"
    }
    ConfirmDialog("Delete $what?", body, if (plan is mcc.core.mcc.DeletePlan.Refuse) "Got it" else "Delete",
        onConfirm = { if (plan !is mcc.core.mcc.DeletePlan.Refuse) onConfirm() }, onDismiss = onDismiss, help = "task.delete")
}
