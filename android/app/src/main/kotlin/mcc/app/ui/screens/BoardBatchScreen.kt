package mcc.app.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import mcc.app.LocalApp
import mcc.app.data.BoardViewStore
import mcc.app.data.OurAgendaRepository
import mcc.app.data.OurAgendaState
import mcc.core.agenda.OurAgendaItem
import mcc.core.agenda.OurAgendaRequests
import mcc.core.board.BoardView
import mcc.core.mcc.RuText
import mcc.core.ui.BoardRoutes

/** Sort Unsorted tasks in bulk. Count only items selected for dispatch. */
@Composable
internal fun BoardBatchScreen(nav: NavHostController) {
    val app = LocalApp.current
    val state by app.board.state.collectAsState()
    BoardAutoRefresh()
    BoardBatchContent(state, move = { item, to -> app.board.move(item, to) }, close = { nav.popBackStack() },
        pause = { item, until -> app.board.pause(item, until) }, delete = { app.board.delete(it) }, cancel = { app.board.cancel(it) },
        openEdit = { anchor -> openRoute(nav, BoardRoutes.edit(anchor)) }, openHelp = { app.v080.openHelp(it) })
}

@Composable
internal fun BoardBatchContent(state: OurAgendaState, move: (OurAgendaItem, String) -> Unit, close: () -> Unit,
                               pause: (OurAgendaItem, String) -> Unit = { _, _ -> }, delete: (OurAgendaItem) -> Unit = {},
                               cancel: (String) -> Unit = {}, openEdit: (String) -> Unit = {}, openHelp: (String) -> Unit = {},
                               clock: () -> ZonedDateTime = { ZonedDateTime.now() }) {
    val ctx = LocalContext.current
    // the kept filter by chat follows the rename of the chat (the registry of chat names of the board)
    val registry = state.snapshot?.chatRegistry.orEmpty()
    val filter = remember(ctx, registry) { BoardViewStore(ctx).load().renamed(registry).filter }
    // a task the user decided here or left for later is not offered again while the screen is open
    val skipped = remember { mutableStateListOf<String>() }
    // the tasks the user decided here (a quadrant, a pause, a deletion): the result names their number, and “Restore”
    // takes back the request of one of them while it still waits on the phone
    val done = remember { mutableStateListOf<String>() }
    val requests = remember(state.requests) { state.requests.associateBy { it.anchor } }
    val nowMs = boardNowMs(state.requests)
    val snap = state.snapshot
    val left = snap?.let { board -> BoardView.visible(board.items, filter, clock().toInstant()).filter { row ->
        row.quadrant == null && boardMovable(row, requests) && row.anchor?.let(skipped::contains) != true } }.orEmpty()
    val next = left.firstOrNull()
    fun decided(row: OurAgendaItem) { row.anchor?.let { skipped.add(it); done.add(it) } }
    fun until(days: Long) = clock().plusDays(days).withNano(0).toOffsetDateTime().toString()
    Column(Modifier.fillMaxSize().testTag("board-batch-screen").verticalScroll(rememberScrollState())
        .padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (next == null) {
            Text(mcc.app.programs.Language.text("No more tasks to sort."), style = MaterialTheme.typography.titleMedium)
            if (skipped.isNotEmpty()) Text("Sorted ${done.size} of ${skipped.size}", Modifier.testTag("board-batch-result"),
                style = MaterialTheme.typography.bodyMedium)
        } else {
            val more = left.size - 1
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Task ${skipped.size + 1} of ${skipped.size + left.size}", Modifier.weight(1f).testTag("board-batch-count"),
                    style = MaterialTheme.typography.labelLarge)
                Text("$more more " + RuText.plural(more, "unsorted task", "unsorted tasks", "unsorted tasks"),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            BoardBar(skipped.size.toFloat() / (skipped.size + left.size))
            BoardPanel {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(next.boardTitle(), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 5,
                        overflow = TextOverflow.Ellipsis)
                    OutlinedButton(onClick = { next.anchor?.let(openEdit) }, enabled = state.supports(OurAgendaRequests.EDIT),
                        modifier = Modifier.testTag("board-batch-edit"), contentPadding = PaddingValues(horizontal = 10.dp)) {
                        Icon(Icons.Filled.Edit, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text(mcc.app.programs.Language.text("Edit"))
                    }
                }
                listOfNotNull(BoardView.products(next).takeIf { it.isNotEmpty() }?.joinToString(" · "), BoardView.chat(next)?.let { "chat “$it”" },
                    next.date?.let { "date $it" }).takeIf { it.isNotEmpty() }?.let {
                    Text(it.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                next.details?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
                if (!state.supports(OurAgendaRequests.EDIT)) BoardUnsupported()
            }
            Text(mcc.app.programs.Language.text("Move to"), style = MaterialTheme.typography.labelLarge)
            QuadrantButtons(null) { to -> decided(next); move(next, to) }
            Text(mcc.app.programs.Language.text("Or"), style = MaterialTheme.typography.labelLarge)
            BoardPanel(Modifier.testTag("board-batch-pause"), inner = true) {
                val can = state.supports(OurAgendaRequests.PAUSE)
                val pad = PaddingValues(horizontal = 6.dp)
                BoardMeta(Icons.Filled.Pause, "Pause for")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { decided(next); pause(next, until(1)) }, enabled = can, contentPadding = pad,
                        modifier = Modifier.weight(1f).testTag("board-batch-pause-day")) { Text(mcc.app.programs.Language.text("One day"), maxLines = 1) }
                    OutlinedButton(onClick = { decided(next); pause(next, until(7)) }, enabled = can, contentPadding = pad,
                        modifier = Modifier.weight(1f).testTag("board-batch-pause-week")) { Text(mcc.app.programs.Language.text("One week"), maxLines = 1) }
                    OutlinedButton(onClick = { pickPauseEnd(ctx, clock(), openHelp) { end -> decided(next); pause(next, end) } },
                        enabled = can, contentPadding = pad, modifier = Modifier.weight(1.2f).testTag("board-batch-pause-date")) {
                        Text(mcc.app.programs.Language.text("Until…"), maxLines = 1)
                    }
                }
                Text(mcc.app.programs.Language.text("The task will return to Unsorted when the pause ends."), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!can) BoardUnsupported()
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { decided(next); delete(next) }, enabled = state.supports(OurAgendaRequests.DELETE),
                    modifier = Modifier.weight(1f).testTag("board-batch-delete"),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Icon(Icons.Filled.Delete, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(mcc.app.programs.Language.text("Delete"))
                }
                OutlinedButton(onClick = { next.anchor?.let { skipped.add(it) } }, modifier = Modifier.weight(1f).testTag("board-batch-leave")) {
                    Icon(Icons.Filled.SkipNext, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(mcc.app.programs.Language.text("Keep"))
                }
            }
            if (!state.supports(OurAgendaRequests.DELETE)) BoardUnsupported()
        }
        // what the user decided last still waits on the phone: it is said, with the seconds left, and can be taken back
        val held = state.requests.lastOrNull { it.state == "local" && (it.holdUntil ?: 0L) > nowMs && it.anchor in done }
        if (held != null) Column(Modifier.fillMaxWidth().testTag("board-batch-undo"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val name = snap?.items?.firstOrNull { it.anchor == held.anchor }?.boardTitle().orEmpty()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text((if (held.action == "delete") "Deleted “$name”" else requestWords(held, snap)) + " · sending in " +
                    secondsLeft(held, nowMs) + " s", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { cancel(held.eventId); skipped.remove(held.anchor); done.remove(held.anchor) }) { Text(mcc.app.programs.Language.text("Restore")) }
            }
            BoardBar(((held.holdUntil ?: 0L) - nowMs) / OurAgendaRepository.HOLD_MS.toFloat())
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = close, modifier = Modifier.testTag("board-batch-close")) { Text(mcc.app.programs.Language.text("Close")) }
        }
    }
}

/** the end of a pause as a date: the system's date window with its “?”; the pause ends at nine in the morning of the
 *  chosen day, and a day earlier than tomorrow cannot be chosen */
private fun pickPauseEnd(ctx: Context, now: ZonedDateTime, openHelp: (String) -> Unit, take: (String) -> Unit) {
    val first = now.plusDays(1)
    val d = boardHelp(android.app.DatePickerDialog(ctx, { _, y, m, day ->
        take(ZonedDateTime.of(LocalDate.of(y, m + 1, day), LocalTime.of(9, 0), now.zone).toOffsetDateTime().toString())
    }, first.year, first.monthValue - 1, first.dayOfMonth), help = "our_agenda.batch", open = openHelp)
    d.datePicker.minDate = first.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli()
    d.show()
}
