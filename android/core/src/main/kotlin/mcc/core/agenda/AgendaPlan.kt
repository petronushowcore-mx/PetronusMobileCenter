package mcc.core.agenda

import java.time.LocalDateTime
import kotlinx.serialization.json.*

/**
 * Board item extensions include work activity, the step plan and messages. Keep rejection codes aligned with the
 * server so a client can identify exactly which part of the item was rejected.
 */
data class AgendaPulse(
    val state: String, val measuredAt: String, val takenAt: String?, val itemEventAt: String?, val chatSeenAt: String?,
    val until: String?, val note: String?, val hiddenNote: Boolean, val sources: List<String>,
) {
    companion object {
        const val WORKING = "working"
        const val SILENT = "silent"
        const val LIMIT = "limit"
        const val WAITING_USER = "waiting_user"
        val STATES = listOf(WORKING, "busy_elsewhere", SILENT, LIMIT, WAITING_USER, "waiting_peer", "run_failed")
        val SOURCES = listOf("session", "events", "mail", "limits", "alarms", "decisions")
    }
}

/** the conditions of a step the user or the Agenda wrote: every text is optional */
data class AgendaPassport(
    val goal: String?, val method: String?, val inputs: String?, val expected: String?, val accept: String?,
    val words: String?, val humanAccept: Boolean?,
) {
    /** the five texts of the conditions with their names in the protocol, those that are set */
    val texts: List<Pair<String, String>>
        get() = listOf("goal" to goal, "method" to method, "inputs" to inputs, "expected" to expected, "accept" to accept)
            .mapNotNull { (key, value) -> value?.let { key to it } }
}

data class AgendaAttachment(val name: String, val type: String, val size: Long, val sha256: String, val privacy: String,
                            val givenTo: List<String>)

data class AgendaResult(val title: String, val kind: String, val ref: String)

/** a record of a plan's history ([kind] null, [by] set) or of a step's log ([kind] set); [withheld]: only its time is known */
data class AgendaRecord(val at: String, val withheld: Boolean, val by: String?, val note: String?, val event: String?, val kind: String?)

data class AgendaAttempts(val series: Int, val attempt: Int)

data class AgendaSubmission(val id: String, val criteriaRevision: Long)

/** A step of a plan. A step hidden on the phone ([withheld]) carries its name and its status and nothing else. */
data class AgendaStep(
    val id: String, val status: String, val withheld: Boolean = false, val title: String? = null,
    val statusAt: String? = null, val startedAt: String? = null, val finishedAt: String? = null, val deadline: String? = null,
    val executor: String? = null, val source: String? = null, val verdict: String? = null, val evidence: Boolean = false,
    val attempts: AgendaAttempts? = null, val question: String? = null, val passport: AgendaPassport? = null,
    val passportSha256: String? = null, val attachments: List<AgendaAttachment> = emptyList(),
    val results: List<AgendaResult> = emptyList(), val log: List<AgendaRecord> = emptyList(),
    val submission: AgendaSubmission? = null,
    val reviewKeyIds: Set<String> = emptySet(),
) {
    /** the name of the step this one stands under; null: a step of the plan's top level */
    val parent: String? get() = id.substringBeforeLast('/', "").ifEmpty { null }
    /** how deep the step stands: 1 for a step of the top level */
    val level: Int get() = id.count { it == '/' } + 1
    /** the step's own number among the steps of its parent */
    val number: Int get() = id.substringAfterLast('/').drop(1).toInt()

    companion object {
        const val PLANNED = "planned"
        const val WORKING = "working"
        const val WAITING_USER = "waiting_user"
        const val SUBMITTED = "submitted"
        const val DONE_CLAIMED = "done_claimed"
        const val CONFIRMED = "confirmed"
        const val CANCELLED = "cancelled"
        val STATUSES = listOf(PLANNED, WORKING, "paused", "blocked", WAITING_USER, SUBMITTED, "rework", DONE_CLAIMED, CONFIRMED, CANCELLED)
        val SOURCES = listOf("chat", "user", "agenda")
        val VERDICTS = listOf("works", "fails", "partial", "unknown")
        val RESULT_KINDS = listOf("report", "file", "commit", "link")
        val LOG_KINDS = listOf("attempt", "started", "submitted", "question", "answer", "rework", "note")
        val PRIVACY = listOf("private", "shared")
        /** A step ID has up to eight levels, each numbered 1 to 999. For example, s2/s1 is the first child of s2. */
        val ID = Regex("s[1-9][0-9]{0,2}(?:/s[1-9][0-9]{0,2}){0,7}")
    }
}

data class AgendaPlan(val revision: Int, val state: String, val revisedAt: String, val revisedBy: String,
                      val steps: List<AgendaStep>, val history: List<AgendaRecord>) {
    val proposed: Boolean get() = state == PROPOSED
    /** the steps that stand right under [parent] (null: the top level), in the order of the plan */
    fun children(parent: String?): List<AgendaStep> = steps.filter { it.parent == parent }
    fun step(id: String): AgendaStep? = steps.firstOrNull { it.id == id }

    companion object {
        const val PROPOSED = "proposed"
        const val ACTIVE = "active"
        val STATES = listOf(PROPOSED, ACTIVE)
        const val STEPS_LIMIT = 60
        const val REVISION_TOP = 1_000_000L
    }
}

/** A message of the thread with the executor. A hidden one ([withheld]) carries its number, its time and its side. */
data class AgendaMessage(
    val id: String, val at: String, val from: String, val withheld: Boolean = false, val by: String? = null,
    val text: String? = null, val step: String? = null, val intent: String? = null, val deliveredAt: String? = null,
    val more: Boolean = false,
) {
    companion object {
        const val USER = "user"
        val FROM = listOf(USER, "executor", "agenda")
        /** One-tap information requests cannot order a chat to continue. */
        val INTENTS = listOf("none", "nudge", "where", "show_result")
        const val THREAD_LIMIT = 12
    }
}

/**
 * An action requiring the user, such as a terminal command, disk connection or sign-in. Filtered requests retain
 * their number, chat, kind and time so users can find the waiting chat.
 */
data class HandRequest(
    val hid: String, val client: String, val chat: String, val kind: String, val askedAt: String, val withheld: Boolean = false,
    val title: String? = null, val command: String? = null, val shell: String? = null, val admin: Boolean = false,
    val where: String? = null, val why: String? = null, val anchor: String? = null,
) {
    companion object {
        const val COMMAND = "command"
        val KINDS = listOf(COMMAND, "action")
        val SHELLS = listOf("powershell", "cmd", "bash", "wsl")
        val ID = Regex("h-[0-9]{8}T[0-9]{6}-[0-9a-f]{6}")
        const val LIMIT = 30
    }
}

/** a closed request for the user's hands: how it ended ([OUTCOMES]) and who closed it ([BY]) */
data class HandRecord(val hid: String, val chat: String, val title: String?, val closedAt: String, val outcome: String, val by: String) {
    companion object {
        const val DONE = "done"
        val OUTCOMES = listOf(DONE, "declined", "withdrawn", "expired")
        val BY = listOf("user", "chat", "agenda")
        const val LIMIT = 20
    }
}

/** Chat registry entry with a stable opaque key, current display name and previous names. */
data class ChatName(val id: String, val name: String, val former: List<String> = emptyList()) {
    companion object {
        val ID = Regex("[a-z0-9][a-z0-9-]{0,31}")
        const val LIMIT = 200
        const val FORMER_LIMIT = 10

        /** The name a chat is called now, for a name kept on the phone (a saved filter): a name that is nobody's now
         *  and was the former name of exactly one chat becomes that chat's name; any other name stays as it is. */
        fun current(name: String?, registry: List<ChatName>): String? {
            if (name == null || registry.any { it.name == name }) return name
            return registry.filter { name in it.former }.singleOrNull()?.name ?: name
        }
    }
}

/** the parts of one item as they were read; [errors]: the refusal code of each part that was not (pulse, plan, thread) */
data class AgendaParts(val pulse: AgendaPulse? = null, val plan: AgendaPlan? = null, val thread: List<AgendaMessage>? = null,
                       val errors: Map<String, String> = emptyMap()) {
    fun error(part: String): String? = errors[part]

    /** The screen maps each rejection code to a message. */
    private class Refused(val code: String) : IllegalArgumentException(code)

    companion object {
        const val PULSE = "pulse"
        const val PLAN = "plan"
        const val THREAD = "thread"
        const val HANDS = "hands"
        const val HANDS_HISTORY = "hands_history"
        const val CHAT_REGISTRY = "chat_registry"
        private val CLIENT = Regex("[a-z][a-z0-9-]{0,31}")
        private val ANCHOR = Regex("[a-z0-9][a-z0-9-]*")

        /** A list a file carries besides its own content (the requests for the user's hands, their history, the
         *  registry of chat names): it is read whole or not at all, and a mistake in it does not refuse the file.
         *  -> the list (empty when it is absent, null or refused) and the refusal code (null: read) */
        private fun <T> list(field: JsonElement?, parse: (JsonElement) -> List<T>): Pair<List<T>, String?> {
            val value = field?.takeUnless { it == JsonNull } ?: return emptyList<T>() to null
            return try { parse(value) to null } catch (e: Refused) { emptyList<T>() to e.code }
        }
        fun hands(field: JsonElement?): Pair<List<HandRequest>, String?> = list(field, ::handRequests)
        fun handsHistory(field: JsonElement?): Pair<List<HandRecord>, String?> = list(field, ::handRecords)
        fun chatRegistry(field: JsonElement?): Pair<List<ChatName>, String?> = list(field, ::chatNames)

        private fun handRequests(e: JsonElement): List<HandRequest> {
            val rows = (e as? JsonArray)?.takeIf { it.size <= HandRequest.LIMIT } ?: no("bad_hands")
            val hands = rows.map { row ->
                val o = row as? JsonObject ?: no("bad_hand")
                val hid = o["hid"]?.string()?.takeIf { HandRequest.ID.matches(it) } ?: no("bad_hand")
                val client = o["client"]?.string()?.takeIf { CLIENT.matches(it) } ?: no("bad_hand")
                val chat = row(o["chat"], 80) ?: no("bad_hand")
                val kind = o["kind"]?.string()?.takeIf { it in HandRequest.KINDS } ?: no("bad_hand")
                val asked = time(o["asked_at"]) ?: no("bad_hand")
                if (hidden(o)) return@map HandRequest(hid, client, chat, kind, asked, withheld = true)
                o.flag("withheld", "bad_hand")
                val title = row(o["title"], 200) ?: no("bad_hand_title")
                val command = o.maybeText("command", 2000, "bad_hand_command")
                if (kind == HandRequest.COMMAND && command == null) no("bad_hand_command")
                val shell = o.maybeWord("shell", HandRequest.SHELLS, "bad_hand_command")
                if (shell != null && command == null) no("bad_hand_command")
                val admin = o["admin"]?.truth() ?: no("bad_hand_admin")
                val where = o.maybeRow("where", 80, "bad_hand_words")
                val why = o.maybeText("why", 500, "bad_hand_words")
                val anchor = o.maybe("anchor")?.let { it.string()?.takeIf { name -> ANCHOR.matches(name) } ?: no("bad_hand_anchor") }
                HandRequest(hid, client, chat, kind, asked, false, title, command, shell, admin, where, why, anchor)
            }
            if (hands.map { it.hid }.distinct().size != hands.size) no("bad_hands")
            return hands
        }

        private fun handRecords(e: JsonElement): List<HandRecord> {
            val rows = (e as? JsonArray)?.takeIf { it.size <= HandRecord.LIMIT } ?: no("bad_hands_history")
            return rows.map { row ->
                val o = row as? JsonObject ?: no("bad_hands_history")
                HandRecord(o["hid"]?.string()?.takeIf { HandRequest.ID.matches(it) } ?: no("bad_hands_history"),
                    row(o["chat"], 80) ?: no("bad_hands_history"), o.maybeRow("title", 200, "bad_hands_history"),
                    time(o["closed_at"]) ?: no("bad_hands_history"),
                    o["outcome"]?.string()?.takeIf { it in HandRecord.OUTCOMES } ?: no("bad_hands_history"),
                    o["by"]?.string()?.takeIf { it in HandRecord.BY } ?: no("bad_hands_history"))
            }
        }

        private fun chatNames(e: JsonElement): List<ChatName> {
            val rows = (e as? JsonArray)?.takeIf { it.size <= ChatName.LIMIT } ?: no("bad_registry")
            val names = rows.map { row ->
                val o = row as? JsonObject ?: no("bad_registry")
                val id = o["id"]?.string()?.takeIf { ChatName.ID.matches(it) } ?: no("bad_registry")
                val name = row(o["name"], 80) ?: no("bad_registry")
                val former = o.maybe("former")?.let { f ->
                    ((f as? JsonArray)?.takeIf { it.size <= ChatName.FORMER_LIMIT } ?: no("bad_registry_former"))
                        .map { row(it, 80) ?: no("bad_registry_former") }
                }.orEmpty()
                ChatName(id, name, former)
            }
            if (names.map { it.id }.distinct().size != names.size) no("bad_registry")
            return names
        }
        private val TIME = Regex("(20[0-9]{2})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})Z")
        private val SHA = Regex("[0-9a-f]{64}")

        /** the three parts of a board item; a part that is not there (or is null) is simply absent */
        fun read(item: JsonObject): AgendaParts {
            val errors = mutableMapOf<String, String>()
            fun <T> part(name: String, parse: (JsonElement) -> T): T? {
                val field = item[name]?.takeUnless { it == JsonNull } ?: return null
                return try { parse(field) } catch (e: Refused) { errors[name] = e.code; null }
            }
            return AgendaParts(part(PULSE, ::pulse), part(PLAN, ::plan), part(THREAD, ::thread), errors)
        }

        /** the verdict on one part alone, as the sample gives it: null when it holds, else the refusal code */
        fun check(part: String, value: JsonElement): String? = try {
            when (part) {
                PULSE -> pulse(value); PLAN -> plan(value); THREAD -> thread(value)
                HANDS -> handRequests(value); HANDS_HISTORY -> handRecords(value); CHAT_REGISTRY -> chatNames(value)
                else -> error("no such part: $part")
            }
            null
        } catch (e: Refused) { e.code }

        private fun no(code: String): Nothing = throw Refused(code)

        /** a field that is absent or null is “nothing” */
        private fun JsonObject.maybe(key: String): JsonElement? = this[key]?.takeUnless { it == JsonNull }
        private fun JsonElement.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonElement.truth(): Boolean? = (this as? JsonPrimitive)?.takeUnless { it.isString || it == JsonNull }?.booleanOrNull
        private fun JsonElement.whole(least: Long, top: Long): Long? =
            (this as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toLongOrNull()?.takeIf { it in least..top }

        /** a time of this century, UTC with Z, to the second, and a real moment */
        internal fun time(e: JsonElement?): String? {
            val text = e?.string() ?: return null
            val found = TIME.matchEntire(text) ?: return null
            val (y, mo, d, h, mi, s) = found.destructured
            return runCatching { LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt()) }.getOrNull()?.let { text }
        }
        /** one trimmed line, not empty, of at most [limit] signs */
        internal fun row(e: JsonElement?, limit: Int): String? = e?.string()?.takeIf { OurAgendaRequests.name(it, limit) }
        /** the same with line feeds inside; [empty]: the empty string holds too */
        private fun text(e: JsonElement?, limit: Int, empty: Boolean = false): String? =
            e?.string()?.takeIf { OurAgendaRequests.text(it, limit, empty) }
        /** a flag is true or false when it is there; null in its place is refused */
        private fun JsonObject.flag(key: String, code: String): Boolean = this[key]?.let { it.truth() ?: no(code) } ?: false
        private fun JsonObject.maybeTime(key: String, code: String): String? = maybe(key)?.let { time(it) ?: no(code) }
        private fun JsonObject.maybeRow(key: String, limit: Int, code: String): String? = maybe(key)?.let { row(it, limit) ?: no(code) }
        private fun JsonObject.maybeText(key: String, limit: Int, code: String): String? = maybe(key)?.let { text(it, limit) ?: no(code) }
        private fun JsonObject.maybeWord(key: String, words: List<String>, code: String): String? =
            maybe(key)?.let { it.string()?.takeIf { word -> word in words } ?: no(code) }
        private fun hidden(o: JsonObject): Boolean = o["withheld"] == JsonPrimitive(true)

        private fun pulse(e: JsonElement): AgendaPulse {
            val o = e as? JsonObject ?: no("bad_pulse")
            val state = o["state"]?.string()?.takeIf { it in AgendaPulse.STATES } ?: no("bad_pulse_state")
            val measured = time(o["measured_at"]) ?: no("bad_pulse_time")
            val taken = o.maybeTime("taken_at", "bad_pulse_time")
            val event = o.maybeTime("item_event_at", "bad_pulse_time")
            val seen = o.maybeTime("chat_seen_at", "bad_pulse_time")
            val until = o.maybeTime("until", "bad_pulse_time")
            val note = o.maybeRow("note", 200, "bad_pulse_note")
            val hiddenNote = o.flag("hidden_note", "bad_pulse_note")
            val rows = o["sources"] as? JsonArray ?: no("bad_pulse_sources")
            val sources = rows.map { it.string()?.takeIf { word -> word in AgendaPulse.SOURCES } ?: no("bad_pulse_sources") }
            if (rows.size > AgendaPulse.SOURCES.size || sources.distinct().size != sources.size) no("bad_pulse_sources")
            return AgendaPulse(state, measured, taken, event, seen, until, note, hiddenNote, sources)
        }

        /** a record of a plan's history ([kinds] null) or of a step's log; null: it does not hold */
        private fun record(e: JsonElement, kinds: List<String>?): AgendaRecord? {
            val o = e as? JsonObject ?: return null
            val at = time(o["at"]) ?: return null
            if (hidden(o)) return AgendaRecord(at, true, null, null, null, null)
            if (o["withheld"]?.let { it.truth() == null } == true) return null
            val note = o.maybe("note")?.let { row(it, 200) ?: return null }
            if (kinds == null) {
                val by = row(o["by"], 80) ?: return null
                val event = o.maybe("event")?.let { it.string()?.takeIf { id -> AgendaJournalEntry.EVENT.matches(id) } ?: return null }
                return AgendaRecord(at, false, by, note, event, null)
            }
            val kind = o["kind"]?.string()?.takeIf { it in kinds } ?: return null
            return AgendaRecord(at, false, null, note, null, kind)
        }

        private fun step(e: JsonElement): AgendaStep {
            val o = e as? JsonObject ?: no("bad_step_id")
            val id = o["id"]?.string()?.takeIf { AgendaStep.ID.matches(it) } ?: no("bad_step_id")
            val status = o["status"]?.string()?.takeIf { it in AgendaStep.STATUSES } ?: no("bad_step_status")
            if (hidden(o)) return AgendaStep(id, status, withheld = true)
            o.flag("withheld", "bad_step")
            val title = row(o["title"], 300) ?: no("bad_step_title")
            val statusAt = o.maybeTime("status_at", "bad_step_time")
            val startedAt = o.maybeTime("started_at", "bad_step_time")
            val finishedAt = o.maybeTime("finished_at", "bad_step_time")
            val deadline = o.maybeTime("deadline", "bad_step_time")
            val executor = o.maybeRow("executor", 80, "bad_step_executor")
            val source = o.maybeWord("source", AgendaStep.SOURCES, "bad_step_source")
            val verdict = o.maybeWord("verdict", AgendaStep.VERDICTS, "bad_step_verdict")
            val evidence = o.flag("evidence", "bad_step_verdict")
            val attempts = o.maybe("attempts")?.let { a ->
                val pair = a as? JsonObject ?: no("bad_step_attempts")
                AgendaAttempts((pair["series"]?.whole(1, 99) ?: no("bad_step_attempts")).toInt(),
                    (pair["attempt"]?.whole(1, 3) ?: no("bad_step_attempts")).toInt())
            }
            val question = o.maybeText("question", 500, "bad_step_question")
            val passport = o.maybe("passport")?.let { p ->
                val set = p as? JsonObject ?: no("bad_step_passport")
                fun own(key: String, limit: Int) = set.maybeText(key, limit, "bad_step_passport")
                AgendaPassport(own("goal", 1000), own("method", 1000), own("inputs", 1000), own("expected", 1000), own("accept", 1000),
                    own("words", 2000), set.maybe("human_accept")?.let { it.truth() ?: no("bad_step_passport") })
            }
            val fingerprint = o["passport_sha256"]?.string()?.takeIf { SHA.matches(it) } ?: no("bad_step_fingerprint")
            val attachments = o.maybe("attachments")?.let { list ->
                val rows = (list as? JsonArray)?.takeIf { it.size <= 10 } ?: no("bad_step_attachments")
                rows.map { row ->
                    val a = row as? JsonObject ?: no("bad_step_attachments")
                    val given = a.maybe("given_to")?.let { g ->
                        ((g as? JsonArray)?.takeIf { it.size <= 5 } ?: no("bad_step_attachments")).map { row(it, 80) ?: no("bad_step_attachments") }
                    }.orEmpty()
                    AgendaAttachment(row(a["name"], 200) ?: no("bad_step_attachments"), row(a["type"], 100) ?: no("bad_step_attachments"),
                        a["size"]?.whole(0, 1L shl 53) ?: no("bad_step_attachments"),
                        a["sha256"]?.string()?.takeIf { SHA.matches(it) } ?: no("bad_step_attachments"),
                        a["privacy"]?.string()?.takeIf { it in AgendaStep.PRIVACY } ?: no("bad_step_attachments"), given)
                }
            }.orEmpty()
            val results = o.maybe("results")?.let { list ->
                val rows = (list as? JsonArray)?.takeIf { it.size <= 5 } ?: no("bad_step_results")
                rows.map { row ->
                    val r = row as? JsonObject ?: no("bad_step_results")
                    AgendaResult(row(r["title"], 200) ?: no("bad_step_results"),
                        r["kind"]?.string()?.takeIf { it in AgendaStep.RESULT_KINDS } ?: no("bad_step_results"),
                        row(r["ref"], 300) ?: no("bad_step_results"))
                }
            }.orEmpty()
            val log = o.maybe("log")?.let { list ->
                val rows = (list as? JsonArray)?.takeIf { it.size <= 6 } ?: no("bad_step_log")
                rows.map { record(it, AgendaStep.LOG_KINDS) ?: no("bad_step_log") }
            }.orEmpty()
            val submission = (o["submission"] as? JsonObject)?.let { received ->
                val submissionId = received["id"]?.string()?.takeIf(OurAgendaRequests.SUBMISSION_ID::matches)
                val criteria = received["criteria_revision"]?.whole(1, OurAgendaRequests.CRITERIA_REVISION_TOP)
                if (submissionId != null && criteria != null) AgendaSubmission(submissionId, criteria) else null
            }
            val reviewKeys = if (status == AgendaStep.SUBMITTED && submission != null) {
                (o["review_authority"] as? JsonObject)?.takeIf { it.keys == setOf("key_ids") }
                    ?.get("key_ids")?.let { it as? JsonArray }?.let { ids ->
                        val keys = ids.mapNotNull { it.string()?.takeIf(SignedStepVerdict::validKeyId) }.toSet()
                        keys.takeIf { it.size == ids.size }
                    }.orEmpty()
            } else emptySet()
            return AgendaStep(id, status, false, title, statusAt, startedAt, finishedAt, deadline, executor, source, verdict, evidence,
                attempts, question, passport, fingerprint, attachments, results, log, submission, reviewKeys)
        }

        private fun plan(e: JsonElement): AgendaPlan {
            val o = e as? JsonObject ?: no("bad_plan")
            val revision = o["revision"]?.whole(1, AgendaPlan.REVISION_TOP) ?: no("bad_plan_revision")
            val state = o["state"]?.string()?.takeIf { it in AgendaPlan.STATES } ?: no("bad_plan_state")
            val revisedAt = time(o["revised_at"]) ?: no("bad_plan_revised")
            val revisedBy = row(o["revised_by"], 80) ?: no("bad_plan_revised")
            val rows = (o["steps"] as? JsonArray)?.takeIf { it.size <= AgendaPlan.STEPS_LIMIT } ?: no("bad_plan_steps")
            val steps = rows.map(::step)
            val ids = steps.map { it.id }
            if (ids.distinct().size != ids.size) no("bad_step_id")
            if (steps.any { it.parent != null && it.parent !in ids }) no("bad_step_parent")
            val history = o.maybe("history")?.let { list ->
                val records = (list as? JsonArray)?.takeIf { it.size <= 12 } ?: no("bad_plan_history")
                records.map { record(it, null) ?: no("bad_plan_history") }
            }.orEmpty()
            return AgendaPlan(revision.toInt(), state, revisedAt, revisedBy, steps, history)
        }

        private fun message(e: JsonElement): AgendaMessage {
            val o = e as? JsonObject ?: no("bad_message")
            val id = o["id"]?.string()?.takeIf { AgendaJournalEntry.EVENT.matches(it) } ?: no("bad_message")
            val at = time(o["at"]) ?: no("bad_message")
            val from = o["from"]?.string()?.takeIf { it in AgendaMessage.FROM } ?: no("bad_message")
            if (hidden(o)) return AgendaMessage(id, at, from, withheld = true)
            o.flag("withheld", "bad_message")
            val more = o.flag("more", "bad_message")
            val by = row(o["by"], 80) ?: no("bad_message_by")
            val intent = o.maybeWord("intent", AgendaMessage.INTENTS, "bad_message_intent")
            val text = text(o["text"], 1000, empty = intent != null && intent != "none") ?: no("bad_message_text")
            val step = o.maybe("step")?.let { it.string()?.takeIf { name -> AgendaStep.ID.matches(name) } ?: no("bad_message_step") }
            val delivered = o.maybeTime("delivered_at", "bad_message_time")
            return AgendaMessage(id, at, from, false, by, text, step, intent, delivered, more)
        }

        private fun thread(e: JsonElement): List<AgendaMessage> {
            val rows = (e as? JsonArray)?.takeIf { it.size <= AgendaMessage.THREAD_LIMIT } ?: no("bad_thread")
            val messages = rows.map(::message)
            if (messages.map { it.id }.distinct().size != messages.size) no("bad_thread")
            return messages
        }
    }
}
