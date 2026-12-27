package mcc.app.debug.i18n

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import mcc.core.accept.UiYes

// Synthetic four-button approval dialog. Actions are Yes, No, Postpone and Rephrase.

/** Mock accepts the reply phrase only. Task text and rephrased content cannot enter the sink. */
interface ApprovalSink {
    fun approve(taskId: String, sha: String, source: UiYes.Source, input: UiYes.Input, phrase: String)
    fun reject(taskId: String, sha: String, source: UiYes.Source, input: UiYes.Input, phrase: String)
    fun postpone(taskId: String, sha: String, until: Instant)
    fun rephraseRequest(taskId: String, sha: String)
}

data class SinkEvent(val kind: String, val taskId: String, val sha: String, val until: Instant? = null,
                     val source: UiYes.Source? = null, val input: UiYes.Input? = null, val phrase: String = "")

/** Record mock app_action lines for tests that check for leaked text. */
class RecordingApprovalSink : ApprovalSink {
    val events = mutableListOf<SinkEvent>()
    override fun approve(taskId: String, sha: String, source: UiYes.Source, input: UiYes.Input, phrase: String) { events += SinkEvent("approve", taskId, sha, null, source, input, phrase) }
    override fun reject(taskId: String, sha: String, source: UiYes.Source, input: UiYes.Input, phrase: String) { events += SinkEvent("reject", taskId, sha, null, source, input, phrase) }
    override fun postpone(taskId: String, sha: String, until: Instant) { events += SinkEvent("postpone", taskId, sha, until) }
    override fun rephraseRequest(taskId: String, sha: String) { events += SinkEvent("rephrase_request", taskId, sha) }
    fun line(e: SinkEvent) = listOfNotNull(e.kind, e.taskId, e.sha, e.until?.toString(), e.source?.wire, e.input?.wire, e.phrase.takeIf { it.isNotEmpty() }).joinToString("|")
}

/** Synthetic task identity, content hash and dependencies. */
data class TaskRev(val id: String, val sha: String, val title: String, val dependsOn: Set<String> = emptySet())

const val UNSPECIFIED_MODEL_SOURCE = "unspecified"

/** A model explanation is bound to the task ID and digest. Its source may be undeclared. */
data class Rephrased(val taskId: String, val sha: String, val text: String, val modelSource: String = UNSPECIFIED_MODEL_SOURCE)

enum class QState { OPEN, POSTPONED, WAIT_REPHRASE, YES, NO, STALE, EXPIRED }

enum class Button { YES, NO, POSTPONE, REPHRASE }

class Question(val qid: String, val task: TaskRev, val createdAt: Instant) {
    var state: QState = QState.OPEN; internal set
    var until: Instant? = null; internal set
    var reminders: Int = 0; internal set
    var rephrased: Rephrased? = null; internal set
    /** Allow early replies to postponed questions. */
    val answerable get() = state == QState.OPEN || state == QState.POSTPONED || state == QState.WAIT_REPHRASE
    /** Show only these four actions while a question is open. */
    val buttons: List<Button> get() = if (answerable) Button.entries.toList() else emptyList()
    val isRephrased get() = rephrased != null
}

sealed class PostponeOption {
    object Hour : PostponeOption()
    object Evening : PostponeOption()
    object Tomorrow : PostponeOption()
    data class Custom(val at: Instant) : PostponeOption()
    object Default : PostponeOption()
}

/** Reject invalid source/input combinations and missing chat phrases. */
enum class Answer { ACCEPTED, STALE, NOT_OPEN, UNKNOWN, REFUSED_INPUT }
enum class Attach { ATTACHED, REFUSED_FOREIGN, REFUSED_STALE, REFUSED_NOT_REQUESTED, REFUSED_SOURCE }
enum class WriterView { APPLY, REJECTED, NO_ANSWER, WAITING }

interface Notifier { fun remind(qid: String, n: Int) }

class QuestionDesk(private val sink: ApprovalSink, val journal: QuestionJournal, private val zone: ZoneId = ZoneId.of("Europe/Warsaw"), private val notifier: Notifier? = null) {
    companion object {
        const val DEFAULT_POSTPONE_HOURS = 24L
        const val EVENING_HOUR = 19
        const val TOMORROW_HOUR = 9
        const val MAX_REMINDERS = 3
        const val EXPIRE_DAYS = 7L
    }
    private val qs = linkedMapOf<String, Question>(); private var seq = 0
    val all: List<Question> @Synchronized get() = qs.values.toList()
    @Synchronized fun get(qid: String): Question? = qs[qid]
    /** Latest question for a task. */
    @Synchronized fun current(taskId: String): Question? = qs.values.lastOrNull { it.task.id == taskId }

    /** Reuse an open question at the same revision. Invalidate it on a digest change. */
    @Synchronized fun ask(task: TaskRev, now: Instant): Question {
        current(task.id)?.let { c ->
            if (c.answerable && c.task.sha == task.sha) return c
            if (c.answerable) burn(c, now)
        }
        return Question("q-${++seq}", task, now).also { qs[it.qid] = it }
    }

    /** Replace the question whenever the task digest changes. */
    @Synchronized fun revise(task: TaskRev, now: Instant): Question = ask(task, now)

    private fun burn(q: Question, now: Instant) { q.state = QState.STALE; journal.record(q, JournalKind.STALE, now) }

    private fun check(qid: String, seenSha: String, now: Instant): Pair<Question?, Answer> {
        val q = qs[qid] ?: return null to Answer.UNKNOWN
        if (!q.answerable) return q to Answer.NOT_OPEN
        if (seenSha != q.task.sha) { burn(q, now); return q to Answer.STALE }
        return q to Answer.ACCEPTED
    }

    /** Bind approval to the original task ID and digest even when displaying an explanation. Buttons supply no phrase. */
    @Synchronized fun yes(qid: String, seenSha: String, now: Instant, source: UiYes.Source = UiYes.Source.BUTTON,
                          input: UiYes.Input = UiYes.Input.BUTTON, phrase: String = ""): Answer {
        val p = phraseOf(source, input, phrase) ?: return Answer.REFUSED_INPUT
        val (q, a) = check(qid, seenSha, now); if (a != Answer.ACCEPTED) return a
        q!!.state = QState.YES; sink.approve(q.task.id, q.task.sha, source, input, p); return a
    }
    @Synchronized fun no(qid: String, seenSha: String, now: Instant, source: UiYes.Source = UiYes.Source.BUTTON,
                         input: UiYes.Input = UiYes.Input.BUTTON, phrase: String = ""): Answer {
        val p = phraseOf(source, input, phrase) ?: return Answer.REFUSED_INPUT
        val (q, a) = check(qid, seenSha, now); if (a != Answer.ACCEPTED) return a
        q!!.state = QState.NO; sink.reject(q.task.id, q.task.sha, source, input, p); return a
    }

    /** Buttons have no phrase. Chat replies require a phrase and a non-button input method. */
    private fun phraseOf(source: UiYes.Source, input: UiYes.Input, phrase: String): String? = when (source) {
        UiYes.Source.BUTTON -> if (input == UiYes.Input.BUTTON && phrase.isEmpty()) "" else null
        UiYes.Source.CHAT_UI -> if (input != UiYes.Input.BUTTON) UiYes.capPhrase(phrase).takeIf { it.isNotBlank() } else null
    }

    fun untilOf(opt: PostponeOption, now: Instant): Instant? {
        val z = ZonedDateTime.ofInstant(now, zone)
        return when (opt) {
            PostponeOption.Hour -> now.plus(Duration.ofHours(1))
            PostponeOption.Default -> now.plus(Duration.ofHours(DEFAULT_POSTPONE_HOURS))
            PostponeOption.Evening -> { val e = z.toLocalDate().atTime(LocalTime.of(EVENING_HOUR, 0)).atZone(zone); (if (e.isAfter(z)) e else e.plusDays(1)).toInstant() }
            PostponeOption.Tomorrow -> LocalDate.from(z).plusDays(1).atTime(LocalTime.of(TOMORROW_HOUR, 0)).atZone(zone).toInstant()
            is PostponeOption.Custom -> opt.at.takeIf { it.isAfter(now) }
        }
    }

    /** Postponement is a separate state. Invalid dates return null. */
    @Synchronized fun postpone(qid: String, seenSha: String, opt: PostponeOption, now: Instant): Answer? {
        val until = untilOf(opt, now) ?: return null
        val (q, a) = check(qid, seenSha, now); if (a != Answer.ACCEPTED) return a
        q!!.state = QState.POSTPONED; q.until = until; sink.postpone(q.task.id, q.task.sha, until); return a
    }

    /** Send only a rephrase request with the task ID and digest. */
    @Synchronized fun rephrase(qid: String, seenSha: String, now: Instant): Answer {
        val (q, a) = check(qid, seenSha, now); if (a != Answer.ACCEPTED) return a
        q!!.state = QState.WAIT_REPHRASE; sink.rephraseRequest(q.task.id, q.task.sha); return a
    }

    /** Match the request, task and revision before displaying the model reply on the card. */
    @Synchronized fun attachRephrase(qid: String, r: Rephrased): Attach {
        val q = qs[qid] ?: return Attach.REFUSED_FOREIGN
        if (r.taskId != q.task.id) return Attach.REFUSED_FOREIGN
        if (q.state != QState.WAIT_REPHRASE) return Attach.REFUSED_NOT_REQUESTED
        if (r.sha != q.task.sha) return Attach.REFUSED_STALE
        if (r.modelSource != UNSPECIFIED_MODEL_SOURCE) return Attach.REFUSED_SOURCE
        q.rephrased = r; q.state = QState.OPEN; return Attach.ATTACHED
    }

    /** On wake-up, restore four actions and notify up to three times. Expire after seven days. */
    @Synchronized fun tick(now: Instant) {
        for (q in qs.values) {
            if (!q.answerable) continue
            if (!now.isBefore(q.createdAt.plus(Duration.ofDays(EXPIRE_DAYS)))) { q.state = QState.EXPIRED; journal.record(q, JournalKind.EXPIRED, now); continue }
            val u = q.until
            if (q.state == QState.POSTPONED && u != null && !now.isBefore(u) && q.reminders < MAX_REMINDERS) {
                q.reminders++; q.state = QState.OPEN; q.until = null; notifier?.remind(q.qid, q.reminders)
            }
        }
    }

    /** Postponed list and home counter. */
    @Synchronized fun postponed(): List<Question> = qs.values.filter { it.state == QState.POSTPONED }
    fun postponedCount(): Int = postponed().size

    /** Apply only explicit approval. Treat expiry as unanswered. */
    @Synchronized fun writerView(taskId: String): WriterView = when (current(taskId)?.state) {
        QState.YES -> WriterView.APPLY
        QState.NO -> WriterView.REJECTED
        QState.EXPIRED -> WriterView.NO_ANSWER
        else -> WriterView.WAITING
    }

    /** Block this task and its transitive dependents only. */
    @Synchronized fun blocked(tasks: Collection<TaskRev>): Set<String> {
        val roots = tasks.map { it.id }.filter { writerView(it) != WriterView.APPLY && current(it) != null }.toMutableSet()
        var grew = true
        while (grew) { grew = false; for (t in tasks) if (t.id !in roots && t.dependsOn.any { it in roots }) { roots += t.id; grew = true } }
        return roots
    }

    /** Reopening creates a new question against the latest digest. */
    @Synchronized fun raise(entry: JournalEntry, currentTask: TaskRev, now: Instant): Question? {
        if (entry.taskId != currentTask.id) return null
        return ask(currentTask, now)
    }

    /** Accept only the owner’s original chat input. A translated or stale message requires a fresh answer. */
    @Synchronized fun chatAnswer(chat: ChatState, msgId: String, now: Instant): Answer? {
        val own = chat.ownInput(msgId) ?: return null
        val qid = own.qid ?: return null
        val seen = own.seenSha ?: return null
        return when (AnswerClassifier.classifyChat(own.msg.text, own.uiLang)) {
            YesNo.YES -> yes(qid, seen, now, UiYes.Source.CHAT_UI, UiYes.Input.KEYBOARD, own.msg.text)
            YesNo.NO -> no(qid, seen, now, UiYes.Source.CHAT_UI, UiYes.Input.KEYBOARD, own.msg.text)
            YesNo.ASK -> null
        }
    }
}

/** Format postponement in the desk time zone and interface locale. */
fun localTimeText(at: Instant, lang: UiLang, zone: ZoneId = ZoneId.of("Europe/Warsaw")): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(Locale.forLanguageTag(lang.code)).withZone(zone).format(at)

