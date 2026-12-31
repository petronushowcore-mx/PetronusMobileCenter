package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollState as rss
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import mcc.app.LocalApp
import mcc.app.MccApp
import mcc.app.ui.features.Screens
import mcc.core.mcc.CaptureItem
import mcc.core.mcc.Eisenhower
import mcc.core.mcc.RuText
import mcc.core.mcc.TaskStatus
import mcc.core.mcc.Wording
import mcc.core.tasks.StatusRules
import mcc.core.tasks.TaskChips
import mcc.core.tasks.TaskLocalState

/** shared list header: title + refresh + loading bar + error */
@Composable
fun ListHeader(title: String) {
    val app = LocalApp.current
    val items by app.repo.items.collectAsState()
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        IconButton(onClick = { app.repo.refreshItemsByUser() }) { Icon(Icons.Filled.Refresh, "Refresh") }
    }
    if (items.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    items.error?.let { Row(Modifier.padding(horizontal = 16.dp)) { ErrorText(it) } }
}

/** the key of a task in the app's own event log */
fun taskKey(item: CaptureItem): String = item.taskId?.takeIf { it.length >= 3 } ?: item.id

fun localTask(app: MccApp, item: CaptureItem): TaskLocalState? = runCatching { app.taskEvents.state(taskKey(item)) }.getOrNull()

fun bumpLocal(app: MccApp) { app.capture.marksTick.value = app.capture.marksTick.value + 1 }

private fun isTaskItem(it: CaptureItem) = (it.isTask || it.taskId != null) && !it.isTrashed && !it.isSuperseded && !it.inTaskTrash

/** Group task rows by Eisenhower quadrant. Keep destructive actions explicit. */
@Composable
fun TasksScreen(nav: NavHostController) {
    val app = LocalApp.current
    val items by app.repo.items.collectAsState()
    val tick by app.capture.marksTick.collectAsState()
    val agenda by app.exec.agenda.collectAsState()
    val ops by app.exec.ops.collectAsState()
    val rev by app.settings.rev.collectAsState()
    val stuckMinutes = remember(rev) { app.settings.stuckMinutes }
    val now = rememberNow()
    LaunchedEffect(Unit) { app.repo.refreshItems(); app.exec.refreshAgenda() }
    var panel by remember { mutableStateOf(mcc.core.ui.FilterPanel.of(mcc.core.ideas.TaskFilter())) }
    val all = items.value?.items.orEmpty()
    val tasks = all.filter(::isTaskItem)
    val hidden = remember(all) { all.filter { it.isTrashed || it.isSuperseded || it.inTaskTrash }.map { it.id }.toSet() }
    val del = rememberTaskDelete()
    val byId = remember(all) { all.associateBy { it.id } }
    val onDel: (mcc.core.exec.Pipeline.Card) -> Unit = { c -> del(c.captureId, c.summary, byId[c.captureId]) }
    val localQ = remember(tick, tasks) { tasks.associate { it.id to runCatching { app.taskQuadrants.get(it.id) }.getOrNull() } }
    val agendaCards = rememberPipeline()
    val cards = remember(agendaCards, tasks, localQ, hidden) {
        mcc.core.exec.Pipeline.forTasks(agendaCards.filter { it.captureId !in hidden }, tasks) { localQ[it] }
    }
    val taskIds = remember(tasks) { tasks.map { it.id }.toSet() }
    val f = panel.applied
    val allBlocks = mcc.core.exec.Pipeline.blocks(cards)
    val shown = cards.filter { c -> (!f.answerOnly || c.waitingUser) && (f.quadrant == null || c.block == f.quadrant) }
    val filtered = f.activeCount > 0
    val expanded = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    var pending by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    LaunchedEffect(agenda.value, ops["rank"]) { pending = emptyMap() }
    Column(Modifier.fillMaxSize()) {
        ListHeader("Tasks")
        FilterBar(f.activeCount, f.summary(), panel.open, onToggle = { panel = panel.toggle() }, onReset = { panel = panel.reset() },
            trailing = "Total · ${cards.size} · awaiting a reply · ${cards.count { it.waitingUser }}" +
                (agenda.value?.tasks?.count { it.closedByModel }?.takeIf { it > 0 }?.let { " · closed by model · $it" } ?: ""))
        FilterPanelHost(panel.open, onApply = { panel = panel.apply() }, onCancel = { panel = panel.cancel() },
            onResetDraft = { panel = panel.edit { mcc.core.ideas.TaskFilter() } }, draftCount = panel.draft.activeCount,
            panel = { TaskFilterPanel(panel.draft, cards.count { it.waitingUser }, allBlocks.associate { it.first to it.second.size }) { ch -> panel = panel.edit(ch) } }) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OpLine("rank")
                OpLine("task_trash")
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { DeleteNoAskHint() }
                    TextButton(onClick = { openRoute(nav, "trash#tasks") }) { Text(stringResource(R.string.ui_126)) }
                }
                if (cards.isEmpty() && !items.loading) Text(mcc.app.programs.Language.text("No tasks."), style = MaterialTheme.typography.bodyMedium)
                if (cards.isNotEmpty() && shown.isEmpty()) Text(mcc.app.programs.Language.text("No matches for this filter."), style = MaterialTheme.typography.bodyMedium)
                mcc.core.exec.Pipeline.blocks(shown).forEach { (block, list0) ->
                    // Agenda cards keep the MCC rank (drag, “Up” / “Down”); records MCC does not know yet follow, fixed
                    val ag0 = list0.filter { it.fromAgenda }
                    val rest = list0.filter { !it.fromAgenda }
                    val order = pending[block]
                    val ag = if (order == null) ag0 else ag0.sortedBy { order.indexOf(it.captureId).let { k -> if (k < 0) Int.MAX_VALUE else k } }
                    Text("${Eisenhower.LABELS[block]?.replaceFirstChar { it.uppercase() } ?: block} (${list0.size})",
                        style = MaterialTheme.typography.titleSmall, color = mcc.app.ui.theme.Tokens.quadrant(block).color,
                        modifier = Modifier.padding(start = 4.dp, top = 4.dp))
                    val open: (mcc.core.exec.Pipeline.Card) -> Unit = { c ->
                        mcc.app.ui.screens.push(nav, if (c.captureId in taskIds) Screens.task(c.captureId) else Screens.card(c.captureId)) }
                    if (ag.isNotEmpty()) BlockStrips(ag, dragOn = !filtered && ag.size > 1, now = now, stuckMinutes = stuckMinutes, expanded = expanded,
                        onMove = { from, to ->
                            val ids = mcc.core.exec.Pipeline.moved(ag.map { it.captureId }, from, to)
                            if (ids != ag.map { it.captureId }) { pending = pending + (block to ids); app.exec.rankSet(block, ids) }
                        },
                        onOpen = open, onCard = { mcc.app.ui.screens.push(nav, Screens.card(it.captureId)) }, onHistory = {}, brief = true, onDelete = onDel)
                    if (rest.isNotEmpty()) BlockStrips(rest, dragOn = false, now = now, stuckMinutes = stuckMinutes, expanded = expanded,
                        onMove = { _, _ -> }, onOpen = open, onCard = { mcc.app.ui.screens.push(nav, Screens.card(it.captureId)) }, onHistory = {}, brief = true, onDelete = onDel)
                }
                if (cards.any { !it.fromAgenda }) Text(mcc.app.programs.Language.text("Tasks missing from MCC Agenda keep their order at the end of the group. Tap Refresh when Termux is available."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(Wording.TASKS_FOOTER, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** the content of the tasks filter panel */
@Composable
fun TaskFilterPanel(d: mcc.core.ideas.TaskFilter, answerCount: Int, counts: Map<String, Int>,
                    onChange: ((mcc.core.ideas.TaskFilter) -> mcc.core.ideas.TaskFilter) -> Unit) {
    FilterGroup("Show") {
        ToneFilterChip(!d.answerOnly, { onChange { it.copy(answerOnly = false) } }, "all")
        ToneFilterChip(d.answerOnly, { onChange { it.copy(answerOnly = true) } }, "awaiting reply ($answerCount)")
    }
    FilterGroup("Eisenhower") {
        ToneFilterChip(d.quadrant == null, { onChange { it.copy(quadrant = null) } }, "any")
        Eisenhower.ORDER.forEach { q ->
            val n = counts[q] ?: 0
            if (q != "unsorted" || n > 0)
                ToneFilterChip(d.quadrant == q, { onChange { it.copy(quadrant = q) } }, "${Eisenhower.LABELS.getValue(q)} ($n)", mcc.app.ui.theme.Tokens.quadrant(q))
        }
    }
}

@Composable
fun TaskCard(item: CaptureItem, localQuadrant: String?, tick: Int, nav: NavHostController, onLongPress: (() -> Unit)? = null) {
    MccCard(onClick = { mcc.app.ui.screens.push(nav, Screens.task(item.id)) }, onLongClick = onLongPress) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TaskBody(item, localQuadrant, tick)
        }
    }
}

/** Show the header, status, location, assignee and read-back actions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskBody(item: CaptureItem, localQuadrant: String?, tick: Int, detail: Boolean = false, onTrashed: () -> Unit = {}) {
    val app = LocalApp.current
    var askQ by remember { mutableStateOf(false) }
    var askStatus by remember { mutableStateOf(false) }
    var askWho by remember { mutableStateOf(false) }
    val local = remember(tick, item.id) { localTask(app, item) }
    TaskCardContent(item, localQuadrant, TaskChips.status(item, local), local?.status != null, TaskChips.location(item, local),
        onQuadrant = { askQ = true }, onStatus = { askStatus = true }, onWho = { askWho = true }, exec = rememberExecView(item.id))
    if (detail) ItemActions(item, onTrashed = onTrashed)
    else if (item.needsAnswer || item.readbackOk) ItemActions(item, showDelete = false)
    if (askQ) QuadrantDialog(item, localQuadrant, onPick = { q ->
        runCatching { app.taskQuadrants.set(item.id, q) }   // Always cache task selections. Access ideas only when unlocked.
            .onSuccess { app.capture.messages.tryEmit("Quadrant saved on phone") }
            .onFailure { app.capture.messages.tryEmit(it.message ?: "Something went wrong") }
        bumpLocal(app)
    }, onDismiss = { askQ = false })
    if (askStatus) StatusSheet(item, local) { askStatus = false }
    if (askWho) AssigneeDialog(item, local) { askWho = false }
}

/** the pure part of a task card (header + status/location pills); also used by the previews */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskCardContent(item: CaptureItem, localQuadrant: String?, st: TaskStatus?, stLocal: Boolean, location: String,
                    onQuadrant: () -> Unit, onStatus: () -> Unit, onWho: () -> Unit, exec: mcc.core.exec.ExecView? = null) {
    ItemHeader(item, localQuadrant = localQuadrant, onQuadrant = onQuadrant, showTaskStatus = false)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val t = mcc.app.ui.theme.Tokens.status(st)
        AssistChip(onClick = onStatus, label = { Text("status · " + (st?.ru ?: mcc.core.exec.ExecLabels.NO_STATUS) + if (stLocal) " (on this phone)" else "") },
            shape = MaterialTheme.shapes.small,
            leadingIcon = { Icon(t.icon, null, tint = t.color, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.semantics { contentDescription = "Status · ${st?.ru ?: mcc.core.exec.ExecLabels.NO_STATUS}. Change" })
        AssistChip(onClick = onWho, label = { Text(location) }, shape = MaterialTheme.shapes.small,
            modifier = Modifier.semantics { contentDescription = "Location · $location. Change assignee" })
    }
    ExecCardLines(item, exec ?: mcc.core.exec.ExecView(null, null))
}

/** User status changes append a local event (authority=user) that stays on the phone. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StatusSheet(item: CaptureItem, local: TaskLocalState?, onDismiss: () -> Unit) {
    val app = LocalApp.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val from = TaskChips.status(item, local)
    val allowed = StatusRules.allowedFrom(from)
    var pick by remember { mutableStateOf<TaskStatus?>(null) }
    val fields = remember { mutableStateMapOf<String, String>() }
    var err by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).navigationBarsPadding().verticalScroll(rss()),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(mcc.app.programs.Language.text("Task status"), style = MaterialTheme.typography.titleLarge)
            Text("Current · ${from?.ru ?: "unspecified"}. You make the change (authority=user). The event stays on this phone.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            StatusRules.SETTABLE.forEach { s ->
                val ok = s in allowed
                Row(Modifier.fillMaxWidth().clickable(enabled = ok) { pick = s; err = null }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = pick == s, enabled = ok, onClick = { pick = s; err = null })
                    Text(s.ru, color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = false, enabled = false, onClick = {})
                Column {
                    Text(TaskStatus.CONFIRMED.ru, color = MaterialTheme.colorScheme.outline)
                    Text(StatusRules.CONFIRMED_NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                }
            }
            pick?.let { s ->
                StatusRules.required(s).forEach { f ->
                    if (f == StatusRules.Field.REVIEWER_KIND) {
                        Text(f.ru, style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("user", "agent", "human").forEach { k ->
                                FilterChip(fields[f.key] == k, { fields[f.key] = k }, label = { Text(k) })
                            }
                        }
                    } else OutlinedTextField(fields[f.key].orEmpty(), { fields[f.key] = it }, label = { mcc.app.ui.screens.FieldLabel(f.ru) },
                        singleLine = f != StatusRules.Field.QUESTION, modifier = Modifier.fillMaxWidth())
                }
            }
            err?.let { ErrorText(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = pick != null, onClick = {
                    val s = pick ?: return@Button
                    val f = StatusRules.required(s).associate { it.key to fields[it.key].orEmpty().trim() }
                    StatusRules.check(from, s, f)?.let { err = it; return@Button }
                    runCatching { app.taskEvents.setStatus(taskKey(item), item.revision?.revision, from, s, f) }
                        .onSuccess { app.capture.messages.tryEmit("Status “${s.ru}” saved locally"); bumpLocal(app); onDismiss() }
                        .onFailure { err = it.message ?: "Something went wrong" }
                }) { Text(stringResource(R.string.ui_105)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_66)) }
            }
        }
    }
}

@Composable
fun AssigneeDialog(item: CaptureItem, local: TaskLocalState?, onDismiss: () -> Unit) {
    val app = LocalApp.current
    var v by remember { mutableStateOf(local?.assignee.orEmpty()) }
    var err by remember { mutableStateOf<String?>(null) }
    fun save(who: String?) = runCatching { app.taskEvents.setAssignee(taskKey(item), item.revision?.revision, who) }
        .onSuccess { bumpLocal(app); app.capture.messages.tryEmit("Assignee saved on phone"); onDismiss() }
        .onFailure { err = it.message ?: "Something went wrong" }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(R.string.ui_127), "task") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Current · ${TaskChips.location(item, local)}. Saved on this phone only.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(v, { v = it }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_128)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                err?.let { ErrorText(it) }
            }
        },
        confirmButton = { TextButton(enabled = v.isNotBlank(), onClick = { save(v.trim()) }) { Text(stringResource(R.string.ui_105)) } },
        dismissButton = {
            Row {
                if (local?.assignee != null) TextButton(onClick = { save(null) }) { Text(stringResource(R.string.ui_129)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_66)) }
            }
        },
    )
}

/** Task details include the local history timeline. */
@Composable
fun TaskDetailScreen(id: String, nav: NavHostController) {
    val app = LocalApp.current
    val items by app.repo.items.collectAsState()
    val tick by app.capture.marksTick.collectAsState()
    // a waiting_user notification may carry the MCC task id instead of the capture id
    val item = items.value?.items?.let { l -> l.firstOrNull { it.id == id } ?: l.firstOrNull { it.taskId == id } }
    Column(Modifier.fillMaxSize().verticalScroll(rss()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (item == null) { Text(stringResource(R.string.ui_130)); return@Column }
        val localQ = remember(tick, id) { runCatching { app.taskQuadrants.get(id) }.getOrNull() }
        SectionCard { TaskBody(item, localQ, tick, detail = true, onTrashed = { nav.popBackStack() }) }
        ExecSection(item, nav)
        LedgerPanel(item, rememberExecView(item.id).execution?.confirmation?.ledgerReceipt)
        SplitSection(item)
        // every MCC change with its time (list / history <id>), in the chosen zone
        val execTasks by app.exec.tasks.collectAsState()
        val histories by app.exec.histories.collectAsState()
        LaunchedEffect(item.id) { if (execTasks[item.id]?.timeline.isNullOrEmpty()) app.exec.loadHistory(item.id) }
        SectionCard("MCC history with timestamps") {
            TimedHistory(execTasks[item.id]?.timeline?.takeIf { it.isNotEmpty() } ?: histories[item.id]?.events.orEmpty())
            OpLine("history:${item.id}")
            TextButton(onClick = { app.exec.loadHistory(item.id, byUser = true) }) { Text(stringResource(R.string.ui_131)) }
        }
        val events = remember(tick, id) { localTask(app, item)?.events.orEmpty() }
        val zone = LocalZone.current
        SectionCard("History on phone") {
            if (events.isEmpty()) Text(mcc.app.programs.Language.text("No events yet. Tap a status or assignee to record one."), style = MaterialTheme.typography.bodySmall)
            events.takeLast(20).asReversed().forEach { e ->
                Text(RuText.clean(TaskChips.historyLine(e) { mcc.core.time.MccTime.display(it, zone) }), style = MaterialTheme.typography.bodySmall)
            }
            Text(mcc.app.programs.Language.text("Events are append-only (writer=user) and stay in local app files."),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        }
        Text(Wording.TASKS_FOOTER, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
