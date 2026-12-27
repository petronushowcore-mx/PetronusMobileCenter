package mcc.core.agenda

import java.time.OffsetDateTime
import java.util.Base64
import kotlinx.serialization.json.*

/** Saved automation settings shared by phone and computer. [allow] contains the five named permissions in [ALLOW]. */
data class AutomationSettings(val mode: String, val execChat: String?, val how: String, val planFirst: Boolean,
                              val allow: Map<String, Boolean>, val limit: Int) {
    fun toJson(): JsonObject = buildJsonObject {
        put("mode", mode); put("exec_chat", execChat); put("how", how); put("plan_first", planFirst)
        put("allow", buildJsonObject { allow.forEach { (key, value) -> put(key, value) } }); put("limit", limit)
    }

    companion object {
        val MODES = listOf("executor", "exec_chat")
        val HOWS = listOf("batch", "single")
        val ALLOW = listOf("take", "move", "close", "delete", "write")
        val KEYS = setOf("mode", "exec_chat", "how", "plan_first", "allow", "limit")
        const val LIMIT_MIN = 1
        const val LIMIT_TOP = 20

        /** Strict, by the rules of the request (the bridge's settings_ok): a set that breaks one is refused whole. */
        fun parse(o: JsonObject): AutomationSettings {
            require(o.keys == KEYS) { "Invalid set of automation settings" }
            val mode = o.str("mode")
            require(mode in MODES) { "Unknown automation mode" }
            require(o["exec_chat"] == JsonNull || OurAgendaRequests.name(o.str("exec_chat"), 80)) { "Execution chat must fit on one line of up to 80 characters" }
            val how = o.str("how")
            require(how in HOWS) { "Unknown distribution method" }
            val plan = o.bool("plan_first") ?: throw IllegalArgumentException("No setting for showing the distribution plan")
            val allow = o["allow"] as? JsonObject
            require(allow != null && allow.keys == ALLOW.toSet() && ALLOW.all { allow.bool(it) != null }) { "Invalid automation permission list" }
            val limit = o.whole("limit")
            require(limit != null && limit >= LIMIT_MIN && limit <= LIMIT_TOP) { "Set tasks per turn between $LIMIT_MIN and $LIMIT_TOP" }
            return AutomationSettings(mode!!, o.str("exec_chat"), how!!, plan, ALLOW.associateWith { allow.bool(it)!! }, limit.toInt())
        }
    }
}

/**
 * Automatic reply rule with a client, chat, question type, reply and delay in seconds. [ANY] matches every
 * location and zero delay means immediate.
 */
data class AutoAnswerRule(val id: String, val client: String, val chat: String, val kind: String, val answer: String, val afterS: Int) {
    fun toJson(): JsonObject = buildJsonObject {
        put("id", id); put("client", client); put("chat", chat); put("kind", kind); put("answer", answer); put("after_s", afterS)
    }

    companion object {
        const val ANY = "any"
        val KINDS = listOf("yes_no", "recommended")
        val ANSWERS = listOf("yes", "recommended")
        /** the whole set holds at most this many rules */
        const val LIMIT = 16
        const val AFTER_TOP = 3600
        val ID = Regex("[a-z0-9-]{1,32}")
        /** the kind of chat (its client) is data from the computer; the phone checks only its form */
        val CLIENT = Regex("[a-z][a-z0-9-]{0,31}")
        private val FIELDS = setOf("id", "client", "chat", "kind", "answer", "after_s")

        /** Strict, by the rules of the request (the bridge's rule_ok). */
        fun parse(o: JsonObject): AutoAnswerRule {
            require(o.keys == FIELDS) { "Invalid automatic reply rule" }
            val id = o.str("id")
            require(id != null && ID.matches(id)) { "Use up to 32 lowercase Latin letters, digits or hyphens for the rule name" }
            val client = o.str("client")
            require(client != null && CLIENT.matches(client)) { "Invalid chat type in rule" }
            val chat = o.str("chat")
            require(chat == ANY || OurAgendaRequests.name(chat, 80)) { "Use one line of up to 80 characters for the rule's chat" }
            val kind = o.str("kind")
            require(kind in KINDS) { "Unknown question type in rule" }
            val answer = o.str("answer")
            require(answer in ANSWERS) { "Unknown reply in rule" }
            val after = o.whole("after_s")
            require(after != null && after >= 0 && after <= AFTER_TOP) { "Set the delay from 0 to $AFTER_TOP seconds" }
            return AutoAnswerRule(id, client, chat!!, kind!!, answer!!, after.toInt())
        }

        /** the whole set: at most [LIMIT] rules, each by the rules, no two under one name */
        fun parseSet(field: JsonElement?): List<AutoAnswerRule> {
            val rows = field as? JsonArray ?: throw IllegalArgumentException("Missing automatic reply rules")
            require(rows.size <= LIMIT) { "Use at most $LIMIT automatic reply rules" }
            val rules = rows.map { parse(it as? JsonObject ?: throw IllegalArgumentException("Invalid automatic reply rule")) }
            require(rules.map { it.id }.distinct().size == rules.size) { "Two rules have the same name" }
            return rules
        }
    }
}

/** the set of auto-answer rules as one request carries it */
data class AutoAnswerRules(val enabled: Boolean, val rules: List<AutoAnswerRule>)

/** 0.8.24: what a correction of a task changes; null: the field stays as it is. [details] "" wipes them;
 *  [product], [chat] and [deadline] take [NONE] to clear. One correction is one request: the deadline goes in it too. */
data class AgendaEdit(val title: String? = null, val details: String? = null, val product: String? = null,
                      val chat: String? = null, val deadline: String? = null) {
    /** the changed fields by their names in the request */
    val fields: Map<String, String>
        get() = listOf("title" to title, "details" to details, "product" to product, "chat" to chat, "deadline" to deadline)
            .mapNotNull { (key, value) -> value?.let { key to it } }.toMap()
    val isEmpty: Boolean get() = fields.isEmpty()

    fun toJson(): JsonObject = buildJsonObject { fields.forEach { (key, value) -> put(key, value) } }

    companion object {
        const val NONE = OurAgendaRequests.NONE
        val KEYS = listOf("title", "details", "product", "chat", "deadline")

        /** the set of a stored request, checked by the request's own rules */
        fun parse(o: JsonObject): AgendaEdit {
            OurAgendaRequests.checkEdit(o)
            return AgendaEdit(o.str("title"), o.str("details"), o.str("product"), o.str("chat"), o.str("deadline"))
        }

        /** What differs between the task on the board and the form: only that goes into the request. A form field left
         *  empty (null) clears the product, the chat, the deadline; the texts are trimmed as the bridge trims them. */
        fun changes(item: OurAgendaItem, title: String, details: String, product: String?, chat: String?, deadline: String?) = AgendaEdit(
            title = OurAgendaRequests.strip(title).takeIf { it != item.title },
            details = OurAgendaRequests.strip(details).takeIf { it != item.details.orEmpty() },
            product = (product ?: NONE).takeIf { product != item.product },
            chat = (chat ?: NONE).takeIf { chat != item.chat },
            deadline = (deadline ?: NONE).takeIf { deadline != item.deadlineAt })
    }
}

/**
 * Initial conditions for mcc-agenda-step-create-1 include five text fields and the human acceptance flag. Omit
 * null fields.
 */
data class StepPassport(val goal: String? = null, val method: String? = null, val inputs: String? = null,
                        val expected: String? = null, val accept: String? = null, val humanAccept: Boolean? = null) {
    fun toJson(): JsonObject = buildJsonObject {
        listOf("goal" to goal, "method" to method, "inputs" to inputs, "expected" to expected, "accept" to accept)
            .forEach { (key, value) -> if (value != null) put(key, value) }
        if (humanAccept != null) put("human_accept", humanAccept)
    }
}

/** 0.8.25: what a correction of a step changes (mcc-agenda-step-edit-1); null: the condition stays as it is. A text
 *  set to "" is wiped; [executor] and [deadline] take [OurAgendaRequests.NONE] to clear. */
data class StepEdit(val title: String? = null, val goal: String? = null, val method: String? = null, val inputs: String? = null,
                    val expected: String? = null, val accept: String? = null, val humanAccept: Boolean? = null,
                    val executor: String? = null, val deadline: String? = null) {
    val isEmpty: Boolean get() = toJson().isEmpty()

    fun toJson(): JsonObject = buildJsonObject {
        listOf("title" to title, "goal" to goal, "method" to method, "inputs" to inputs, "expected" to expected,
            "accept" to accept, "executor" to executor, "deadline" to deadline).forEach { (key, value) -> if (value != null) put(key, value) }
        if (humanAccept != null) put("human_accept", humanAccept)
    }
}

/**
 * Phone requests cover pauses, deletion, task edits, responses to broken seals, dispatch, automation and reply
 * rules. Each request must use a format supported by both the phone and the bridge.
 */
object OurAgendaRequests {
    const val MOVE = "mcc-agenda-quadrant-move-1"
    const val KIND = "mcc-agenda-kind-change-1"
    const val DISPATCH = "mcc-automation-dispatch-1"
    const val DEADLINE = "mcc-agenda-deadline-1"
    const val CLOSE = "mcc-agenda-close-1"
    const val CLOSE_V2 = "mcc-agenda-close-2"
    const val CREATE = "mcc-agenda-create-1"
    const val DECISION = "mcc-decision-answer-1"
    const val PAUSE = "mcc-agenda-pause-1"
    const val DELETE = "mcc-agenda-delete-1"
    const val EDIT = "mcc-agenda-edit-1"
    const val SEAL = "mcc-agenda-seal-1"
    const val DISPATCH_MARKED = "mcc-automation-dispatch-2"
    const val SETTINGS = "mcc-automation-settings-1"
    const val RULES = "mcc-decision-rules-1"
    // 0.8.25: the plan of a task, its steps and the thread with the executor. A request of a plan names
    // the plan's revision the phone saw (0: no plan yet) where a request of an item names the item's fingerprint.
    // Keep plan validation consistent with valid_plan in mcc_agenda_board.py.
    const val STEP_CREATE = "mcc-agenda-step-create-1"
    const val STEP_EDIT = "mcc-agenda-step-edit-1"
    const val STEP_CANCEL = "mcc-agenda-step-cancel-1"
    const val PLAN_ORDER = "mcc-agenda-plan-order-1"
    const val PLAN_PROPOSE = "mcc-agenda-plan-propose-1"
    const val PLAN_ACCEPT = "mcc-agenda-plan-accept-1"
    const val STEP_VERDICT = "mcc-agenda-step-verdict-1"
    const val STEP_VERDICT_V2 = "mcc-agenda-step-verdict-2"
    internal const val CRITERIA_REVISION_TOP = 9_007_199_254_740_991L
    internal val SUBMISSION_ID = Regex("[A-Za-z0-9_.:-]{1,100}")
    const val MESSAGE = "mcc-agenda-message-1"
    /** 0.8.25: the user's answer to a request for his hands - he did it, or he will not. Like an
     *  answer to a question it names the list of the decisions file the phone saw, not the board */
    const val HANDS = "mcc-hands-answer-1"
    val HANDS_ACTIONS = listOf("done", "declined")
    private val HANDS_FIELDS = setOf("format", "event_id", "by", "at", "device", "hid", "action", "note", "seen_decisions_sha256")
    /** the eight requests of 0.8.25, each with the fields it carries besides the common ones */
    val PLAN_OWN = mapOf(
        STEP_CREATE to setOf("anchor", "seen_plan_revision", "parent", "place", "ref", "title", "passport", "executor", "deadline"),
        STEP_EDIT to setOf("anchor", "step", "seen_passport_sha256", "set"),
        STEP_CANCEL to setOf("anchor", "step", "seen_plan_revision", "mode"),
        PLAN_ORDER to setOf("anchor", "seen_plan_revision", "parent", "order"),
        PLAN_PROPOSE to setOf("anchor", "seen_item_sha256", "hint"),
        PLAN_ACCEPT to setOf("anchor", "seen_plan_revision", "action"),
        STEP_VERDICT to setOf("anchor", "step", "seen_status", "action", "note"),
        STEP_VERDICT_V2 to setOf("anchor", "step", "seen_status", "action", "note",
            "seen_submission_id", "seen_criteria_revision"),
        MESSAGE to setOf("anchor", "step", "intent", "text"))
    val PASSPORT_TEXTS = listOf("goal", "method", "inputs", "expected", "accept")
    val STEP_SET = PASSPORT_TEXTS.toSet() + setOf("title", "human_accept", "executor", "deadline")
    /** where a new step stands: right after the current one, at the end, before the step it names, or first in the plan */
    val STEP_PLACES = listOf("current", "end", "before", "urgent")
    /** Step cancellation modes leave the assignee's current turn running. */
    val CANCEL_MODES = listOf("finish_current", "hand_in", "stop_now")
    /** the statuses of a step the user can judge */
    val VERDICT_SEEN = listOf(AgendaStep.SUBMITTED, AgendaStep.DONE_CLAIMED)

    /** Version 0.8.23 computers accept these requests without advertising a format list. */
    val BOARD_0823 = setOf(MOVE, KIND, DISPATCH, DEADLINE, CLOSE, CREATE)
    val DECISIONS_0823 = setOf(DECISION)
    /** the formats the list of questions answers for; every other one is the board's */
    val OF_DECISIONS = setOf(DECISION, RULES, HANDS)
    /** the words of an action the computer does not apply: the refusal of the request and the sign under its button */
    const val UNSUPPORTED = "The computer does not support this yet"
    /** the shape of a format's name in the computer's list of formats */
    val FORMAT = Regex("(?:mcc|agenda)-[a-z0-9-]+-[0-9]+")
    /** the computer names at most this many formats */
    const val FORMATS_LIMIT = 40

    const val NONE = "none"
    val SEAL_ACTIONS = listOf("resume", "revert", "stop")
    /** a dispatch names at most this many marked items */
    const val ANCHORS_LIMIT = 50
    /** the bridge takes a request of at most this many base64 signs */
    const val PAYLOAD_LIMIT = 16000

    private val COMMON = setOf("format", "event_id", "by", "at", "device", "seen_source_commit")
    private val RULES_FIELDS = setOf("format", "event_id", "by", "at", "device", "seen_decisions_sha256", "enabled", "rules")
    private val ITEM = setOf("anchor", "seen_item_sha256")
    private val EVENT_ID = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
    private val DEVICE = Regex("[A-Za-z0-9_.:-]{1,100}")
    private val COMMIT = Regex("[0-9a-f]{40}")
    private val ANCHOR = Regex("[a-z0-9][a-z0-9-]*")

    /** who asks and when: the fields every request carries besides its own */
    data class Origin(val eventId: String, val device: String, val at: String)

    /** a pause until [to] (a time with its zone); null takes the pause off. [from]: the pause the board shows */
    fun pause(origin: Origin, commit: String, anchor: String, seen: String, from: String?, to: String?): JsonObject =
        check(buildJsonObject { common(PAUSE, origin, commit); item(anchor, seen); put("from", from ?: NONE); put("to", to ?: NONE) })

    fun plannedClose(origin: Origin, commit: String, anchor: String, seen: String, closeBinding: String): JsonObject =
        check(buildJsonObject {
            common(CLOSE_V2, origin, commit)
            item(anchor, seen)
            put("from", "open")
            put("to", "done")
            put("close_binding", closeBinding)
        })

    fun delete(origin: Origin, commit: String, anchor: String, seen: String): JsonObject =
        check(buildJsonObject { common(DELETE, origin, commit); item(anchor, seen); put("from", "open"); put("to", "deleted") })

    fun edit(origin: Origin, commit: String, anchor: String, seen: String, set: AgendaEdit): JsonObject =
        check(buildJsonObject { common(EDIT, origin, commit); item(anchor, seen); put("set", set.toJson()) })

    /** [action]: one of [SEAL_ACTIONS] */
    fun seal(origin: Origin, commit: String, anchor: String, seen: String, action: String): JsonObject =
        check(buildJsonObject { common(SEAL, origin, commit); item(anchor, seen); put("action", action) })

    /** a dispatch of the marked items only; [seenCount]: how many items of the automation the phone saw waiting */
    fun dispatch(origin: Origin, commit: String, seenCount: Int, anchors: List<String>): JsonObject =
        check(buildJsonObject {
            common(DISPATCH_MARKED, origin, commit); put("scope", "auto"); put("seen_count", seenCount)
            put("anchors", buildJsonArray { anchors.forEach { add(it) } })
        })

    fun settings(origin: Origin, commit: String, settings: AutomationSettings): JsonObject =
        check(buildJsonObject { common(SETTINGS, origin, commit); put("settings", settings.toJson()) })

    /** the whole set of auto-answer rules; like an answer to a question it names the list it was made on, not the board */
    fun rules(origin: Origin, seenDecisions: String, enabled: Boolean, rules: List<AutoAnswerRule>): JsonObject =
        check(buildJsonObject {
            put("format", RULES); put("event_id", origin.eventId); put("by", "user"); put("at", origin.at)
            put("device", origin.device); put("seen_decisions_sha256", seenDecisions); put("enabled", enabled)
            put("rules", buildJsonArray { rules.forEach { add(it.toJson()) } })
        })

    /** 0.8.25: a new step of a task's plan. [parent]: the step it stands under (null: the top level); [place]: one of
     *  [STEP_PLACES], and [ref] the step it stands before when the place is “before”. The computer writes the step into
     *  the plan: until its receipt the step is the user's proposal. */
    fun stepCreate(origin: Origin, commit: String, anchor: String, seenRevision: Int, parent: String?, place: String, ref: String?,
                   title: String, passport: StepPassport, executor: String?, deadline: String?): JsonObject =
        check(buildJsonObject {
            common(STEP_CREATE, origin, commit); put("anchor", anchor); put("seen_plan_revision", seenRevision)
            put("parent", parent ?: NONE); put("place", place); put("ref", ref ?: NONE); put("title", title)
            put("passport", passport.toJson()); put("executor", executor ?: NONE); put("deadline", deadline ?: NONE)
        })

    /** [seenPassport]: the fingerprint of the step's conditions the board showed */
    fun stepEdit(origin: Origin, commit: String, anchor: String, step: String, seenPassport: String, set: StepEdit): JsonObject =
        check(buildJsonObject {
            common(STEP_EDIT, origin, commit); put("anchor", anchor); put("step", step)
            put("seen_passport_sha256", seenPassport); put("set", set.toJson())
        })

    /** [mode]: one of [CANCEL_MODES] */
    fun stepCancel(origin: Origin, commit: String, anchor: String, step: String, seenRevision: Int, mode: String): JsonObject =
        check(buildJsonObject {
            common(STEP_CANCEL, origin, commit); put("anchor", anchor); put("step", step)
            put("seen_plan_revision", seenRevision); put("mode", mode)
        })

    /** the steps right under [parent] (null: the top level) in their new order */
    fun planOrder(origin: Origin, commit: String, anchor: String, seenRevision: Int, parent: String?, order: List<String>): JsonObject =
        check(buildJsonObject {
            common(PLAN_ORDER, origin, commit); put("anchor", anchor); put("seen_plan_revision", seenRevision)
            put("parent", parent ?: NONE); put("order", buildJsonArray { order.forEach { add(it) } })
        })

    /** Ask the lead chat for a step plan. [hint] may be empty. */
    fun planPropose(origin: Origin, commit: String, anchor: String, seen: String, hint: String): JsonObject =
        check(buildJsonObject { common(PLAN_PROPOSE, origin, commit); item(anchor, seen); put("hint", hint) })

    fun planAccept(origin: Origin, commit: String, anchor: String, seenRevision: Int, accept: Boolean): JsonObject =
        check(buildJsonObject {
            common(PLAN_ACCEPT, origin, commit); put("anchor", anchor); put("seen_plan_revision", seenRevision)
            put("action", if (accept) "accept" else "reject")
        })

    /** the acceptance of a step: [accept] confirms it, otherwise it goes back for rework and [note] says why */
    fun stepVerdict(origin: Origin, commit: String, anchor: String, step: String, seenStatus: String, accept: Boolean, note: String): JsonObject =
        check(buildJsonObject {
            common(STEP_VERDICT, origin, commit); put("anchor", anchor); put("step", step); put("seen_status", seenStatus)
            put("action", if (accept) "accept" else "rework"); put("note", note)
        })

    fun stepVerdictV2(origin: Origin, commit: String, anchor: String, step: String, submission: AgendaSubmission,
                      accept: Boolean, note: String): JsonObject = check(buildJsonObject {
        common(STEP_VERDICT_V2, origin, commit)
        put("anchor", anchor)
        put("step", step)
        put("seen_status", AgendaStep.SUBMITTED)
        put("seen_submission_id", submission.id)
        put("seen_criteria_revision", submission.criteriaRevision)
        put("action", if (accept) "accept" else "rework")
        put("note", strip(note))
    })

    /** a message to the executor of a task; [step]: the step it is about (null: the task); [intent]: one of
     *  [AgendaMessage.INTENTS]. It reaches the chat as a letter: it is not the user's order there. */
    fun message(origin: Origin, commit: String, anchor: String, step: String?, intent: String, text: String): JsonObject =
        check(buildJsonObject {
            common(MESSAGE, origin, commit); put("anchor", anchor); put("step", step ?: NONE); put("intent", intent); put("text", text)
        })

    /** the answer to a request for the user's hands: [done] says he did it, otherwise he will not; [note] may be empty */
    fun handsAnswer(origin: Origin, seenDecisions: String, hid: String, done: Boolean, note: String): JsonObject =
        check(buildJsonObject {
            put("format", HANDS); put("event_id", origin.eventId); put("by", "user"); put("at", origin.at)
            put("device", origin.device); put("hid", hid); put("action", if (done) "done" else "declined"); put("note", note)
            put("seen_decisions_sha256", seenDecisions)
        })

    private fun JsonObjectBuilder.common(format: String, origin: Origin, commit: String) {
        put("format", format); put("event_id", origin.eventId); put("by", "user"); put("at", origin.at)
        put("device", origin.device); put("seen_source_commit", commit)
    }

    private fun JsonObjectBuilder.item(anchor: String, seen: String) {
        put("anchor", anchor); put("seen_item_sha256", seen)
    }

    /** The bridge's valid_request for the formats of 0.8.24: the request itself when every rule holds, else a refusal
     *  with the reason in words. */
    fun check(event: JsonObject): JsonObject {
        val format = event.str("format")
        if (format == RULES) return checkRules(event)
        if (format in PLAN_OWN) return checkPlan(event)
        if (format == HANDS) return checkHands(event)
        val own = when (format) {
            PAUSE, DELETE -> ITEM + setOf("from", "to")
            CLOSE_V2 -> ITEM + setOf("from", "to", "close_binding")
            EDIT -> ITEM + "set"
            SEAL -> ITEM + "action"
            DISPATCH_MARKED -> setOf("scope", "seen_count", "anchors")
            SETTINGS -> setOf("settings")
            else -> throw IllegalArgumentException("Unknown request format")
        }
        require(event.keys == COMMON + own) { "Unexpected or missing request fields" }
        val at = origin(event)
        require(event.str("seen_source_commit")?.let { COMMIT.matches(it) } == true) { "Board revision cannot be used for this request" }
        if (ITEM.all { it in own }) require(event.str("anchor")?.let { ANCHOR.matches(it) } == true &&
            event.str("seen_item_sha256")?.let { OurAgendaSnapshot.sha.matches(it) } == true) { "Invalid task name or fingerprint" }
        when (format) {
            PAUSE -> {
                val from = event.str("from")
                val to = event.str("to")
                require(from != null && to != null && (from == NONE || moment(from) != null) && (to == NONE || moment(to) != null)) {
                    "A pause needs a time and time zone"
                }
                require(from != to) { if (to == NONE) "This task is not paused" else "The pause has not changed" }
                require(to == NONE || moment(to)!!.toInstant() > at.toInstant()) { "The pause must end in the future" }
            }
            CLOSE_V2 -> {
                require(event.str("from") == "open" && event.str("to") == "done") { "Invalid transition to closed" }
                require(event.str("close_binding")?.let { OurAgendaSnapshot.sha.matches(it) } == true) {
                    "Invalid closure reference"
                }
            }
            DELETE -> require(event.str("from") == "open" && event.str("to") == "deleted") { "Invalid deletion request" }
            EDIT -> checkEdit(event["set"])
            SEAL -> require(event.str("action") in SEAL_ACTIONS) { "Unknown seal action" }
            DISPATCH_MARKED -> {
                require(event.str("scope") == "auto" && (event.whole("seen_count") ?: -1L) >= 0L) { "Invalid distribution request" }
                val anchors = (event["anchors"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                require(anchors != null && anchors.isNotEmpty() && anchors.size <= ANCHORS_LIMIT && anchors.all { it != null && ANCHOR.matches(it) } &&
                    anchors.distinct().size == anchors.size) { "Select 1 to $ANCHORS_LIMIT distinct tasks" }
            }
            else -> AutomationSettings.parse(event["settings"] as? JsonObject ?: throw IllegalArgumentException("Missing automation settings"))
        }
        payload(event)
        return event
    }

    /** 0.8.25: the bridge's valid_plan - a request of a task's plan, of one of its steps, or a message to the executor */
    private fun checkPlan(event: JsonObject): JsonObject {
        val format = event.str("format")
        val own = PLAN_OWN[format] ?: throw IllegalArgumentException("Unknown request format")
        require(event.keys == COMMON + own) { "Unexpected or missing request fields" }
        origin(event)
        require(event.str("seen_source_commit")?.let { COMMIT.matches(it) } == true) { "Board revision cannot be used for this request" }
        require(event.str("anchor")?.let { ANCHOR.matches(it) } == true) { "Invalid task name" }
        if ("seen_plan_revision" in own) {
            val least = if (format == PLAN_ACCEPT) 1L else 0L
            require(event.whole("seen_plan_revision")?.let { it in least..AgendaPlan.REVISION_TOP } == true) {
                if (format == PLAN_ACCEPT) "There is no plan to accept yet" else "Invalid plan revision"
            }
        }
        if ("step" in own) require(stepOk(event.str("step")) || (format == MESSAGE && event.str("step") == NONE)) { "Invalid step name" }
        fun parentOk(): Boolean = event.str("parent").let { it == NONE || (stepOk(it) && it!!.count { c -> c == '/' } < 7) }
        fun executorOk(value: String?): Boolean = value == NONE || name(value, 80)
        fun deadlineOk(value: String?): Boolean = value == NONE || (value != null && moment(value) != null)
        when (format) {
            STEP_CREATE -> {
                require(parentOk()) { "The parent step is invalid or too deeply nested" }
                val place = event.str("place")
                val ref = event.str("ref")
                require(place in STEP_PLACES && (if (place == "before") stepOk(ref) else ref == NONE)) { "Invalid position for new step" }
                require(name(event.str("title"), 300)) { "Use one line of up to 300 characters for the step title" }
                val passport = event["passport"] as? JsonObject
                require(passport != null && (PASSPORT_TEXTS + "human_accept").containsAll(passport.keys) &&
                    PASSPORT_TEXTS.all { it !in passport || text(passport.str(it), 1000) } &&
                    ("human_accept" !in passport || passport.bool("human_accept") != null)) { "Each step condition must contain 1 to 1000 characters" }
                require(executorOk(event.str("executor"))) { "Use one line of up to 80 characters for the assignee" }
                require(deadlineOk(event.str("deadline"))) { "Unrecognized deadline" }
            }
            STEP_EDIT -> {
                require(event.str("seen_passport_sha256")?.let { OurAgendaSnapshot.sha.matches(it) } == true) { "Missing step conditions fingerprint" }
                val set = event["set"] as? JsonObject
                require(set != null && set.isNotEmpty() && STEP_SET.containsAll(set.keys)) { "Edit 1 to 9 step conditions" }
                require("title" !in set || name(set.str("title"), 300)) { "Use one line of up to 300 characters for the step title" }
                require(PASSPORT_TEXTS.all { it !in set || text(set.str(it), 1000, empty = true) } &&
                    ("human_accept" !in set || set.bool("human_accept") != null)) { "Use up to 1000 characters per step condition" }
                require("executor" !in set || executorOk(set.str("executor"))) { "Use one line of up to 80 characters for the assignee" }
                require("deadline" !in set || deadlineOk(set.str("deadline"))) { "Unrecognized deadline" }
            }
            STEP_CANCEL -> require(event.str("mode") in CANCEL_MODES) { "Unknown withdrawal method" }
            PLAN_ORDER -> {
                require(parentOk()) { "The parent step is invalid or too deeply nested" }
                val head = event.str("parent").let { if (it == NONE) "" else "$it/" }
                val order = (event["order"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                require(order != null && order.size in 2..AgendaPlan.STEPS_LIMIT && order.all { stepOk(it) } &&
                    order.distinct().size == order.size && order.all { it!!.startsWith(head) && '/' !in it.substring(head.length) }) {
                    "Order 2 to ${AgendaPlan.STEPS_LIMIT} distinct steps at the same level"
                }
            }
            PLAN_PROPOSE -> {
                require(event.str("seen_item_sha256")?.let { OurAgendaSnapshot.sha.matches(it) } == true) { "Invalid task name or fingerprint" }
                require(event.str("hint").let { it == "" || name(it, 500) }) { "Use one line of up to 500 characters for the plan hint" }
            }
            PLAN_ACCEPT -> require(event.str("action") in listOf("accept", "reject")) { "Unknown reply to plan" }
            STEP_VERDICT, STEP_VERDICT_V2 -> {
                val action = event.str("action")
                val statuses = if (format == STEP_VERDICT_V2) listOf(AgendaStep.SUBMITTED) else VERDICT_SEEN
                require(event.str("seen_status") in statuses && action in listOf("accept", "rework")) { "This step cannot be accepted right now" }
                if (format == STEP_VERDICT_V2) {
                    require(action == "rework") { "This format supports returning a step for revision" }
                    require(event.str("at")?.let(::moment)?.offset?.totalSeconds == 0) { "Decision time must be in UTC" }
                    require(event.str("note")?.none(Char::isISOControl) == true) { "The reason contains a control character" }
                    require(event.str("seen_submission_id")?.let(SUBMISSION_ID::matches) == true &&
                        event.whole("seen_criteria_revision")?.let { it in 1L..CRITERIA_REVISION_TOP } == true) { "Cannot determine submission revision" }
                }
                val note = event.str("note")
                require((note == "" && action == "accept") || name(note, 500)) {
                    if (note == "") "Describe what to revise" else "Use one line of up to 500 characters for the comment"
                }
            }
            else -> {
                val intent = event.str("intent")
                require(intent in AgendaMessage.INTENTS) { "Unknown message type" }
                require(text(event.str("text"), 1000, empty = intent != NONE)) {
                    if (event.str("text") == "") "Enter a message" else "Messages can contain up to 1000 characters"
                }
            }
        }
        payload(event)
        return event
    }

    /** the name of a step in its plan (the bridge's step_ok) */
    internal fun stepOk(value: String?): Boolean = value != null && AgendaStep.ID.matches(value)

    /** 0.8.25: the bridge's valid_hands */
    private fun checkHands(event: JsonObject): JsonObject {
        require(event.keys == HANDS_FIELDS) { "Unexpected or missing request fields" }
        origin(event)
        require(event.str("hid")?.let { HandRequest.ID.matches(it) } == true) { "Invalid request ID" }
        require(event.str("seen_decisions_sha256")?.let { OurAgendaSnapshot.sha.matches(it) } == true) { "Missing question list fingerprint" }
        require(event.str("action") in HANDS_ACTIONS) { "Unknown reply to request" }
        require(event.str("note").let { it == "" || name(it, 500) }) { "Use one line of up to 500 characters for the comment" }
        payload(event)
        return event
    }

    private fun checkRules(event: JsonObject): JsonObject {
        require(event.keys == RULES_FIELDS) { "Unexpected or missing request fields" }
        origin(event)
        require(event.str("seen_decisions_sha256")?.let { OurAgendaSnapshot.sha.matches(it) } == true) { "Missing question list fingerprint" }
        require(event.bool("enabled") != null) { "Automatic reply setting is missing" }
        AutoAnswerRule.parseSet(event["rules"])
        payload(event)
        return event
    }

    /** event_id, by, device and at of every request; the moment of the request */
    private fun origin(event: JsonObject): OffsetDateTime {
        require(event.str("event_id")?.let { EVENT_ID.matches(it) } == true) { "Invalid request ID" }
        require(event.str("by") == "user" && event.str("device")?.let { DEVICE.matches(it) } == true) { "Invalid request source" }
        return event.str("at")?.let(::moment) ?: throw IllegalArgumentException("Requests need a time and time zone")
    }

    /** the set of a correction: one to five of the task's fields, each by its rule (the bridge's own checks) */
    internal fun checkEdit(field: JsonElement?) {
        val set = field as? JsonObject
        require(set != null && set.isNotEmpty() && AgendaEdit.KEYS.containsAll(set.keys)) { "Edit 1 to 5 task fields" }
        if ("title" in set) require(line(set.str("title"), 300)) { "Use one line of up to 300 characters for the title" }
        if ("details" in set) require(line(set.str("details"), 1000, empty = true)) { "Use up to 1000 characters for details" }
        if ("product" in set) require(set.str("product") == NONE || line(set.str("product"), 60)) { "Use one line of up to 60 characters for the product" }
        if ("chat" in set) require(set.str("chat") == NONE || line(set.str("chat"), 80)) { "Use one line of up to 80 characters for the chat" }
        if ("deadline" in set) require(set.str("deadline").let { it == NONE || (it != null && moment(it) != null) }) { "Unrecognized deadline" }
    }

    /** a time with its zone, as the request and the board carry it; null: not one */
    internal fun moment(value: String): OffsetDateTime? = runCatching { OffsetDateTime.parse(value) }.getOrNull()

    /** signs as the bridge counts them (Python's len): a sign outside the basic plane is one, not two */
    internal fun signs(value: String): Int = value.codePointCount(0, value.length)

    /** Python's str.strip(): the bridge trims with it, so the phone trims by the same list of spaces */
    fun strip(value: String): String = value.trim { space(it) }

    /** the signs Python's str.isspace() names, by their code points (written as numbers: none of them is visible) */
    private fun space(c: Char): Boolean = when (c.code) {
        in 0x09..0x0D, in 0x1C..0x20, 0x85, 0xA0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
        else -> false
    }

    /** A sign a reader of the Agenda's file ends a row at (the bridge's breaks_row; Python's str.splitlines(): LF, CR,
     *  VT, FF, FS, GS, RS, NEL, the line separator and the paragraph separator), or another control sign; a tab stays.
     *  One such sign inside a title made a second row of its tail, and no reader could read the file after it
     *  (measured on the computer side). The signs are named by their numbers: none of them is visible. */
    fun breaksRow(c: Char): Boolean =
        (c.code < 0x20 && c.code != 0x09) || c.code == 0x7F || c.code == 0x85 || c.code == 0x2028 || c.code == 0x2029

    /** one line of text for the Agenda's file (the bridge's line_ok): trimmed, no sign that ends a row, no comment marks */
    private fun line(value: String?, limit: Int, empty: Boolean = false): Boolean =
        value != null && value == strip(value) && (empty || value.isNotEmpty()) && signs(value) <= limit &&
            value.none { breaksRow(it) } && "<!--" !in value && "-->" !in value

    /** a chat's name as data (the bridge's name_ok): one trimmed line, not empty */
    internal fun name(value: String?, limit: Int): Boolean =
        value != null && value == strip(value) && value.isNotEmpty() && signs(value) <= limit && value.none { breaksRow(it) }

    /** a text of a step or of a message (the bridge's text_ok): trimmed, of at most [limit] signs; a line feed is the
     *  only sign that ends a row it may hold. [empty]: the empty string holds too */
    internal fun text(value: String?, limit: Int, empty: Boolean = false): Boolean =
        value != null && value == strip(value) && (empty || value.isNotEmpty()) && signs(value) <= limit &&
            value.none { it != '\n' && breaksRow(it) }

    /** The request's bytes as the bridge writes them (mcc_agenda_board.encoded): keys in alphabetical order, nothing
     *  between the elements, UTF-8 with letters as they are, a line feed at the end. */
    fun bytes(event: JsonObject): ByteArray =
        StringBuilder().also { write(event, it) }.append('\n').toString().toByteArray(Charsets.UTF_8)

    /** what the app hands to the bridge: [bytes] in base64url without padding, at most [PAYLOAD_LIMIT] signs */
    fun payload(event: JsonObject): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(event))
        .also { require(it.length <= PAYLOAD_LIMIT) { "Request is too large to send" } }

    private fun write(e: JsonElement, out: StringBuilder) {
        when (e) {
            is JsonObject -> {
                out.append('{')
                e.keys.sorted().forEachIndexed { i, key ->
                    if (i > 0) out.append(',')
                    quote(key, out); out.append(':'); write(e.getValue(key), out)
                }
                out.append('}')
            }
            is JsonArray -> {
                out.append('[')
                e.forEachIndexed { i, value -> if (i > 0) out.append(','); write(value, out) }
                out.append(']')
            }
            is JsonNull -> out.append("null")
            is JsonPrimitive -> if (e.isString) quote(e.content, out) else out.append(e.content.toLongOrNull()?.toString() ?: e.content)
        }
    }

    private const val HEX = "0123456789abcdef"

    /** a JSON string as Python's json.dumps(ensure_ascii=False) writes it: seven short escapes, the other controls as \u00xx */
    private fun quote(s: String, out: StringBuilder) {
        out.append('"')
        for (c in s) when (c) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            '\b' -> out.append("\\b")
            '\u000C' -> out.append("\\f")
            else -> if (c < ' ') out.append("\\u00").append(HEX[c.code shr 4]).append(HEX[c.code and 15]) else out.append(c)
        }
        out.append('"')
    }
}

/** a JSON string and nothing else; no exception: the caller names the refusal */
internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** a JSON true or false and nothing else */
internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

/** a whole JSON number and nothing else (not a text of digits, not a fraction, not true or false) */
internal fun JsonObject.whole(key: String): Long? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toLongOrNull()
