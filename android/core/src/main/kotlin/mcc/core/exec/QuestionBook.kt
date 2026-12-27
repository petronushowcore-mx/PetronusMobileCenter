package mcc.core.exec

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Phone copy of a notification question. Timestamps are epoch milliseconds. [prev] preserves state during
 * sending. Older servers support affirmative replies only.
 */
data class QuestionRecord(
    val questionId: String, val captureId: String, val planSha: String, val wording: Int, val wordingsMax: Int,
    val title: String, val question: String, val brief: String, val summary: String, val text: String,
    val askedUtc: String?, val expiresAt: Long, val state: QState = QState.OPEN, val seq: Long = 0,
    val reminders: Int = 0, val until: Long? = null, val prev: QState? = null, val sendingAt: Long? = null,
    val sendingAct: String? = null, val generation: Int? = null, val release: String? = null,
    val sendingUntil: Long? = null, val sendingWording: Int? = null, val bindsQuestionId: Boolean = false,
    val readbackReady: Boolean = false, val postponementN: Int = 0, val taskId: String? = null,
)

/**
 * Track questions by question_id. New questions supersede older ones for the same task. Keep closed questions
 * briefly to handle old notification taps.
 */
class QuestionBook(records: Collection<QuestionRecord> = emptyList()) {
    private val map = LinkedHashMap<String, QuestionRecord>()
    private var seq = 0L

    init {
        records.sortedBy { it.seq }.forEach { map[it.questionId] = it }
        seq = records.maxOfOrNull { it.seq } ?: 0L
    }

    /** [record]: what to post now (null: nothing - answered, older, or waiting for MCC's reply); [staled]: became STALE */
    data class Recorded(val record: QuestionRecord?, val staled: List<QuestionRecord>)

    val all: List<QuestionRecord> get() = map.values.toList()
    fun get(qid: String): QuestionRecord? = map[qid]
    /** the newest question of [capture] ([NEWER]): the one its notification shows */
    fun current(capture: String): QuestionRecord? = map.values.filter { it.captureId == capture }.maxWithOrNull(NEWER)

    /** a fresh notice ([Notice.answerableAt] checked by the caller): a new question, or a newer wording of an open one;
     *  the question keeps the release its notice came with (a newer wording without one keeps the question's) */
    fun record(n: Notice, nowMs: Long): Recorded {
        val qid = n.questionId ?: return NONE
        val cap = n.target ?: return NONE
        val sha = n.planSha ?: return NONE
        val w = n.wording ?: 1
        val old = map[qid]
        if (old != null) {
            if (old.state.isFinal || old.captureId != cap || old.planSha != sha || w < old.wording) return NONE
            if (old.taskId != null && n.taskId != null && n.taskId != old.taskId) return NONE
            val upd = old.copy(wording = w, wordingsMax = n.wordingsMax ?: old.wordingsMax, title = n.title, text = n.text,
                question = n.question ?: old.question, brief = n.brief ?: old.brief, summary = n.summary ?: old.summary,
                expiresAt = expiresMs(n) ?: old.expiresAt, release = n.release ?: old.release, bindsQuestionId = old.bindsQuestionId || n.bindsQuestionId,
                taskId = old.taskId ?: n.taskId)
            map[qid] = upd
            return Recorded(upd.takeIf { it.state == QState.OPEN }, emptyList())
        }
        val fresh = QuestionRecord(qid, cap, sha, w, n.wordingsMax ?: 1, n.title, n.question.orEmpty(), n.brief.orEmpty(),
            n.summary.orEmpty(), n.text, n.askedUtc, expiresMs(n) ?: nowMs, seq = seq + 1, generation = n.planGeneration,
            release = n.release, bindsQuestionId = n.bindsQuestionId, taskId = n.taskId)
        // an older question read after a newer one of the same task never takes its place (an equal one: the one read last)
        val cur = current(cap)
        if (cur != null && NEWER.compare(cur, fresh) > 0) return NONE
        seq = fresh.seq
        val staled = map.values.filter { it.captureId == cap && !it.state.isFinal }
            .map { it.copy(state = QState.STALE, prev = null, sendingAt = null, sendingAct = null, sendingUntil = null, sendingWording = null) }
        staled.forEach { map[it.questionId] = it }
        map[qid] = fresh
        trim()
        return Recorded(fresh, staled)
    }

    /** A persisted, unresolved send remains claimed until its outcome has been reconciled with MCC. */
    fun claim(qid: String, act: QuestionRules.Act, nowMs: Long, until: Long? = null): QuestionRules.Claim {
        val q = map[qid] ?: return QuestionRules.Claim.STALE
        val claim = QuestionRules.claim(q.state)
        if (claim == QuestionRules.Claim.GO) map[qid] = q.copy(state = QState.SENDING, prev = q.state,
            sendingAt = nowMs, sendingAct = act.wire, sendingUntil = until, sendingWording = q.wording, readbackReady = false)
        return claim
    }

    /** The transport completed without evidence of the result. Permit readback immediately, keeping the claim. */
    fun unknown(qid: String): QuestionRecord? = map[qid]?.takeIf { it.state == QState.SENDING }?.let {
        it.copy(readbackReady = true).also { pending -> map[qid] = pending }
    }

    /** MCC answered, or the send failed: the question moves to [state]; POSTPONED keeps [until]; SENDING is left */
    fun settle(qid: String, state: QState, until: Long? = null, postponementN: Int? = null): QuestionRecord? = map[qid]?.let { q ->
        q.copy(state = state, readbackReady = false, postponementN = postponementN ?: q.postponementN, until = if (state == QState.POSTPONED) (until ?: q.until) else null, prev = null, sendingAt = null,
            sendingAct = null, sendingUntil = null, sendingWording = null).also { map[qid] = it }
    }

    /** The next wording for the same plan. */
    fun reworded(qid: String, wording: Int, text: String): QuestionRecord? = map[qid]?.takeIf { wording > it.wording }?.let { q ->
        q.copy(wording = wording, text = text, state = QState.OPEN, prev = null, sendingAt = null, sendingAct = null, sendingUntil = null, sendingWording = null).also { map[qid] = it }
    }

    /** a reminder is shown: one more counted, the question is open again */
    fun reminded(qid: String): QuestionRecord? = map[qid]?.let { q ->
        q.copy(reminders = q.reminders + 1, state = QState.OPEN, until = null).also { map[qid] = it }
    }

    /** the user answered the plan in the app: its current question, if still open here, is closed */
    fun closeFor(capture: String, state: QState): QuestionRecord? =
        current(capture)?.takeIf { !it.state.isFinal }?.let { settle(it.questionId, state) }

    fun postponed(): List<QuestionRecord> = map.values.filter { it.state == QState.POSTPONED && it.until != null }

    /** the open ones and the newest [KEEP] answered ones are kept */
    private fun trim() {
        map.values.filter { it.state.isFinal }.sortedByDescending { it.seq }.drop(KEEP).forEach { map.remove(it.questionId) }
    }

    fun toJson(): String = buildJsonObject {
        put("format", FORMAT)
        putJsonArray("questions") {
            map.values.forEach { q ->
                addJsonObject {
                    put("question_id", q.questionId); put("capture_id", q.captureId); put("plan_sha", q.planSha)
                    put("task_id", q.taskId)
                    put("wording", q.wording); put("wordings_max", q.wordingsMax); put("title", q.title); put("question", q.question)
                    put("brief", q.brief); put("summary", q.summary); put("text", q.text); put("asked_utc", q.askedUtc)
                    put("expires_at", q.expiresAt); put("state", q.state.name); put("seq", q.seq); put("reminders", q.reminders)
                    put("until", q.until); put("prev", q.prev?.name); put("sending_at", q.sendingAt); put("sending_act", q.sendingAct)
                    put("generation", q.generation); put("release", q.release); put("binds_question_id", q.bindsQuestionId)
                    put("sending_until", q.sendingUntil); put("sending_wording", q.sendingWording)
                    put("readback_ready", q.readbackReady); put("postponement_n", q.postponementN)
                }
            }
        }
    }.toString()

    companion object {
        const val FORMAT = "mcc-app-questions-1"
        /** Keep recently closed questions for stale notification taps. */
        const val KEEP = 50
        private val NONE = Recorded(null, emptyList())
        /** which question of one task is newer: MCC's plan generation (two plans of one second keep their order
         *  whatever order they are read in), then the time MCC asked it, then the order this phone read them */
        private val NEWER: Comparator<QuestionRecord> = compareBy<QuestionRecord>({ it.generation ?: 0 }, { it.askedUtc ?: "" }, { it.seq })

        fun expiresMs(n: Notice): Long? = mcc.core.time.MccTime.parse(n.expiresUtc)?.toEpochMilli()

        /** an unreadable file is an empty book: an old tap then finds no question and sends nothing */
        fun fromJson(s: String): QuestionBook = runCatching {
            val o = Json.parseToJsonElement(s) as JsonObject
            QuestionBook(((o["questions"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { (it as? JsonObject)?.let(::rec) })
        }.getOrElse { QuestionBook() }

        private fun rec(o: JsonObject): QuestionRecord? {
            fun s(k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun l(k: String): Long? = (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
            fun st(k: String): QState? = s(k)?.let { n -> QState.entries.firstOrNull { it.name == n } }
            val qid = s("question_id") ?: return null
            val cap = s("capture_id") ?: return null
            val sha = s("plan_sha") ?: return null
            val exp = l("expires_at") ?: return null
            return QuestionRecord(qid, cap, sha, l("wording")?.toInt() ?: 1, l("wordings_max")?.toInt() ?: 1, s("title").orEmpty(),
                s("question").orEmpty(), s("brief").orEmpty(), s("summary").orEmpty(), s("text").orEmpty(), s("asked_utc"), exp,
                st("state") ?: QState.CLOSED, l("seq") ?: 0L, l("reminders")?.toInt() ?: 0, l("until"), st("prev"), l("sending_at"),
                s("sending_act"), l("generation")?.toInt(), s("release"), l("sending_until"), l("sending_wording")?.toInt(),
                (o["binds_question_id"] as? JsonPrimitive)?.let { !it.isString && it.content == "true" } == true,
                (o["readback_ready"] as? JsonPrimitive)?.let { !it.isString && it.content == "true" } == true, l("postponement_n")?.toInt() ?: 0, s("task_id"))
        }
    }
}
