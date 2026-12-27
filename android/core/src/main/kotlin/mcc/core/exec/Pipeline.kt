package mcc.core.exec

import mcc.core.time.MccTime
import java.time.Duration
import java.time.Instant

/**
 * Agenda pipeline view with stage, location, assignee, elapsed time and next step. Use only reported data and
 * label unknown values explicitly.
 */
object Pipeline {
    enum class Stage(val ru: String) {
        PROPOSAL("proposal"), ACCEPTED("accepted"), WORKING("in progress"), WAITING_USER("waiting for user"),
        WAITING_AGENT("waiting for agent"), REVIEW("under review"), CLOSED("closed"),
    }
    enum class Place(val ru: String) { PHONE("phone"), REPO("mcc-capture repository"), BUS("bus"), AGENT("with agent") }

    const val NO_NEXT = "next step unknown"
    const val NO_EXECUTOR = "unassigned"
    const val USER = "user"
    const val PHONE_LOCAL = "phone (local)"
    const val OTHER_AGENT = "another agent"
    /** Executor filter buckets follow this order. Agent names come only from the user’s registry
     *  (~/mcc/agents.json via `agents`); no agent name is written in code. No registry -> no agent buckets. */
    fun executors(agents: List<String>): List<String> =
        listOf(USER, PHONE_LOCAL) + agents.map { it.trim() }.filter { it.isNotEmpty() }.distinct() + listOf(OTHER_AGENT, NO_EXECUTOR)
    /** Store the user's custom stall threshold in minutes. */
    const val DEFAULT_STUCK_MINUTES = 24 * 60

    data class Card(
        val captureId: String, val taskId: String?, val summary: String, val quadrant: String?, val agendaIndex: Int,
        val stage: Stage, val stageNote: String?, val closeMode: String?,
        val place: Place, val placeNote: String?, val executor: String, val executorBucket: String,
        val next: String, val nextWho: String?,
        val createdAt: Instant?, val stageSince: Instant?, val events: List<TimedEvent>, val historyLoaded: Boolean,
        /** 3.1.9 */
        val block: String = UNSORTED, val rank: Int? = null, val rankSetDisplay: String? = null,
        val priorityWords: List<String> = emptyList(), val hasCard: Boolean = false, val openClarifications: Int = 0, val gist: String? = null,
        /** Deadline and Agenda membership. Only Agenda rows can be ranked. */
        val deadline: String? = null, val fromAgenda: Boolean = true, val needsAnswer: Boolean = false,
    ) {
        /** Tasks awaiting a user reply include outstanding read-back questions. */
        val waitingUser: Boolean get() = stage == Stage.WAITING_USER || needsAnswer
        fun inStage(now: Instant): String = MccTime.span(stageSince, now)
        fun total(now: Instant): String = MccTime.span(createdAt, now)
        fun stuck(now: Instant, minutes: Int): Boolean = stage != Stage.CLOSED && stageSince != null &&
            Duration.between(stageSince, now).toMinutes() > minutes.toLong()
    }

    data class Summary(val waitingUser: Int, val atAgents: Int, val inWork: Int, val stuck: Int, val total: Int, val phoneQueued: Int = 0)

    // ---- stage --------------------------------------------------------------------------------------------------
    fun stage(taskStatus: String?, execStatus: String?, proposalState: String? = null): Stage = when {
        taskStatus in setOf("confirmed", "cancelled") || execStatus in setOf("confirmed", "cancelled") -> Stage.CLOSED
        proposalState == "rejected" && taskStatus.isNullOrBlank() -> Stage.CLOSED
        taskStatus in setOf("review", "done_claimed") || execStatus in setOf("done_pending_confirm", "reply_received") -> Stage.REVIEW
        taskStatus == "waiting_user" || execStatus == "waiting_user" -> Stage.WAITING_USER
        execStatus in setOf("handoff_queued", "handoff_sent", "handoff_delivered") -> Stage.WAITING_AGENT
        taskStatus in setOf("working", "rework", "paused", "blocked") || execStatus in setOf("working", "blocked", "routed") -> Stage.WORKING
        taskStatus == "planned" -> Stage.ACCEPTED
        taskStatus.isNullOrBlank() -> Stage.PROPOSAL
        else -> Stage.WORKING
    }

    /** the closing mode of a closed task: user | user_rule | auto_review (MCC confirmed_by / confirmation.mode) */
    fun closeMode(row: AgendaRow?, ex: Execution?): String? =
        ex?.confirmation?.mode ?: ex?.confirmation?.confirmedBy ?: row?.confirmedBy

    private fun stageNote(stage: Stage, task: String?, ex: Execution?, proposal: String?, closeMode: String?): String? = when (stage) {
        Stage.CLOSED -> when {
            task == "cancelled" || ex?.status == "cancelled" -> "cancelled"
            proposal == "rejected" && task.isNullOrBlank() -> "proposal rejected"
            closeMode != null -> ExecLabels.CLOSE_MODE_RU[closeMode] ?: closeMode
            else -> "closure mode unspecified"
        }
        Stage.WORKING -> when (task) { "paused" -> "paused"; "blocked" -> "blocked"; "rework" -> "needs revision"; else -> if (ex?.status == "blocked") "blocked" else null }
        Stage.PROPOSAL -> when (proposal) {
            "published_inbox" -> "in Coura inbox, waiting for Agenda"; "deferred" -> "deferred by Agenda"; "split" -> "split"; else -> null }
        Stage.WAITING_USER -> ExecLabels.waitingFor(ex?.waitingFor) ?: if (ex?.status == "rejected") "plan rejected" else null
        Stage.REVIEW -> ExecLabels.taskStatus(task).takeIf { !task.isNullOrBlank() }
        else -> null
    }

    // ---- where and who ------------------------------------------------------------------------------------------
    fun place(ex: Execution?, proposal: String?, stage: Stage): Pair<Place, String?> {
        val reply = ex?.replies?.lastOrNull()
        val h = ex?.handoffs?.lastOrNull()
        return when {
            reply != null && (reply.busRef != null || reply.relay != null) && stage != Stage.CLOSED -> Place.BUS to (reply.relay?.let { "via $it" })
            ex?.status == "handoff_delivered" -> Place.AGENT to ex.targetAgent
            ex?.status == "handoff_sent" || (ex?.status == "handoff_queued" && h?.pushedUtc != null) -> Place.REPO to "handoff sent"
            ex?.status == "handoff_queued" -> Place.PHONE to "handoff waiting to be sent"
            ex?.route in setOf("local", "user") -> Place.PHONE to null
            ex == null && proposal == "published_inbox" -> Place.PHONE to "Coura inbox, sending not recorded"
            ex == null && proposal == "accepted" -> Place.REPO to "accepted by Agenda"
            else -> Place.PHONE to null
        }
    }

    fun executor(ex: Execution?, templates: List<HandoffTemplate> = ExecLabels.TEMPLATES_FALLBACK): String = when (ex?.route) {
        "user" -> USER
        "local" -> PHONE_LOCAL
        "agent" -> ex.targetAgent?.takeIf { it.isNotBlank() } ?: templates.firstOrNull { it.id == ex.template }?.agent ?: "unnamed agent"
        else -> NO_EXECUTOR
    }

    /** [agents] = names from the user's registry; an executor that matches none of them is [OTHER_AGENT] */
    fun bucket(executor: String, agents: List<String> = emptyList()): String {
        val l = executor.trim().lowercase()
        return when (executor) {
            USER, PHONE_LOCAL, NO_EXECUTOR -> executor
            else -> agents.map { it.trim() }.filter { it.isNotEmpty() }
                .firstOrNull { a -> a.lowercase() == l || a.lowercase() in l || (l.length >= 3 && l in a.lowercase()) } ?: OTHER_AGENT
        }
    }

    /** what has to happen next and who does it; MCC said nothing usable -> [NO_NEXT], who null */
    fun next(stage: Stage, task: String?, ex: Execution?, proposal: String?, executor: String): Pair<String, String?> {
        val agent = ex?.targetAgent ?: if (ex?.route == "agent") executor else "agent"
        return when {
            stage == Stage.CLOSED -> "nothing, task closed" to null
            ex?.waitsPlan == true || (ex?.status == "waiting_user" && ex.waitingFor == "plan_approval") -> "approve or reject the plan" to USER
            ex?.status == "waiting_user" && ex.waitingFor == "agent_question" -> "answer the agent's question" to USER
            ex?.status == "waiting_user" && ex.waitingFor == "user_action" -> "complete the task and tap Done" to USER
            ex?.status == "waiting_user" && ex.waitingFor == "agent_failed" -> "decide what to do after the agent failed" to USER
            ex?.status == "rejected" -> "decide what to do after plan rejection" to USER
            ex?.status in Execution.CONFIRMABLE -> "review the result and tap Done to close" to USER
            ex?.status == "handoff_queued" -> "send the handoff to the repository" to "phone"
            ex?.status == "handoff_sent" -> "retrieve the handoff and begin" to agent
            ex?.status == "handoff_delivered" -> "complete and reply" to agent
            ex?.status == "working" && ex.route == "local" -> "execute the plan on the phone" to "phone"
            ex?.status == "failed" -> "investigate execution error" to USER
            ex == null && stage == Stage.ACCEPTED -> "start execution" to USER
            ex == null && stage == Stage.PROPOSAL && proposal == "published_inbox" -> "accept or reject the proposal" to "Agenda"
            ex == null && stage == Stage.PROPOSAL -> "start execution or hand off to Agenda" to USER
            ex == null && stage == Stage.REVIEW -> "review the result and close" to USER
            else -> NO_NEXT to null
        }
    }

    // ---- time ---------------------------------------------------------------------------------------------------
    private val TASK_RU_TO_CODE: Map<String, String?> = ExecLabels.TASK_STATUS_RU.entries.associate { it.value to it.key } + ("none" to null)

    /** the events sorted by time (stable; unknown times keep their place at the start, they are older records) */
    fun ordered(events: List<TimedEvent>): List<TimedEvent> {
        val idx = events.withIndex().toList()
        return idx.sortedWith(compareBy<IndexedValue<TimedEvent>> { MccTime.parse(it.value.at) ?: Instant.MIN }.thenBy { it.index }).map { it.value }
    }

    /**
     * when the task entered its CURRENT stage: replay task-status and execution events, take the first event of the
     * last run that already gives this stage. Its time unknown -> null. No such event: a proposal counts from its
     * creation, anything else is unknown.
     */
    fun stageSince(current: Stage, events: List<TimedEvent>, createdAt: Instant?, proposal: String? = null): Instant? {
        var task: String? = null; var exec: String? = null
        var since: TimedEvent? = null; var found = false; var lastStage: Stage? = null
        for (e in ordered(events)) {
            val ev = e.event ?: continue
            when {
                ev == "created" -> {}
                ev == "task_status" -> {
                    val to = e.text.substringAfterLast("->", "").trim().ifEmpty { return null }
                    task = if (TASK_RU_TO_CODE.containsKey(to)) TASK_RU_TO_CODE[to] else to
                }
                ev.startsWith("exec_") -> exec = ev.removePrefix("exec_")
                else -> continue
            }
            val s = if (ev == "created") Stage.PROPOSAL else stage(task, exec, proposal)
            if (s != lastStage) { since = e; lastStage = s }
            found = found || s == current
        }
        if (lastStage == current && since != null) return MccTime.parse(since.at)
        return if (current == Stage.PROPOSAL && events.none { it.event == "task_status" || it.event?.startsWith("exec_") == true }) createdAt else null
    }

    // ---- build --------------------------------------------------------------------------------------------------
    /**
     * one card per agenda row (in agenda order); [tasks] = `list` / `status` by capture id (execution + timeline);
     * [histories] = `history <id>` loaded on demand for tasks without execution.
     */
    fun build(
        rows: List<AgendaRow>, tasks: Map<String, ExecTask>, histories: Map<String, ItemHistory> = emptyMap(),
        templates: List<HandoffTemplate> = ExecLabels.TEMPLATES_FALLBACK, agents: List<String> = emptyList(),
    ): List<Card> = rows.mapIndexed { i, r ->
        val t = tasks[r.captureId]
        val ex = t?.execution
        val taskStatus = t?.taskStatus ?: r.taskStatus
        val stage = stage(taskStatus, ex?.status ?: r.execStatus, r.proposalState)
        val cm = if (stage == Stage.CLOSED) closeMode(r, ex) else null
        val (pl, pn) = place(ex, r.proposalState, stage)
        val who = executor(ex, templates)
        val (nx, nw) = next(stage, taskStatus, ex, r.proposalState, who)
        val h = histories[r.captureId]
        val events = t?.timeline?.takeIf { it.isNotEmpty() } ?: h?.events ?: emptyList()
        val created = MccTime.parse(r.createdAt ?: t?.createdAt ?: h?.createdAt)
        Card(
            r.captureId, r.taskId ?: t?.taskId, r.summary ?: t?.summary ?: r.captureId, r.quadrantWire ?: t?.quadrant?.lowercase(), i,
            stage, stageNote(stage, taskStatus, ex, r.proposalState, cm), cm, pl, pn, who, bucket(who, agents), nx, nw,
            created, stageSince(stage, events, created, r.proposalState), events, events.isNotEmpty() || h != null,
            blockOf(r.block ?: r.quadrantWire ?: t?.quadrant), r.rank, r.rankSetDisplay, r.priorityWords, r.hasCard,
            r.openClarifications ?: 0, r.gist, deadline = r.deadline,
        )
    }

    /**
     * Display Agenda cards in server order with rank and priority. Follow with task records missing from Agenda.
     * Use the phone's quadrant only when the server does not assign one.
     */
    fun forTasks(agendaCards: List<Card>, items: List<mcc.core.mcc.CaptureItem>, localQuadrant: (String) -> String? = { null }): List<Card> {
        val byId = items.associateBy { it.id }
        val fromAgenda = agendaCards.map { c -> byId[c.captureId]?.let { c.copy(needsAnswer = it.needsAnswer, deadline = c.deadline ?: it.deadline) } ?: c }
        val seen = agendaCards.map { it.captureId }.toSet()
        val base = agendaCards.size
        val rest = items.filter { it.id !in seen }.sortedBy { it.created ?: "" }.mapIndexed { i, it -> fromItem(it, base + i, localQuadrant(it.id)) }
        return fromAgenda + rest
    }

    /** a strip for a task record that MCC's Agenda does not list (no execution data: stage from the record status) */
    fun fromItem(it: mcc.core.mcc.CaptureItem, index: Int, localQuadrant: String? = null): Card {
        val st = stage(it.taskStatus?.raw?.takeIf { s -> s != "?" }, null, it.proposalState)
        val created = MccTime.parse(it.created)
        val q = it.quadrant?.lowercase()?.takeIf { x -> x in BLOCKS } ?: localQuadrant
        val (nx, nw) = next(st, it.taskStatus?.raw, null, it.proposalState, NO_EXECUTOR)
        return Card(it.id, it.taskId, it.summary?.takeIf { s -> s.isNotBlank() } ?: it.text.take(80), q, index, st, null, null,
            Place.PHONE, null, NO_EXECUTOR, bucket(NO_EXECUTOR), nx, nw, created, created, emptyList(), false,
            block = blockOf(q), deadline = it.deadline, fromAgenda = false, needsAnswer = it.needsAnswer)
    }

    private val Q_ORDER = listOf("q1", "q3", "q2", "q4")
    /** pipeline order of stages; inside a stage the Eisenhower order (q1, q3, q2, q4, unsorted), then agenda order */
    fun sorted(cards: List<Card>): List<Card> = cards.sortedWith(compareBy<Card> { it.stage.ordinal }
        .thenBy { Q_ORDER.indexOf(it.quadrant?.lowercase()).let { q -> if (q < 0) 9 else q } }.thenBy { it.agendaIndex })

    // ---- 3.1.9 thin strips: Eisenhower blocks, the user's order -------------------------------------------------
    const val UNSORTED = "unsorted"
    val BLOCKS = ExecCommand.BLOCKS
    /** Order by importance then urgency, followed by items without a quadrant. */
    val STRIP_ORDER = listOf("q1", "q2", "q3", "q4", UNSORTED)
    /** Use the same labels as mcc.core.agenda.QuadrantNames. */
    val BLOCK_RU: Map<String, String> = mcc.core.agenda.QuadrantNames.CANON.entries
        .associate { (code, name) -> code.lowercase() to name } + (UNSORTED to "No quadrant")
    fun blockOf(q: String?): String = q?.lowercase()?.takeIf { it in BLOCKS } ?: UNSORTED

    /**
     * the strips grouped by block in [BLOCKS] order; inside a block MCC's agenda order (priority words without a
     * manual place first, then the user's order, then the rest). Empty blocks are left out.
     */
    fun blocks(cards: List<Card>): List<Pair<String, List<Card>>> =
        STRIP_ORDER.map { b -> b to cards.filter { it.block == b }.sortedBy { it.agendaIndex } }.filter { it.second.isNotEmpty() }

    /** [ids] with the element at [from] moved to [to] (both clamped); the same list when nothing moves */
    fun moved(ids: List<String>, from: Int, to: Int): List<String> {
        if (from !in ids.indices) return ids
        val t = to.coerceIn(0, ids.lastIndex)
        if (t == from) return ids
        return ids.toMutableList().also { val x = it.removeAt(from); it.add(t, x) }
    }

    /** where a dragged strip lands: [dy] pixels from its start, every strip [rowPx] high */
    fun dropIndex(from: Int, dy: Float, rowPx: Float, size: Int): Int =
        if (rowPx <= 0f || size <= 0) from else (from + Math.round(dy / rowPx)).coerceIn(0, size - 1)

    fun summary(cards: List<Card>, now: Instant, stuckMinutes: Int, phoneQueued: Int = 0): Summary = Summary(
        cards.count { it.stage == Stage.WAITING_USER }, cards.count { it.stage == Stage.WAITING_AGENT },
        cards.count { it.stage == Stage.WORKING }, cards.count { it.stuck(now, stuckMinutes) }, cards.size, phoneQueued,
    )

    /** Use one count for phone records awaiting Agenda in both the panel and summary. */
    fun phoneOnly(inAgenda: Set<String>, items: List<mcc.core.mcc.CaptureItem>): List<mcc.core.mcc.CaptureItem> =
        items.filter { it.id !in inAgenda && it.status != "cancelled" }

    /** Mention queued phone records even when Agenda is empty. */
    fun emptyLine(cardsEmpty: Boolean, phoneQueued: Int): String? = when {
        !cardsEmpty -> null
        phoneQueued > 0 -> "No tasks in Agenda yet. Recordings queued on phone ($phoneQueued) appear below."
        else -> "No tasks in Agenda yet."
    }

    fun totalLine(s: Summary): String =
        "total tasks · ${s.total}" + (if (s.phoneQueued > 0) " · queued on phone · ${s.phoneQueued}" else "") + " · change the stall threshold in Settings"

    fun filter(cards: List<Card>, stages: Set<Stage>, executors: Set<String>, onlyStuck: Boolean = false, now: Instant = Instant.now(), stuckMinutes: Int = DEFAULT_STUCK_MINUTES) =
        cards.filter { (stages.isEmpty() || it.stage in stages) && (executors.isEmpty() || it.executorBucket in executors) && (!onlyStuck || it.stuck(now, stuckMinutes)) }
}

/** Accept preset hours or custom hours and minutes. Store and compare the stall threshold in minutes. */
object StuckThreshold {
    val PRESET_HOURS = listOf(4, 8, 24, 48, 72, 168)
    const val MAX_MINUTES = 999 * 60 + 59

    fun presetMinutes(): List<Int> = PRESET_HOURS.map { it * 60 }
    fun valid(minutes: Int): Boolean = minutes in 1..MAX_MINUTES

    /** Show hours and minutes without zero components. */
    fun label(minutes: Int): String {
        val h = minutes / 60; val m = minutes % 60
        return when { h == 0 -> "$m min"; m == 0 -> "$h h"; else -> "$h h $m min" }
    }

    sealed class Parsed {
        data class Ok(val minutes: Int) : Parsed()
        data class Bad(val why: String) : Parsed()
    }

    /** the user's own value: whole hours 0..999 and minutes 0..59, together more than zero; an empty field is 0 */
    fun parse(hours: String, minutes: String): Parsed {
        val h = hours.trim().ifEmpty { "0" }
        val m = minutes.trim().ifEmpty { "0" }
        val hi = h.takeIf { it.length <= 3 && it.all(Char::isDigit) }?.toInt() ?: return Parsed.Bad("Hours must be an integer from 0 to 999")
        val mi = m.takeIf { it.length <= 2 && it.all(Char::isDigit) }?.toInt()?.takeIf { it <= 59 }
            ?: return Parsed.Bad("Minutes must be an integer from 0 to 59")
        val total = hi * 60 + mi
        return if (total < 1) Parsed.Bad("Set hours or minutes above zero") else Parsed.Ok(total)
    }
}
