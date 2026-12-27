package mcc.core.agenda

import java.time.Instant
import kotlinx.serialization.json.*

/**
 * A chat's choice question from board/decisions.json. The computer filters addresses and paths ahead of time.
 * Answer by option position. Withheld questions require an answer in the originating chat.
 */
private val recommendedMark = Regex("\\(recommended\\)", RegexOption.IGNORE_CASE)

data class DecisionOption(val label: String, val description: String) {
    /** the chat named this option its recommendation (AskUserQuestion puts it first with such a mark) */
    val recommended get() = recommendedMark.containsMatchIn(label)
}
data class DecisionQuestion(val question: String, val header: String, val multiSelect: Boolean, val options: List<DecisionOption>)
data class DecisionItem(val qid: String, val client: String, val chat: String, val askedAt: String?, val expiresAt: String?,
                        val questions: List<DecisionQuestion>, val withheld: Boolean,
                        val anchor: String? = null, val sourceChat: String? = null, val answerIn: String? = null,
                        val answerState: String? = null, val operatorWait: String? = null,
                        val operatorSummary: String? = null) {
    val windowEnd: Instant? get() = expiresAt?.let { OurAgendaRequests.moment(it)?.toInstant() }

    /** Only the published list decides whether a question remains open. Expiry changes the place to answer. */
    fun allowsPhoneAnswer(now: Instant): Boolean = !withheld && answerState == null && operatorWait != "not_waiting" && answerIn != "source" &&
        (expiresAt == null || windowEnd?.isAfter(now) == true)

    val sourceName: String? get() = sourceChat ?: chat.takeIf { !withheld && it.isNotBlank() }
}

/** 0.8.24: a closed question of the history: who closed it ([BY]), the text of its first question after
 *  the filter, the chosen labels (null: not known or none) and, for an auto-answer, the rule it was given under. */
data class DecisionRecord(val qid: String, val client: String, val chat: String, val closedAt: String, val by: String,
                          val summary: String?, val choice: List<String>?, val rule: String?) {
    companion object {
        const val PHONE = "user-phone"
        const val CHAT = "user-chat"
        const val AUTO = "auto"
        const val EXPIRED = "expired"
        val BY = setOf(PHONE, CHAT, AUTO, EXPIRED)
        /** the list of questions carries at most this many closed ones */
        const val LIMIT = 50
        const val SUMMARY_SIGNS = 200
    }
}

/** a kind of question the auto-answer never takes, whatever the rules: its name and its words */
data class AutoAnswerNever(val id: String, val label: String)

/** how an auto-answer is signed on the computer: the scheme, the key and the revision of the user's rules, as the
 *  computer names it (a number, or a name: the computer side names a revision by the request that set the rules) */
data class AutoAnswerSignature(val scheme: String, val keyId: String, val policyRevision: String) {
    companion object {
        const val REVISION_SIGNS = 200
    }
}

/** where an auto-answer is recorded on the computer, and how many answers the record still has room for */
data class AutoAnswerLedger(val scheme: String, val version: String, val capacityLeft: Int)

/** 0.8.24: the auto-answer as the computer holds it. It is off until the user turns it on from the phone.
 *  [kinds]: the kinds of questions the computer can answer; [never]: the fixed list it always leaves to the user;
 *  [rulesEvent]: the request that set the rules; [last]: the time of the last auto-answer. */
data class AutoAnswerState(val supported: Boolean, val enabled: Boolean = false, val kinds: List<String> = emptyList(),
                           val rules: List<AutoAnswerRule> = emptyList(), val rulesSetAt: String? = null,
                           val rulesEvent: String? = null, val never: List<AutoAnswerNever> = emptyList(),
                           val answeredToday: Int? = null, val last: String? = null,
                           val signature: AutoAnswerSignature? = null, val ledger: AutoAnswerLedger? = null,
                           val note: String? = null) {
    /** the kinds of questions a rule may name here: those the computer can answer and the phone can ask for */
    val ruleKinds: List<String> get() = AutoAnswerRule.KINDS.filter { it in kinds }
}

data class OurAgendaDecisions(val generatedAt: String, val items: List<DecisionItem>, val withheldCount: Int, val sha256: String,
                              // 0.8.24: the closed questions (null: the computer sends no history), the
                              // auto-answer (null: the computer has none) and the request formats the computer applies
                              val history: List<DecisionRecord>? = null, val auto: AutoAnswerState? = null,
                              val formats: List<String>? = null,
                              // 0.8.25: what the chats ask the user to do with his own hands, and the
                              // requests that are closed. A mistake in either list does not refuse the file (the chats'
                              // questions stay in sight): the lists are then empty and handsError holds the refusal code
                              val hands: List<HandRequest> = emptyList(), val handsHistory: List<HandRecord> = emptyList(),
                              val handsError: String? = null) {
    /** 0.8.24: whether the computer applies this request about questions. A computer that names no
     *  formats is one of 0.8.23 and applies only the answer; one that names them applies exactly those */
    fun supports(format: String): Boolean = formats?.contains(format) ?: (format in OurAgendaRequests.DECISIONS_0823)

    private val byAnchor = items.filter { it.anchor != null }.groupBy { it.anchor }

    fun forCard(card: OurAgendaItem): List<DecisionItem> =
        if (card.withheld || card.anchorAmbiguous || card.anchor == null) emptyList() else byAnchor[card.anchor].orEmpty()

    companion object {
        const val FORMAT = "mcc-decisions-1"
        val qid = Regex("q-\\d{8}T\\d{6}-[0-9a-f]{6}")
        /** the kind of chat (its client) is data from the computer; the phone checks only its form */
        private val clientForm = AutoAnswerRule.CLIENT
        private val eventId = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")

        private fun history(field: JsonElement?): List<DecisionRecord>? {
            if (field == null || field == JsonNull) return null
            val rows = field as? JsonArray ?: throw IllegalArgumentException("Invalid question history")
            require(rows.size <= DecisionRecord.LIMIT) { "Question history exceeds ${DecisionRecord.LIMIT} entries" }
            return rows.map { row ->
                val r = row as? JsonObject ?: throw IllegalArgumentException("Invalid question history entry")
                val id = r.text("qid")
                require(id != null && qid.matches(id)) { "Invalid question ID in history" }
                val client = r.text("client")
                require(client != null && clientForm.matches(client)) { "Invalid chat type in history" }
                val closedAt = r.time("closed_at") ?: throw IllegalArgumentException("History entry missing closing time")
                val by = r.text("by")
                require(by != null && by in DecisionRecord.BY) { "Unknown question closer" }
                val summary = r.text("summary")
                require(summary == null || OurAgendaRequests.signs(summary) <= DecisionRecord.SUMMARY_SIGNS) { "Question text in history is too long" }
                val rule = r.text("rule")
                require(rule == null || AutoAnswerRule.ID.matches(rule)) { "Invalid rule name in history" }
                DecisionRecord(id, client, r.text("chat").orEmpty(), closedAt, by, summary, r.names("choice"), rule)
            }
        }

        private fun auto(field: JsonElement?): AutoAnswerState? {
            if (field == null || field == JsonNull) return null
            val o = field as? JsonObject ?: throw IllegalArgumentException("Invalid automatic reply status")
            val supported = o.bool("supported") ?: throw IllegalArgumentException("The computer did not report whether it supports automatic replies")
            fun present(key: String) = o[key] != null && o[key] != JsonNull
            fun count(key: String): Int? = o.number(key)?.also { require(it >= 0) { "Invalid number $key" } }
            fun part(key: String): JsonObject? = if (!present(key)) null else
                o[key] as? JsonObject ?: throw IllegalArgumentException("Invalid field $key")
            // 0.8.27: a field that is absent or null makes its part hollow - read as no part at all
            fun absent(from: JsonObject, key: String) = from[key] == null || from[key] == JsonNull
            fun word(from: JsonObject, key: String): String = from.text(key)?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Invalid field $key")
            val enabled = if (present("enabled")) o.bool("enabled") ?: throw IllegalArgumentException("Invalid enabled flag") else false
            val event = o.text("rules_event")
            require(event == null || eventId.matches(event)) { "Invalid rules request ID" }
            val never = if (!present("never")) emptyList<AutoAnswerNever>() else
                (o["never"] as? JsonArray ?: throw IllegalArgumentException("Invalid never list")).map { row ->
                    val n = row as? JsonObject ?: throw IllegalArgumentException("Invalid never list entry")
                    AutoAnswerNever(word(n, "id"), word(n, "label"))
                }
            // the time of the last auto-answer: a time with its zone, or a record that carries it as `at` (the computer
            // side sends the record: the time, the question and the rule); both are read, anything else is refused
            val last = when (val field = o["last"]) {
                is JsonObject -> field.text("at")?.takeIf { OurAgendaRequests.moment(it) != null }
                    ?: throw IllegalArgumentException("Invalid last timestamp")
                else -> o.time("last")
            }
            // the revision of the rules: a number from zero up, or a name of one line (the computer side names the
            // revision by the request that set the rules); it is only shown, so both forms are read
            fun revision(s: JsonObject): String {
                val field = s["policy_revision"] as? JsonPrimitive
                val value = when {
                    field == null || field is JsonNull -> null
                    field.isString -> field.content.takeIf { it.isNotBlank() && it == OurAgendaRequests.strip(it) &&
                        OurAgendaRequests.signs(it) <= AutoAnswerSignature.REVISION_SIGNS && it.none { c -> OurAgendaRequests.breaksRow(c) } }
                    else -> field.intOrNull?.takeIf { it >= 0 }?.toString()
                }
                return value ?: throw IllegalArgumentException("Invalid policy_revision")
            }
            return AutoAnswerState(supported, enabled, o.names("kinds").orEmpty(),
                if (present("rules")) AutoAnswerRule.parseSet(o["rules"]) else emptyList(),
                o.time("rules_set_at"), event, never, count("answered_today"), last,
                part("signature")?.let { s -> if (absent(s, "key_id") || absent(s, "policy_revision")) null
                    else AutoAnswerSignature(word(s, "scheme"), word(s, "key_id"), revision(s)) },
                part("ledger")?.let { l -> if (absent(l, "version") || absent(l, "capacity_left")) null
                    else AutoAnswerLedger(word(l, "scheme"), word(l, "version"),
                    l.number("capacity_left")?.takeIf { it >= 0 } ?: throw IllegalArgumentException("Invalid capacity_left")) },
                o.text("note"))
        }

        /** Strict, like the board: a malformed list is refused whole, never shown in part. [sha256]: of these bytes. */
        fun parse(text: String, sha256: String): OurAgendaDecisions {
            require(OurAgendaSnapshot.sha.matches(sha256)) { "Missing question list fingerprint" }
            val doc = Json.parseToJsonElement(text).jsonObject
            require(doc.text("format") == FORMAT) { "Invalid question list format" }
            val generated = doc.text("generated_at") ?: error("Missing question list timestamp")
            Instant.parse(generated)
            val rows = doc.getValue("items").jsonArray
            require(doc.number("count") == rows.size) { "Incomplete question list" }
            val items = rows.map { row ->
                val r = row.jsonObject
                val id = r.text("qid") ?: error("Missing question ID")
                require(qid.matches(id)) { "Invalid question ID" }
                val client = r.text("client") ?: error("Missing chat for question")
                require(clientForm.matches(client)) { "Invalid chat type" }
                val anchor = r.text("anchor")?.also { require(OurAgendaSnapshot.anchorForm.matches(it)) { "Invalid question anchor" } }
                val source = r.text("source_chat")?.also { require(it.isNotBlank() && it == it.trim() &&
                    OurAgendaRequests.signs(it) <= 80 && it.none { c -> OurAgendaRequests.breaksRow(c) }) { "Invalid source chat name" } }
                val route = r.text("answer_in")?.also { require(it == "mcc" || it == "source") { "Invalid reply destination" } }
                val wait = r.text("operator_wait")?.also {
                    require(it == "waiting" || it == "not_waiting") { "Invalid waiting state" }
                }
                if (r["withheld"] == JsonPrimitive(true)) {
                    require(r["questions"] == null) { "Hidden question contains text" }
                    return@map DecisionItem(id, client, "", r.text("asked_at"), r.text("expires_at"), emptyList(), withheld = true,
                        anchor = anchor, sourceChat = source, answerIn = route,
                        operatorWait = wait.takeUnless { r["answer_state"] == JsonPrimitive("recorded") })
                }
                val answerState = r.text("answer_state")?.also {
                    require(it == "recorded" && route == "source") { "Invalid state for submitted reply" }
                }
                val summary = r.text("operator_summary")?.takeIf { it.isNotBlank() && it.none(OurAgendaRequests::breaksRow) }
                val questions = r.getValue("questions").jsonArray.map { q ->
                    val o = q.jsonObject
                    val text = o.text("question") ?: error("Missing question text")
                    require(text.isNotBlank()) { "Empty question" }
                    val options = o.getValue("options").jsonArray.map { opt ->
                        val p = opt.jsonObject
                        DecisionOption(p.text("label") ?: error("Missing option"), p.text("description").orEmpty())
                    }
                    require(options.size in 1..16 && options.all { it.label.isNotBlank() }) { "Invalid answer options" }
                    val multi = (o["multiSelect"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: false
                    DecisionQuestion(text, o.text("header").orEmpty(), multi, options)
                }
                require(questions.size in 1..4) { "Invalid question count" }
                DecisionItem(id, client, r.text("chat").orEmpty(), r.text("asked_at"), r.text("expires_at"), questions, withheld = false,
                    anchor = anchor, sourceChat = source, answerIn = route, answerState = answerState,
                    operatorWait = wait, operatorSummary = summary)
            }
            require(items.map { it.qid }.distinct().size == items.size) { "Duplicate question ID" }
            require(doc.number("withheld_count") == items.count { it.withheld }) { "Incorrect hidden question count" }
            // 0.8.24: the three are optional; what is there is read as strictly as the questions
            val hands = AgendaParts.hands(doc["hands"])
            val closed = AgendaParts.handsHistory(doc["hands_history"])
            return OurAgendaDecisions(generated, items, items.count { it.withheld }, sha256,
                history(doc["history"]), auto(doc["auto"]), doc.formats(),
                hands = hands.first, handsHistory = closed.first, handsError = hands.second ?: closed.second)
        }
    }
}
