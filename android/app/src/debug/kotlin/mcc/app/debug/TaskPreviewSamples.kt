package mcc.app.debug

import mcc.core.exec.AgentQuestion
import mcc.core.exec.AgentReply
import mcc.core.exec.ExecTask
import mcc.core.exec.Execution
import mcc.core.exec.Handoff
import mcc.core.mcc.CouraReceipt
import mcc.core.mcc.CouraStatus
import mcc.core.mcc.UNMEASURED_FACTS
import mcc.app.debug.taskcard.AcceptanceRecord
import mcc.app.debug.taskcard.AskKind
import mcc.app.debug.taskcard.PreviewTaskCard
import mcc.app.debug.taskcard.PreviewTaskCardRules

/** Debug fixtures contain synthetic tasks, agents and witnesses only. */
object TaskPreviewSamples {
    private fun ex(status: String?, question: String?, hs: List<Handoff>, rs: List<AgentReply>, qs: List<AgentQuestion>,
                   upd: String) =
        Execution("t", "agent", null, null, null, null, null, null, status, null, question, null, emptyList(), hs, rs, qs, null, emptyList(), upd)
    private fun h(id: String, agent: String, at: String) = Handoff(id, "syn", agent, "outbox/syn/$id.md", at, at)
    private fun r(hid: String, agent: String, kind: String, at: String, ref: String?) = AgentReply(hid, kind, agent, null, at, "syn", ref)
    private fun receipt(attempt: String) = CouraReceipt(CouraStatus.OUTCOME_UNKNOWN, null, null, UNMEASURED_FACTS, "mcc/task/t-syn-0001/rev/0123456789ab",
        "0123456789ab", null, true, null, attempt, null, null, null, "2026-11-05T13:05:00Z", "unknown outcome · check the state and retry only if you choose to")

    /** Case q has four attempts, a pending reply and a result from attempt two. */
    val question: PreviewTaskCard get() = PreviewTaskCardRules.from(ExecTask("cap-syn-0001", "t-syn-0001", "Summarize the sample build checks", "q2", null, "waiting_user",
        ex("waiting_user", null,
            listOf(h("h-syn-01", "a1", "2026-11-05T09:00:00Z"), h("h-syn-02", "a2", "2026-11-05T10:30:00Z"),
                h("h-syn-03", "a2", "2026-11-05T13:00:00Z"), h("h-syn-04", "a3", "2026-11-05T15:00:00Z")),
            listOf(r("h-syn-01", "a1", "failed", "2026-11-05T09:40:00Z", null),
                r("h-syn-02", "a2", "done", "2026-11-05T11:10:00Z", "bus:syn/outbox/t-syn-0001/h-syn-02/RESULT.md")),
            listOf(AgentQuestion("q-syn-1", "h-syn-04", "a3", "user", "Keep the one-page summary or the full report with the attempts table?",
                "2026-11-05T15:20:00Z", null, "open")),
            "2026-11-05T15:20:00Z")), receipt("h-syn-03"),
        // Approval of h-syn-02 does not cover the current attempt.
        AcceptanceRecord("h-syn-02", "witness:w1", "witness:w1", "witness", "2026-11-05T11:30:00Z"))

    /** Case b blocks the current attempt. */
    val blocker: PreviewTaskCard get() = PreviewTaskCardRules.from(ExecTask("cap-syn-0002", "t-syn-0002", "Run the sample task card checks", "q1", null, "blocked",
        ex("blocked", "Both test environments are in use",
            listOf(h("h-syn-11", "a1", "2026-11-05T12:00:00Z")), emptyList(), emptyList(), "2026-11-05T12:15:00Z"))).let { c ->
        c.copy(ask = c.ask?.copy(kind = AskKind.BLOCKER, holder = "agent:a1", need = "decide whether to wait or reschedule",
            options = listOf("Wait for an environment", "Reschedule for tomorrow")))
    }

    /** Case a separates the assignee’s claim from independent approval. */
    val accepted: PreviewTaskCard get() = PreviewTaskCardRules.from(ExecTask("cap-syn-0003", "t-syn-0003", "List sample task card fields", "q2", null, "done_claimed",
        ex("done_pending_confirm", null, listOf(h("h-syn-21", "a1", "2026-11-05T08:00:00Z")),
            listOf(r("h-syn-21", "a1", "done", "2026-11-05T08:30:00Z", "bus:syn/outbox/t-syn-0003/h-syn-21/RESULT.md")), emptyList(),
            "2026-11-05T09:00:00Z")), null,
        AcceptanceRecord("h-syn-21", "witness:w1", "witness:w1", "witness", "2026-11-05T09:00:00Z"))

    fun byKey(k: String?): PreviewTaskCard = when (k) { "b" -> blocker; "a" -> accepted; else -> question }
}
