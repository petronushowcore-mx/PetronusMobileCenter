package mcc.app.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import kotlinx.coroutines.launch
import mcc.app.LocalApp
import mcc.app.data.BoardViewStore
import mcc.app.data.OurAgendaState
import mcc.core.agenda.DeadlineRule
import mcc.core.agenda.OurAgendaItem
import mcc.core.board.BoardFilter
import mcc.core.board.BoardLook
import mcc.core.board.BoardText
import mcc.core.board.BoardView
import mcc.core.ui.BoardRoutes
import mcc.core.ui.FilterPanel
import java.time.Duration
import java.time.Instant

@Composable
internal fun OurAgendaScreen(nav: NavHostController) {
    val app = LocalApp.current
    val actions = mcc.app.LocalActions.current
    val termux by app.repo.termux.collectAsState()
    val board = app.board
    val state by board.state.collectAsState()
    // the board checks itself while the screen is on view (BoardAutoRefresh): at once on entering or coming back
    // to the app, then every boardCheckSeconds (Settings); nothing runs while the app is in the background
    BoardAutoRefresh(atOnce = true)
    OurAgendaContent(state, { board.refresh() }, { i, t -> board.move(i, t) }, { i, k -> board.classify(i, k) },
        { route -> openRoute(nav, route) }, { openRoute(nav, "agenda") },
        if (termux.state == mcc.core.termux.TermuxSetup.State.NO_PERMISSION) actions::requestRunCommandPermission else null,
        create = { board.create(it, "none") }, cancel = { board.cancel(it) },
        answer = { item, choices -> board.answer(item, choices) },
        autoAnswerLine = autoAnswerWords(state.decisions?.auto), unpause = { board.pause(it, null) })
}

/**
 * Agenda starts with the snapshot and its age, followed by “Awaiting your decision”
 * (what holds the work right now), the buttons (“Filters”, “Organize · N”, “Task”) with the panel “View and filters”
 * under them, the row “Agenda requests”, the quadrants two by two, the row “Automation”, “Unsorted”.
 * [openScreen] leads to a screen of the board by its route (mcc.core.ui.BoardRoutes): the decisions, the auto-answer,
 * the batch, the requests, the automation. [autoAnswerLine]: the state of the auto-answer in words when it is on.
 */
// BringIntoViewRequester (the numbers of the summary row scroll the board to their place) is experimental in
// the Foundation this build is pinned to
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun OurAgendaContent(state: OurAgendaState, refresh: () -> Unit, move: (OurAgendaItem, String) -> Unit,
                             classify: (OurAgendaItem, String) -> Unit, openScreen: (String) -> Unit, execution: () -> Unit,
                             requestSyncPermission: (() -> Unit)? = null,
                             create: (String) -> Unit = {}, cancel: (String) -> Unit = {},
                             answer: (mcc.core.agenda.DecisionItem, List<List<Int>>) -> Unit = { _, _ -> },
                             autoAnswerLine: String? = null, unpause: (OurAgendaItem) -> Unit = {}) {
    val deadlines = remember(state.snapshot, state.decisions) {
        state.snapshot?.items.orEmpty().filter { it.kind == "user" && !it.withheld }.mapNotNull { it.deadlineInstant } +
            state.decisions?.items.orEmpty().mapNotNull { it.windowEnd }
    }
    val now = boardNow(deadlines)
    val groups = remember(state.decisions, state.requests, now) {
        DecisionGroups(state.decisions?.items.orEmpty(), state.requests, now)
    }
    val answeringAnchors = groups.waiting.mapNotNull { it.anchor }.toSet()
    var focusQid by remember(groups.confirmedIds) { mutableStateOf<String?>(null) }
    val snap = remember(state.snapshot, state.decisions, answeringAnchors) {
        state.snapshot?.let { board ->
            board.copy(items = board.items.map { row ->
                if (row.withheld || row.anchorAmbiguous || row.anchor !in answeringAnchors) row else row.copy(waitsForMe = true)
            })
        }
    }
    val ctx = LocalContext.current
    val prefs = remember(ctx) { ctx.getSharedPreferences("our-agenda-personal-colours", Context.MODE_PRIVATE) }
    val colours = remember(prefs) { mutableStateMapOf<String, String>().apply {
        prefs.all.forEach { (key, v) -> if (v is String && v in boardPalette) put(key, v) }
    } }
    // the grouping and the filters are the user's and are kept between launches (BoardViewStore).
    // The panel “View and filters” edits a draft; the board shows what was applied last
    val store = remember(ctx) { BoardViewStore(ctx) }
    var panel by rememberSaveable(stateSaver = BoardPanelSaver) {
        mutableStateOf(store.load().let { FilterPanel(it, it, false, BoardLook()) })
    }
    // Keep filters synchronized with renamed chats and persist refreshed names.
    val registry = snap?.chatRegistry.orEmpty()
    val look = remember(panel.applied, registry) { panel.applied.renamed(registry) }
    LaunchedEffect(look) {
        if (look != panel.applied) { panel = panel.copy(applied = look, draft = panel.draft.renamed(registry)); store.save(look) }
    }
    // a tap on a window opens it on the whole screen; “Back” returns to the board
    var openLane by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<OurAgendaItem?>(null) }
    var creating by remember { mutableStateOf(false) }
    val nowMs = boardNowMs(state.requests)
    // a task on a pause is off the board while its pause lasts (the minute's tick brings it back)
    val overdue = remember(snap, now) { BoardView.overdue(snap?.items.orEmpty(), now) }
    val visible = remember(snap, look.filter, now) { BoardView.visible(snap?.items.orEmpty(), look.filter, now) }
    val otherWaits = remember(snap, state.decisions) { BoardView.unlinkedWaits(snap?.items.orEmpty(), state.decisions) }
    val requests = remember(state.requests) { state.requests.associateBy { it.anchor } }
    val cards = boardCards(visible, requests, nowMs, look, { state.notice(it) }) { anchor -> colours[anchor]?.let(boardPalette::get) }
    var pausedOpen by rememberSaveable { mutableStateOf(false) }
    // the places a number of the summary row brings into view
    val jump = rememberCoroutineScope()
    val lanesAt = remember { BringIntoViewRequester() }
    val decisionsAt = remember { BringIntoViewRequester() }
    val unsortedAt = remember { BringIntoViewRequester() }
    // Show elapsed time and current status even when a task has no plan.
    val openCard: (OurAgendaItem) -> Unit = { item ->
        val route = item.anchor?.takeIf { !item.withheld && !item.anchorAmbiguous }
            ?.let { runCatching { BoardRoutes.task(it) }.getOrNull() }
        if (route != null) openScreen(route) else selected = item
    }

    // the cards of the page “In progress”. Like the numbers of the summary row they are every task of the user that an
    // executor holds, whatever filter the board shows by, so they are built apart from the cards of the board
    val summaryRows = when (openLane) {
        LANE_WORK -> BoardView.inWork(snap?.items.orEmpty(), now)
        LANE_OVERDUE -> overdue
        else -> emptyList()
    }
    val summaryCards = boardCards(summaryRows, requests, nowMs, look, { state.notice(it) }) { anchor -> colours[anchor]?.let(boardPalette::get) }
    val lane = openLane?.takeIf { snap != null }
    // Keep screen and window tags on separate nodes. Compose exposes only the outer tag on a shared node.
    if (lane != null) Box(Modifier.fillMaxSize().testTag("our-agenda-screen").padding(horizontal = 10.dp, vertical = 4.dp)) {
        // the lists of the summary row (“In progress”, “Paused”) open as pages of their own
        if (lane == LANE_PAUSED) BoardPausedPage(BoardView.paused(snap?.items.orEmpty(), now),
            canReturn = { row -> state.supports(mcc.core.agenda.OurAgendaRequests.PAUSE) && boardMovable(row, requests) },
            unpause = unpause, change = { state.notice(it) }, onBack = { openLane = null }, modifier = Modifier.fillMaxSize())
        else AgendaLaneFull(lane, if (lane == LANE_WORK || lane == LANE_OVERDUE) summaryCards else cards.filter { it.lane() == lane },
            { openCard(it.item) }, { item, kind -> classify(item, kind) }, onBack = { openLane = null }, modifier = Modifier.fillMaxSize())
    }
    // the board scrolls as a whole and every window keeps its natural height - what stands above it pushes it down,
    // never squeezes it. Three notices once took half the screen and left the windows only two millimetres high.
    else Column(Modifier.fillMaxSize().testTag("our-agenda-screen").verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Put the tappable board summary above the snapshot.
        if (snap != null) BoardSummaryRow(
            remember(snap, groups, otherWaits, now) { BoardView.summary(snap.items, groups.waiting.size + (state.decisions?.hands?.size ?: 0) + otherWaits.size, now) },
            onAll = { jump.launch { lanesAt.bringIntoView() } }, onWork = { openLane = LANE_WORK }, onPaused = { openLane = LANE_PAUSED },
            onWaits = {
                val first = groups.confirmed.firstOrNull()
                if (first == null) jump.launch { decisionsAt.bringIntoView() } else focusQid = first.qid
            },
            onUnsorted = { jump.launch { unsortedAt.bringIntoView() } })
        Row(Modifier.fillMaxWidth().testTag("board-header"), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (snap == null) "Shared Agenda" else "Snapshot " + snap.revision.take(8) + (if (snap.dirty) " · working copy" else ""),
                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                if (snap != null) {
                    val stamp = runCatching { Instant.parse(snap.generatedAt) }.getOrNull()
                    val age = boardAge(stamp ?: state.loadedAt, now)
                    // Separate snapshot age from the most recent refresh attempt.
                    val checked = (if (state.boardReadFailed) " · connection unconfirmed" else "") +
                        (state.checkedAt?.let { " · checked " + boardAge(it, now) }.orEmpty())
                    val same = if (state.unchanged && !state.boardReadFailed && state.checkedAt != null) " · no new changes" else ""
                    Text((if (stamp != null) "built $age" else "Received · $age") + checked + same, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            TextButton(onClick = execution, modifier = Modifier.testTag("board-execution")) { Text(mcc.app.programs.Language.text("Execution")) }
            IconButton(onClick = refresh, enabled = !state.loading) { Icon(Icons.Filled.Refresh, "Refresh shared Agenda") }
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let { problem ->
            val missingRemote = problem == "Termux: snapshot_unavailable"
            val notice = when {
                missingRemote && snap != null -> "Showing a saved snapshot. No newer copy in Termux yet."
                missingRemote -> "No shared Agenda snapshot in Termux yet."
                else -> problem
            }
            Text(notice, style = MaterialTheme.typography.bodySmall,
                color = if (missingRemote && snap != null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                maxLines = if (snap == null) 6 else 2, overflow = TextOverflow.Ellipsis)
        }
        if (requestSyncPermission != null) TextButton(onClick = requestSyncPermission, modifier = Modifier.testTag("board-sync-permission")) {
            Text(mcc.app.programs.Language.text("Allow Termux sync"))
        }
        // the chats' choice questions stand first: they are what holds the work right now.
        // the first one is a whole card, the others are rows; “All” and the rows lead to the screen of the decisions
        // “Waiting for you” of the summary row brings this place into view: the questions of the chats and, under them,
        // the actions users must perform themselves. The “Waiting for you” count includes both
        Column(Modifier.bringIntoViewRequester(decisionsAt), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BoardDecisions(state.decisions, state.requests, nowMs, now, answer, cancel, openAll = { openScreen(BoardRoutes.DECISIONS) },
                autoAnswerLine = autoAnswerLine, openAutoAnswer = { openScreen(BoardRoutes.AUTOANSWER) },
                tasks = state.snapshot?.items.orEmpty(), openTask = { openScreen(BoardRoutes.task(it)) },
                focusQid = focusQid, focusHandled = { focusQid = null })
            BoardHands(state.decisions, now, openAll = { openScreen(BoardRoutes.HANDS) })
            otherWaits.forEach { row ->
                BoardListRow(Icons.Filled.Pause, row.boardTitle(), row.waits ?: "Waiting for you", null,
                    Modifier.testTag("board-wait-task-" + row.line)) { openCard(row) }
            }
        }
        if (snap == null) {
            if (!state.loading) Text(mcc.app.programs.Language.text("No shared Agenda snapshot yet."), Modifier.padding(vertical = 8.dp))
        } else {
            if (snap.policyError != null) Text(mcc.app.programs.Language.text("Policy hints unmeasured"), style = MaterialTheme.typography.labelSmall)
            BoardActions(look.filter.activeCount, panel.open, cards.count { it.lane() == "none" },
                cards.any { it.canMove && it.item.quadrant == null },
                onFilters = { panel = panel.toggle() }, onBatch = { openScreen(BoardRoutes.BATCH) }, onCreate = { creating = true })
            if (panel.open) BoardViewPanel(panel.draft, snap.items, now, onChange = { change -> panel = panel.edit(change) },
                onReset = { panel = panel.edit { it.copy(filter = BoardFilter()) } },
                onShow = { val shown = panel.apply(); panel = shown; store.save(shown.applied) })
            // a decision is held on the phone for a few seconds and can be withdrawn. An answer to
            // a chat's question has its own countdown and “Withdraw” in its card
            state.requests.filter { it.action != "decision" && it.state == "local" && (it.holdUntil ?: 0L) > nowMs }.takeLast(3).forEach { r ->
                Row(Modifier.fillMaxWidth().testTag("board-held"), verticalAlignment = Alignment.CenterVertically) {
                    Text(requestWords(r, snap) + " · sending in " + secondsLeft(r, nowMs) + " s", Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { cancel(r.eventId) }) { Text(mcc.app.programs.Language.text("Cancel")) }
                }
            }
            // what the Agenda did not apply and what is still on its way is one row here; the words of
            // each request and what can be done about it (“Retry”, “Remove” and the rest) are on the screen of the requests
            if (state.requests.isNotEmpty()) {
                val divergences = boardNotices(state.requests, snap).size
                BoardListRow(Icons.Filled.SyncProblem, "Agenda requests", BoardText.requests(divergences, boardInTransit(state.requests)),
                    divergences.takeIf { it > 0 }?.toString(), Modifier.testTag("board-requests"),
                    valueColor = MaterialTheme.colorScheme.error, iconTint = if (divergences > 0) MaterialTheme.colorScheme.error else null,
                    subLines = 2) { openScreen(BoardRoutes.REQUESTS) }
            }
            if (overdue.isNotEmpty()) {
                BoardListRow(Icons.Filled.SyncProblem, "Overdue tasks", "Due date has passed", overdue.size.toString(),
                    Modifier.testTag("board-overdue"), valueColor = MaterialTheme.colorScheme.error) { openLane = LANE_OVERDUE }
            }
            AgendaLanes(cards, { openCard(it.item) }, move, Modifier.fillMaxWidth().bringIntoViewRequester(lanesAt),
                onClassify = { item, kind -> classify(item, kind) }, unsorted = Modifier.bringIntoViewRequester(unsortedAt),
                onOpenLane = { openLane = it }, between = {
                    val a = snap.automation
                    BoardListRow(Icons.Filled.SmartToy, "Automation", BoardText.automation(a.markerCount, a.autoOpen),
                        if (BoardText.dispatchable(a.markerCount, a.autoOpen)) "Assign" else null,
                        Modifier.testTag("board-automation"), subLines = 2) { openScreen(BoardRoutes.AUTOMATION) }
                })
            // the tasks on a pause stand in one row under the board: it counts them and opens their
            // list, where a pause can be ended at once; a pause that has run out brings its task back by itself
            val paused = remember(snap, now) { BoardView.paused(snap.items, now) }
            if (paused.isNotEmpty()) {
                BoardListRow(Icons.Filled.Pause, "Paused", "Tasks return to Unsorted when the pause ends",
                    paused.size.toString(), Modifier.testTag("board-paused"), subLines = 2) { pausedOpen = !pausedOpen }
                if (pausedOpen) BoardPanel(Modifier.testTag("board-paused-list")) {
                    paused.forEach { row ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(row.boardTitle(), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                BoardRowBadge(state.notice(row))
                                Text("until " + (whenWords(row.pausedUntil, java.time.ZoneId.systemDefault()) ?: "pause ends"),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { unpause(row) }, enabled = state.supports(mcc.core.agenda.OurAgendaRequests.PAUSE) &&
                                boardMovable(row, requests)) { Text(mcc.app.programs.Language.text("Restore")) }
                        }
                    }
                }
            }
        }
    }

    val card = selected?.let { choice -> (cards + summaryCards).firstOrNull { it.item == choice } }
    LaunchedEffect(selected, card) { if (selected != null && card == null) selected = null }
    if (card != null) {
        val row = card.item
        val id = row.anchor?.takeUnless { row.anchorAmbiguous || row.withheld }
        AlertDialog(onDismissRequest = { selected = null }, title = { DialogTitle(row.boardTitle(), "our_agenda.item", maxLines = 5, overflow = TextOverflow.Ellipsis) },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (row.withheld) Text(mcc.app.programs.Language.text("Source snapshot hides the contents.")) else {
                BoardView.products(row).takeIf { it.isNotEmpty() }?.let { Text("Product · " + it.joinToString(" · ")) }
                row.executor?.let { Text("Assignee · $it") }
                row.waits?.let { Text("Waiting · $it") }
                row.date?.let { Text("Date · $it") }
                row.issue?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                row.suggestedQuadrant?.let { Text("Agenda tip · $it") }
                row.deadlineLine()?.let { Text(it) }
                row.anchor?.let(requests::get)?.let { r -> Text(listOfNotNull(boardRequestState(r.state, r.action), r.detail).joinToString(" · ")) }
                if (id == null) Text(if (row.anchorAmbiguous) "Multiple items share this name. Cannot move."
                    else "This item has no stable name. Cannot move.")
                }
            } }, confirmButton = { TextButton(onClick = { selected = null }) { Text(mcc.app.programs.Language.text("Close")) } })
    }
    if (creating) TextInputDialog(title = "New task", label = "What to do", confirm = "Create", singleLine = true,
        onConfirm = { t -> creating = false; if (t.isNotBlank()) create(t.trim()) }, onDismiss = { creating = false },
        help = "our_agenda.create")
}

/** Offer future due dates and run the due date rule before asking for confirmation.
 * Call [onDone] when the dialog closes, even if the user leaves the date unchanged. */
@Composable
internal fun BoardDeadlineDialog(row: OurAgendaItem, setDeadline: (OurAgendaItem, String?, DeadlineRule.Verdict?) -> Unit, onDone: () -> Unit,
                                 openHelp: (String) -> Unit = {}, clock: () -> java.time.ZonedDateTime = { java.time.ZonedDateTime.now() }) {
    val ctx = LocalContext.current
    var chosen by remember { mutableStateOf<java.time.ZonedDateTime?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var pastPick by remember { mutableStateOf(false) }
    var timer by rememberSaveable(row.anchor) { mutableStateOf(false) }
    var hours by rememberSaveable(row.anchor) { mutableStateOf("") }
    var minutes by rememberSaveable(row.anchor) { mutableStateOf("") }
    val now = clock()
    val zone = now.zone
    val today = now.toLocalDate()
    fun at(d: java.time.LocalDate, h: Int) = java.time.ZonedDateTime.of(d, java.time.LocalTime.of(h, 0), zone)
    // an evening already past is offered as tomorrow's, named so; no choice lies in the past
    val evening = at(today, 20).takeIf { it.isAfter(now) }?.let { "Today at 20:00" to it } ?: ("Tomorrow at 20:00" to at(today.plusDays(1), 20))
    val choices = listOf(evening, "Tomorrow at 12:00" to at(today.plusDays(1), 12), "In 3 days" to at(today.plusDays(3), 12),
        "In a week" to at(today.plusDays(7), 12)).filter { it.second.isAfter(now) }
    fun shut() = onDone()
    val pick = if (timer) deadlineAfter(now, hours, minutes) else chosen
    // Check sufficiency.json before asking about a due date. Report disagreement with the server verdict.
    val ruleLoad = remember { runCatching { DeadlineRule.minEstimateMin() } }
    val rule = pick?.let { p -> ruleLoad.getOrNull()?.let { DeadlineRule.check(p, now, row.effortMin, it) } }
    AlertDialog(onDismissRequest = { shut() }, title = { DialogTitle("Due date", "our_agenda.deadline") },
        // the body scrolls like the other dialogs: content taller than the window is centred by layout and the top
        // line (the task's name) would be cut off on a small screen or with large text
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // the line on top names the task the deadline is for
            Text("Task · " + row.boardTitle(), maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            row.deadlineLine()?.let { line -> Text(line + (row.deadlineAt?.let { leftWords(it, now) }?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall) }
            if (timer) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(hours, { hours = it }, Modifier.weight(1f).testTag("deadline-hours"),
                        label = { FieldLabel("Hours") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(minutes, { minutes = it }, Modifier.weight(1f).testTag("deadline-minutes"),
                        label = { FieldLabel("Minutes") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            }
            when {
                clearing -> Text(mcc.app.programs.Language.text("Clear due date?"), fontWeight = FontWeight.Medium)
                pick != null -> {   // Show the selected time and remaining interval before requesting confirmation.
                    // Display the local rule or its read failure before confirmation.
                    if (rule == null) Text("Due date rule unchecked · " + (ruleLoad.exceptionOrNull()?.message ?: "no threshold"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    else DeadlineRule.warning(rule)?.let { Text(it, Modifier.testTag("deadline-rule-warning"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    // Distinguish a lower bound from a measured estimate when checking the due date.
                    rule?.let { DeadlineRule.minimumNote(it) }?.let { Text(it, Modifier.testTag("deadline-rule-minimum"),
                        style = MaterialTheme.typography.bodySmall) }
                    Text("Set due date · " + deadlineWords(pick, now) + "?", fontWeight = FontWeight.Medium)
                    Text("Time left · " + spanWords(java.time.Duration.between(now, pick)), style = MaterialTheme.typography.bodySmall)
                    if (timer) Text(utcDeadlineLabel(pick.toInstant()), style = MaterialTheme.typography.bodySmall)
                }
                timer -> Text(if (hours.isEmpty() && minutes.isEmpty()) "Fill in one or both fields."
                    else "Enter a positive whole number of hours or minutes.", style = MaterialTheme.typography.bodySmall)
                else -> {
                    TextButton(onClick = { timer = true; pastPick = false }, modifier = Modifier.testTag("deadline-timer")) {
                        Text(mcc.app.programs.Language.text("In hours or minutes"))
                    }
                    choices.forEach { (label, z) -> TextButton(onClick = { chosen = z; pastPick = false }) { Text(label) } }
                    // Use the system date and time pickers for a custom deadline.
                    TextButton(onClick = { pickDeadline(ctx, now, openHelp, { pastPick = true }) { chosen = it; pastPick = false } }) { Text(mcc.app.programs.Language.text("Custom date…")) }
                    if (pastPick) Text(mcc.app.programs.Language.text("Choose a future due date"), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                    if (row.deadlineAt != null) TextButton(onClick = { clearing = true }) { Text(mcc.app.programs.Language.text("Remove due date")) }
                }
            }
        } },
        confirmButton = {
            if (clearing || pick != null || timer) TextButton(enabled = clearing || pick != null, onClick = {
                // Relative deadlines start when the user confirms, including time spent editing the form.
                val sentAt = clock()
                val target = if (timer) deadlineAfter(sentAt, hours, minutes) else chosen
                if (clearing || target != null && target.isAfter(sentAt)) {
                    val at = if (timer) target?.toInstant()?.toString() else target?.toOffsetDateTime()?.toString()
                    val check = target?.let { end -> ruleLoad.getOrNull()?.let { DeadlineRule.check(end, sentAt, row.effortMin, it) } }
                    setDeadline(row, at, check)
                    shut()
                } else {
                    chosen = null
                    pastPick = true
                }
            }) { Text(if (clearing) "Unassign" else "Set") }
            else TextButton(onClick = { shut() }) { Text(mcc.app.programs.Language.text("Cancel")) }
        },
        dismissButton = { if (timer || clearing || pick != null) TextButton(onClick = { chosen = null; clearing = false; timer = false }) { Text(mcc.app.programs.Language.text("Back")) } })
}

/** A relative user deadline must fit the four-digit year of the board protocol. */
internal fun deadlineAfter(start: java.time.ZonedDateTime, hours: String, minutes: String): java.time.ZonedDateTime? {
    fun number(text: String): Long? = when {
        text.isEmpty() -> 0L
        text.all { it in '0'..'9' } -> text.toLongOrNull()
        else -> null
    }
    val h = number(hours) ?: return null
    val m = number(minutes) ?: return null
    if (h == 0L && m == 0L) return null
    return runCatching { start.plusHours(h).plusMinutes(m) }.getOrNull()?.takeIf { it.year in 1..9999 }
}

private val utcDeadlineFormat = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm 'UTC'", java.util.Locale.ROOT)
    .withZone(java.time.ZoneOffset.UTC)

internal fun utcDeadlineLabel(instant: Instant): String = utcDeadlineFormat.format(instant)

/** Show today, tomorrow or a weekday alongside local date and time. */
internal fun deadlineWords(z: java.time.ZonedDateTime, now: java.time.ZonedDateTime): String {
    val local = z.withZoneSameInstant(now.zone)
    val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), local.toLocalDate())
    val time = "%02d:%02d".format(local.hour, local.minute)
    val date = "%02d.%02d".format(local.dayOfMonth, local.monthValue)
    return when (days) {
        0L -> "today, $time"
        1L -> "tomorrow, $date, $time"
        else -> listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")[local.dayOfWeek.value - 1] + ", $date, $time"
    }
}

/** Express the remaining interval using days, hours and minutes. */
internal fun spanWords(d: java.time.Duration): String {
    val m = d.toMinutes().coerceAtLeast(0)
    return when {
        m >= 1440 -> "${m / 1440} d ${m % 1440 / 60} h"
        m >= 60 -> "${m / 60} h ${m % 60} min"
        else -> "$m min"
    }
}

private fun leftWords(at: String, now: java.time.ZonedDateTime): String? = runCatching {
    val d = java.time.Duration.between(now.toInstant(), java.time.OffsetDateTime.parse(at).toInstant())
    if (d.isNegative) "past due" else "time left · " + spanWords(d)
}.getOrNull()

/** Open date then time pickers with help. The caller reports past deadlines. */
internal fun pickDeadline(ctx: Context, now: java.time.ZonedDateTime, openHelp: (String) -> Unit, past: () -> Unit,
                         take: (java.time.ZonedDateTime) -> Unit) {
    val start = now.plusHours(1)
    val d = boardHelp(android.app.DatePickerDialog(ctx, { _, y, m, day ->
        val t = boardHelp(android.app.TimePickerDialog(ctx, { _, h, min ->
            val z = java.time.ZonedDateTime.of(java.time.LocalDate.of(y, m + 1, day), java.time.LocalTime.of(h, min), now.zone)
            if (z.isAfter(java.time.ZonedDateTime.now(now.zone))) take(z) else past()
        }, start.hour, 0, true), help = "our_agenda.deadline", open = openHelp)
        t.show()
    }, start.year, start.monthValue - 1, start.dayOfMonth), help = "our_agenda.deadline", open = openHelp)
    d.datePicker.minDate = System.currentTimeMillis() - 60_000L
    d.show()
}

/** Open the help card for a system dialog over the app. */
internal fun <D : android.app.AlertDialog> boardHelp(d: D, help: String, open: (String) -> Unit): D = d.apply {
    setButton(android.content.DialogInterface.BUTTON_NEUTRAL, "?") { _, _ -> open(help) }
}

private fun boardAge(stamp: Instant?, now: Instant): String {
    if (stamp == null) return "time unknown"
    val minutes = Duration.between(stamp, now).toMinutes()
    return when {
        minutes < 0 -> stamp.toString()
        minutes == 0L -> "less than a minute ago"
        minutes < 1440L -> "$minutes min ago"
        else -> "${minutes / 1440} d ago"
    }
}

/** the tasks on a pause as a page of their own, opened from the summary row; “Back” (the
 *  button or the system Back) returns to the board. A pause can be ended here at once, as in the row under the board. */
@Composable
private fun BoardPausedPage(paused: List<OurAgendaItem>, canReturn: (OurAgendaItem) -> Boolean, unpause: (OurAgendaItem) -> Unit,
                            change: (OurAgendaItem) -> BoardRowNotice?,
                            onBack: () -> Unit, modifier: Modifier = Modifier) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    Column(modifier.testTag("board-lane-full-" + LANE_PAUSED).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, modifier = Modifier.testTag("board-lane-back")) { Text(mcc.app.programs.Language.text("← Back")) }
            Text(boardLists[LANE_PAUSED].orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Text(paused.size.toString(), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelMedium)
        }
        BoardPanel {
            if (paused.isEmpty()) Text(mcc.app.programs.Language.text("Nothing here."), style = MaterialTheme.typography.bodySmall)
            paused.forEach { row ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(row.boardTitle(), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        BoardRowBadge(change(row))
                        Text("until " + (whenWords(row.pausedUntil, java.time.ZoneId.systemDefault()) ?: "pause ends"),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { unpause(row) }, enabled = canReturn(row)) { Text(mcc.app.programs.Language.text("Restore")) }
                }
            }
        }
    }
}
