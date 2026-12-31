package mcc.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import java.time.Instant
import java.time.ZoneId
import mcc.app.LocalApp
import mcc.app.data.OurAgendaRequest
import mcc.app.data.OurAgendaState
import mcc.app.ui.theme.Tokens
import mcc.core.agenda.HandRecord
import mcc.core.agenda.HandRequest
import mcc.core.agenda.OurAgendaDecisions
import mcc.core.agenda.OurAgendaRequests
import mcc.core.board.BoardText
import mcc.core.ui.BoardRoutes

// Show the complete manual execution request sent by each chat.

/** the shell a command is for, as the user knows it; null: the request names none */
internal fun shellWords(shell: String?): String? = when (shell) {
    "powershell" -> "PowerShell"; "cmd" -> "cmd"; "bash" -> "bash"; "wsl" -> "WSL"; else -> null
}

/** what a request asks, in one line: its title, and for a request the filter hid - that it is hidden */
internal fun handTitle(hand: HandRequest): String = hand.title ?: "Request hidden by filter"

/** where the user is waited for: the chat by the name he gave it, and that the command needs an administrator */
internal fun handWhere(hand: HandRequest): String =
    listOfNotNull(whoWords(hand.client, hand.chat), if (hand.admin) "as administrator" else null).joinToString(" · ")

/** how a closed request ended and who closed it */
internal fun handOutcome(record: HandRecord): String = when (record.outcome) {
    HandRecord.DONE -> when (record.by) {
        "user" -> "You marked it done"
        "chat" -> "The chat saw the result"
        else -> "Agenda closed it"
    }
    "declined" -> "You declined"
    "withdrawn" -> "The chat withdrew the request"
    "expired" -> "Request expired"
    else -> record.outcome
}

/** Count completed actions among the closed requests shown. */
internal fun handsDoneWords(history: List<HandRecord>): String =
    "Done " + history.count { it.outcome == HandRecord.DONE } + " of " + history.size

/**
 * The block of the board. It stands under “Awaiting your decision” and only while a chat waits for the user's hands (or
 * while the list of the requests did not read: then the reason is said). Every row names what to do and the chat that
 * waits; the block and its rows lead to the screen of the requests.
 */
@Composable
internal fun BoardHands(decisions: OurAgendaDecisions?, now: Instant, openAll: () -> Unit) {
    val hands = decisions?.hands.orEmpty()
    val problem = decisions?.handsError
    if (hands.isEmpty()) {
        if (problem != null) Text("Could not read Run manually requests · $problem", Modifier.testTag("board-hands-error"),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        return
    }
    BoardPanel(Modifier.testTag("board-hands"), urgent = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Run manually · ${hands.size}", style = MaterialTheme.typography.titleMedium)
                decisions?.handsHistory?.takeIf { it.isNotEmpty() }?.let { history ->
                    Text(handsDoneWords(history), Modifier.testTag("board-hands-done"), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            TextButton(onClick = openAll, modifier = Modifier.testTag("board-hands-all")) { Text(mcc.app.programs.Language.text("All")) }
        }
        hands.take(BOARD_HANDS_ROWS).forEach { hand ->
            BoardListRow(Icons.Filled.Terminal, handTitle(hand), handWhere(hand), BoardText.waited(hand.askedAt, now),
                Modifier.testTag("board-hand-row-" + hand.hid), iconTint = if (hand.admin) MaterialTheme.colorScheme.error else null,
                subLines = 2, onClick = openAll)
        }
        if (hands.size > BOARD_HANDS_ROWS) Text("and " + (hands.size - BOARD_HANDS_ROWS), Modifier.testTag("board-hands-more"),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (problem != null) Text("Could not read some requests · $problem", Modifier.testTag("board-hands-error"),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

/** how many requests the block of the board shows as rows; the others are counted under them */
internal const val BOARD_HANDS_ROWS = 3

/** Manual execution request screen. */
@Composable
internal fun BoardHandsScreen(nav: NavHostController) {
    val app = LocalApp.current
    val state by app.board.state.collectAsState()
    BoardAutoRefresh()
    BoardHandsContent(state, answer = { hand, done -> app.board.hands(hand, done) }, cancel = { app.board.cancel(it) },
        openTask = { anchor -> runCatching { BoardRoutes.task(anchor) }.getOrNull()?.let { openRoute(nav, it) } })
}

/** Separate pending requests and history. Show all details and allow undo before dispatch. */
@Composable
internal fun BoardHandsContent(state: OurAgendaState, answer: (HandRequest, Boolean) -> Unit, cancel: (String) -> Unit,
                               openTask: (String) -> Unit = {}, zone: ZoneId = ZoneId.systemDefault()) {
    val nowMs = boardNowMs(state.requests)
    val now = boardNow()
    val decisions = state.decisions
    val hands = decisions?.hands.orEmpty()
    val history = decisions?.handsHistory.orEmpty()
    val can = state.supports(OurAgendaRequests.HANDS)
    var tab by rememberSaveable { mutableStateOf("now") }
    val sent = remember(state.requests) { state.requests.filter { it.action == "hands" }.associateBy { it.anchor } }
    val tasks = remember(state.snapshot) { state.snapshot?.items.orEmpty().mapNotNull { it.anchor?.takeIf { _ -> it.movable } }.toSet() }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxSize().testTag("board-hands-screen").verticalScroll(rememberScrollState())
        .padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        BoardSegments(listOf("now" to "Waiting · ${hands.size}", "history" to "History · ${history.size}"), tab, "board-hands-tab") { tab = it }
        decisions?.handsError?.let { Text("Could not read requests · $it", Modifier.testTag("board-hands-error"),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        when {
            decisions == null -> Text(mcc.app.programs.Language.text("Waiting for the list from the computer."), Modifier.testTag("board-hands-no-list"),
                style = MaterialTheme.typography.bodyMedium, color = dim)
            tab == "history" -> if (history.isEmpty()) Text(mcc.app.programs.Language.text("No closed requests yet."), style = MaterialTheme.typography.bodyMedium, color = dim)
            else {
                Text(handsDoneWords(history), Modifier.testTag("board-hands-done"), style = MaterialTheme.typography.labelLarge)
                history.forEach { record -> key(record.hid) { HandRecordCard(record, zone) } }
            }
            hands.isEmpty() -> Text(mcc.app.programs.Language.text("No chats are asking you to run anything right now."), style = MaterialTheme.typography.bodyMedium, color = dim)
            else -> {
                if (!can) BoardUnsupported()
                hands.forEach { hand ->
                    key(hand.hid) {
                        BoardPanel(inner = true) {
                            HandCard(hand, sent[hand.hid], nowMs, can, answer, cancel, BoardText.waited(hand.askedAt, now),
                                openTask.takeIf { hand.anchor in tasks })
                        }
                    }
                }
            }
        }
    }
}

/** one request whole. [request]: the answer of this phone that is on its way; [openTask]: leads to the task of the
 *  Agenda the request belongs to (null: it names none, or the board does not hold it) */
@Composable
internal fun HandCard(hand: HandRequest, request: OurAgendaRequest?, nowMs: Long, can: Boolean,
                      answer: (HandRequest, Boolean) -> Unit, cancel: (String) -> Unit, waited: String? = null,
                      openTask: ((String) -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().testTag("hand-" + hand.hid), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(whoWords(hand.client, hand.chat), Modifier.weight(1f).testTag("hand-chat-" + hand.hid),
                style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (waited != null) Text("waiting $waited", Modifier.testTag("hand-waited-" + hand.hid),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        if (hand.withheld) {
            Text(mcc.app.programs.Language.text("Filter hid this request. Open the chat on the computer."), style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        Text(handTitle(hand), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        val marks = listOfNotNull(
            if (hand.admin) "as administrator" to MaterialTheme.colorScheme.error else null,
            shellWords(hand.shell)?.let { it to Tokens.Amber }, hand.where?.let { it to MaterialTheme.colorScheme.onSurfaceVariant })
        if (marks.isNotEmpty()) Row(Modifier.testTag("hand-marks-" + hand.hid), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            marks.forEach { (words, tone) -> BoardPill(words, tone) }
        }
        hand.why?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 8, overflow = TextOverflow.Ellipsis) }
        // the command as it is to be typed: every sign of it, in the letters of a terminal; it can be selected and copied
        hand.command?.let { command ->
            SelectionContainer {
                Text(command, Modifier.fillMaxWidth().testTag("hand-command-" + hand.hid)
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)).padding(8.dp),
                    style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
        val held = request != null && request.state == "local" && (request.holdUntil ?: 0L) > nowMs
        val onItsWay = request != null && request.state in pendingBoardStates
        val said = if (request?.to == "declined") "“Decline”" else "“Done”"
        when {
            held -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$said will be sent in " + secondsLeft(request!!, nowMs) + " s", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { cancel(request.eventId) }) { Text(mcc.app.programs.Language.text("Cancel")) }
            }
            onItsWay -> Text("$said sent, awaiting the computer", style = MaterialTheme.typography.bodySmall)
            request?.state == "applied" -> Text("$said accepted. The chat will be notified.", style = MaterialTheme.typography.bodySmall)
            request?.state == "conflict" -> Text("Request already closed" + (request.detail?.let { ": $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            request?.state == "rejected" -> Text("Reply rejected" + (request.detail?.let { ": $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (onItsWay || request?.state == "applied") return@Column
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { answer(hand, true) }, enabled = can, modifier = Modifier.testTag("hand-done-" + hand.hid)) { Text(mcc.app.programs.Language.text("Done")) }
            OutlinedButton(onClick = { answer(hand, false) }, enabled = can, modifier = Modifier.testTag("hand-declined-" + hand.hid)) { Text(mcc.app.programs.Language.text("Decline")) }
            val anchor = hand.anchor
            if (openTask != null && anchor != null) TextButton(onClick = { openTask(anchor) },
                modifier = Modifier.testTag("hand-task-" + hand.hid)) { Text(mcc.app.programs.Language.text("Go to task")) }
        }
    }
}

/** a closed request of the history: the chat and when it was closed, what was asked, and how it ended */
@Composable
private fun HandRecordCard(record: HandRecord, zone: ZoneId) {
    BoardPanel(Modifier.testTag("hand-record-" + record.hid), inner = true) {
        BoardMeta(Icons.Filled.History, listOfNotNull("“" + record.chat + "”", whenWords(record.closedAt, zone)).joinToString(" · "))
        Text(record.title ?: "Request hidden by filter", style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
        Text(handOutcome(record), style = MaterialTheme.typography.bodySmall,
            color = if (record.outcome == HandRecord.DONE) Tokens.Sage else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
