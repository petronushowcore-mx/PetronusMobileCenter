package mcc.app.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import mcc.app.LocalApp
import mcc.app.data.OurAgendaState
import mcc.app.ui.theme.Tokens
import mcc.core.agenda.AgendaEdit
import mcc.core.agenda.OurAgendaItem
import mcc.core.agenda.OurAgendaRequests
import mcc.core.agenda.OurAgendaSnapshot

/** the screen “Edit task” (route BoardRoutes.EDIT): the text of the task, its details, its
 *  product, its deadline and the chat that leads it. “Save” sends ONE request with the changed fields only; the
 *  correction changes the task in the whole shared Agenda, and an executor at work gets the signal of the changed
 *  conditions. The request waits on the phone like every decision and can be taken back from the board. */
@Composable
internal fun BoardEditScreen(nav: NavHostController) {
    val app = LocalApp.current
    val state by app.board.state.collectAsState()
    BoardEditContent(boardAnchor(), state, save = { item, set -> app.board.edit(item, set) },
        openHelp = { app.v080.openHelp(it) }, back = { nav.popBackStack() })
}

/** why the texts of a correction cannot be sent as they are, in words; null when they can. The bridge refuses the same
 *  (a line break, the marks of a comment, a text beyond its limit): the user is told before anything is queued. */
internal fun editProblem(title: String, details: String): String? = when {
    title.isBlank() -> "Enter a task description"
    title.contains('\n') || details.contains('\n') -> "Keep the description and details on a single line"
    // a sign that ends a row for a reader of the Agenda's file and is not seen on the screen (it comes with pasted text)
    title.any { OurAgendaRequests.breaksRow(it) } || details.any { OurAgendaRequests.breaksRow(it) } ->
        "Remove the hidden control character or retype the text. Pasting can introduce these characters."
    listOf(title, details).any { "<!--" in it || "-->" in it } -> "The text cannot contain “<!--” or “-->”"
    details.codePointCount(0, details.length) > OurAgendaSnapshot.DETAILS_SIGNS ->
        "Details must be no longer than " + OurAgendaSnapshot.DETAILS_SIGNS + " characters"
    else -> null
}

@Composable
internal fun BoardEditContent(anchor: String?, state: OurAgendaState, save: (OurAgendaItem, AgendaEdit) -> Unit = { _, _ -> },
                              openHelp: (String) -> Unit = {}, clock: () -> ZonedDateTime = { ZonedDateTime.now() }, back: () -> Unit) {
    val snap = state.snapshot
    val row = anchor?.let { name -> snap?.items?.firstOrNull { it.anchor == name } }
    Column(Modifier.fillMaxSize().testTag("board-edit-screen").verticalScroll(rememberScrollState())
        .padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (row == null || snap == null || row.withheld) {
            Text(mcc.app.programs.Language.text("This task is missing from the board."), Modifier.testTag("board-task-missing"), style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        var title by rememberSaveable(row.anchor) { mutableStateOf(row.title) }
        var details by rememberSaveable(row.anchor) { mutableStateOf(row.details.orEmpty()) }
        var product by rememberSaveable(row.anchor) { mutableStateOf(row.product) }
        var chat by rememberSaveable(row.anchor) { mutableStateOf(row.chat) }
        // the deadline as the board wrote it: a user who did not touch it sends no “change” to the same moment
        var deadline by rememberSaveable(row.anchor) { mutableStateOf(row.deadlineAt) }
        OutlinedTextField(title, { title = it }, label = { FieldLabel("Task") }, minLines = 2, maxLines = 4,
            modifier = Modifier.fillMaxWidth().testTag("board-edit-title"))
        OutlinedTextField(details, { details = it }, label = { FieldLabel("Details") }, minLines = 2, maxLines = 6,
            modifier = Modifier.fillMaxWidth().testTag("board-edit-details"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BoardSelect("Product", product, snap.productChoices, "board-edit-product", Modifier.weight(1f), none = "No product") { product = it }
            EditDeadline(deadline, clock(), openHelp, Modifier.weight(1f)) { deadline = it }
        }
        BoardSelect("Responsible chat", chat, snap.chatChoices, "board-edit-chat", none = "No chat") { chat = it }
        BoardPanel(urgent = true) {
            BoardMeta(Icons.Filled.NotificationsActive, "What happens when you save", tone = Tokens.Amber)
            Text("Agenda will receive the edit. If work is in progress, the edit invalidates the assignee’s seal. The assignee will receive a notice, " +
                "stop work and wait for your decision.", style = MaterialTheme.typography.bodySmall)
        }
        val change = AgendaEdit.changes(row, OurAgendaRequests.strip(title), OurAgendaRequests.strip(details), product, chat, deadline)
        val problem = editProblem(title, details)
        val waiting = state.requests.lastOrNull { it.anchor == row.anchor && it.state in pendingBoardStates }
        if (problem != null) Text(problem, Modifier.testTag("board-edit-problem"), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error)
        if (waiting != null) Text(requestWords(waiting) + " · " + boardRequestState(waiting.state, waiting.action) +
            ". You can edit again after Agenda replies.", Modifier.testTag("board-edit-waiting"), style = MaterialTheme.typography.bodySmall)
        if (!state.supports(OurAgendaRequests.EDIT)) BoardUnsupported()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = back, modifier = Modifier.testTag("board-edit-cancel")) { Text(mcc.app.programs.Language.text("Cancel")) }
            Button(onClick = { save(row, change); back() }, modifier = Modifier.testTag("board-edit-save"),
                enabled = !change.isEmpty && problem == null && waiting == null && row.movable && state.supports(OurAgendaRequests.EDIT)) {
                Text(mcc.app.programs.Language.text("Save"))
            }
        }
    }
}

/** the deadline of the correction: none, a ready one or the user's own through the system's date and time windows */
@Composable
private fun EditDeadline(value: String?, now: ZonedDateTime, openHelp: (String) -> Unit, modifier: Modifier, onPick: (String?) -> Unit) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var past by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    val words = value?.let { text ->
        runCatching { deadlineWords(OffsetDateTime.parse(text).atZoneSameInstant(now.zone), now) }.getOrNull() ?: text
    } ?: "No due date"
    fun at(days: Long, hour: Int) = ZonedDateTime.of(now.toLocalDate().plusDays(days), LocalTime.of(hour, 0), now.zone)
    val ready = listOf("Today at 20:00" to at(0, 20), "Tomorrow at 12:00" to at(1, 12), "In 3 days" to at(3, 12),
        "In a week" to at(7, 12)).filter { it.second.isAfter(now) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(mcc.app.programs.Language.text("Due date"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            Row(Modifier.fillMaxWidth().height(40.dp).clip(shape).border(1.dp, MaterialTheme.colorScheme.outline, shape)
                .clickable(role = Role.DropdownList, onClickLabel = "Due date") { open = true }.padding(start = 12.dp, end = 4.dp)
                .testTag("board-edit-deadline"), verticalAlignment = Alignment.CenterVertically) {
                Text(words, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Filled.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text(mcc.app.programs.Language.text("No due date")) }, onClick = { past = false; onPick(null); open = false })
                ready.forEach { (label, moment) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { past = false; onPick(moment.toOffsetDateTime().toString()); open = false })
                }
                DropdownMenuItem(text = { Text(mcc.app.programs.Language.text("Custom date…")) }, onClick = {
                    open = false
                    pickDeadline(ctx, now, openHelp, { past = true }) { moment -> past = false; onPick(moment.toOffsetDateTime().toString()) }
                })
            }
        }
        if (past) Text(mcc.app.programs.Language.text("Choose a future due date"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}
