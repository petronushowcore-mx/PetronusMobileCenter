package mcc.app.debug.agenda

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import mcc.app.debug.cardcolor.BadgeColors
import mcc.app.debug.cardcolor.CardColor
import mcc.app.debug.cardcolor.CardContrast
import mcc.app.debug.TaskPreviewScreen
import mcc.app.debug.taskcard.AskKind
import mcc.app.debug.taskcard.PreviewTaskCard
import mcc.app.debug.taskcard.WaitingOn
import mcc.app.ui.theme.GraphiteDark
import mcc.core.mcc.TaskStatus

// Debug Agenda screenshots use synthetic data without writes or network calls.

/** [raw] holds the exact status when available. [cite] explains the stage shown in the preview. */
enum class ProposalStage(val raw: String?, val short: String, val ru: String, val cite: String) {
    PUBLISHED_INBOX("published_inbox", "in inbox, awaiting approval", "proposal in the Agenda inbox awaiting user approval",
        "A proposal in published_inbox is waiting for approval. Its task is not yet planned."),
    APPROVED_WAITING_FOR_WRITER(null, "approved, waiting for writer", "user approval recorded, waiting for manual pickup",
        "Your approval has been recorded. The task will appear in Agenda once the change is processed."),
    INSERTED_EMITTED(null, "added, awaiting MCC result", "writer added the item to Agenda and issued acceptance, awaiting MCC result",
        "Agenda has added the task. MCC is waiting for confirmation."),
    APPLIED("applied", "applied", "applied · proposal.state accepted, status planned",
        "MCC has applied the acceptance and marked the task as planned."),
}

/** Match a proposal to its reply by task ID, revision ID and digest. */
data class ProposalView(
    val taskId: String, val revisionId: String, val digest16: String, val title: String,
    val stage: ProposalStage, val writerSid: String?, val canonicalRef: String?, val carrierRef: String?,
    val conflict: Boolean = false,
) {
    val key: String get() = "$taskId|$revisionId|$digest16…"
    val fileName: String get() = "mcc_task_${taskId}_rev_${revisionId}_cd_$digest16.json"
}

/** Rows show status, waiting_on and any question or blocker badge. */
data class AgendaRow(val taskId: String, val title: String, val status: TaskStatus?, val proposal: ProposalStage?,
                     val waitingOn: WaitingOn, val badge: AskKind?, val subDone: Int = 0, val subAll: Int = 0)

data class SubtaskRow(val id: String, val title: String, val status: TaskStatus, val waitingOn: WaitingOn, val badge: AskKind? = null)
data class ForkView(val id: String, val question: String, val options: List<String>, val addressee: String, val chosen: String?)

// Use the Graphite dark theme and its palette and contrast table.

@Composable private fun Muted(s: String, color: Color? = null) = Text(s, style = MaterialTheme.typography.bodySmall, color = color ?: MaterialTheme.colorScheme.onSurfaceVariant)
@Composable private fun H(s: String) = Text(s, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
/** Derive badge colors from the backdrop. Outline uses the card text color. */
@Composable private fun Chip(s: String, strong: Boolean = false, alert: Boolean = false,
                             badge: BadgeColors = CardContrast.badgeOn(CardContrast.NONE_BACKDROP), outline: Color? = null) = when {
    alert -> Surface(shape = MaterialTheme.shapes.small, color = Color(badge.bg), contentColor = Color(badge.text)) {
        Text(s, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold) }
    outline != null -> Surface(shape = MaterialTheme.shapes.small, color = Color.Transparent, contentColor = outline, border = BorderStroke(1.dp, outline)) {
        Text(s, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium) }
    else -> Surface(shape = MaterialTheme.shapes.small,
        color = if (strong) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
        Text(s, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium) }
}
@Composable private fun Banner(s: String) = Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.small) {
    Text(s, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium)
}
@Composable private fun Mine(s: String) = Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
    Text("Layout · $s", Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodySmall)
}
@Composable private fun Screen(content: @Composable ColumnScope.() -> Unit) = GraphiteDark {
    Surface(Modifier.fillMaxSize(), color = Color(CardContrast.SCREEN_BG), contentColor = MaterialTheme.colorScheme.onBackground) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

/** Show the proposal’s authorized writer separately from the assignee. */
private fun waitLine(r: AgendaRow): String =
    if (r.proposal != null && r.waitingOn.raw.startsWith("agent:")) "waiting_on · ${r.waitingOn.raw.take(14)}… · waiting for an authorized writer"
    else "waiting_on: ${r.waitingOn.raw} · ${r.waitingOn.ru}"

// Task list.
/** The user’s local [color] belongs in CardColorStore. */
@Composable
fun AgendaRowCard(r: AgendaRow, color: CardColor = CardColor.NONE, modifier: Modifier = Modifier) = GraphiteDark {
    val bg = CardContrast.backdrop(color)
    val txt = color.argb?.let { Color(CardContrast.textOn(it)) }
    val badge = CardContrast.badgeOn(bg)
    val chipLine = txt ?: Color(CardContrast.NONE_CHIP)
    Card(modifier.fillMaxWidth(), colors = if (color.argb == null) CardDefaults.cardColors(containerColor = Color(CardContrast.NONE_BACKDROP), contentColor = Color(CardContrast.THEME_TEXT_DIM))
        else CardDefaults.cardColors(containerColor = Color(color.argb), contentColor = txt!!)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (r.proposal != null) Chip(r.proposal.raw?.let { "proposal · $it" } ?: "proposal stage · ${r.proposal.short}", strong = true, outline = chipLine)
                else Chip("status · ${r.status?.ru ?: "unknown"}", strong = true, outline = chipLine)
                r.badge?.let { Chip(it.ru, alert = true, badge = badge) }
            }
            Text(r.title, style = MaterialTheme.typography.titleMedium)
            Muted(r.taskId, txt)
            Text(waitLine(r), style = MaterialTheme.typography.bodyMedium)
            if (r.proposal != null) Muted(r.proposal.ru, txt)
            if (r.subAll > 0) Muted("subtasks · ${r.subAll}", txt)
            if (color.argb != null) Muted("color · ${color.ru} (this phone only)", txt)
        }
    }
}

@Composable
fun AgendaListScreen(rows: List<AgendaRow>, colorOf: (String) -> CardColor = { CardColor.NONE }, note: String? = null) = Screen {
    Banner("Agenda preview · simulated data · read only")
    Text("Agenda", style = MaterialTheme.typography.headlineSmall)
    Mine(note ?: "Proposals come first. The remaining items follow the same status order as in Tasks.")
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(rows) { r -> AgendaRowCard(r, colorOf(r.taskId)) }
    }
}

// Card color picker.
@Composable
fun CardColorPickerScreen(row: AgendaRow, selected: CardColor, onPick: (CardColor) -> Unit) = Screen {
    Banner("Preview · task card color · simulated data")
    Text("Task card color", style = MaterialTheme.typography.headlineSmall)
    Muted("Colors stay on this phone. They do not sync to tasks, Agenda or the bus.")
    AgendaRowCard(row, selected)
    H("Palette")
    CardColor.entries.chunked(3).forEach { line ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            line.forEach { c ->
                val bg = CardContrast.backdrop(c)
                val fg = if (c.argb == null) MaterialTheme.colorScheme.onSurface else Color(CardContrast.textOn(bg))
                val on = c == selected
                Surface(Modifier.weight(1f).height(84.dp).clickable { onPick(c) }, shape = MaterialTheme.shapes.medium,
                    color = Color(bg), contentColor = fg,
                    border = BorderStroke(if (on) 3.dp else 1.dp, Color(if (on) CardContrast.TILE_SELECTED else CardContrast.TILE_OUTLINE))) {
                    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text((if (on) "✓ " else "") + c.ru, style = MaterialTheme.typography.labelLarge, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                        Text(CardContrast.textLabel(c),
                            style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
    Muted("Text contrast is at least 4.5:1. Question and blocker badges switch between light and dark for at least 3:1 contrast.")
    Mine("The palette and color picker are local to this preview.")
}

// Proposal stages.
@Composable
fun ProposalStagesBlock(p: ProposalView) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        H("Proposal and user response")
        ProposalStage.entries.forEach { s ->
            val done = s.ordinal <= p.stage.ordinal
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(if (s == p.stage) "current" else if (done) "past" else "next", strong = s == p.stage)
                Column(Modifier.weight(1f)) {
                    Text(s.ru, fontWeight = if (s == p.stage) FontWeight.SemiBold else FontWeight.Normal)
                    Muted(s.cite)
                }
            }
        }
        if (p.conflict) Muted("proposal.conflict = true · a second decision for this revision conflicts with the first. The original state is retained.")
        Muted("idempotency_key: ${p.key}")
        p.writerSid?.let { Muted("writer: $it (allowlisted)") }
        p.canonicalRef?.let { Muted("canonical_ref · $it (stable anchor)") }
        p.carrierRef?.let { Muted("approval · authority kind=user, carrier.ref=$it") }
        Muted("This phone preview has no approval button. Approval is manual.")
        Muted("This preview cannot confirm delivery to a phone.")
    }
}

// Combined proposal and task card.
@Composable
fun AgendaCardScreen(p: ProposalView, card: PreviewTaskCard) = Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
    contentColor = MaterialTheme.colorScheme.onBackground) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Banner("Agenda preview · task card · simulated data")
            ProposalStagesBlock(p)
            HorizontalDivider()
        }
        Box(Modifier.weight(1f)) { TaskPreviewScreen(card, null) }
    }
}

// Proposal before acceptance.
@Composable
fun ProposalCardScreen(p: ProposalView) = Screen {
    Banner("Agenda preview · proposal before acceptance · simulated data")
    Text("Task proposal", style = MaterialTheme.typography.headlineSmall)
    Text(p.title, style = MaterialTheme.typography.titleLarge)
    Muted("${p.taskId} · ${p.revisionId}")
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Chip(p.stage.raw?.let { "proposal · $it" } ?: "proposal stage · ${p.stage.short}", strong = true)
        Chip("task pending · published_inbox differs from planned")
    }
    if (p.stage == ProposalStage.PUBLISHED_INBOX) Muted("This proposal needs your approval before it can become a task.")
    else Muted("Proposal file · ${p.fileName}")
    HorizontalDivider()
    ProposalStagesBlock(p)
    HorizontalDivider()
    H("Restrictions at this stage")
    Muted("The writer must check your approval before accepting this proposal.")
    Muted("Run the writer manually. No schedules, hooks or polling.")
    Muted("An agent forwarding a yes does not authorize an action.")
}

// Subtasks.
@Composable
fun AgendaSubtasksScreen(parent: AgendaRow, subs: List<SubtaskRow>, fork: ForkView?) = Screen {
    Banner("Agenda preview · subtasks · simulated data · read only")
    Text("Task and subtasks", style = MaterialTheme.typography.headlineSmall)
    Mine("Each record contains one task and its subtasks. Subtask IDs use <task_id>/s<N>.")
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Chip("status · ${parent.status?.ru ?: "unknown"}", strong = true)
            Text(parent.title, style = MaterialTheme.typography.titleMedium)
            Muted(parent.taskId)
            Text("waiting_on: ${parent.waitingOn.raw} · ${parent.waitingOn.ru}")
            Muted("subtasks · " + subs.groupBy { it.status.ru }.entries.joinToString(", ") { "${it.key} ${it.value.size}" })
        }
    }
    subs.forEach { s ->
        Card(Modifier.fillMaxWidth().padding(start = 20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip(s.status.ru, strong = true); s.badge?.let { Chip(it.ru, alert = true) }
                }
                Text(s.title)
                Muted("${s.id} · waiting_on: ${s.waitingOn.raw}")
            }
        }
    }
    fork?.let { f ->
        Card(Modifier.fillMaxWidth().padding(start = 20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Decision ${f.id}", fontWeight = FontWeight.SemiBold)
                Text(f.question)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { f.options.forEach { OutlinedButton(onClick = {}, enabled = false) { Text(it) } } }
                Muted("To ${f.addressee} · response · ${f.chosen ?: "none"}")
                Muted("This sample does not submit a decision. Only you can decide.")
            }
        }
    }
}
