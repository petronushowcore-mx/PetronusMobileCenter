package mcc.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.navigation.NavHostController
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import mcc.app.LocalApp
import mcc.app.data.OurAgendaRequest
import mcc.app.data.OurAgendaState
import mcc.app.ui.theme.Tokens
import mcc.core.agenda.DeadlineRule
import mcc.core.agenda.AgendaCloseTarget
import mcc.core.agenda.OurAgendaItem
import mcc.core.agenda.OurAgendaRequests
import mcc.core.agenda.OurAgendaSnapshot
import mcc.core.ui.BoardRoutes

/** Agenda requests group discrepancies and in-transit requests, including items still on the phone. */
@Composable
internal fun BoardRequestsScreen(nav: NavHostController) {
    val app = LocalApp.current
    val board = app.board
    val state by board.state.collectAsState()
    val rev by app.settings.rev.collectAsState()
    val fresh = remember(rev) { app.settings.requestFreshMinutes }
    BoardAutoRefresh()
    BoardRequestsContent(state, { board.refresh() }, { i, t -> board.move(i, t) }, { i, k -> board.classify(i, k) },
        setDeadline = { i, at, rule -> board.setDeadline(i, at, rule) }, closeItem = { board.close(it) }, dismiss = { board.dismiss(it) },
        cancel = { board.cancel(it) }, freshMinutes = fresh,
        openTask = { anchor -> runCatching { BoardRoutes.task(anchor) }.getOrNull()?.let { openRoute(nav, it) } },
        openEdit = { anchor -> runCatching { BoardRoutes.edit(anchor) }.getOrNull()?.let { openRoute(nav, it) } },
        openHelp = { app.v080.openHelp(it) })
}

/** the requests that are about one task of the board: their card says under the task's name what was asked of it */
private val aboutATask = setOf("move", "classify", "deadline", "close", "pause", "delete", "edit", "seal")

/** the state of a request on its card: the words of the mark, its tone ("error", "warn", "plain") and the reason */
internal data class RequestVerdict(val pill: String, val tone: String, val detail: String?)

/** what the card of a request says of its state. [late]: it has been on its way longer than the user's threshold. */
internal fun requestVerdict(r: OurAgendaRequest, snap: OurAgendaSnapshot?, late: Boolean, nowMs: Long,
                            zone: ZoneId = ZoneId.systemDefault()): RequestVerdict = when {
    r.state == "conflict" && r.action == "decision" -> RequestVerdict("Not sent. The question is closed.", "error", r.detail)
    r.state == "conflict" -> RequestVerdict(failWords(r.action) + " · task changed since snapshot", "error",
        r.detail ?: "The task changed while the request was in transit. Refresh the board and retry if needed.")
    r.state == "rejected" -> RequestVerdict(failWords(r.action) + " · rejected by Agenda", "error", r.detail)
    // an applied deadline stands among the notices when the computer finds it late or disagrees with the phone's rule;
    // a deadline that has passed while the task is still on the board says so, and how long ago
    r.state == "applied" -> {
        val due = snap?.items?.firstOrNull { it.anchor == r.anchor }?.deadlineAt
        val now = Instant.ofEpochMilli(nowMs)
        val passed = due?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }?.isBefore(now) == true
        RequestVerdict(if (passed) listOfNotNull("Past due", daysAgoWords(due, now, zone)).joinToString(" ") else "Due date set",
            "warn", noticeWords(r, snap))
    }
    late -> RequestVerdict("Taking longer than expected. Agenda will check the task before applying changes.", "warn", r.detail)
    r.state == "local" && (r.holdUntil ?: 0L) > nowMs ->
        RequestVerdict(boardRequestState(r.state, r.action) + " · sending in " + secondsLeft(r, nowMs) + " s", "plain", r.detail)
    else -> RequestVerdict(boardRequestState(r.state, r.action), "plain", r.detail)
}

/** Actions available on a discrepancy card. */
internal enum class NoticeAct(val label: String) {
    RETRY("Retry"), CHANGE("Edit and send"), NEW_DEADLINE("New due date"), DROP_DEADLINE("Remove due date"),
    CLOSE("Close item"), OPEN("Open task"), REMOVE("Remove")
}

/** the requests whose decision the user can make otherwise right from the notice: another quadrant, the other kind,
 *  another deadline, another correction */
internal val changeable = setOf("move", "classify", "deadline", "edit")

/** Derive recovery actions for each notice and always allow dismissal. */
internal fun noticeActs(r: OurAgendaRequest, row: OurAgendaItem?, canClose: Boolean,
                       canSignClose: Boolean = false): List<NoticeAct> = buildList {
    val free = row?.movable == true
    val legacyClose = canClose && row?.canLegacyClose == true
    if (r.state == "applied") {   // a deadline the computer applied and warns about
        if (free) {
            add(NoticeAct.NEW_DEADLINE); add(NoticeAct.DROP_DEADLINE)
            if (legacyClose || canSignClose) add(NoticeAct.CLOSE)
        }
    } else if (free) {
        if (r.action in retryable && (r.action != "close" || (legacyClose && !r.signedClose))) add(NoticeAct.RETRY)
        if (r.action == "close" && r.signedClose && canSignClose) add(NoticeAct.CLOSE)
        if (r.action in changeable) add(NoticeAct.CHANGE)
    }
    if (row != null && !row.withheld && row.anchor != null && !row.anchorAmbiguous) add(NoticeAct.OPEN)
    add(NoticeAct.REMOVE)
}

/** Date of the reply or, if unanswered, the original request. */
internal fun noticeAge(r: OurAgendaRequest, now: Instant, zone: ZoneId): String? =
    daysAgoWords((r.times.answered ?: r.times.created)?.toString(), now, zone)

@Composable
internal fun BoardRequestsContent(state: OurAgendaState, refresh: () -> Unit, move: (OurAgendaItem, String) -> Unit,
                                  classify: (OurAgendaItem, String) -> Unit,
                                  setDeadline: (OurAgendaItem, String?, DeadlineRule.Verdict?) -> Unit = { _, _, _ -> },
                                  closeItem: (OurAgendaItem) -> Unit = {}, dismiss: (String) -> Unit = {},
                                  clock: () -> java.time.ZonedDateTime = { java.time.ZonedDateTime.now() },
                                  cancel: (String) -> Unit = {}, freshMinutes: Int = 2, zone: ZoneId = ZoneId.systemDefault(),
                                  openTask: (String) -> Unit = {}, openEdit: (String) -> Unit = {}, openHelp: (String) -> Unit = {}) {
    val snap = state.snapshot
    // a retry waits for the fresh board
    var retry by remember { mutableStateOf<OurAgendaRequest?>(null) }
    var retryAfter by remember { mutableStateOf<Instant?>(null) }
    // “Retry” sends the same decision again once the fresh board has come
    LaunchedEffect(retry, state.loadedAt, state.loading) {
        val r = retry ?: return@LaunchedEffect
        if (state.loading || state.loadedAt == retryAfter) return@LaunchedEffect
        retry = null
        val row = snap?.items?.firstOrNull { it.anchor == r.anchor }?.takeIf { it.movable }
        if (r.action == "close" && (r.signedClose ||
                state.closeTarget(r.anchor) !is AgendaCloseTarget.Legacy)) return@LaunchedEffect
        dismiss(r.eventId)
        if (row == null) return@LaunchedEffect
        when (r.action) {
            "move" -> move(row, r.to)
            "classify" -> classify(row, r.to)
            "deadline" -> {   // Recheck the rule on the latest row after the previous user response.
                val at = r.to.takeUnless { it == "none" }
                val rule = at?.let { a -> runCatching { java.time.OffsetDateTime.parse(a).toZonedDateTime() }.getOrNull() }
                    ?.let { z -> runCatching { DeadlineRule.minEstimateMin() }.getOrNull()?.let { DeadlineRule.check(z, clock(), row.effortMin, it) } }
                setDeadline(row, at, rule)
            }
            "close" -> closeItem(row)
        }
    }
    // the notice whose other decision is being chosen (its event), and the notice a new deadline is picked for
    var changing by rememberSaveable { mutableStateOf<String?>(null) }
    var due by remember { mutableStateOf<OurAgendaRequest?>(null) }
    val act: (OurAgendaRequest, OurAgendaItem?, NoticeAct) -> Unit = { r, row, what ->
        when (what) {
            NoticeAct.RETRY -> { retry = r; retryAfter = state.loadedAt; refresh() }
            NoticeAct.CHANGE -> when (r.action) {
                "deadline" -> due = r
                "edit" -> row?.anchor?.let(openEdit)
                else -> changing = if (changing == r.eventId) null else r.eventId
            }
            NoticeAct.NEW_DEADLINE -> due = r
            // the new decision takes the place of the one the notice is about: the notice goes, the history keeps it
            NoticeAct.DROP_DEADLINE -> if (row != null) { setDeadline(row, null, null); dismiss(r.eventId) }
            NoticeAct.CLOSE -> when (val target = row?.anchor?.let(state::closeTarget)) {
                is AgendaCloseTarget.Signed -> openTask(target.anchor)
                is AgendaCloseTarget.Legacy -> if (!r.signedClose && row != null) {
                    closeItem(row)
                    dismiss(r.eventId)
                }
                null -> Unit
            }
            NoticeAct.OPEN -> row?.anchor?.let(openTask)
            NoticeAct.REMOVE -> dismiss(r.eventId)
        }
    }
    var tab by rememberSaveable { mutableStateOf("notices") }
    val nowMs = boardNowMs(state.requests)
    // the minute's tick renews the lines “in transit N”; the moment itself is the caller's clock
    val now = boardNow().let { clock().toInstant() }
    // Include rejected changes and due dates the board considers infeasible.
    val notices = boardNotices(state.requests, snap).asReversed()
    val transit = state.requests.filter { it.state in inTransitBoardStates || (it.state == "accepted" && it.action != "dispatch") }.asReversed()
    Column(Modifier.fillMaxSize().testTag("board-requests-screen").verticalScroll(rememberScrollState())
        .padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        BoardSegments(listOf("notices" to "Discrepancies · ${notices.size}", "transit" to "In transit · ${transit.size}"), tab,
            "board-requests-tab") { tab = it }
        Text(forecastWords(state.forecast), Modifier.testTag("board-requests-forecast"), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val notice = tab == "notices"
        val shown = if (notice) notices else transit
        if (shown.isEmpty()) Text(when {
            state.requests.isEmpty() -> "No Agenda requests yet."
            notice -> "No discrepancies."
            else -> "Nothing in transit."
        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        shown.forEach { r ->
            key(r.eventId) {
                val timing = requestTiming(r, now, freshMinutes, zone)
                // a notice is judged at the caller's moment (whether its deadline has passed); a request on its way keeps
                // the tick of the phone's own hold
                val verdict = requestVerdict(r, snap, !notice && timing?.late == true, if (notice) now.toEpochMilli() else nowMs, zone)
                val row = snap?.items?.firstOrNull { it.anchor == r.anchor }
                BoardPanel(Modifier.testTag(if (notice) "board-notice" else "board-request")) {
                    Text(requestName(r, snap), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    // what was asked of the task; a request that is not about a task of the board is named by its title alone
                    if (r.action in aboutATask) Text(requestWords(r), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (timing != null) BoardMeta(Icons.Filled.Timer, timing.text, Modifier.testTag("board-request-timing"),
                        tone = if (timing.late) Tokens.Amber else null, lines = 3)
                    // a notice says how long ago it came: the line of the moments above carries the hours, not the day
                    val age = if (notice && r.state != "applied") noticeAge(r, now, zone) else null
                    BoardPill(listOfNotNull(verdict.pill, age).joinToString(" · "), when (verdict.tone) {
                        "error" -> MaterialTheme.colorScheme.error
                        "warn" -> Tokens.Amber
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }, Modifier.testTag("board-request-state"))
                    verdict.detail?.let {
                        if (notice) BoardPanel(Modifier.testTag("board-notice-why"), inner = true) {
                            Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 6, overflow = TextOverflow.Ellipsis)
                        } else Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                    divergenceWords(r, snap)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    val closeTarget = row?.anchor?.let(state::closeTarget)
                    if (notice) NoticeActions(r, row, noticeActs(r, row, closeTarget is AgendaCloseTarget.Legacy,
                        closeTarget is AgendaCloseTarget.Signed), changing == r.eventId,
                        onAct = { what -> act(r, row, what) },
                        decide = { send -> if (row != null) { send(row); dismiss(r.eventId) }; changing = null }, move = move, classify = classify)
                    // only a request that has not left the phone is taken back
                    else if (r.withdrawable) Row {
                        TextButton(onClick = { cancel(r.eventId) }, modifier = Modifier.testTag("board-request-withdraw")) { Text(mcc.app.programs.Language.text("Withdraw")) }
                    }
                }
            }
        }
    }
    val dueRow = due?.let { r -> snap?.items?.firstOrNull { it.anchor == r.anchor }?.takeIf { it.movable } }
    val dueOf = due
    if (dueRow != null && dueOf != null) BoardDeadlineDialog(dueRow, { item, at, rule -> setDeadline(item, at, rule); dismiss(dueOf.eventId) },
        onDone = { due = null }, openHelp = openHelp, clock = clock)
}

/** the buttons of a notice, and under them the other decision when the user is choosing one. The first button is the
 *  one the notice is mostly answered with; “Remove” is the quiet one. [decide]: sends the chosen decision for the task
 *  and takes the notice away. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NoticeActions(r: OurAgendaRequest, row: OurAgendaItem?, acts: List<NoticeAct>, changing: Boolean,
                          onAct: (NoticeAct) -> Unit, decide: ((OurAgendaItem) -> Unit) -> Unit,
                          move: (OurAgendaItem, String) -> Unit, classify: (OurAgendaItem, String) -> Unit) {
    FlowRow(Modifier.testTag("board-notice-acts-" + r.eventId), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        acts.forEachIndexed { index, what ->
            val tag = Modifier.testTag("board-notice-" + what.name.lowercase().replace('_', '-') + "-" + r.eventId)
            when {
                what == NoticeAct.REMOVE -> TextButton(onClick = { onAct(what) }, modifier = tag) { Text(what.label) }
                index == 0 && what != NoticeAct.OPEN -> Button(onClick = { onAct(what) }, modifier = tag) { Text(what.label) }
                else -> OutlinedButton(onClick = { onAct(what) }, modifier = tag) { Text(what.label) }
            }
        }
    }
    if (changing && row != null) BoardPanel(Modifier.testTag("board-notice-choice-" + r.eventId), inner = true) {
        if (r.action == "classify") {
            Text(mcc.app.programs.Language.text("Task owner"), style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { decide { classify(it, "user") } }, modifier = Modifier.testTag("board-notice-kind-user-" + r.eventId)) { Text(mcc.app.programs.Language.text("Manual")) }
                OutlinedButton(onClick = { decide { classify(it, "auto") } }, modifier = Modifier.testTag("board-notice-kind-auto-" + r.eventId)) { Text(mcc.app.programs.Language.text("Automatic")) }
            }
        } else {
            Text(mcc.app.programs.Language.text("Move to"), style = MaterialTheme.typography.labelLarge)
            QuadrantButtons(row.quadrant) { to -> decide { move(it, to) } }
        }
    }
}
