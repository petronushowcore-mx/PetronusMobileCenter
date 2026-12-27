package mcc.app.debug.agenda

import mcc.app.debug.taskcard.AcceptanceRecord
import mcc.app.debug.taskcard.AskKind
import mcc.app.debug.taskcard.PreviewTaskCard
import mcc.app.debug.taskcard.PreviewTaskCardRules
import mcc.app.debug.taskcard.WaitingOn
import mcc.core.exec.AgentQuestion
import mcc.core.exec.AgentReply
import mcc.core.exec.ExecTask
import mcc.core.exec.Execution
import mcc.core.exec.Handoff
import mcc.core.mcc.TaskStatus

/**
 * Demo data only. The sample writer ID does not authorize actions.
 */
object AgendaSamples {
    const val WRITER_SID = "00000000-0000-4000-8000-000000000001"

    private fun ex(status: String?, question: String?, hs: List<Handoff>, rs: List<AgentReply>, qs: List<AgentQuestion>, upd: String) =
        Execution("t", "agent", null, null, null, null, null, null, status, null, question, null, emptyList(), hs, rs, qs, null, emptyList(), upd)
    private fun h(id: String, agent: String, at: String) = Handoff(id, "syn", agent, "outbox/syn/$id.md", at, at)
    private fun r(hid: String, agent: String, kind: String, at: String, ref: String?) = AgentReply(hid, kind, agent, null, at, "syn", ref)

    private fun prop(t: String, title: String, st: ProposalStage, conflict: Boolean = false) = ProposalView(
        taskId = t, revisionId = "rev-syn-r1", digest16 = "0123456789abcdef", title = title, stage = st,
        writerSid = if (st.ordinal >= ProposalStage.INSERTED_EMITTED.ordinal) WRITER_SID else null,
        canonicalRef = if (st.ordinal >= ProposalStage.INSERTED_EMITTED.ordinal) "sample-agenda#mcc-$t-rev-syn-r1" else null,
        carrierRef = if (st.ordinal >= ProposalStage.APPROVED_WAITING_FOR_WRITER.ordinal) "synthetic-fixture-not-user#$t|rev-syn-r1|0123456789abcdef…" else null,
        conflict = conflict)

    val pInbox = prop("t-syn-0104", "Prepare sample questions for the test environment", ProposalStage.PUBLISHED_INBOX)
    val pWaitWriter = prop("t-syn-0103", "Summarize the sample attempt log", ProposalStage.APPROVED_WAITING_FOR_WRITER)
    val pInserted = prop("t-syn-0105", "Check the sample proposal inbox", ProposalStage.INSERTED_EMITTED)
    val pApplied = prop("t-syn-0101", "Summarize the sample proposal inbox", ProposalStage.APPLIED)

    /** Synthetic task. The first attempt reports completion, the second asks the user. */
    val cardQ: PreviewTaskCard get() = PreviewTaskCardRules.from(ExecTask("cap-syn-0101", "t-syn-0101", pApplied.title, "q2", null, "waiting_user",
        ex("waiting_user", null,
            listOf(h("h-syn-101", "a1", "2026-11-06T05:00:00Z"), h("h-syn-102", "a2", "2026-11-06T05:40:00Z")),
            listOf(r("h-syn-101", "a1", "done", "2026-11-06T05:30:00Z", "bus:syn/outbox/t-syn-0101/h-syn-101/RESULT.md")),
            listOf(AgentQuestion("q-syn-101", "h-syn-102", "a2", "user", "Keep the brief report or the full one with an attempts table?",
                "2026-11-06T05:50:00Z", null, "open")),
            "2026-11-06T05:50:00Z")), null, null)

    /** Blocker for the current attempt. Include the responsible party and unmet requirement. */
    val cardB: PreviewTaskCard get() = PreviewTaskCardRules.from(ExecTask("cap-syn-0102", "t-syn-0102", "Run the sample inbox check", "q1", null, "blocked",
        ex("blocked", "Both test environments are in use",
            listOf(h("h-syn-111", "a1", "2026-11-06T06:00:00Z")), emptyList(), emptyList(), "2026-11-06T06:10:00Z"))).let { c ->
        c.copy(ask = c.ask?.copy(kind = AskKind.BLOCKER, holder = "agent:a1", need = "decide whether to wait or reschedule",
            options = listOf("Wait for an environment", "Reschedule")))
    }
    val pB = prop("t-syn-0102", "Run the sample inbox check", ProposalStage.APPLIED)

    /** Proposals precede tasks in TaskStatus.ORDER. */
    val rows: List<AgendaRow> get() {
        val props = listOf(
            AgendaRow(pInbox.taskId, pInbox.title, null, ProposalStage.PUBLISHED_INBOX, WaitingOn.USER, null),
            AgendaRow(pWaitWriter.taskId, pWaitWriter.title, null, ProposalStage.APPROVED_WAITING_FOR_WRITER, WaitingOn.agent(WRITER_SID), null),
            AgendaRow(pInserted.taskId, pInserted.title, null, ProposalStage.INSERTED_EMITTED, WaitingOn.agent(WRITER_SID), null))
        val tasks = listOf(
            AgendaRow("t-syn-0106", "Sample task card summary", TaskStatus.DONE_CLAIMED, null, WaitingOn.WITNESS, null),
            AgendaRow(pApplied.taskId, pApplied.title, TaskStatus.WAITING_USER, null, WaitingOn.USER, AskKind.QUESTION, 0, 3),
            AgendaRow(pB.taskId, pB.title, TaskStatus.BLOCKED, null, WaitingOn.USER, AskKind.BLOCKER),
            AgendaRow("t-syn-0107", "Sample screenshot run", TaskStatus.WORKING, null, WaitingOn.agent("a3"), null),
            AgendaRow("t-syn-0108", "Sample task after acceptance", TaskStatus.PLANNED, null, WaitingOn.NONE, null),
        ).sortedBy { TaskStatus.ORDER.indexOf(it.status) }
        return props + tasks
    }

    val parent: AgendaRow get() = rows.first { it.taskId == "t-syn-0101" }
    val subtasks = listOf(
        SubtaskRow("t-syn-0101/s1", "Collect attempts from the log", TaskStatus.DONE_CLAIMED, WaitingOn.WITNESS),
        SubtaskRow("t-syn-0101/s2", "Choose a report format", TaskStatus.WAITING_USER, WaitingOn.USER, AskKind.QUESTION),
        SubtaskRow("t-syn-0101/s3", "Save the result and share a link", TaskStatus.PLANNED, WaitingOn.agent("a2")),
    )
    val fork = ForkView("t-syn-0101/s2", "One page or the full report with an attempts table?", listOf("Brief", "Full"), "user", null)
}

/** Seed screenshot colors in CardColorStore. Keep t-syn-0105 uncolored. */
object AgendaSamplesColors {
    val demo = mapOf(
        "t-syn-0104" to mcc.app.debug.cardcolor.CardColor.YELLOW,
        "t-syn-0103" to mcc.app.debug.cardcolor.CardColor.BLUE,
        "t-syn-0101" to mcc.app.debug.cardcolor.CardColor.RED,
        "t-syn-0102" to mcc.app.debug.cardcolor.CardColor.ORANGE,
        "t-syn-0107" to mcc.app.debug.cardcolor.CardColor.TEAL,
        "t-syn-0108" to mcc.app.debug.cardcolor.CardColor.GREEN,
        "t-syn-0106" to mcc.app.debug.cardcolor.CardColor.PURPLE,
    )
}
