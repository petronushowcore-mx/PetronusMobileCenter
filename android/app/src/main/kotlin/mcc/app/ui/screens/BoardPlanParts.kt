package mcc.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import mcc.app.data.OurAgendaRequest
import mcc.app.ui.theme.Tokens
import mcc.app.vault.AgendaMessageScope
import mcc.core.agenda.AgendaPlan
import mcc.core.agenda.AgendaStep
import mcc.core.agenda.AgendaCloseTarget
import mcc.core.agenda.OurAgendaItem
import mcc.core.agenda.OurAgendaRequests
import mcc.core.agenda.SignedAgendaMessage
import mcc.core.agenda.StepEdit
import mcc.core.agenda.StepPassport
import mcc.core.board.PlanText

// what the screen of a task and the screen of a step are built of.

/** What the screens of a task and of a step ask of the app. Every action is a request to the Agenda: it waits on the
 *  phone like every decision, and the computer writes it into the plan. */
internal class PlanActions(
    /** opens the screen of a step: the task's anchor and the step's name */
    val openStep: (String, String) -> Unit = { _, _ -> },
    /** a message to the executor: the task, the step it is about (null: the task), what it asks, its words */
    val message: (OurAgendaItem, String?, String, String) -> Unit = { _, _, _, _ -> },
    /** “Break into steps”: the task and a hint for the plan (may be empty) */
    val propose: (OurAgendaItem, String) -> Unit = { _, _ -> },
    /** the user's word on a proposed plan */
    val acceptPlan: (OurAgendaItem, Boolean) -> Unit = { _, _ -> },
    /** a new step: the task, the step it stands under (null: the top level), its place, its title and its conditions */
    val createStep: (OurAgendaItem, String?, String, String, StepPassport) -> Unit = { _, _, _, _, _ -> },
    val editStep: (OurAgendaItem, AgendaStep, StepEdit) -> Unit = { _, _, _ -> },
    /** a step is taken back, in one of OurAgendaRequests.CANCEL_MODES */
    val cancelStep: (OurAgendaItem, AgendaStep, String) -> Unit = { _, _, _ -> },
    /** the acceptance of a step: accepted, or back for rework with a note */
    val verdict: (OurAgendaItem, AgendaStep, Boolean, String) -> Unit = { _, _, _, _ -> },
    /** the steps right under a parent (null: the top level) in their new order */
    val order: (OurAgendaItem, String?, List<String>) -> Unit = { _, _, _ -> },
    val move: (OurAgendaItem, String) -> Unit = { _, _ -> },
    val classify: (OurAgendaItem, String) -> Unit = { _, _ -> },
    val close: (AgendaCloseTarget) -> Unit = {},
    /** withdraws a request that still waits on the phone */
    val cancel: (String) -> Unit = {},
    /** A fixed operator command for the exact published target and confirmed device scope. */
    val operatorMessage: (SignedAgendaMessage.Target, AgendaMessageScope, String) -> Unit = { _, _, _ -> },
)

/** the colour of the place a step takes in the picture of a plan */
@Composable
internal fun toneColor(tone: PlanText.Tone): Color = when (tone) {
    PlanText.Tone.DONE -> Tokens.Sage
    PlanText.Tone.WORK -> Tokens.Teal
    PlanText.Tone.WAITS -> Tokens.SteelBlue
    PlanText.Tone.STALLED -> MaterialTheme.colorScheme.error
    PlanText.Tone.PLANNED, PlanText.Tone.GONE -> MaterialTheme.colorScheme.outline
}

/** the bar of a plan: one segment a step right under [parent], in the order of the plan, coloured by its state */
@Composable
internal fun PlanBar(plan: AgendaPlan, modifier: Modifier = Modifier, parent: String? = null) {
    val steps = plan.children(parent).filter { PlanText.tone(it.status) != PlanText.Tone.GONE }
    if (steps.isEmpty()) return
    Row(modifier.fillMaxWidth().height(6.dp).testTag("plan-bar"), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        steps.forEach { step ->
            Box(Modifier.weight(1f).fillMaxHeight().testTag("plan-bar-" + PlanText.tone(step.status).name.lowercase())
                .background(toneColor(PlanText.tone(step.status)), RoundedCornerShape(3.dp)))
        }
    }
}

/** a step in the list of a plan: its number in the colour of its state, its title, and the line of its state.
 *  [onClick]: opens the step (null: a step the filter hid opens nothing) */
@Composable
internal fun StepRow(plan: AgendaPlan, step: AgendaStep, now: Instant, zone: ZoneId, onClick: (() -> Unit)?, change: BoardRowNotice? = null) {
    val tone = toneColor(PlanText.tone(step.status))
    Row(Modifier.fillMaxWidth().testTag("plan-step-" + step.id)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(28.dp).background(tone.copy(alpha = 0.22f), CircleShape).border(1.dp, tone, CircleShape),
            contentAlignment = Alignment.Center) {
            Text(PlanText.number(plan, step), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Column(Modifier.weight(1f)) {
            Text(PlanText.title(step), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 3,
                overflow = TextOverflow.Ellipsis)
            BoardRowBadge(change)
            Text(stepLine(step, now, zone, plan.children(step.id).size), Modifier.testTag("plan-step-line-" + step.id),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3,
                overflow = TextOverflow.Ellipsis)
        }
        if (onClick != null) Icon(Icons.Filled.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** a small tile of the head of a task: a label, a value, a line under it and, where there is one, an action */
@Composable
internal fun TaskTile(label: String, value: String, sub: String?, tag: String, modifier: Modifier = Modifier,
                      action: String? = null, onAction: (() -> Unit)? = null, time: String? = null, subMaxLines: Int = 1) {
    val shape = RoundedCornerShape(10.dp)
    Column(modifier.testTag(tag).background(Tokens.row(MaterialTheme.colorScheme.surface), shape)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape).padding(horizontal = 10.dp, vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        time?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
        if (sub != null) Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = subMaxLines, overflow = TextOverflow.Ellipsis)
        if (action != null && onAction != null) Text(action, Modifier.clickable(role = Role.Button, onClick = onAction)
            .testTag("$tag-action").padding(top = 2.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

/** the request of this phone that still waits for the task: what it is, where it is, and “Withdraw” while it has not
 *  left the phone. One request of the user per task: while one waits, the other actions of the task are off. */
@Composable
internal fun WaitingRequest(waiting: OurAgendaRequest?, nowMs: Long, cancel: (String) -> Unit, tag: String) {
    if (waiting == null) return
    Row(Modifier.fillMaxWidth().testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        val held = waiting.state == "local" && (waiting.holdUntil ?: 0L) > nowMs
        Text(requestWords(waiting) + " · " + (if (held) "sending in " + secondsLeft(waiting, nowMs) + " s"
            else boardRequestState(waiting.state, waiting.action)), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (waiting.withdrawable) TextButton(onClick = { cancel(waiting.eventId) }, modifier = Modifier.testTag("$tag-cancel")) { Text(mcc.app.programs.Language.text("Cancel")) }
    }
}

/** the limit of a message to the executor and of a text of a step's conditions, in signs (the bridge's own) */
internal const val PLAN_TEXT_LIMIT = 1000
internal const val STEP_TITLE_LIMIT = 300
private fun signs(text: String) = text.codePointCount(0, text.length)

/** the box of a message to the executor: the text and “Send”. [send] takes the text trimmed as the bridge trims. */
@Composable
internal fun MessageBox(can: Boolean, tag: String, label: String = "Message to assignee", send: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(value = text, onValueChange = { if (signs(it) <= PLAN_TEXT_LIMIT) text = it },
        modifier = Modifier.fillMaxWidth().testTag("$tag-text"), label = { FieldLabel(label) }, minLines = 2, maxLines = 6)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("" + signs(text) + " of $PLAN_TEXT_LIMIT", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { send(OurAgendaRequests.strip(text)); text = "" }, enabled = can && text.isNotBlank(),
            modifier = Modifier.testTag("$tag-send")) { Text(mcc.app.programs.Language.text("Send")) }
    }
}

/** what the form of a step holds while the user fills it */
internal data class StepDraft(val title: String = "", val goal: String = "", val method: String = "", val inputs: String = "",
                              val expected: String = "", val accept: String = "", val humanAccept: Boolean = false,
                              val urgent: Boolean = false) {
    /** the conditions of a new step: an empty text is not written at all */
    fun passport() = StepPassport(clean(goal), clean(method), clean(inputs), clean(expected), clean(accept), true.takeIf { humanAccept })

    /** what a correction changes against the step as the board shows it: only the fields that differ; a text the user
     *  wiped goes as an empty one */
    fun changes(step: AgendaStep): StepEdit {
        val was = of(step)
        fun text(now: String, before: String) = OurAgendaRequests.strip(now).takeIf { it != before }
        return StepEdit(title = text(title, was.title), goal = text(goal, was.goal), method = text(method, was.method),
            inputs = text(inputs, was.inputs), expected = text(expected, was.expected), accept = text(accept, was.accept),
            humanAccept = humanAccept.takeIf { it != was.humanAccept })
    }

    companion object {
        private fun clean(text: String): String? = OurAgendaRequests.strip(text).ifEmpty { null }

        /** the form filled with the step as the board shows it */
        fun of(step: AgendaStep) = StepDraft(step.title.orEmpty(), step.passport?.goal.orEmpty(), step.passport?.method.orEmpty(),
            step.passport?.inputs.orEmpty(), step.passport?.expected.orEmpty(), step.passport?.accept.orEmpty(),
            step.passport?.humanAccept == true)
    }
}

/**
 * The form of a step: its title (one line) and the five texts of its conditions, each in a field of its own; whether
 * the user accepts the step himself; and, for a new step ([withPlace]), whether it goes first. [ready]: what makes
 * the confirming button active besides a title (a correction needs a change).
 */
@Composable
internal fun StepForm(heading: String, start: StepDraft, confirm: String, withPlace: Boolean, can: Boolean, tag: String,
                      ready: (StepDraft) -> Boolean = { true }, onDone: (StepDraft) -> Unit, onCancel: () -> Unit) {
    var draft by rememberSaveable(stateSaver = StepDraftSaver) { mutableStateOf(start) }
    BoardPanel(Modifier.testTag(tag)) {
        Text(heading, style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(value = draft.title, onValueChange = { if (signs(it) <= STEP_TITLE_LIMIT && '\n' !in it) draft = draft.copy(title = it) },
            modifier = Modifier.fillMaxWidth().testTag("$tag-title"), label = { FieldLabel("What to do") }, singleLine = true)
        listOf<Triple<String, String, (String) -> StepDraft>>(
            Triple("goal", draft.goal) { draft.copy(goal = it) }, Triple("method", draft.method) { draft.copy(method = it) },
            Triple("inputs", draft.inputs) { draft.copy(inputs = it) }, Triple("expected", draft.expected) { draft.copy(expected = it) },
            Triple("accept", draft.accept) { draft.copy(accept = it) }).forEach { (key, value, set) ->
            OutlinedTextField(value = value, onValueChange = { if (signs(it) <= PLAN_TEXT_LIMIT) draft = set(it) },
                modifier = Modifier.fillMaxWidth().testTag("$tag-$key"), label = { FieldLabel(passportField(key)) }, minLines = 1, maxLines = 5)
        }
        BoardToggle("I will review this", draft.humanAccept, "$tag-human", sub = "Only your approval can close this step") {
            draft = draft.copy(humanAccept = it)
        }
        if (withPlace) BoardToggle("Urgent", draft.urgent, "$tag-urgent", sub = "Place the step first in the plan. Otherwise it goes last.") {
            draft = draft.copy(urgent = it)
        }
        if (!can) BoardUnsupported()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onDone(draft) }, enabled = can && draft.title.isNotBlank() && ready(draft),
                modifier = Modifier.testTag("$tag-confirm")) { Text(confirm) }
            OutlinedButton(onClick = onCancel, modifier = Modifier.testTag("$tag-cancel")) { Text(mcc.app.programs.Language.text("Cancel")) }
        }
    }
}

private val StepDraftSaver = androidx.compose.runtime.saveable.listSaver<StepDraft, Any>(
    save = { listOf(it.title, it.goal, it.method, it.inputs, it.expected, it.accept, it.humanAccept, it.urgent) },
    restore = { StepDraft(it[0] as String, it[1] as String, it[2] as String, it[3] as String, it[4] as String, it[5] as String,
        it[6] as Boolean, it[7] as Boolean) })
