package mcc.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import java.time.Instant
import java.time.ZoneId
import mcc.app.LocalApp
import mcc.app.data.OurAgendaState
import mcc.app.ui.theme.Tokens
import mcc.core.agenda.AgendaStep
import mcc.core.agenda.OurAgendaRequests
import mcc.core.board.BoardText
import mcc.core.board.PlanText
import mcc.core.ui.BoardRoutes

/** the name of the step a screen was opened for: the second argument of the route [BoardRoutes.STEP]; null: not a name */
@Composable
internal fun boardStep(): String? =
    BoardRoutes.stepId((LocalLifecycleOwner.current as? NavBackStackEntry)?.arguments?.getString(BoardRoutes.STEP_ARG))

/** Address a plan step by task anchor and step ID. */
@Composable
internal fun BoardStepScreen(nav: NavHostController) {
    val app = LocalApp.current
    val state by app.board.state.collectAsState()
    BoardAutoRefresh()
    val board = app.board
    val actions = remember(board, nav) {
        PlanActions(openStep = { anchor, step ->
            runCatching { BoardRoutes.step(anchor, step) }.getOrNull()?.let { route ->
                if (!nav.popBackStack(route, false)) openRoute(nav, route)
            }
        },
            message = { item, step, intent, text -> board.message(item, step, intent, text) },
            createStep = { item, parent, place, title, passport -> board.stepCreate(item, parent, place, title, passport) },
            editStep = { item, step, set -> board.stepEdit(item, step, set) },
            cancelStep = { item, step, mode -> board.stepCancel(item, step, mode) },
            verdict = { item, step, yes, note -> board.stepVerdict(item, step, yes, note) }, cancel = { board.cancel(it) })
    }
    BoardStepContent(boardAnchor(), boardStep(), state, actions, openTask = { anchor ->
        runCatching { BoardRoutes.task(anchor) }.getOrNull()?.let { route ->
            if (!nav.popBackStack(route, false)) openRoute(nav, route)
        }
    })
}

/** Show the full specification and progress alongside available actions. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun BoardStepContent(anchor: String?, stepId: String?, state: OurAgendaState, plan: PlanActions = PlanActions(),
                              zone: ZoneId = ZoneId.systemDefault(), now: Instant? = null,
                              openTask: ((String) -> Unit)? = null) {
    val row = anchor?.let { name -> state.snapshot?.items?.firstOrNull { it.anchor == name } }
    val steps = row?.plan
    val step = stepId?.let { steps?.step(it) }
    val clock = boardNow()
    val at = now ?: clock
    val nowMs = boardNowMs(state.requests)
    Column(Modifier.fillMaxSize().testTag("board-step-screen").verticalScroll(rememberScrollState())
        .padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (row == null || steps == null || step == null) {
            Text(if (row == null) "This task is missing from the board." else "This step is missing from the task plan.", Modifier.testTag("board-step-missing"),
                style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        val name = row.anchor.orEmpty()
        val waiting = state.requests.lastOrNull { it.anchor == row.anchor && it.action != "message" && it.state in pendingBoardStates }
        val free = waiting == null && row.movable && !step.withheld
        val canWrite = state.supports(OurAgendaRequests.MESSAGE) && row.movable && !step.withheld
        var form by rememberSaveable(name, step.id) { mutableStateOf("") }   // "", "child", "edit", "cancel"
        var reworkFor by rememberSaveable(name, step.id) { mutableStateOf<String?>(null) }
        val submission = step.submission
        val submissionKey = submission?.let { "${it.criteriaRevision}:${it.id}" }
        val reviewRequest = submission?.let {
            state.requests.lastOrNull { request ->
                request.anchor == name && request.step == step.id && request.action == "step-verdict" &&
                    request.to == "rework" && request.submission == it
            }
        }
        val named = !row.withheld && !row.anchorAmbiguous && name.isNotEmpty()
        val taskLink = openTask?.takeIf { named }
        val crumb = if (taskLink == null) Modifier else Modifier.testTag("board-step-task-link")
            .clickable(role = Role.Button, onClickLabel = "Go to task") { taskLink(name) }
        Column(crumb.fillMaxWidth().padding(vertical = 6.dp)) {
            Text(row.boardTitle() + " › " + PlanText.place(steps, step), Modifier.testTag("board-step-crumb"),
                style = MaterialTheme.typography.labelMedium,
                color = if (taskLink == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (named) {
            step.parent?.let(steps::step)?.takeUnless { it.withheld }?.let { parent ->
                StepParentLink("Parent step", PlanText.title(parent), "board-step-parent-link") {
                    plan.openStep(name, parent.id)
                }
            }
        }

        // ---- the head ------------------------------------------------------------------------------------------------
        BoardPanel(Modifier.testTag("board-step-head")) {
            Text(PlanText.title(step), Modifier.testTag("board-step-name"), style = MaterialTheme.typography.titleLarge)
            BoardRowBadge(state.notice(row, step.id))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val tone = PlanText.tone(step.status)
                BoardPill(PlanText.status(step.status) + (BoardText.waited(step.statusAt, at)?.takeIf { tone == PlanText.Tone.STALLED }?.let { " $it" } ?: ""),
                    toneColor(tone), Modifier.testTag("board-step-state"))
                if (!step.withheld) {
                    step.executor?.let { BoardPill(it, Tokens.SteelBlue, Modifier.testTag("board-step-executor")) }
                    attemptsWords(step)?.let { BoardPill(it, Tokens.Amber, Modifier.testTag("board-step-attempts-count")) }
                }
            }
            val currentId = row.management.currentStep ?: PlanText.current(steps)?.id
            val running = step.id == currentId && !row.pausedAt(at)
            Text(stepLine(step, at, zone, running = running), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!step.withheld && PlanText.tone(step.status) != PlanText.Tone.WORK) {
                whenWords(step.startedAt, zone)?.let { started ->
                    val time = listOfNotNull("Step started $started", stepElapsedWords(step, at, running)).joinToString(" · ")
                    Text(time, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (step.withheld) {
            Text(mcc.app.programs.Language.text("Filter hid this step. View its criteria and progress on the computer."), Modifier.testTag("board-step-hidden"), style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        WaitingRequest(waiting, nowMs, plan.cancel, "board-step-request")

        // ---- what waits for the user -----------------------------------------------------------------------------------
        if (step.status == AgendaStep.WAITING_USER) BoardPanel(Modifier.testTag("board-step-asks"), urgent = true) {
            Text(mcc.app.programs.Language.text("Waiting for you"), style = MaterialTheme.typography.titleSmall, color = Tokens.SteelBlue)
            Text(step.question ?: "The assignee awaits your decision.", Modifier.testTag("board-step-question"), style = MaterialTheme.typography.bodyMedium)
            MessageBox(canWrite, "board-step-answer", label = "Your reply to the assignee") { text -> plan.message(row, step.id, "none", text) }
        }
        if (step.status in OurAgendaRequests.VERDICT_SEEN) BoardPanel(Modifier.testTag("board-step-handed"), urgent = true) {
            Text(mcc.app.programs.Language.text("Submitted for review"), style = MaterialTheme.typography.titleSmall, color = Tokens.SteelBlue)
            Text(listOfNotNull(PlanText.verdict(step.verdict)?.let { "Assignee says “$it”" },
                if (step.evidence) "evidence attached" else "no evidence").joinToString(" · "),
                Modifier.testTag("board-step-claim"), style = MaterialTheme.typography.bodySmall)
            val applied = reviewRequest?.state == "applied"
            val canRework = free && !applied && state.canReviewStepV2(step)
            if (reworkFor == null || reworkFor != submissionKey || step.status != AgendaStep.SUBMITTED) {
                OutlinedButton(onClick = { reworkFor = submissionKey }, enabled = canRework,
                    modifier = Modifier.testTag("board-step-rework")) { Text(mcc.app.programs.Language.text("Return for revision")) }
            } else {
                var note by rememberSaveable(step.id, submissionKey) { mutableStateOf("") }
                val reason = OurAgendaRequests.strip(note)
                OutlinedTextField(value = note, onValueChange = {
                    if (it.length <= 500 && '\n' !in it && '\r' !in it) note = it
                }, modifier = Modifier.fillMaxWidth().testTag("board-step-rework-note"),
                    label = { FieldLabel("Reason for return") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { reworkFor = null; plan.verdict(row, step, false, reason) },
                        enabled = canRework && reason.isNotBlank(),
                        modifier = Modifier.testTag("board-step-rework-send")) { Text(mcc.app.programs.Language.text("Return for revision")) }
                    TextButton(onClick = { reworkFor = null }) { Text(mcc.app.programs.Language.text("Cancel")) }
                }
            }
            reviewRequest?.takeUnless { it.dismissed }?.let { request ->
                val outcome = when (request.state) {
                    "applied" -> "Decision recorded. Waiting for the step to update."
                    "conflict", "rejected" -> noticeWords(request, state.snapshot)
                    else -> null
                }
                outcome?.let {
                    Text(it, Modifier.testTag("board-step-verdict-outcome"), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (!state.supports(OurAgendaRequests.STEP_VERDICT_V2)) {
                BoardUnsupported()
            } else if (step.status != AgendaStep.SUBMITTED || submission == null) {
                Text(mcc.app.programs.Language.text("No step submission with a criteria revision."), Modifier.testTag("board-step-verdict-unbound"),
                    style = MaterialTheme.typography.bodySmall)
            }
        }

        // ---- the conditions: every text in a block of its own ----------------------------------------------------------
        BoardTitledPanel("Specification", Modifier.testTag("board-step-passport")) {
            val passport = step.passport
            val texts = passport?.texts.orEmpty()
            if (texts.isEmpty() && passport?.words == null) Text(mcc.app.programs.Language.text("No criteria recorded for this step."), Modifier.testTag("board-step-no-passport"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            texts.forEach { (key, value) ->
                BoardPanel(Modifier.testTag("board-step-field-$key"), inner = true) {
                    Text(passportField(key), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(value, style = MaterialTheme.typography.bodyMedium)
                }
            }
            passport?.words?.let { words ->
                BoardPanel(Modifier.testTag("board-step-field-words"), inner = true) {
                    Text(mcc.app.programs.Language.text("In your words"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(words, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (passport?.humanAccept == true) BoardPill("You approve this step", Tokens.SteelBlue, Modifier.testTag("board-step-human"))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TaskTile("Due date", whenWords(step.deadline, zone) ?: "unspecified", null, "board-step-deadline", Modifier.weight(1f))
                TaskTile("Position in plan", PlanText.place(steps, step), step.parent?.let { parent -> steps.step(parent)?.let { "in step " + PlanText.number(steps, it) } },
                    "board-step-place", Modifier.weight(1f))
            }
        }

        // ---- the attempts: each a block of its own, the latest first ---------------------------------------------------
        val attempts = step.log.filter { it.kind == "attempt" }
        if (attempts.isNotEmpty()) BoardTitledPanel("Attempts", Modifier.testTag("board-step-attempts"), subtitle = attemptsWords(step)) {
            Text("Recorded attempts · " + attempts.size, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                val first = (attempts.size - 8).coerceAtLeast(0)
                for (index in first until attempts.size) {
                    val tone = if (index == attempts.lastIndex) Tokens.SteelBlue else MaterialTheme.colorScheme.outline
                    Surface(
                        modifier = Modifier.testTag("board-step-attempt-marker-" + (index + 1)),
                        shape = CircleShape, border = BorderStroke(1.dp, tone),
                        color = tone.copy(alpha = 0.16f),
                    ) {
                        Row(Modifier.sizeIn(minWidth = 30.dp, minHeight = 30.dp).padding(horizontal = 5.dp),
                            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Text((index + 1).toString(), style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            attempts.withIndex().reversed().forEach { (index, record) ->
                BoardPanel(Modifier.testTag("board-step-attempt-" + (index + 1)), inner = true) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Attempt " + (index + 1), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        whenWords(record.at, zone)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    Text(if (record.withheld) "Record hidden by filter" else record.note ?: "No explanation", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        AgendaMaterials(listOf(step))
        val course = step.log.filter { it.kind != "attempt" }
        if (course.isNotEmpty()) BoardTitledPanel("Step progress", Modifier.testTag("board-step-log")) {
            course.forEach { record ->
                BoardMeta(Icons.Filled.History, listOfNotNull(stepRecordKind(record.kind), whenWords(record.at, zone),
                    record.by?.let { byWords(it) }, if (record.withheld) "record hidden by filter" else record.note).joinToString(" · "), lines = 4)
            }
        }

        // ---- its own steps ---------------------------------------------------------------------------------------------
        val children = steps.children(step.id)
        if (children.isNotEmpty()) BoardTitledPanel("Substeps", Modifier.testTag("board-step-children"), subtitle = PlanText.progress(PlanText.counts(steps, step.id))) {
            PlanBar(steps, parent = step.id)
            children.forEachIndexed { index, child ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                StepRow(steps, child, at, zone, change = state.notice(row, child.id), onClick = { plan.openStep(name, child.id) }.takeIf { !child.withheld })
            }
        }

        // ---- what the user does with the step --------------------------------------------------------------------------
        val alive = step.status != AgendaStep.CONFIRMED && step.status != AgendaStep.CANCELLED
        when (form) {
            "child" -> StepForm("New substep", StepDraft(), "Create", withPlace = true, can = state.supports(OurAgendaRequests.STEP_CREATE) && free,
                tag = "board-step-form", onDone = { draft -> form = ""
                    plan.createStep(row, step.id, if (draft.urgent) "urgent" else "end", OurAgendaRequests.strip(draft.title), draft.passport()) },
                onCancel = { form = "" })
            "edit" -> StepForm("Edit step", StepDraft.of(step), "Save", withPlace = false, can = state.supports(OurAgendaRequests.STEP_EDIT) && free,
                tag = "board-step-form", ready = { draft -> !draft.changes(step).isEmpty },
                onDone = { draft -> form = ""; plan.editStep(row, step, draft.changes(step)) }, onCancel = { form = "" })
            "cancel" -> BoardTitledPanel("Withdraw step", Modifier.testTag("board-step-cancel-panel")) {
                cancelModes.forEach { (mode, words) ->
                    OutlinedButton(onClick = { form = ""; plan.cancelStep(row, step, mode) }, enabled = state.supports(OurAgendaRequests.STEP_CANCEL) && free,
                        modifier = Modifier.fillMaxWidth().testTag("board-step-cancel-$mode")) { Text(words.first) }
                    Text(words.second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!state.supports(OurAgendaRequests.STEP_CANCEL)) BoardUnsupported()
                TextButton(onClick = { form = "" }) { Text(mcc.app.programs.Language.text("Keep step")) }
            }
            else -> {
                BoardTitledPanel("Message assignee", Modifier.testTag("board-step-write")) {
                    MessageBox(canWrite, "board-step-message") { text -> plan.message(row, step.id, "none", text) }
                    if (!state.supports(OurAgendaRequests.MESSAGE)) BoardUnsupported()
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (step.level < 8) OutlinedButton(onClick = { form = "child" }, enabled = state.supports(OurAgendaRequests.STEP_CREATE) && free && alive,
                        modifier = Modifier.testTag("board-step-add")) { Text(mcc.app.programs.Language.text("+ Substep")) }
                    OutlinedButton(onClick = { form = "edit" }, enabled = state.supports(OurAgendaRequests.STEP_EDIT) && free && alive && step.passportSha256 != null,
                        modifier = Modifier.testTag("board-step-edit")) { Text(mcc.app.programs.Language.text("Edit")) }
                    if (alive) OutlinedButton(onClick = { form = "cancel" }, enabled = state.supports(OurAgendaRequests.STEP_CANCEL) && free,
                        modifier = Modifier.testTag("board-step-cancel")) { Text(mcc.app.programs.Language.text("Withdraw"), color = if (free) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
}

@Composable
private fun StepParentLink(label: String, title: String, tag: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag(tag),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
