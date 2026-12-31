package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import mcc.app.LocalApp
import mcc.app.ui.features.Screens
import mcc.app.ui.theme.Tokens
import mcc.core.exec.Pipeline
import mcc.core.exec.Pipeline.Stage
import mcc.core.exec.TimedEvent
import mcc.core.mcc.Eisenhower
import mcc.core.mcc.RuText
import mcc.core.time.MccTime
import java.time.Instant

// ================================================================================================================
// “Agenda”: every Agenda task in its pipeline - stage, where it is, who does it, how long, what is next.
// thin strips grouped by Eisenhower block (q1, q3, q2, q4, unsorted), filters folded into one line, the
// user's order inside a block by long press + drag (MCC 3.1.9 `rank-set --by=user`, the only write here).
// Reads (agenda + list + history) run on screen open and on “Refresh”; the clock ticks only while the screen is
// visible (rememberNow).
// ================================================================================================================

fun stageTone(s: Stage): mcc.app.ui.theme.Tone = Tokens.status(when (s) {
    Stage.PROPOSAL -> null
    Stage.ACCEPTED -> mcc.core.mcc.TaskStatus.PLANNED
    Stage.WORKING -> mcc.core.mcc.TaskStatus.WORKING
    Stage.WAITING_USER -> mcc.core.mcc.TaskStatus.WAITING_USER
    Stage.WAITING_AGENT -> mcc.core.mcc.TaskStatus.PAUSED
    Stage.REVIEW -> mcc.core.mcc.TaskStatus.REVIEW
    Stage.CLOSED -> mcc.core.mcc.TaskStatus.CONFIRMED
})

@Composable
private fun Line(text: String, muted: Boolean = true) = Text(RuText.clean(text), style = MaterialTheme.typography.bodySmall,
    color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)

/** the agenda cards from what the repository holds right now */
@Composable
fun rememberPipeline(): List<Pipeline.Card> {
    val app = LocalApp.current
    val agenda by app.exec.agenda.collectAsState()
    val tasks by app.exec.tasks.collectAsState()
    val histories by app.exec.histories.collectAsState()
    val templates by app.exec.templates.collectAsState()
    val deleted by app.exec.deleted.collectAsState()
    val agents by app.exec.agents.collectAsState()
    return remember(agenda, tasks, histories, templates, deleted, agents) {
        Pipeline.sorted(Pipeline.build(agenda.value?.tasks.orEmpty(), tasks, histories,
            templates.value?.templates?.takeIf { it.isNotEmpty() } ?: mcc.core.exec.ExecLabels.TEMPLATES_FALLBACK,
            agents.value?.agents.orEmpty().map { it.name }))
            .filter { it.captureId !in deleted } // deleted in this session - hidden before the next read
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgendaScreen(nav: NavHostController) {
    val app = LocalApp.current
    val agenda by app.exec.agenda.collectAsState()
    val ops by app.exec.ops.collectAsState()
    val rev by app.settings.rev.collectAsState()
    val stuckMinutes = remember(rev) { app.settings.stuckMinutes }
    val now = rememberNow()
    val cards = rememberPipeline()
    val agentsReg by app.exec.agents.collectAsState()
    val agentNames = agentsReg.value?.agents.orEmpty().map { it.name }
    LaunchedEffect(Unit) { app.exec.refreshPipeline(); if (agentsReg.value == null) app.exec.refreshAgents() }
    // records without execution are not in `list`: ask `history <id>` once per screen visit
    val asked = remember { mutableSetOf<String>() }
    LaunchedEffect(cards.map { it.captureId to it.historyLoaded }) {
        cards.filter { !it.historyLoaded && asked.add(it.captureId) }.forEach { app.exec.loadHistory(it.captureId) }
    }
    val stages = remember { mutableStateListOf<Stage>() }
    val executors = remember { mutableStateListOf<String>() }
    var onlyStuck by remember { mutableStateOf(false) }
    var filtersOpen by rememberSaveable { mutableStateOf(false) }
    var historyOf by remember { mutableStateOf<Pipeline.Card?>(null) }
    val expanded = remember { mutableStateListOf<String>() }
    // the order shown right after a drop, until MCC answers (new agenda) or refuses (op line)
    var pending by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    LaunchedEffect(agenda.value, ops["rank"]) { pending = emptyMap() }
    val filtered = stages.isNotEmpty() || executors.isNotEmpty() || onlyStuck
    // “Delete” in the open strip
    val del = rememberTaskDelete()
    val repoItems by app.repo.items.collectAsState()
    val itemsById = remember(repoItems) { repoItems.value?.items.orEmpty().associateBy { it.id } }
    val phoneLeft = Pipeline.phoneOnly(cards.map { it.captureId }.toSet(), repoItems.value?.items.orEmpty())
    val sum = Pipeline.summary(cards, now, stuckMinutes, phoneLeft.size)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mcc.app.programs.Language.text("Agenda"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = { app.exec.refreshPipelineByUser() }) { Icon(Icons.Filled.Refresh, "Refresh Agenda") }
        }
        TextButton(onClick = { openRoute(nav, "trash#tasks") }) { Text(stringResource(R.string.ui_126)) }
        DeleteNoAskHint()
        OpLine("task_trash")
        Line("Tap a row to expand it or tap Open to view the whole task. Hold and drag to reorder within a group.")
        if (agenda.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        agenda.error?.let { ErrorText(it) }
        OpLine("agenda_screen")
        OpLine("rank")
        SectionCard("Summary", help = "agenda.summary") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ToneFilterChip(Stage.WAITING_USER in stages, { toggle(stages, Stage.WAITING_USER) },
                    "waiting for you · ${sum.waitingUser}", stageTone(Stage.WAITING_USER))
                ToneFilterChip(Stage.WAITING_AGENT in stages, { toggle(stages, Stage.WAITING_AGENT) },
                    "assigned to agents · ${sum.atAgents}", stageTone(Stage.WAITING_AGENT))
                ToneFilterChip(Stage.WORKING in stages, { toggle(stages, Stage.WORKING) }, "in progress · ${sum.inWork}", stageTone(Stage.WORKING))
                ToneFilterChip(onlyStuck, { onlyStuck = !onlyStuck }, "stalled (> ${mcc.core.exec.StuckThreshold.label(stuckMinutes)}) · ${sum.stuck}", Tokens.StackUp)
            }
            Line(Pipeline.totalLine(sum))
        }
        FiltersBar(filtersOpen, { filtersOpen = !filtersOpen }, stages, executors, onlyStuck, stuckMinutes) {
            Line("stage")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Stage.entries.forEach { s -> ToneFilterChip(s in stages, { toggle(stages, s) }, s.ru, stageTone(s)) }
            }
            Line("worker")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Pipeline.executors(agentNames).filter { b -> cards.any { it.executorBucket == b } || b in executors }
                    .forEach { b -> ToneFilterChip(b in executors, { toggle(executors, b) }, b) }
            }
            if (agentNames.isEmpty()) Line(mcc.core.exec.ExecLabels.AGENTS_EMPTY)
            if (filtered) TextButton(onClick = { stages.clear(); executors.clear(); onlyStuck = false }) { Text(stringResource(R.string.ui_146)) }
        }
        val shown = Pipeline.filter(cards, stages.toSet(), executors.toSet(), onlyStuck, now, stuckMinutes)
        if (agenda.value != null) Pipeline.emptyLine(cards.isEmpty(), phoneLeft.size)?.let { Line(it) }
        if (agenda.value == null && !agenda.loading && agenda.error == null) Line("Tap Refresh to load Agenda.")
        if (cards.isNotEmpty() && shown.isEmpty()) Line("No matches for these filters.")
        if (filtered && shown.isNotEmpty()) Line("Clear filters to reorder tasks. Some tasks are hidden.")
        Pipeline.blocks(shown).forEach { (block, list0) ->
            val order = pending[block]
            val list = if (order == null) list0 else list0.sortedBy { order.indexOf(it.captureId).let { k -> if (k < 0) Int.MAX_VALUE else k } }
            val tone = Tokens.quadrant(block)
            // Give each section a separate card.
            SectionCard { Text("${Eisenhower.LABELS[block]?.replaceFirstChar { it.uppercase() } ?: block} (${list.size})",
                style = MaterialTheme.typography.titleMedium, color = tone.color)
            BlockStrips(list, dragOn = !filtered, now = now, stuckMinutes = stuckMinutes, expanded = expanded,
                onMove = { from, to ->
                    val ids = Pipeline.moved(list.map { it.captureId }, from, to)
                    if (ids != list.map { it.captureId }) { pending = pending + (block to ids); app.exec.rankSet(block, ids) }
                },
                onOpen = { mcc.app.ui.screens.push(nav, Screens.task(it.captureId)) }, onCard = { mcc.app.ui.screens.push(nav, Screens.card(it.captureId)) },
                onHistory = { historyOf = it }, onDelete = { del(it.captureId, it.summary, itemsById[it.captureId]) }) }
        }
        PhoneOnlyPanel(cards.map { it.captureId }.toSet(), repoItems.value?.items.orEmpty(), nav)
    }
    historyOf?.let { c -> HistoryDialog(c.captureId, c.summary, onDismiss = { historyOf = null }) }
}

private fun <T> toggle(l: MutableList<T>, v: T) { if (v in l) l.remove(v) else l.add(v) }

/** one line “Filters” + the chips of what is selected; a tap opens the filter chips in place */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FiltersBar(open: Boolean, onToggle: () -> Unit, stages: List<Stage>, executors: List<String>, onlyStuck: Boolean,
                       stuckMinutes: Int, content: @Composable () -> Unit) {
    MccCard {
        Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Hide filters" else "Show filters", onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(mcc.app.programs.Language.text("Filters"), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(8.dp))
            val sel = stages.map { it.ru to stageTone(it) } + executors.map { it to null } + (if (onlyStuck) listOf("stalled > ${mcc.core.exec.StuckThreshold.label(stuckMinutes)}" to Tokens.StackUp) else emptyList())
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (sel.isEmpty()) Line("none selected")
                sel.forEach { (t, tone) -> InfoChip(t, tone = tone) }
            }
            Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (open) "Hide filters" else "Show filters")
        }
        if (open) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

/**
 * the strips of one block. Long press + drag moves a strip (the whole block order goes to MCC `rank-set`);
 * “Up” / “Down” in an open strip and the accessibility actions do the same without a gesture.
 */
@Composable
internal fun BlockStrips(list: List<Pipeline.Card>, dragOn: Boolean, now: Instant, stuckMinutes: Int, expanded: MutableList<String>,
                        onMove: (Int, Int) -> Unit, onOpen: (Pipeline.Card) -> Unit, onCard: (Pipeline.Card) -> Unit,
                        onHistory: (Pipeline.Card) -> Unit, brief: Boolean = false, onDelete: ((Pipeline.Card) -> Unit)? = null) {
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragDy by remember { mutableFloatStateOf(0f) }
    var rowPx by remember { mutableFloatStateOf(0f) }
    val gapPx = with(androidx.compose.ui.platform.LocalDensity.current) { 6.dp.toPx() }
    val ids = list.map { it.captureId }
    val latestIds by rememberUpdatedState(ids)
    val latestMove by rememberUpdatedState(onMove)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        list.forEachIndexed { i, c ->
            val open = c.captureId in expanded
            val drag = if (!dragOn) Modifier else Modifier.pointerInput(c.captureId) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { dragId = c.captureId; dragDy = 0f; expanded.clear() },
                    onDragCancel = { dragId = null; dragDy = 0f },
                    onDragEnd = {
                        val from = latestIds.indexOf(c.captureId)
                        val to = Pipeline.dropIndex(from, dragDy, rowPx + gapPx, latestIds.size)
                        dragId = null; dragDy = 0f
                        if (from >= 0 && to != from) latestMove(from, to)
                    },
                    onDrag = { ch, d -> ch.consume(); dragDy += d.y })
            }
            val moving = dragId == c.captureId
            Strip(c, open, now, stuckMinutes,
                modifier = Modifier.zIndex(if (moving) 1f else 0f).graphicsLayer { translationY = if (moving) dragDy else 0f; alpha = if (moving) 0.85f else 1f }
                    .onSizeChanged { if (!open && it.height > 0) rowPx = it.height.toFloat() }.then(drag)
                    .semantics {
                        if (dragOn) customActions = listOfNotNull(
                            if (i > 0) CustomAccessibilityAction("Move up") { onMove(i, i - 1); true } else null,
                            if (i < list.lastIndex) CustomAccessibilityAction("Move down") { onMove(i, i + 1); true } else null)
                    },
                onToggle = { if (open) expanded.remove(c.captureId) else expanded.add(c.captureId) },
                onOpen = { onOpen(c) }, onCard = { onCard(c) }, onHistory = { onHistory(c) },
                onUp = if (dragOn && i > 0) ({ onMove(i, i - 1) }) else null,
                onDown = if (dragOn && i < list.lastIndex) ({ onMove(i, i + 1) }) else null, brief = brief,
                onDelete = onDelete?.let { d -> { d(c) } })
        }
    }
}

/** the strip badge: stage and executor, the stuck mark */
fun stripBadge(c: Pipeline.Card, now: Instant, stuckMinutes: Int, brief: Boolean = false): String =
    c.stage.ru + (if (brief && c.executor == Pipeline.NO_EXECUTOR) "" else " · " + c.executor) + (if (c.stuck(now, stuckMinutes)) " · stalled" else "") +
        (if (c.needsAnswer && c.stage != Stage.WAITING_USER) " · awaiting an answer" else "")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Strip(c: Pipeline.Card, open: Boolean, now: Instant, stuckMinutes: Int, modifier: Modifier = Modifier, onToggle: () -> Unit,
          onOpen: () -> Unit, onCard: () -> Unit, onHistory: () -> Unit, onUp: (() -> Unit)?, onDown: (() -> Unit)?, brief: Boolean = false,
          onDelete: (() -> Unit)? = null) {
    val tone = Tokens.quadrant(c.block)
    val yesLocal by LocalApp.current.uiYes.local.collectAsState()
    // fixed corners: the theme's small shape is a pill (50%), which turns an opened (tall) strip into an ellipse that clips its text
    Card(modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(if (open) 16.dp else 22.dp),
        colors = CardDefaults.cardColors(containerColor = Tokens.panel(MaterialTheme.colorScheme.surfaceContainer),   // frosted over a living background
            contentColor = MaterialTheme.colorScheme.onSurface),
        border = androidx.compose.foundation.BorderStroke(Tokens.CardBorder, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Collapse" else "Expand", onClick = onToggle)
            .heightIn(min = 44.dp).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(5.dp).height(44.dp).background(tone.color))
            Spacer(Modifier.width(8.dp))
            if (c.priorityWords.isNotEmpty()) {
                Icon(Icons.Filled.PriorityHigh, "priority words · " + c.priorityWords.joinToString(", "), tint = Tokens.quadrant("q1").color,
                    modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(2.dp))
            }
            Text(RuText.clean(c.summary), style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (c.openClarifications > 0) {
                Spacer(Modifier.width(4.dp))
                Text("?${c.openClarifications}", style = MaterialTheme.typography.labelMedium, color = Tokens.quadrant("q3").color,
                    modifier = Modifier.semantics { contentDescription = "open questions · ${c.openClarifications}" })
            }
            Spacer(Modifier.width(6.dp))
            Text(stripBadge(c, now, stuckMinutes, brief), style = MaterialTheme.typography.labelSmall, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, color = stageTone(c.stage).color,
                modifier = Modifier.widthIn(max = 150.dp).border(1.dp, stageTone(c.stage).color.copy(alpha = 0.45f), MaterialTheme.shapes.small)
                    .padding(horizontal = 6.dp, vertical = 2.dp))
        }
        if (open && brief) Column(Modifier.padding(start = 16.dp, end = 12.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // “Tasks”: brief - two lines of the summary, status chips, deadline, who / next; the full card is “Open”
            Text(RuText.clean(c.summary), style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                InfoChip("status · " + c.stage.ru, tone = stageTone(c.stage))
                InfoChip(Eisenhower.LABELS[c.block] ?: c.block, tone = Tokens.quadrant(c.block))
                if (c.waitingUser) InfoChip(if (c.needsAnswer) "waiting for your reply" else "waiting for user", tone = stageTone(Stage.WAITING_USER))
                if (c.stuck(now, stuckMinutes)) InfoChip("stalled > ${mcc.core.exec.StuckThreshold.label(stuckMinutes)}", tone = Tokens.StackUp)
            }
            Line("due · " + (c.deadline?.takeIf { it.isNotBlank() } ?: "unspecified"), muted = false)
            Line("worker · " + c.executor + " · next · " + c.next)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = onOpen) { Text(stringResource(R.string.ui_139)) }
                if (onUp != null) TextButton(onClick = onUp) { Text(stringResource(R.string.ui_147)) }
                if (onDown != null) TextButton(onClick = onDown) { Text(stringResource(R.string.ui_148)) }
                if (onDelete != null) TextButton(onClick = onDelete) { Text(mcc.app.programs.Language.text("Delete"), color = MaterialTheme.colorScheme.error) }
            }
        }
        if (open && !brief) Column(Modifier.padding(start = 16.dp, end = 12.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(RuText.clean(c.summary), style = MaterialTheme.typography.bodyMedium)
            c.gist?.let { Line("summary · $it", muted = false) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                InfoChip(c.stage.ru + (c.stageNote?.let { ": $it" } ?: ""), tone = stageTone(c.stage))
                InfoChip(Eisenhower.LABELS[c.block] ?: c.block, tone = Tokens.quadrant(c.block))
                if (c.stuck(now, stuckMinutes)) InfoChip("stalled > ${mcc.core.exec.StuckThreshold.label(stuckMinutes)}", tone = Tokens.StackUp)
            }
            Line("location · " + c.place.ru + (c.placeNote?.let { " ($it)" } ?: ""), muted = false)
            Line("worker · " + c.executor, muted = false)
            Line("stage · " + c.inStage(now) + " · total · " + c.total(now))
            Line("next · " + c.next + (c.nextWho?.let { " (by $it)" } ?: ""), muted = false)
            if (c.priorityWords.isNotEmpty()) Line("priority words · " + c.priorityWords.joinToString(", ") { "“$it”" } + " - listed first until you reorder the group")
            Line(c.rank?.let { "group position · $it (set by user" + (c.rankSetDisplay?.let { d -> ", $d" } ?: "") + ")" } ?: "group position set automatically")
            if (c.openClarifications > 0) Line("open questions on meaning card · ${c.openClarifications}", muted = false)
            Line(createdText(c.createdAt?.toString()))
            // Bind the owner's approval from a button or an MCC chat reply to this proposal.
            if (c.stage == Stage.PROPOSAL || c.taskId in yesLocal)
                UiYesPanel(c.taskId, applied = c.stage != Stage.PROPOSAL)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = onOpen) { Text(stringResource(R.string.ui_139)) }
                TextButton(onClick = onCard) { Text(if (c.hasCard) "Meaning card" else "No meaning card") }
                TextButton(onClick = onHistory) { Text("History (${c.events.size})") }
                if (onUp != null) TextButton(onClick = onUp) { Text(stringResource(R.string.ui_147)) }
                if (onDown != null) TextButton(onClick = onDown) { Text(stringResource(R.string.ui_148)) }
                if (onDelete != null) TextButton(onClick = onDelete) { Text(mcc.app.programs.Language.text("Delete"), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

/** the whole timed history of a record (MCC `history <id>` / `list`), oldest first, unknown times first */
@Composable
fun TimedHistory(events: List<TimedEvent>) {
    val zone = LocalZone.current
    if (events.isEmpty()) Line("No MCC events for this entry yet.")
    Pipeline.ordered(events).forEach { e ->
        Line(MccTime.display(e.at, zone, UiClock.now()) + "  " + e.text + (e.source?.let { " · $it" } ?: ""), muted = false)
    }
    Line("Times shown in ${zone.id} (${MccTime.offset(zone, UiClock.now())}). MCC stores UTC.")
}

@Composable
fun HistoryDialog(captureId: String, title: String, onDismiss: () -> Unit) {
    val app = LocalApp.current
    val tasks by app.exec.tasks.collectAsState()
    val histories by app.exec.histories.collectAsState()
    val events = tasks[captureId]?.timeline?.takeIf { it.isNotEmpty() } ?: histories[captureId]?.events.orEmpty()
    AlertDialog(onDismissRequest = onDismiss,
        title = { DialogTitle("History · " + RuText.clean(title), "agenda.history", maxLines = 2) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TimedHistory(events); OpLine("history:$captureId") } },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_5)) } },
        dismissButton = { TextButton(onClick = { app.exec.loadHistory(captureId, byUser = true) }) { Text(stringResource(R.string.ui_131)) } })
}
