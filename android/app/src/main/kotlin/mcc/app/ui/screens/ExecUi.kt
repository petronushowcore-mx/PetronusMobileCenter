package mcc.app.ui.screens

import androidx.compose.runtime.saveable.rememberSaveable
import mcc.app.programs.stringResource
import mcc.app.R
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mcc.app.LocalApp
import mcc.app.data.ExecRepository
import mcc.app.data.SharedFiles
import mcc.app.ui.features.Screens
import mcc.core.exec.ExecLabels
import mcc.core.exec.ExecView
import mcc.core.exec.Execution
import mcc.core.exec.HandoffTemplate
import mcc.core.exec.SplitView
import mcc.core.mcc.CaptureItem
import mcc.core.mcc.MccResult
import mcc.core.mcc.RuText

// ================================================================================================================
// A user tap initiates each write (--by=user). The status line and snackbar report failures.
// ================================================================================================================

@Composable
private fun Small(text: String, muted: Boolean = true) = Text(RuText.clean(text), style = MaterialTheme.typography.bodySmall,
    color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)

/** the progress / result line of one exec action group */
@Composable
fun OpLine(key: String) {
    val app = LocalApp.current
    val ops by app.exec.ops.collectAsState()
    val o = ops[key] ?: return
    if (o.running != null) { LinearProgressIndicator(Modifier.fillMaxWidth()); Small(o.running) }
    o.message?.let { if (o.error) ErrorText(it) else Small(it, muted = false) }
    o.detail?.let { Small(it) }
}

/** the exec view of one bridge record (agenda row + full status, by capture_id) */
@Composable
fun rememberExecView(captureId: String): ExecView {
    val app = LocalApp.current
    val tasks by app.exec.tasks.collectAsState()
    val agenda by app.exec.agenda.collectAsState()
    return ExecView(agenda.value?.tasks?.firstOrNull { it.captureId == captureId }, tasks[captureId])
}

/** Show task status, route, state, closure, priority and dependencies. A proposal has no status. */
@Composable
fun ExecCardLines(item: CaptureItem, v: ExecView) {
    val code = v.task?.taskStatus ?: v.row?.taskStatus ?: item.taskStatus?.raw
    Small("MCC status · " + (v.row?.taskStatusRu?.takeIf { code != null } ?: ExecLabels.taskStatus(code)))
    if (v.route != null || v.execStatus != null)
        Small("execution · " + ExecLabels.route(v.route) + " · " + ExecLabels.execStatus(v.execStatus))
    if (v.closedByModel) Text("closed by model" + (v.closeMark?.let { ": $it" } ?: ""), style = MaterialTheme.typography.labelMedium,
        color = mcc.app.ui.theme.Tokens.Amber)
    Small("priority · " + ExecLabels.priority(v.row?.priority))
    SplitView.cardLine(item)?.let { Small(it) }
}

private fun templateTitle(id: String?, all: List<HandoffTemplate>): String =
    id?.let { t -> all.firstOrNull { it.id == t }?.title ?: t } ?: "none selected"

/** the system file picker -> copy into Download/MCC -> [onPath] with the path MCC reads */
@Composable
fun rememberJsonPicker(prefix: String, label: String, onHint: (String) -> Unit, onPath: (String) -> Unit): () -> Unit {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) { onHint("$label · No file selected"); return@rememberLauncherForActivityResult }
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { SharedFiles.importToShared(ctx, uri, prefix) } }
            r.onSuccess { onHint("$label · File copied to $it"); onPath(it) }
                .onFailure { val m = "$label · Could not copy file · ${it.message ?: "error"}"; onHint(m); app.exec.messages.tryEmit(m) }
        }
    }
    return {
        onHint("$label · Choose a .json file to copy to Download/MCC")
        try { launcher.launch(arrayOf("application/json", "text/plain", "*/*")) }
        catch (e: ActivityNotFoundException) { onHint("$label · No file picker available on this phone") }
    }
}

// ---- task detail: execution ------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExecSection(item: CaptureItem, nav: NavHostController) {
    val app = LocalApp.current
    val id = item.id
    val v = rememberExecView(id)
    val tpl by app.exec.templates.collectAsState()
    val templates = tpl.value?.templates?.takeIf { it.isNotEmpty() } ?: ExecLabels.TEMPLATES_FALLBACK
    LaunchedEffect(id) { app.exec.loadStatus(id); if (tpl.value == null) app.exec.refreshTemplates() }
    var askTemplate by remember { mutableStateOf(false) }
    var answer by rememberSaveable(id) { mutableStateOf("") }
    val e: Execution? = v.execution
    SectionCard("Execution") {
        HelpTitle("Start execution", "task.exec")
        val code = v.task?.taskStatus ?: v.row?.taskStatus
        Small("task status · " + ExecLabels.taskStatus(code), muted = false)
        Small("route · " + ExecLabels.route(v.route) + (e?.routeReason?.let { " ($it)" } ?: ""), muted = false)
        Small("state · " + ExecLabels.execStatus(v.execStatus) + (ExecLabels.waitingFor(e?.waitingFor)?.let { ", $it" } ?: ""), muted = false)
        Small("priority · " + ExecLabels.priority(v.row?.priority))
        if (v.closedByModel) Text("closed by model" + (v.closeMark?.let { ": $it" } ?: ""), color = mcc.app.ui.theme.Tokens.Amber,
            style = MaterialTheme.typography.labelLarge)

        // local write plan: steps + the user's decision
        e?.plan?.let { p ->
            Text(mcc.app.programs.Language.text("Phone write plan"), style = MaterialTheme.typography.titleSmall)
            p.ops.forEach { op ->
                Small("${op.n}. ${op.tool} " + op.args.entries.joinToString(", ") { "${it.key}=${it.value}" } +
                    (op.dependsOn.takeIf { it.isNotEmpty() }?.let { " (after ${it.joinToString(", ")})" } ?: ""), muted = false)
            }
            p.previews.forEach { pr -> Small("preview · ${pr.from ?: "-"} -> ${pr.to ?: "-"}" + if (pr.dryRun) " (dry run)" else "") }
            p.problems.forEach { ErrorText(it) }
            Small("plan ${p.planArg}" + (p.approvedUtc?.let { ", accepted ${timeText(it)}" } ?: "") + (p.executedUtc?.let { ", completed ${timeText(it)}" } ?: ""))
            if (e.waitsPlan) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { app.exec.approve(id, p.planArg, v.task?.taskId) }) { Text(stringResource(R.string.ui_75)) }
                OutlinedButton(onClick = { app.exec.reject(id, p.planArg, v.task?.release, v.task?.taskId) }) { Text(stringResource(R.string.ui_76)) }
            }
        }
        e?.steps?.takeIf { it.isNotEmpty() }?.let { st ->
            Text(mcc.app.programs.Language.text("Steps"), style = MaterialTheme.typography.titleSmall)
            st.forEach { s -> Small("${s.n}. ${s.tool ?: s.kind ?: "-"}: " + when (s.ok) { true -> "done"; false -> "error " + (s.error ?: ""); null -> "waiting" }) }
        }

        // Show the handoff template, how it was chosen and controls to change it.
        if (e != null && (e.route == "agent" || e.template != null)) {
            Text(mcc.app.programs.Language.text("Agent handoff"), style = MaterialTheme.typography.titleSmall)
            Small("template · " + templateTitle(e.template, templates) + if (e.templateByModel) " (model suggestion)" else if (e.template != null) " (rule-based)" else "",
                muted = false)
            e.targetAgent?.let { Small("agent · $it") }
            TextButton(onClick = { askTemplate = true }) { Text(stringResource(R.string.ui_77)) }
            e.handoffs.forEach { h -> Small("handoff ${h.id} · " + (h.pushedUtc?.let { "sent ${timeText(it)}" } ?: "queued")) }
            e.replies.forEach { r -> Small("reply from ${r.fromAgent ?: "agent"}: " + (r.text ?: r.kind ?: ""), muted = false) }
        }

        // agent question -> the user's answer (answer --text --by=user)
        e?.openQuestion?.let { q ->
            Text("Agent question" + (q.fromAgent?.let { " ($it)" } ?: ""), style = MaterialTheme.typography.titleSmall)
            Small(q.text, muted = false)
            OutlinedTextField(answer, { answer = it }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_78)) }, modifier = Modifier.fillMaxWidth())
            Button(enabled = answer.isNotBlank(), onClick = { app.exec.answer(id, answer.trim()); answer = "" }) { Text(stringResource(R.string.ui_79)) }
        }
        if (e != null && e.canConfirm) Button(onClick = { app.exec.confirm(id) }) { Text(stringResource(R.string.ui_80)) }

        // the acceptance record (who closed it and how)
        e?.confirmation?.let { c ->
            Text(mcc.app.programs.Language.text("Approval record"), style = MaterialTheme.typography.titleSmall)
            Small("by " + (c.confirmedBy ?: "-") + ", mode · " + (c.modeRu ?: c.mode ?: "-") + (c.ts?.let { ", ${timeText(it)}" } ?: ""), muted = false)
            c.ledgerReceipt?.let { Small("Ledger receipt · $it") }
            c.witnessCheck?.let { Small("witness · $it") }
            c.verdict?.let { vr -> Small("model verdict ${vr.modelId ?: ""} ${vr.modelVersion ?: ""}: ${vr.verdict ?: "-"}" + (vr.reason?.let { ", $it" } ?: "")) }
        }

        // the bridge's acceptance record (MCC 3.1.8.1 task.acceptance), when present
        item.acceptance?.let { a ->
            Text(mcc.app.programs.Language.text("Review proposal"), style = MaterialTheme.typography.titleSmall)
            Small("decision · " + (a.decision ?: "-") + ", by " + (a.authority ?: "-") + (a.ts?.let { ", ${timeText(it)}" } ?: "") +
                (a.acceptanceId?.let { ", id $it" } ?: ""), muted = false)
            a.reason?.let { Small("reason · $it") }
            a.canonicalRef?.let { Small("link · $it") }
        }
        item.proposalState?.let { Small("proposal · $it") }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // the button is always there; when the state does not allow a start, MCC start-check says why and what to do
            if (v.execStatus == null || v.execStatus == "new") Button(onClick = { app.exec.start(id) }) { Text(stringResource(R.string.ui_81)) }
            else OutlinedButton(onClick = { startCheck(app, id) }) { Text(stringResource(R.string.ui_81)) }
            TextButton(onClick = { app.exec.loadStatus(id, byUser = true) }) { Text(stringResource(R.string.ui_82)) }
        }
        OpLine("task:$id")
        StartCheckLine(id)
    }
    if (askTemplate) AlertDialog(
        onDismissRequest = { askTemplate = false },
        title = { DialogTitle(stringResource(R.string.ui_83), "task.exec") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Small(ExecLabels.RETEMPLATE_NOTE)
                if (templates.isEmpty()) Small(ExecLabels.TEMPLATES_WAIT)
                templates.forEach { t ->
                    Row(Modifier.fillMaxWidth().clickable { askTemplate = false; app.exec.retemplate(id, t.id) }.padding(vertical = 6.dp)) {
                        Text(t.title + if (t.id == e?.template) " (current)" else "", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { askTemplate = false }) { Text(stringResource(R.string.ui_66)) } },
    )
}

// Task details and intent split

@Composable
fun SplitSection(item: CaptureItem) {
    val app = LocalApp.current
    val sv = SplitView.of(item)
    val reply by app.exec.split.collectAsState()
    var hint by remember { mutableStateOf<String?>(null) }
    val pick = rememberJsonPicker("mcc-split", "Server analysis", { hint = it }) { app.exec.splitLoad(it) }
    SectionCard("Meaning") {
        HelpTitle("Recording breakdown", "task.split")
        Text(if (sv.final) sv.header else "Analysis · " + sv.header, style = MaterialTheme.typography.titleSmall,
            color = if (sv.final) mcc.app.ui.theme.Tokens.Sage else mcc.app.ui.theme.Tokens.Amber)
        sv.rawText?.let { Small("original text · $it", muted = false) }
        if (!sv.final && sv.rows.isNotEmpty()) Small("Draft only. The server model produces the final breakdown.")
        sv.rows.forEach { r ->
            Small("${r.n}. ${r.title}" + (r.quadrant?.let { " · $it" } ?: "") + (r.agent?.let { " · $it" } ?: "") + " · ${r.after}" +
                (r.subtaskId?.let { " · $it" } ?: ""), muted = !sv.final)
        }
        sv.warnings.forEach { ErrorText(it) }
        sv.sourceLine?.let { Small("source · $it") }
        reply?.let { s ->
            Text("Accepted server analysis" + (s.headline?.let { ": $it" } ?: ""), style = MaterialTheme.typography.titleSmall)
            s.tasks.forEach { Small(it, muted = false) }
            s.warnings.forEach { ErrorText(it) }
        }
        OutlinedButton(onClick = pick) { Text(stringResource(R.string.ui_84)) }
        hint?.let { Small(it) }
        OpLine("split")
    }
}

// ---- drawer: handoffs ----------------------------------------------------------------------------------------------

@Composable
fun HandoffsScreen(nav: NavHostController) {
    val app = LocalApp.current
    val outbox by app.exec.outbox.collectAsState()
    val tasks by app.exec.tasks.collectAsState()
    val token by app.exec.tokenPresent.collectAsState()
    val tpl by app.exec.templates.collectAsState()
    val templates = tpl.value?.templates?.takeIf { it.isNotEmpty() } ?: ExecLabels.TEMPLATES_FALLBACK
    LaunchedEffect(Unit) { app.exec.refreshOutbox(); if (tpl.value == null) app.exec.refreshTemplates() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mcc.app.programs.Language.text("Agent handoffs"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = { app.exec.refreshOutboxByUser() }) { Icon(Icons.Filled.Refresh, "Refresh outbox") }
        }
        if (outbox.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        outbox.error?.let { ErrorText(it) }
        SectionCard("GitHub token") {
            Small(when (token) {
                null -> "Unchecked. The check looks for ~/mcc/gh_token without reading its contents."
                true -> "Found ~/mcc/gh_token without reading its contents."
                false -> ExecLabels.TOKEN_MISSING
            }, muted = token != false)
            OutlinedButton(onClick = { app.exec.checkToken() }) { Text(stringResource(R.string.ui_85)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { app.exec.push() }) { Text(stringResource(R.string.ui_86)) }
            OutlinedButton(onClick = { app.exec.pull() }) { Text(stringResource(R.string.ui_87)) }
        }
        OpLine("handoffs")
        SectionCard("Outbox") {
            val rows = outbox.value.orEmpty()
            if (rows.isEmpty()) Small(if (outbox.value == null) "List not loaded yet." else "Outbox empty.")
            rows.forEach { r ->
                Small(templateTitle(r.template, templates) + (r.targetAgent?.let { " -> $it" } ?: "") + (r.createdUtc?.let { ", ${timeText(it)}" } ?: ""), muted = false)
                r.file?.let { Small(it) }
            }
        }
        SectionCard("Inbox") {
            val inbox = tasks.values.flatMap { t ->
                val ex = t.execution ?: return@flatMap emptyList()
                ex.replies.map { Triple(t.captureId, "reply from ${it.fromAgent ?: "agent"}", it.text ?: it.kind ?: "") } +
                    ex.questions.filter { it.open }.map { Triple(t.captureId, "question from ${it.fromAgent ?: "agent"}", it.text) }
            }
            if (inbox.isEmpty()) Small("No replies or questions yet. Tap Fetch replies.")
            inbox.forEach { (cap, head, text) ->
                Column(Modifier.fillMaxWidth().clickable { mcc.app.ui.screens.push(nav, Screens.task(cap)) }.padding(vertical = 4.dp)
                    .semantics { contentDescription = "$head. Open task" }) {
                    Text(head, style = MaterialTheme.typography.labelLarge)
                    Small(text, muted = false)
                }
            }
        }
    }
}

// ---- drawer: exec trash (user-set period, default from trash_period.json) -----------------------------------------------------------------------------------

@Composable
fun ExecTrashScreen() {
    val app = LocalApp.current
    val trash by app.exec.trash.collectAsState()
    LaunchedEffect(Unit) { app.exec.refreshTrash() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mcc.app.programs.Language.text("Execution trash"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = { app.exec.refreshTrashByUser() }) { Icon(Icons.Filled.Refresh, "Refresh trash") }
        }
        Small("Files replaced or removed by a write plan stay in execution trash for ${mcc.core.v080.TrashPeriod.label()} (configurable, default ${mcc.core.v080.TrashPeriod.DEFAULT}). Only trash-purge can delete them permanently at your request.")
        if (trash.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        trash.error?.let { ErrorText(it) }
        OpLine("trash")
        val rows = trash.value.orEmpty()
        if (rows.isEmpty() && trash.value != null) Small("Trash is empty.")
        rows.forEach { r ->
            SectionCard {
                Small(r.originalPath ?: r.trashId, muted = false)
                Small("in trash since " + timeText(r.trashedUtc) + ", until " + timeText(r.trashUntil))
                when {
                    r.restoredUtc != null -> Small("restored ${timeText(r.restoredUtc)}")
                    r.expired -> Small("expired")
                    else -> OutlinedButton(onClick = { mcc.app.ui.RestoreGate.request("entry") { app.exec.restore(r.trashId) } }) { Text(stringResource(R.string.ui_70)) }
                }
            }
        }
    }
}

// ---- settings: who closes tasks --------------------------------------------------------------------------------------

@Composable
fun CloseModesSection() {
    val app = LocalApp.current
    val auto by app.exec.autoReview.collectAsState()
    val rule by app.exec.rule.collectAsState()
    val agenda by app.exec.agenda.collectAsState()
    LaunchedEffect(Unit) { app.exec.refreshClose(); if (agenda.value == null) app.exec.refreshAgenda() }
    var askResp by remember { mutableStateOf(false) }
    val cur = when {
        auto.value?.enabled == true -> "auto_review"
        rule.value?.enabled == true -> "user_rule"
        auto.value != null || rule.value != null -> "user"
        else -> null
    }
    SectionCard("Who closes tasks") {
        HelpTitle("Closing rule", "settings.close_modes")
        Small("Now · " + when (cur) { "auto_review" -> "automatic model review"; "user_rule" -> "user rule"; "user" -> "user only"; else -> "mode unknown" }, muted = false)
        auto.value?.takeIf { it.enabled }?.let { a -> Small("mode ${a.modeId ?: "-"} v${a.version ?: "-"}, scope ${a.scope ?: "-"}" + (a.enabledBy?.let { ", enabled by $it" } ?: "")) }
        (auto.error ?: rule.error)?.let { ErrorText(it) }
        @Composable fun opt(code: String, title: String, note: String, onPick: () -> Unit) =
            Row(Modifier.fillMaxWidth().clickable(onClick = onPick).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = cur == code, onClick = onPick)
                Column { Text(title); Small(note) }
            }
        // Identify who can close the task in each mode.
        opt("user", "User only (default)", "Only you can mark a task Done. Agents report their work and " +
            "the model may recommend closing a task. You decide.") { app.exec.userOnly() }
        opt("user_rule", "User rule", "Tasks close automatically once a Ledger completion receipt and " +
            "matching witness check are available. You can always mark a task Done.") {
            app.exec.ruleEnable(ExecRepository.RULE_ID, ExecRepository.RULE_VERSION, ExecRepository.SCOPE) }
        opt("auto_review", "Automatic model checks", "The model closes tasks when it approves the work. Enable this only if you accept " +
            "responsibility. These tasks are labeled “closed by model” and counted separately.") { askResp = true }
        val rows = agenda.value?.tasks.orEmpty()
        val byModel = rows.count { it.closedByModel }
        val byUser = rows.count { !it.closedByModel && it.confirmedBy == "user" }
        Small("closed by model · $byModel · closed by user · $byUser" + if (agenda.value == null) " (execution list unavailable)" else "")
        TextButton(onClick = { app.exec.refreshCloseByUser() }) { Text(stringResource(R.string.ui_88)) }
        OpLine("close")
    }
    if (askResp) {
        var ok by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { askResp = false },
            // Provide a help card for the responsibility dialog.
            title = { Row(verticalAlignment = Alignment.CenterVertically) { Text(stringResource(R.string.ui_89), Modifier.weight(1f)); HelpDot("settings.close_consent") } },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Model ${ExecRepository.AUTO_MODE_ID} v${ExecRepository.AUTO_MODE_VERSION} will be able to close tasks in ${ExecRepository.SCOPE}. " +
                        "These tasks are labeled “closed by model” and counted separately. You are responsible for these closures. You can turn this off here.")
                    Row(Modifier.fillMaxWidth().clickable { ok = !ok }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(ok, { ok = it })
                        Text(stringResource(R.string.ui_90))
                    }
                }
            },
            confirmButton = { TextButton(enabled = ok, onClick = { askResp = false
                app.exec.autoReviewEnable(ExecRepository.AUTO_MODE_ID, ExecRepository.AUTO_MODE_VERSION, ExecRepository.SCOPE) }) { Text(stringResource(R.string.ui_91)) } },
            dismissButton = { TextButton(onClick = { askResp = false }) { Text(stringResource(R.string.ui_66)) } },
        )
    }
}

// ---- vocab: passport + language packs ------------------------------------------------------------------------------

@Composable
fun PassportSection() {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val passport by app.exec.passport.collectAsState()
    val preview by app.exec.preview.collectAsState()
    var hint by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf<String?>(null) }
    var askApply by remember { mutableStateOf(false) }
    val checked = remember(preview) { mutableStateMapOf<String, Boolean>().apply { preview?.items?.forEach { put(it.id, it.defaultChecked) } } }
    val pick = rememberJsonPicker("mcc-passport", "Dictionary passport", { hint = it }) { loaded = it; app.exec.passportPreview(it) }
    SectionCard("Dictionary passport") {
        HelpTitle("Transfer dictionary", "vocab.passport")
        Small("Transfer your dictionary to another phone. Review differences before applying only the entries you select.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { app.exec.passportExport() }) { Text(stringResource(R.string.ui_92)) }
            OutlinedButton(onClick = pick) { Text(stringResource(R.string.ui_93)) }
        }
        passport?.let { p ->
            Small("file · ${p.path}", muted = false)
            Small("words · ${p.knownCount ?: "-"}")
            OutlinedButton(onClick = {
                hint = "Reading dictionary passport via Termux…"
                scope.launch {
                    when (val r = app.exec.readShared(p.path)) {
                        is MccResult.Ok -> runCatching { SharedFiles.shareText(ctx, p.path, r.value) }
                            .onSuccess { hint = "Share dialog open for dictionary passport" }
                            .onFailure { hint = "Cannot share dictionary passport · ${it.message}" }
                        is MccResult.Fail -> { hint = r.message; app.exec.messages.tryEmit(r.message) }
                    }
                }
            }) { Text(stringResource(R.string.ui_94)) }
        }
        preview?.let { pv ->
            Text("Differences" + (pv.passportId?.let { " (passport $it)" } ?: ""), style = MaterialTheme.typography.titleSmall)
            pv.errors.forEach { ErrorText(it) }
            if (pv.alreadyApplied) Small("This passport has already been applied.", muted = false)
            if (pv.items.isEmpty() && pv.errors.isEmpty()) Small("No changes. All entries are already in your dictionary.", muted = false)
            if (pv.counts.isNotEmpty()) Small("new · ${pv.counts["ok"] ?: 0}, obsolete · ${pv.counts["stale"] ?: 0}, conflicts · ${pv.counts["conflict"] ?: 0}, invalid · ${pv.counts["invalid"] ?: 0}")
            pv.items.forEach { r ->
                Row(Modifier.fillMaxWidth().clickable { checked[r.id] = !(checked[r.id] ?: false) }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked[r.id] ?: false, { checked[r.id] = it })
                    Column {
                        Text(r.summary, style = MaterialTheme.typography.bodyMedium)
                        Small(r.status + (r.conflict?.let { ", conflict · $it" } ?: "") + (r.reason?.let { ", $it" } ?: ""))
                    }
                }
            }
            val n = checked.count { it.value }
            Button(enabled = pv.ok && n > 0 && pv.deltaSha256 != null, onClick = { askApply = true }) { Text("Apply ($n)") }
        }
        hint?.let { Small(it) }
        OpLine("passport")
    }
    if (askApply) preview?.let { pv ->
        val accept = checked.filter { it.value }.keys.toList()
        AlertDialog(
            onDismissRequest = { askApply = false },
            title = { DialogTitle(stringResource(R.string.ui_95), "vocab.passport") },
            text = { Text("Selected ${accept.size} passport entries. Everything else stays unchanged.") },
            confirmButton = { TextButton(onClick = { askApply = false
                app.exec.passportApply(loaded ?: pv.file.orEmpty(), pv.deltaSha256.orEmpty(), accept) }) { Text(stringResource(R.string.ui_45)) } },
            dismissButton = { TextButton(onClick = { askApply = false }) { Text(stringResource(R.string.ui_66)) } },
        )
    }
}

/** Show pack status and activation controls for supported language packs. */
@Composable
fun LangPacksSection() {
    val app = LocalApp.current
    val packs by app.exec.langPacks.collectAsState()
    LaunchedEffect(Unit) { if (packs.value == null) app.exec.refreshLangPacks() }
    val lp = packs.value
    var ticked by remember(lp?.active) { mutableStateOf(lp?.active?.filter { it == "en" }?.toSet().orEmpty()) }
    SectionCard("Language packs") {
        HelpTitle("MCC packs", "vocab.lang_packs")
        if (lp == null) Small(if (packs.loading) "Reading…" else "List not loaded yet.")
        mcc.core.vocab.LangCanon.TEN.forEach { (code, name) ->
            val pack = lp?.packs?.firstOrNull { it.lang == code }
            val usable = pack?.ok == true
            Row(Modifier.fillMaxWidth().testTag("lang_pack_$code"), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = code in ticked, onCheckedChange = { on -> ticked = if (on) ticked + code else ticked - code },
                    enabled = lp != null && usable, modifier = Modifier.testTag("lang_tick_$code"))
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.bodyMedium)
                    Small(when {
                        lp == null -> code
                        pack == null -> "$code · pack missing"
                        !pack.ok -> "$code · pack errors · " + pack.problems.joinToString("; ")
                        else -> "$code · ${pack.name ?: "pack"} v${pack.version ?: "-"}" + if (code in lp.active) " · enabled" else ""
                    })
                }
            }
        }
        if (lp?.otherPacksActive == true)
            Small("The service has additional packs enabled. Updating the pack selects English only.", muted = false)
        if (lp?.source == "env") Small("MCC_LANG in Termux overrides this setting.", muted = false)
        packs.error?.let { ErrorText(it) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { app.exec.setLangPacksByUser(mcc.core.vocab.LangCanon.ordered(ticked)) },
                enabled = lp != null && ticked.isNotEmpty() && lp.packs.any { it.lang == "en" && it.ok } &&
                    (lp.otherPacksActive || ticked != lp.active.toSet()), modifier = Modifier.testTag("lang_packs_update")) {
                Text(mcc.app.programs.Language.text("Update pack"))
            }
            TextButton(onClick = { app.exec.refreshLangPacksByUser() }) { Text(stringResource(R.string.ui_96)) }
        }
        OpLine("langpacks")
    }
}
