package mcc.app.ui.screens

import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoMode
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import java.time.ZoneId
import kotlinx.coroutines.delay
import mcc.app.LocalApp
import mcc.app.data.ConfirmedAgendaWaitRead
import mcc.app.data.OurAgendaState
import mcc.core.agenda.DecisionItem
import mcc.core.agenda.DecisionRecord
import mcc.core.board.BoardText
import mcc.core.ui.BoardRoutes

internal data class AgendaWaitOpen(val id: Long, val qid: String?) {
    fun toBundle(): Bundle = Bundle().apply {
        putLong("id", id)
        putString("qid", qid)
    }

    companion object {
        const val STATE_KEY = "agenda_wait_open"

        fun fromBundle(bundle: Bundle) = AgendaWaitOpen(bundle.getLong("id"), bundle.getString("qid"))
    }
}

/** Show pending decisions, automatic replies and user replies separately. */
@Composable
internal fun BoardDecisionsScreen(nav: NavHostController) {
    val app = LocalApp.current
    val state by app.board.state.collectAsState()
    BoardAutoRefresh()
    val tab = remember { BoardHandoff.takeTab() }
    val entry = LocalLifecycleOwner.current as? NavBackStackEntry
    val notices = remember(entry) { entry?.savedStateHandle?.getStateFlow<Bundle?>(AgendaWaitOpen.STATE_KEY, null) }
    val notification = notices?.collectAsState()?.value?.let { AgendaWaitOpen.fromBundle(it) }
    BoardDecisionsContent(state, answer = { item, choices -> app.board.answer(item, choices) }, cancel = { app.board.cancel(it) },
        openRule = { client, chat -> BoardHandoff.rule = client to chat; openRoute(nav, BoardRoutes.AUTOANSWER) },
        openAutoAnswer = { openRoute(nav, BoardRoutes.AUTOANSWER) }, startTab = tab,
        openTask = { anchor -> openRoute(nav, BoardRoutes.task(anchor)) },
        notification = notification, readConfirmedWaits = app.board::readConfirmedWaits)
}

private const val NO_HISTORY = "The computer has not sent any history yet."

@Composable
internal fun BoardDecisionsContent(state: OurAgendaState, answer: (DecisionItem, List<List<Int>>) -> Unit, cancel: (String) -> Unit,
                                   openRule: (String, String) -> Unit = { _, _ -> }, openAutoAnswer: () -> Unit = {},
                                   startTab: String = "now", zone: ZoneId = ZoneId.systemDefault(), openTask: ((String) -> Unit)? = null,
                                   notification: AgendaWaitOpen? = null,
                                   readConfirmedWaits: suspend () -> ConfirmedAgendaWaitRead? = { null }) {
    val nowMs = boardNowMs(state.requests)
    val items = state.decisions?.items.orEmpty()
    val now = boardNow(remember(items) { items.mapNotNull { it.windowEnd } })
    val groups = remember(items, state.requests, now) { DecisionGroups(items, state.requests, now) }
    val history = state.decisions?.history
    val auto = history.orEmpty().filter { it.by == DecisionRecord.AUTO }
    val mine = history?.filter { it.by == DecisionRecord.PHONE || it.by == DecisionRecord.CHAT }
    // without a history from the computer the phone still knows the answers it sent itself
    val sentHere = state.requests.filter { it.action == "decision" }.asReversed()
    var tab by rememberSaveable { mutableStateOf(startTab) }
    val scroll = rememberScrollState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var handledNotice by rememberSaveable { mutableStateOf<Long?>(null) }
    var confirmation by remember(notification) { mutableStateOf<ConfirmedAgendaWaitRead?>(null) }
    LaunchedEffect(notification, lifecycle, handledNotice) {
        val target = notification ?: return@LaunchedEffect
        if (handledNotice == target.id) return@LaunchedEffect
        tab = "now"
        val qid = target.qid
        if (qid == null) {
            scroll.scrollTo(0)
            handledNotice = target.id
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                // Retry until the matching revision is shown or a fresh read confirms the wait ended.
                while (handledNotice != target.id) {
                    confirmation = null
                    val result = readConfirmedWaits()
                    if (result != null && qid !in result.snapshot.unconfirmed) {
                        if (qid !in result.snapshot.waiting) {
                            handledNotice = target.id
                            break
                        }
                        confirmation = result
                    }
                    delay(5_000)
                }
            } finally {
                confirmation = null
            }
        }
    }
    val focusQid = notification?.let { notice ->
        notice.qid?.takeIf {
            handledNotice != notice.id && confirmation?.sha256 != null &&
                confirmation?.sha256 == state.decisions?.sha256 && it in groups.confirmedIds
        }
    }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxSize().testTag("board-decisions-screen").verticalScroll(scroll)
        .padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        BoardSegments(listOf("now" to "Now · ${groups.waiting.size}", "auto" to "Auto-reply · ${auto.size}",
            "mine" to "My replies · ${mine?.size ?: sentHere.size}"), tab, "board-decisions-tab") { selected ->
            // A deliberate tab change supersedes a pending focus, including while Termux is unavailable.
            if (selected != "now") handledNotice = notification?.id
            tab = selected
        }
        when (tab) {
            "auto" -> when {
                history == null -> Text(NO_HISTORY, Modifier.testTag("board-decisions-no-history"), style = MaterialTheme.typography.bodyMedium, color = dim)
                auto.isEmpty() -> Text(mcc.app.programs.Language.text("No automatic replies yet."), style = MaterialTheme.typography.bodyMedium, color = dim)
                else -> auto.forEach { record -> key(record.qid) { DecisionRecordCard(record, zone) } }
            }
            "mine" -> if (mine == null) {
                Text(NO_HISTORY, Modifier.testTag("board-decisions-no-history"), style = MaterialTheme.typography.bodyMedium, color = dim)
                if (sentHere.isEmpty()) Text(mcc.app.programs.Language.text("No replies from this phone yet."), style = MaterialTheme.typography.bodyMedium, color = dim)
                sentHere.forEach { r ->
                    key(r.eventId) {
                        BoardPanel(Modifier.testTag("decision-sent"), inner = true) {
                            Text(mcc.app.programs.Language.text("Reply to a chat question"), style = MaterialTheme.typography.labelLarge)
                            Text(listOfNotNull(boardRequestState(r.state, r.action), r.times.created?.let { clockWords(it, zone, false) },
                                r.detail).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = dim)
                        }
                    }
                }
            } else if (mine.isEmpty()) Text(mcc.app.programs.Language.text("You have not answered any questions yet."), style = MaterialTheme.typography.bodyMedium, color = dim)
            else mine.forEach { record -> key(record.qid) { DecisionRecordCard(record, zone) } }
            else -> {
                val summary = when {
                    state.decisions == null && state.loading -> null
                    state.decisions == null -> "Waiting for the question list."
                    state.decisionsReadFailed -> "Showing the latest list received."
                    groups.waiting.isEmpty() -> "No questions to answer right now."
                    else -> null
                }
                if (summary != null) Text(summary, style = MaterialTheme.typography.bodyMedium, color = dim)
                if (items.isNotEmpty()) key(notification?.id) {
                    DecisionOverview(groups, nowMs, now, answer, cancel, openRule,
                        tasks = state.snapshot?.items.orEmpty(), openTask = openTask,
                        focusQid = focusQid, focusHandled = { handledNotice = notification?.id })
                }
            }
        }
        BoardListRow(Icons.Filled.AutoMode, "Auto-reply", autoAnswerWords(state.decisions?.auto) ?: "Rules the computer uses to reply for you",
            null, Modifier.testTag("board-decisions-autoanswer"), subLines = 2) { openAutoAnswer() }
    }
}

/** a closed question of the history: who asked and when it was closed, the question, who answered and what, and for
 *  an auto-answer the rule it was given under */
@Composable
private fun DecisionRecordCard(record: DecisionRecord, zone: ZoneId) {
    BoardPanel(Modifier.testTag("decision-record-" + record.qid), inner = true) {
        BoardMeta(Icons.Filled.History, listOfNotNull(whoWords(record.client, record.chat), whenWords(record.closedAt, zone)).joinToString(" · "))
        Text(record.summary ?: "Question hidden by filter", style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
        val who = when (record.by) {
            DecisionRecord.AUTO -> "Replied automatically"
            DecisionRecord.PHONE -> "You replied on your phone"
            DecisionRecord.CHAT -> "You replied in the chat"
            else -> "Timed out"
        }
        Text(who + (record.choice?.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = ": ") ?: ""), style = MaterialTheme.typography.bodySmall)
        record.rule?.let {
            Text("Rule · $it", Modifier.testTag("decision-record-rule-" + record.qid), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
