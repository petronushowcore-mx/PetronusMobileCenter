package mcc.app.ui.screens

import androidx.compose.ui.graphics.Color
import mcc.app.data.OurAgendaRequest
import mcc.core.agenda.DeadlineRule
import mcc.core.agenda.OurAgendaItem
import mcc.core.agenda.OurAgendaSnapshot
import mcc.core.board.BoardLook
import mcc.core.board.BoardView

// Shared labels and cards for the board, requests, automation and batch actions.

internal val inTransitBoardStates = setOf("local", "queued", "delivered")
internal val pendingBoardStates = inTransitBoardStates + "accepted"

internal fun boardRequestState(state: String, action: String): String = when (state) {
    "local" -> "Saved on phone"
    "queued" -> "Queued to send"
    "delivered" -> "Delivered"
    "accepted" -> if (action == "dispatch") "Coordinator accepted the dispatch request" else "Accepted by Agenda"
    "applied" -> when (action) {
        "decision" -> "Reply accepted for delivery to chat"
        "hands" -> "Reply accepted. The chat will be notified."
        "message" -> "Sent to assignee"
        else -> "Applied by Agenda"
    }
    "conflict" -> when (action) {
        "decision" -> "Not sent. The question is closed."
        "hands" -> "Not sent. Request already closed"
        else -> "Not applied. Task changed since snapshot"
    }
    "rejected" -> "Rejected by Agenda"
    else -> state
}

internal val lateVerdicts = DeadlineRule.LATE
internal val retryable = setOf("move", "classify", "deadline", "close")

internal fun secondsLeft(r: OurAgendaRequest, nowMs: Long) = ((r.holdUntil ?: 0L) - nowMs + 999) / 1000

private fun quadrantWords(q: String) = if (q == "none") "Unsorted" else q + (boardQuadrants[q]?.let { " · $it" } ?: "")

/** a decision in the user's words, for the hold line, the card and the notices */
internal fun requestWords(r: OurAgendaRequest, snap: OurAgendaSnapshot? = null): String {
    val title = snap?.items?.firstOrNull { it.anchor == r.anchor }?.boardTitle()?.let { t ->
        " “" + t.take(40) + (if (t.length > 40) "…" else "") + "”" }.orEmpty()
    return when (r.action) {
        "move" -> "Move$title → " + quadrantWords(r.to)
        // the pair is called “Manual / Automatic”
        "classify" -> "Clarify$title → " + (if (r.to == "auto") "automatic" else "manual")
        "deadline" -> if (r.to == "none") "Clear due date$title" else "Due date$title → " + (runCatching {
            val zone = java.time.ZoneId.systemDefault()
            deadlineWords(java.time.OffsetDateTime.parse(r.to).atZoneSameInstant(zone), java.time.ZonedDateTime.now(zone))
        }.getOrNull() ?: r.to)
        "close" -> "Close$title"
        "create" -> "New task “" + r.to.take(40) + "”"
        "dispatch" -> "Dispatch automated tasks"
        "decision" -> "Reply to a chat question"
        // the answer to a request of a chat for the user's own hands
        "hands" -> "Run manually · " + (if (r.to == "declined") "decline" else "done")
        "pause" -> if (r.to == "none") "Resume$title" else "Pause$title until " + (whenWords(r.to, java.time.ZoneId.systemDefault()) ?: r.to)
        "delete" -> "Delete$title"
        "edit" -> "Edit$title" + (r.edit?.fields?.keys?.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = ": ") { fieldWord(it) } ?: "")
        "seal" -> when (r.to) {
            "resume" -> "Continue with new version$title"
            "revert" -> "Restore criteria$title"
            "stop" -> "Stop assignee$title"
            else -> "Seal$title"
        }
        "settings" -> "Automation settings"
        "rules" -> "Auto-reply rules"
        // the plan of a task, its steps and the thread with the executor
        "message" -> (mcc.core.board.PlanText.intent(r.intent) ?: "Message to assignee") + title
        "plan-propose" -> "Break into steps$title"
        "plan-accept" -> (if (r.to == "accept") "Accept plan" else "Reject plan") + title
        "plan-order" -> "Step order$title"
        "step-create" -> "New step “" + r.to.take(40) + (if (r.to.length > 40) "…" else "") + "”"
        "step-edit" -> "Edit step$title"
        "step-cancel" -> "Withdraw step$title"
        "step-verdict" -> (if (r.to == "accept") "Accept step" else "Return step for revision") + title
        else -> r.action
    }
}

internal fun failWords(action: String) = when (action) {
    "move" -> "Not moved"; "classify" -> "Not clarified"; "deadline" -> "Due date not set"; "close" -> "Not closed"
    "create" -> "Task not created"; "decision" -> "Reply not sent"; "pause" -> "Pause not set"; "delete" -> "Not deleted"
    "hands" -> "Request reply not sent"
    "edit" -> "Edit not applied"; "seal" -> "Seal decision not accepted"; "settings" -> "Settings not saved"
    "rules" -> "Rules not saved"
    "message" -> "Message not sent"; "plan-propose" -> "Plan not requested"; "plan-accept" -> "Plan decision not accepted"
    "plan-order" -> "Order unchanged"; "step-create" -> "Step not created"; "step-edit" -> "Step unchanged"
    "step-cancel" -> "Step not withdrawn"; "step-verdict" -> "Approval not recorded"
    else -> "Not completed"
}

internal fun noticeWords(r: OurAgendaRequest, snap: OurAgendaSnapshot?): String = when (r.state) {
    // for an answer the conflict is a closed question (answered in the chat, time ran out), not a changed task
    "conflict" -> if (r.action == "decision") failWords(r.action) + " · question already closed" + (r.detail?.let { " ($it)" } ?: "")
        else if (r.action == "hands") failWords(r.action) + " · request already closed" + (r.detail?.let { " ($it)" } ?: "")
        else failWords(r.action) + " · task changed since board snapshot. " + requestWords(r, snap)
    "rejected" -> failWords(r.action) + " · rejected by Agenda" + (r.detail?.let { " ($it)" } ?: "") + ". " + requestWords(r, snap)
    else -> {   // Compare the computer’s due date verdict with the phone’s local rule.
        val item = snap?.items?.firstOrNull { it.anchor == r.anchor }
        val line = item?.deadlineLine() ?: requestWords(r, snap)
        if (item?.feasibilityVerdict in lateVerdicts) "Due date set. The assignee cannot meet it · $line" else "Due date set · $line"
    }
}

/** Summarize any conflicting verdicts within the notice line limit. */
internal fun divergenceWords(r: OurAgendaRequest, snap: OurAgendaSnapshot?): String? {
    if (r.state != "applied" || r.action != "deadline") return null
    val item = snap?.items?.firstOrNull { it.anchor == r.anchor } ?: return null
    return DeadlineRule.disagreement(r.precheckFits, r.precheck, item.feasibilityVerdict, item.feasibility)
}

/** Report applied deadlines when late or when the two checks disagree. */
internal fun deadlineNoticed(r: OurAgendaRequest, snap: OurAgendaSnapshot?): Boolean {
    if (r.state != "applied" || r.action != "deadline") return false
    val item = snap?.items?.firstOrNull { it.anchor == r.anchor } ?: return false
    return item.feasibilityVerdict in lateVerdicts || divergenceWords(r, snap) != null
}

/** Keep actionable discrepancies visible until resolved. */
internal fun boardNotices(requests: List<OurAgendaRequest>, snap: OurAgendaSnapshot?): List<OurAgendaRequest> =
    requests.filter { !it.dismissed && (it.state == "conflict" || it.state == "rejected" || deadlineNoticed(it, snap)) }

/** how many requests are still on their way: held or queued on the phone, delivered, or accepted and not yet
 *  applied. A dispatch the master accepted has arrived: nothing more comes for it. */
internal fun boardInTransit(requests: List<OurAgendaRequest>): Int =
    requests.count { it.state in inTransitBoardStates || (it.state == "accepted" && it.action != "dispatch") }

/** the name of a request in the list of the screen “Agenda requests” */
internal fun requestName(r: OurAgendaRequest, snap: OurAgendaSnapshot?): String = when (r.action) {
    "dispatch" -> "Dispatch automated tasks"
    "create" -> "New task · " + r.to
    "decision" -> "Reply to a chat question"
    "hands" -> "Reply to Run manually request"
    "settings" -> "Automation settings"
    "rules" -> "Auto-reply rules"
    else -> snap?.items?.firstOrNull { it.anchor == r.anchor }?.boardTitle() ?: r.anchor
}

/** whether the item can be moved from the board now: it has one stable name, needs no clarifying and no request of
 *  the user is still waiting for it */
internal fun boardMovable(row: OurAgendaItem, requests: Map<String, OurAgendaRequest>): Boolean =
    !row.withheld && row.movable && !row.clarify && row.anchor?.let(requests::get)?.state !in pendingBoardStates

/** the cards of the board. Each visible item with its group ([BoardView.group]), the user's personal colour,
 *  the line of its request and what can be done with it now. */
internal fun boardCards(rows: List<OurAgendaItem>, requests: Map<String, OurAgendaRequest>, nowMs: Long, look: BoardLook,
                        change: (OurAgendaItem) -> BoardRowNotice?, colour: (String) -> Color?): List<AgendaCard> = rows.map { row ->
    val r = row.anchor?.let(requests::get)
    val pending = r?.state in pendingBoardStates
    val mark = when {
        r != null && r.state == "local" && (r.holdUntil ?: 0L) > nowMs -> requestWords(r) + " · sending in " + secondsLeft(r, nowMs) + " s"
        pending && r != null -> requestWords(r) + " · awaiting Agenda"
        r?.state == "conflict" -> failWords(r.action) + " · task changed since snapshot"
        r?.state == "rejected" -> failWords(r.action) + " · rejected by Agenda"
        r?.state == "applied" -> "Applied by Agenda"
        else -> null
    }
    AgendaCard(row, BoardView.group(row, look), row.anchor?.let(colour), mark, boardMovable(row, requests),
        row.clarify && row.movable && !row.withheld && !pending, change(row))
}
