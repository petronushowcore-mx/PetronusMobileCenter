package mcc.app.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import java.time.Instant
import java.time.ZoneId
import mcc.app.LocalApp
import mcc.app.data.OurAgendaState
import mcc.app.data.OurAgendaRequest
import mcc.app.ui.theme.Tokens
import mcc.core.agenda.AgendaJournalEntry
import mcc.core.agenda.AgendaPlan
import mcc.core.agenda.AgendaPulse
import mcc.core.agenda.AgendaStep
import mcc.core.agenda.OurAgendaItem
import mcc.core.agenda.OurAgendaRequests
import mcc.core.agenda.SignedAgendaMessage
import mcc.core.board.BoardText
import mcc.core.board.BoardView
import mcc.core.board.PlanText
import mcc.core.ui.BoardRoutes

/** Load a task by anchor. Include published materials. */
@Composable
internal fun BoardTaskScreen(nav: NavHostController) {
    val app = LocalApp.current
    val state by app.board.state.collectAsState()
    BoardAutoRefresh()
    val board = app.board
    val actions = remember(board, nav) {
        PlanActions(openStep = { anchor, step -> runCatching { BoardRoutes.step(anchor, step) }.getOrNull()?.let { openRoute(nav, it) } },
            message = { item, step, intent, text -> board.message(item, step, intent, text) },
            propose = { item, hint -> board.planPropose(item, hint) }, acceptPlan = { item, yes -> board.planAccept(item, yes) },
            createStep = { item, parent, place, title, passport -> board.stepCreate(item, parent, place, title, passport) },
            editStep = { item, step, set -> board.stepEdit(item, step, set) },
            cancelStep = { item, step, mode -> board.stepCancel(item, step, mode) },
            verdict = { item, step, yes, note -> board.stepVerdict(item, step, yes, note) },
            order = { item, parent, order -> board.planOrder(item, parent, order) },
            move = { item, to -> board.move(item, to) }, classify = { item, kind -> board.classify(item, kind) },
            close = { board.close(it) }, cancel = { board.cancel(it) },
            operatorMessage = { target, expected, intent -> board.sendOperatorMessage(target, expected, intent) })
    }
    BoardTaskContent(boardAnchor(), state, seal = { item, action -> app.board.seal(item, action) },
        edit = { anchor -> openRoute(nav, BoardRoutes.edit(anchor)) }, plan = actions,
        answer = { item, choices -> board.answer(item, choices) },
        setDeadline = { item, at, rule -> board.setDeadline(item, at, rule) }, openHelp = { app.v080.openHelp(it) })
}

/** the icon of a record of the course of a task by its kind */
internal fun journalIcon(kind: String): ImageVector = when (kind) {
    "taken", "resumed" -> Icons.Filled.PlayArrow
    AgendaJournalEntry.CANARY -> Icons.Filled.NotificationsActive
    "paused" -> Icons.Filled.PauseCircle
    "reading" -> Icons.Filled.Visibility
    "reverted" -> Icons.Filled.Restore
    "stopped" -> Icons.Filled.Stop
    "released" -> Icons.Filled.TaskAlt
    else -> Icons.Filled.Edit
}

/** Quote previous and replacement values or mark an empty field. */
private fun shown(value: String?): String = if (value.isNullOrEmpty()) "empty" else "“$value”"

/** the part of an item that did not read, in words for the line that says so */
private fun partWords(part: String): String = when (part) {
    "pulse" -> "Could not read heartbeat"
    "plan" -> "Could not read plan"
    "thread" -> "Could not read thread"
    else -> "Could not read part of the task"
}

/** The phone clock supplies [now] when omitted. [setDeadline], [openHelp] and [clock] drive the due date dialog.
 * Keep [edit] last so callers can supply a trailing lambda. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BoardTaskContent(anchor: String?, state: OurAgendaState, seal: (OurAgendaItem, String) -> Unit = { _, _ -> },
                              zone: ZoneId = ZoneId.systemDefault(), plan: PlanActions = PlanActions(), now: Instant? = null,
                              setDeadline: (OurAgendaItem, String?, mcc.core.agenda.DeadlineRule.Verdict?) -> Unit = { _, _, _ -> },
                              openHelp: (String) -> Unit = {}, clock: () -> java.time.ZonedDateTime = { java.time.ZonedDateTime.now() },
                              answer: (mcc.core.agenda.DecisionItem, List<List<Int>>) -> Unit = { _, _ -> },
                              edit: (String) -> Unit = {}) {
    val row = anchor?.let { name -> state.snapshot?.items?.firstOrNull { it.anchor == name } }
    val deadlines = remember(row, state.decisions) {
        listOfNotNull(row?.deadlineInstant) + row?.let { state.decisions?.forCard(it) }.orEmpty().mapNotNull { it.windowEnd }
    }
    val minute = boardNow(deadlines)
    val at = now ?: minute
    val nowMs = boardNowMs(state.requests)
    var deadline by rememberSaveable(anchor) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().testTag("board-task-screen").verticalScroll(rememberScrollState())
        .padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.boardReadFailed) {
            val stamp = whenWords(state.snapshot?.generatedAt, zone, seconds = true)
            Text(listOfNotNull("Could not read the board from Termux.", stamp?.let { "Showing a snapshot from $it." }).joinToString(" "),
                Modifier.testTag("board-task-stale-board"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (state.decisionsReadFailed) {
            val stamp = whenWords(state.decisions?.generatedAt, zone, seconds = true)
            Text(listOfNotNull("Could not refresh the waiting list.", stamp?.let { "Showing the list from $it." }).joinToString(" "),
                Modifier.testTag("board-task-stale-decisions"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (row == null) {
            val message = when {
                state.snapshot == null -> "Board not loaded yet."
                state.boardReadFailed -> "This snapshot does not contain the task."
                else -> "This task is missing from the board."
            }
            Text(message, Modifier.testTag("board-task-missing"), style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        val steps = row.plan
        val pulse = row.pulse
        val claimed = (row.claimedAt ?: pulse?.takenAt).takeUnless { row.claimActive == false }
        val inWorkFor = elapsedWords(claimed, at)
        // one request of the user per task: while one waits, the actions that change the task or its plan are off and
        // the line says why; a message to the executor is not such a request and holds nothing
        val waiting = state.requests.lastOrNull { it.anchor == row.anchor && it.action != "message" && it.state in pendingBoardStates }
        val free = waiting == null && row.movable
        val name = row.anchor.orEmpty()
        var tab by rememberSaveable(name) { mutableStateOf(if (steps != null) "plan" else "journal") }

        // ---- the head: the whole name, where the task stands, when it was set and since when it is worked on -------
        BoardPanel(Modifier.testTag("board-task-head")) {
            Text(row.boardTitle(), Modifier.testTag("board-task-name"), style = MaterialTheme.typography.titleLarge)
            BoardRowBadge(state.notice(row))
            val neutral = MaterialTheme.colorScheme.onSurfaceVariant
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                taskStateWords(pulse, steps)?.takeUnless { row.withheld }?.let { words ->
                    val tone = when {
                        pulse?.state == AgendaPulse.WAITING_USER -> Tokens.SteelBlue
                        pulse != null && PlanText.stalled(pulse.state) -> MaterialTheme.colorScheme.error
                        else -> Tokens.Teal
                    }
                    BoardPill(words, tone, Modifier.testTag("board-task-state"))
                }
                if (!row.withheld) {
                    row.chat?.takeIf { it.isNotBlank() }?.let { BoardPill("Owner · $it", neutral, Modifier.testTag("board-task-owner")) }
                    row.executor?.takeIf { it.isNotBlank() && it != row.chat }?.let { BoardPill("Assignee · $it", neutral) }
                    row.anchor?.takeUnless { row.anchorAmbiguous }?.let { TaskColorButton(it) }
                }
            }
            TaskQuadrant(row,
                enabled = free && row.kind == "user" && !row.clarify && state.supports(OurAgendaRequests.MOVE),
            ) { plan.move(row, it) }
            val products = BoardView.products(row)
            if (products.isNotEmpty()) BoardMeta(Icons.AutoMirrored.Filled.Label, products.joinToString(" · "), lines = 2)
            row.details?.takeIf { it.isNotBlank() && !row.withheld }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
            if (!row.withheld) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val utc = java.time.ZoneOffset.UTC
                val created = row.createdAt ?: row.date
                val taken = claimed?.let { dayWords(it, utc) }?.let { "since $it" }
                    ?: when (row.claimActive) {
                        true -> "claimed"
                        false -> "unclaimed"
                        null -> "unknown"
                    }
                val createdAge = if (row.createdAt == null) daysAgoWords(row.date, at, utc)
                    else elapsedWords(row.createdAt, at)?.let { "$it ago" }
                TaskTile("Created", dayWords(created, utc) ?: "unspecified", createdAge,
                    "board-task-set", Modifier.weight(1f), time = utcTimeWords(row.createdAt) ?: "time unknown", subMaxLines = 2)
                TaskTile("In progress", taken, inWorkFor, "board-task-taken", Modifier.weight(1f),
                    time = utcTimeWords(claimed), subMaxLines = 2)
                TaskTile("Due date", dayWords(row.deadlineAt, utc) ?: "unspecified", if (row.overdueAt(at)) "Past due" else row.feasibility,
                    "board-task-deadline", Modifier.weight(1f), time = utcTimeWords(row.deadlineAt), action = if (row.deadlineAt == null) "Set" else "Edit",
                    onAction = { deadline = true }.takeIf { free && state.supports(OurAgendaRequests.DEADLINE) })
            }
            if (steps != null) {
                PlanBar(steps)
                Text(PlanText.progress(PlanText.counts(steps)), Modifier.testTag("board-task-progress"),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // a part of the task that did not read is said, never passed over: the task is shown without it
        row.parts.errors.forEach { (part, code) ->
            Text(partWords(part) + ": " + code, Modifier.testTag("board-task-part-$part"), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
        }
        WaitingRequest(waiting, nowMs, plan.cancel, "board-task-request")
        val questions = state.decisions?.forCard(row).orEmpty()
        if (questions.isNotEmpty()) {
            val groups = DecisionGroups(questions, state.requests, at)
            BoardTitledPanel(if (groups.toAnswer.size == questions.size) "Waiting for you" else "Chat questions",
                Modifier.testTag("board-task-decisions")) {
                key(row.anchor) { DecisionOverview(groups, nowMs, at, answer, plan.cancel, compactHiddenSources = true) }
            }
        } else if (row.waitsForMe == true && !row.withheld) {
            BoardTitledPanel("Waiting for you", Modifier.testTag("board-task-decisions")) {
                Text(row.waits ?: "Task awaiting your decision", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (!row.withheld) ManagementDetails(row, zone)

        // ---- what waits for the user: a step whose executor asked, and a step that waits for acceptance -------------
        val canWrite = state.supports(OurAgendaRequests.MESSAGE) && row.movable
        steps?.steps?.firstOrNull { it.status == AgendaStep.WAITING_USER && !it.withheld }?.let { asking ->
            BoardPanel(Modifier.testTag("board-task-asks"), urgent = true) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(mcc.app.programs.Language.text("Waiting for you"), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Tokens.SteelBlue)
                    BoardText.waited(asking.statusAt, at)?.let { Text("question from assignee · $it", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                Text(asking.question ?: PlanText.title(asking), Modifier.testTag("board-task-question"), style = MaterialTheme.typography.bodyMedium)
                MessageBox(canWrite, "board-task-answer", label = "Your reply to the assignee") { text -> plan.message(row, asking.id, "none", text) }
                TextButton(onClick = { plan.openStep(name, asking.id) }, modifier = Modifier.testTag("board-task-asks-step")) { Text(mcc.app.programs.Language.text("Open step")) }
            }
        }
        steps?.steps?.filter { it.status in OurAgendaRequests.VERDICT_SEEN && !it.withheld }?.forEach { handed ->
            BoardListRow(Icons.Filled.TaskAlt, "Awaiting review · " + PlanText.title(handed), stepLine(handed, at, zone), null,
                Modifier.testTag("board-task-handed-" + handed.id), iconTint = Tokens.SteelBlue, subLines = 2) { plan.openStep(name, handed.id) }
        }

        // ---- now: where the work stands, the sign of life, why it stands and where that is known from ----------------
        val current = steps?.takeUnless { it.proposed }?.let { active ->
            val id = row.management.currentStep
            if (id == null) PlanText.current(active) else active.step(id)
        }
        val operatorFormat = SignedAgendaMessage.FORMAT
        val operatorBridge = state.bridgeFormats?.contains(operatorFormat) == true
        val operatorScope = state.messageEnrollment
        val operatorTarget = operatorScope?.takeIf { operatorBridge && !state.boardReadFailed }?.let {
            state.snapshot?.operatorMessageTarget(name, it.audience, it.keyId)
        }
        val lastCommand = latestOperatorMessage(state.requests, name)
        if (!row.withheld && (lastCommand != null || pulse != null || current != null || row.management.nextAction != null ||
                operatorTarget != null)) BoardPanel(Modifier.testTag("board-task-now")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(mcc.app.programs.Language.text("Now"), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (steps != null && current != null) Text(PlanText.place(steps, current), Modifier.testTag("board-task-now-place"),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            row.management.nextAction?.let { Text("Next · $it", Modifier.testTag("board-task-next"), style = MaterialTheme.typography.bodyMedium) }
            if (current != null) {
                val open = Modifier.clickable(role = Role.Button, onClickLabel = "Open subtask") { plan.openStep(name, current.id) }
                Text(PlanText.title(current), Modifier.testTag("board-task-now-step").then(if (current.withheld) Modifier else open)
                    .padding(vertical = 4.dp), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                    color = if (current.withheld) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (inWorkFor != null) Row {
                Text(mcc.app.programs.Language.text("Since claim"), Modifier.width(112.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(inWorkFor, Modifier.testTag("board-task-now-work-time"), style = MaterialTheme.typography.bodySmall)
            }
            current?.startedAt?.let { started ->
                val stepTime = listOfNotNull(whenWords(started, zone), stepElapsedWords(current, at, running = !row.pausedAt(at)))
                    .joinToString(" · ")
                Row {
                    Text(mcc.app.programs.Language.text("Step started"), Modifier.width(112.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stepTime, Modifier.testTag("board-task-now-step-time"), style = MaterialTheme.typography.bodySmall)
                }
            }
            (current?.executor ?: row.executor)?.let { executor ->
                Row { Text(mcc.app.programs.Language.text("Assignee"), Modifier.width(112.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(executor, style = MaterialTheme.typography.bodySmall) }
            }
            if (pulse != null) {
                val stands = PlanText.stalled(pulse.state)
                pulseSeen(pulse, at)?.let { seen ->
                    Row { Text(mcc.app.programs.Language.text("Last activity"), Modifier.width(112.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(seen, Modifier.testTag("board-task-seen"), style = MaterialTheme.typography.bodySmall,
                            color = if (stands) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
                }
                BoardPanel(inner = true) {
                    pulseWhy(pulse, zone)?.let { why -> Text((if (stands) "Blocked by " else "") + why, Modifier.testTag("board-task-why"),
                        style = MaterialTheme.typography.bodyMedium) }
                    Text(pulseKnown(pulse, zone), Modifier.testTag("board-task-known"), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(Modifier.testTag("board-task-pulse-actions").horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("nudge", "where").forEach { intent ->
                    OutlinedButton(onClick = {
                        if (operatorTarget != null && operatorScope != null) plan.operatorMessage(operatorTarget, operatorScope, intent)
                    }, enabled = operatorTarget != null,
                        modifier = Modifier.testTag("board-task-$intent")) { Text(PlanText.intent(intent).orEmpty(), maxLines = 1) }
                }
            }
            lastCommand?.let { OperatorMessageReceipt(it, operatorTarget?.messageBinding) }
            if (operatorTarget == null) {
                val snapshot = state.snapshot
                val reason = when {
                    state.boardReadFailed || snapshot == null || state.bridgeFormats == null -> "Refresh the board before sending"
                    !snapshot.supports(operatorFormat) || snapshot.signedMessageAudience == null -> "Enable these commands on the computer"
                    !operatorBridge -> "The phone bridge does not accept these commands yet"
                    operatorScope == null -> "Commands require a verified device key"
                    else -> "No verified key binding for this task"
                }
                Text(reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // Task conditions and change history.
        val mark = row.seal
        val broken = mark?.changed == true
        if (mark != null && broken) {
            BoardPanel(Modifier.testTag("board-task-canary"), urgent = true) {
                BoardMeta(Icons.Filled.NotificationsActive, "Changed while in progress", tone = Tokens.Amber)
                Text("The task criteria changed after work started. This breaks the task seal. The assignee gets " +
                    "a notice and stops until you decide how to proceed.", style = MaterialTheme.typography.bodySmall)
                // the canary's own verdict, by the strength of its last signal: a change is not yet a fault
                row.journal.lastOrNull { it.kind == AgendaJournalEntry.CANARY }?.let { signal ->
                    Text(canaryWords(signal.strength) + (signal.affected.takeIf { it.isNotEmpty() }
                        ?.joinToString(", ", prefix = ": ") { fieldWord(it) } ?: ""), Modifier.testTag("board-task-strength"),
                        style = MaterialTheme.typography.labelLarge)
                    if (signal.strength == null || signal.strength == "change") Text(CANARY_CHANGE_NOTE,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BoardPill(executorState(row.journal), MaterialTheme.colorScheme.error, Modifier.testTag("board-task-executor"))
            }
            if (mark.fields.isNotEmpty()) BoardTitledPanel("What changed", Modifier.testTag("board-task-diff")) {
                mark.fields.forEach { field ->
                    Text(fieldWord(field).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelMedium)
                    Text("Before · " + shown(mark.was[field]), Modifier.testTag("board-task-was-$field"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("After · " + shown(mark.now[field]), Modifier.testTag("board-task-now-$field"),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            // one request of the user per task: while one waits, the buttons of the seal are off and the line says why
            val can = state.supports(OurAgendaRequests.SEAL) && waiting == null && row.movable
            Button(onClick = { seal(row, "resume") }, enabled = can, modifier = Modifier.fillMaxWidth().testTag("board-task-resume")) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(mcc.app.programs.Language.text("Continue with the new version"))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { seal(row, "revert") }, enabled = can, modifier = Modifier.weight(1f).testTag("board-task-revert")) {
                    Text(mcc.app.programs.Language.text("Restore previous version"), maxLines = 2)
                }
                OutlinedButton(onClick = { seal(row, "stop") }, enabled = can, modifier = Modifier.weight(1f).testTag("board-task-stop")) {
                    Text(mcc.app.programs.Language.text("Stop"), maxLines = 1)
                }
            }
            if (!state.supports(OurAgendaRequests.SEAL)) BoardUnsupported()
            if (waiting != null) Text(requestWords(waiting) + " · " + boardRequestState(waiting.state, waiting.action),
                Modifier.testTag("board-task-waiting"), style = MaterialTheme.typography.bodySmall)
        }

        // ---- the plan, the course, the thread and the materials ------------------------------------------------------
        if (!row.withheld) BoardSegments(listOf("plan" to "Plan", "journal" to "Progress",
            "thread" to ("Thread" + (row.thread.size.takeIf { it > 0 }?.let { " · $it" } ?: "")),
            "materials" to "Materials"), tab, "board-task-tab") { tab = it }
        when (if (row.withheld) "journal" else tab) {
            "plan" -> PlanTab(row, steps, state, free, at, zone, plan)
            "thread" -> ThreadTab(row, steps, state, canWrite, nowMs, zone, plan)
            "materials" -> Column(Modifier.testTag("board-task-materials")) {
                AgendaMaterials(steps?.steps.orEmpty(), labelSteps = true, onStep = { plan.openStep(name, it.id) })
            }
            else -> {
                if (row.journal.isNotEmpty()) BoardTitledPanel("Task progress", Modifier.testTag("board-task-journal")) {
                    row.journal.forEach { record ->
                        BoardMeta(journalIcon(record.kind), journalWords(record, mark, zone), Modifier.testTag("board-task-log-" + record.kind),
                            tone = if (record.kind == AgendaJournalEntry.CANARY) Tokens.Amber else null, lines = 4)
                    }
                }
                if (steps != null && steps.history.isNotEmpty()) BoardTitledPanel("Plan editors", Modifier.testTag("board-task-plan-history")) {
                    steps.history.asReversed().forEach { record -> BoardMeta(Icons.Filled.History, planRecordWords(record, zone), lines = 4) }
                }
                BoardTitledPanel("How seals work", help = "our_agenda.task") {
                    if (mark != null) Text("Seal " + mark.short + " · applied " + (whenWords(mark.sealedAt, zone) ?: mark.sealedAt) +
                        " · " + mark.by, Modifier.testTag("board-task-seal"), style = MaterialTheme.typography.bodySmall)
                    Text("When an assignee claims a task, they seal its criteria with a fingerprint. Any edit changes the fingerprint and " +
                        "alerts the assignee. A matching fingerprint tells the assignee the criteria are still current.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (row.movable) OutlinedButton(onClick = { row.anchor?.let(edit) }, modifier = Modifier.testTag("board-task-edit")) {
            Icon(Icons.Filled.Edit, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(mcc.app.programs.Language.text("Edit task"))
        }
        if (row.movable) TaskMore(row, state, free, plan)
    }
    // Use the same due date rules as the board.
    val due = row?.takeIf { deadline }
    if (due != null) BoardDeadlineDialog(due, setDeadline, onDone = { deadline = false }, openHelp = openHelp, clock = clock)
}

/** the tab “Plan”: the steps of the top level and what is done with a plan as a whole */
@Composable
private fun PlanTab(row: OurAgendaItem, steps: AgendaPlan?, state: OurAgendaState, free: Boolean, now: Instant, zone: ZoneId, plan: PlanActions) {
    val name = row.anchor.orEmpty()
    var adding by rememberSaveable(name) { mutableStateOf(false) }
    // the names of the steps of the top level in the order the user is putting them; null: the order is not being changed
    var order by remember(name, steps?.revision) { mutableStateOf<List<String>?>(null) }
    val canAdd = state.supports(OurAgendaRequests.STEP_CREATE) && free
    if (steps == null) {
        var hint by rememberSaveable(name) { mutableStateOf("") }
        BoardPanel(Modifier.testTag("board-task-no-plan")) {
            Text(mcc.app.programs.Language.text("This task has no plan yet."), style = MaterialTheme.typography.bodyMedium)
            Text(mcc.app.programs.Language.text("Ask the responsible chat to break the task into steps. You can then accept or reject the proposed plan."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(value = hint, onValueChange = { if (it.length <= 500 && '\n' !in it) hint = it },
                modifier = Modifier.fillMaxWidth().testTag("board-task-hint"), label = { FieldLabel("Optional instructions for the plan") }, singleLine = true)
            val canAsk = state.supports(OurAgendaRequests.PLAN_PROPOSE) && free
            Button(onClick = { plan.propose(row, OurAgendaRequests.strip(hint)) }, enabled = canAsk,
                modifier = Modifier.testTag("board-task-propose")) { Text(mcc.app.programs.Language.text("Break into steps")) }
            if (!state.supports(OurAgendaRequests.PLAN_PROPOSE)) BoardUnsupported()
        }
    } else {
        if (steps.proposed) BoardPanel(Modifier.testTag("board-task-proposed"), urgent = true) {
            Text(mcc.app.programs.Language.text("Plan proposed"), style = MaterialTheme.typography.titleSmall)
            Text(mcc.app.programs.Language.text("Review the steps. Work starts once you accept the plan."), style = MaterialTheme.typography.bodySmall)
            val canSay = state.supports(OurAgendaRequests.PLAN_ACCEPT) && free
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { plan.acceptPlan(row, true) }, enabled = canSay, modifier = Modifier.testTag("board-task-plan-accept")) { Text(mcc.app.programs.Language.text("Accept plan")) }
                OutlinedButton(onClick = { plan.acceptPlan(row, false) }, enabled = canSay, modifier = Modifier.testTag("board-task-plan-reject")) { Text(mcc.app.programs.Language.text("Decline")) }
            }
            if (!state.supports(OurAgendaRequests.PLAN_ACCEPT)) BoardUnsupported()
        }
        val top = steps.children(null)
        BoardPanel(Modifier.testTag("board-task-plan")) {
            val shown = order?.mapNotNull { id -> top.firstOrNull { it.id == id } } ?: top
            if (shown.isEmpty()) Text(mcc.app.programs.Language.text("No steps in this plan yet."), style = MaterialTheme.typography.bodyMedium)
            shown.forEachIndexed { index, step ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val moving = order
                if (moving == null) StepRow(steps, step, now, zone, change = state.notice(row, step.id), onClick = { plan.openStep(name, step.id) }.takeIf { !step.withheld })
                else Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { StepRow(steps, step, now, zone, onClick = null, change = state.notice(row, step.id)) }
                    fun swap(with: Int) { order = moving.toMutableList().also { list -> list[index] = moving[with]; list[with] = moving[index] } }
                    IconButton(onClick = { swap(index - 1) }, enabled = index > 0, modifier = Modifier.testTag("plan-up-" + step.id)) {
                        Icon(Icons.Filled.ArrowUpward, "Move up · " + PlanText.title(step)) }
                    IconButton(onClick = { swap(index + 1) }, enabled = index < moving.lastIndex, modifier = Modifier.testTag("plan-down-" + step.id)) {
                        Icon(Icons.Filled.ArrowDownward, "Move down · " + PlanText.title(step)) }
                }
            }
            Text(planFooter(steps, zone), Modifier.testTag("board-task-plan-footer"), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (row.trimmed) Text(mcc.app.programs.Language.text("Showing part of the plan and thread. View both in full on the computer."), Modifier.testTag("board-task-trimmed"),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        BoardFinalization(row)
        val moving = order
        if (moving != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { plan.order(row, null, moving); order = null }, enabled = moving != top.map { it.id },
                modifier = Modifier.testTag("board-task-order-save")) { Text(mcc.app.programs.Language.text("Save order")) }
            OutlinedButton(onClick = { order = null }, modifier = Modifier.testTag("board-task-order-cancel")) { Text(mcc.app.programs.Language.text("Cancel")) }
        } else if (!adding) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { adding = true }, enabled = canAdd, modifier = Modifier.testTag("board-task-add-step")) { Text(mcc.app.programs.Language.text("+ Subtask")) }
            OutlinedButton(onClick = { order = top.map { it.id } }, enabled = state.supports(OurAgendaRequests.PLAN_ORDER) && free && top.size > 1,
                modifier = Modifier.testTag("board-task-order")) { Text(mcc.app.programs.Language.text("Reorder")) }
        }
    }
    if (steps == null && !adding) OutlinedButton(onClick = { adding = true }, enabled = canAdd,
        modifier = Modifier.testTag("board-task-add-step")) { Text(mcc.app.programs.Language.text("+ Subtask")) }
    if (adding) StepForm("New subtask", StepDraft(), "Create", withPlace = true, can = canAdd, tag = "board-step-form",
        onDone = { draft -> adding = false; plan.createStep(row, null, if (draft.urgent) "urgent" else "end", OurAgendaRequests.strip(draft.title), draft.passport()) },
        onCancel = { adding = false })
}

/** the tab “Thread”: the last messages with the executor, what this phone sent and has not seen there yet, and the box */
@Composable
private fun ThreadTab(row: OurAgendaItem, steps: AgendaPlan?, state: OurAgendaState, canWrite: Boolean, nowMs: Long, zone: ZoneId,
                      plan: PlanActions) {
    val thread = row.thread
    if (thread.isEmpty()) Text(mcc.app.programs.Language.text("No messages with the assignee yet."), Modifier.testTag("board-task-no-thread"),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    thread.forEach { message ->
        BoardPanel(Modifier.testTag("board-task-msg-" + message.id), inner = true) {
            Text(messageHead(message, steps, zone), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (message.withheld) "Message hidden by filter" else message.text.orEmpty(), style = MaterialTheme.typography.bodyMedium)
            if (message.more) Text(mcc.app.programs.Language.text("Preview only. Read the full message on the computer."), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    // what this phone sent and the thread of the board does not carry yet
    val known = thread.map { it.id }.toSet()
    state.requests.filter { it.action == "message" && it.anchor == row.anchor && it.eventId !in known && it.state in pendingBoardStates }.forEach { sent ->
        BoardPanel(Modifier.testTag("board-task-sent-" + sent.eventId), inner = true) {
            val held = sent.state == "local" && (sent.holdUntil ?: 0L) > nowMs
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("You · " + (if (held) "sending in " + secondsLeft(sent, nowMs) + " s" else boardRequestState(sent.state, sent.action)),
                    Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (sent.withdrawable) TextButton(onClick = { plan.cancel(sent.eventId) }) { Text(mcc.app.programs.Language.text("Cancel")) }
            }
            Text(sent.to, style = MaterialTheme.typography.bodyMedium, maxLines = 8, overflow = TextOverflow.Ellipsis)
        }
    }
    if (row.trimmed) Text(mcc.app.programs.Language.text("Showing part of the plan and thread. View both in full on the computer."), style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    MessageBox(canWrite, "board-task-message") { text -> plan.message(row, null, "none", text) }
    if (!state.supports(OurAgendaRequests.MESSAGE)) BoardUnsupported()
}

@Composable
private fun TaskColorButton(anchor: String) {
    val ctx = LocalContext.current
    val prefs = remember(ctx) { ctx.getSharedPreferences("our-agenda-personal-colours", Context.MODE_PRIVATE) }
    var colour by remember(anchor) { mutableStateOf(prefs.getString(anchor, null)?.takeIf { it in boardPalette }) }
    var expanded by remember { mutableStateOf(false) }
    Box {
        BoardPill("Label", colour?.let(boardPalette::get) ?: MaterialTheme.colorScheme.onSurfaceVariant,
            Modifier.testTag("board-task-mark")
                .clickable(role = Role.Button, onClickLabel = "Choose a personal label") { expanded = true }
                .padding(vertical = 4.dp))
        DropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.testTag("board-task-colours")) {
            boardPalette.forEach { (label, tone) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    leadingIcon = { Box(Modifier.size(14.dp).background(tone, CircleShape)) },
                    modifier = Modifier.semantics { contentDescription = if (colour == label) "$label · selected" else label },
                    onClick = { colour = label; prefs.edit().putString(anchor, label).apply(); expanded = false },
                )
            }
            if (colour != null) DropdownMenuItem(
                text = { Text(mcc.app.programs.Language.text("Remove label")) },
                onClick = { colour = null; prefs.edit().remove(anchor).apply(); expanded = false },
            )
        }
    }
}

@Composable
private fun TaskQuadrant(row: OurAgendaItem, enabled: Boolean, move: (String) -> Unit) {
    var open by remember(row.anchor) { mutableStateOf(false) }
    val current = row.quadrant ?: "none"
    val labels = boardQuadrants + ("none" to "Unsorted")
    val currentLabel = if (current == "none") labels.getValue(current)
        else listOfNotNull(current, labels[current]).joinToString(" · ")
    Box {
        OutlinedButton(
            onClick = { open = true },
            enabled = enabled,
            modifier = Modifier.testTag("board-task-quadrant"),
        ) { Text("Quadrant · $currentLabel") }
        DropdownMenu(expanded = open && enabled, onDismissRequest = { open = false }) {
            labels.forEach { (id, label) ->
                DropdownMenuItem(
                    text = { Text(if (id == "none") label else "$id · $label") },
                    enabled = id != current,
                    modifier = Modifier.testTag("board-task-move-$id"),
                    onClick = { open = false; move(id) },
                )
            }
        }
    }
}

/** “More”: the kind and closing a task. */
@Composable
private fun TaskMore(row: OurAgendaItem, state: OurAgendaState, free: Boolean, plan: PlanActions) {
    val name = row.anchor ?: return
    var open by rememberSaveable(name) { mutableStateOf(false) }
    val target = state.closeTarget(name).takeIf { free && !state.loading }
    var closing by remember(name, target) { mutableStateOf(false) }
    OutlinedButton(onClick = { open = !open }, modifier = Modifier.testTag("board-task-more")) { Text(if (open) "Collapse" else "More") }
    if (!open) return
    BoardPanel(Modifier.testTag("board-task-more-panel")) {
        if (row.clarify) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { plan.classify(row, "user") }, enabled = free, modifier = Modifier.testTag("board-task-kind-user")) { Text(mcc.app.programs.Language.text("Manual")) }
            OutlinedButton(onClick = { plan.classify(row, "auto") }, enabled = free, modifier = Modifier.testTag("board-task-kind-auto")) { Text(mcc.app.programs.Language.text("Automatic")) }
        }
        if (!closing) OutlinedButton(onClick = { closing = true }, enabled = target != null,
            modifier = Modifier.testTag("board-task-close")) { Text(mcc.app.programs.Language.text("Close item")) }
        else BoardTitledPanel("Close item", Modifier.testTag("board-task-close-panel"), help = "our_agenda.close") {
            Text(mcc.app.programs.Language.text("Agenda will mark this item as done."), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { closing = false; target?.let(plan.close) }, enabled = target != null,
                    modifier = Modifier.testTag("board-task-close-yes")) { Text(mcc.app.programs.Language.text("Close")) }
                TextButton(onClick = { closing = false }, modifier = Modifier.testTag("board-task-close-no")) { Text(mcc.app.programs.Language.text("Cancel")) }
            }
        }
    }
}

internal fun latestOperatorMessage(requests: List<OurAgendaRequest>, anchor: String): OurAgendaRequest? =
    requests.lastOrNull { it.anchor == anchor && it.operatorMessageBinding != null }

@Composable
internal fun OperatorMessageReceipt(request: OurAgendaRequest, currentBinding: String?) {
    val command = PlanText.intent(request.intent ?: return) ?: return
    val status = if (request.state == "applied") "The assignee’s chat confirmed reading it"
        else boardRequestState(request.state, request.action)
    val earlier = if (currentBinding != null && request.operatorMessageBinding != currentBinding)
        " · based on an earlier snapshot" else ""
    Text("Last command from this phone · $command · $status$earlier",
        Modifier.testTag("board-task-operator-receipt"), style = MaterialTheme.typography.bodySmall)
}
