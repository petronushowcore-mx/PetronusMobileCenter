package mcc.app

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import java.time.Instant
import mcc.app.notify.QuestionCenter.Layout
import mcc.core.exec.Notice
import mcc.core.exec.QState
import mcc.core.exec.QuestionRules
import mcc.core.exec.QuestionRules.Act
import mcc.core.exec.QuestionRules.Claim
import mcc.core.mcc.MccMin

/**
 * push buttons: the one door for an answer from the plan question notification (Yes, No, a postpone time, Rephrase).
 * NOT exported, no UI (Theme.NoDisplay), no history, an empty task affinity of its own: it never brings the app forward
 * and never starts MainActivity (ActionTrampoline would: its default affinity is the app's task). The system starts it
 * from a notification button only after the phone is unlocked (finger, face, PIN); a cancelled unlock starts nothing,
 * and a phone that is still locked here is refused again.
 * Then one answer: the question must be the current one of its task with the same plan, not expired, not answered on
 * this phone (one claim per question, on disk before the command), and only then exactly one command leaves at once,
 * while this activity is on screen. MCC refuses an old plan and a second answer anyway (--plan, --by=user).
 * The server version attached to the question controls available actions. No, Postpone and Rephrase
 * require MccMin.EXEC_QUESTION or later. Approve also works on older servers.
 */
class QuestionAnswerActivity : Activity() {
    private enum class Refuse { BAD, INSECURE, LOCKED, UNKNOWN, STALE, EXPIRED, OLD_MCC, NO_POSTPONE, PAST, ALREADY, STORAGE }

    private val app get() = application as MccApp
    private val store get() = app.questions.store
    /** what the refusal line needs: the tapped task, question and answer (set as soon as the extras are valid) */
    private var tappedTask: String? = null
    private var tappedQuestion: String? = null
    private var tappedAct: Act? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        finishAndRemoveTask()
    }

    private fun handle(i: Intent?) {
        if (i?.action != ACTION_ANSWER) return
        val capture = i.getStringExtra(EXTRA_CAPTURE)?.takeIf { c -> runCatching { mcc.core.mcc.Validate.id(c) }.isSuccess } ?: return refuse(Refuse.BAD)
        val qid = i.getStringExtra(EXTRA_QID)?.takeIf { Notice.PQ_RX.matches(it) } ?: return refuse(Refuse.BAD)
        val sha = i.getStringExtra(EXTRA_SHA)?.takeIf { Notice.SHA16_RX.matches(it) } ?: return refuse(Refuse.BAD)
        val act = QuestionRules.act(i.getStringExtra(EXTRA_ACT)) ?: return refuse(Refuse.BAD)
        tappedTask = capture; tappedQuestion = qid; tappedAct = act
        // Without a secure lock screen, direct the user to the task to answer.
        if (!getSystemService(KeyguardManager::class.java).isDeviceSecure) return refuse(Refuse.INSECURE)
        if (getSystemService(KeyguardManager::class.java).isDeviceLocked) return refuse(Refuse.LOCKED)
        val q = store.get(qid)?.takeIf { it.captureId == capture } ?: return refuse(Refuse.UNKNOWN)
        if (store.current(capture)?.questionId != qid || q.planSha != sha) return refuse(Refuse.STALE)
        val now = Instant.now()
        val expires = Instant.ofEpochMilli(q.expiresAt)
        if (QuestionRules.expired(now, expires)) return refuse(Refuse.EXPIRED)
        // If the release is missing or too old, accept only the approval action.
        if (act != Act.YES && !MccMin.atLeast(q.release, MccMin.EXEC_QUESTION)) return refuse(Refuse.OLD_MCC)
        // Reject even a previously drawn postponement option after the final reminder.
        if (act == Act.POSTPONE && !QuestionRules.postponeLeft(q.reminders)) return refuse(Refuse.NO_POSTPONE)
        // a postpone option carries the time shown on it; a time that passed meanwhile brings the options back
        val until = if (act != Act.POSTPONE) null else i.getStringExtra(EXTRA_UNTIL)
            ?.let { u -> runCatching { Instant.parse(u) }.getOrNull() }?.let { QuestionRules.custom(it, now, expires) } ?: return refuse(Refuse.PAST)
        when (store.claim(qid, act, until?.toEpochMilli())) {
            Claim.GO -> Unit
            Claim.STORAGE_FAILED -> return refuse(Refuse.STORAGE)
            else -> return refuse(Refuse.ALREADY)
        }
        // “Rephrase” sends the wording the user saw (MCC's check-and-set); the other answers go to the plan sha
        app.questions.answer(store.get(qid) ?: q, act, until, if (act == Act.REPHRASE) i.getIntExtra(EXTRA_WORDING, q.wording) else q.wording)
    }

    /** nothing is sent; where it helps, the notification says why */
    private fun refuse(r: Refuse) {
        val c = app.questions
        val q = tappedQuestion?.let { store.get(it) }
        when (r) {
            Refuse.BAD, Refuse.UNKNOWN -> Unit
            Refuse.STORAGE -> q?.let { c.show(it, Layout.RESULT, getString(R.string.q_store_failed)) }
            Refuse.INSECURE -> q?.let { c.show(it, Layout.RESULT, getString(R.string.q_insecure)) }
            Refuse.NO_POSTPONE -> q?.takeIf { it.state == QState.OPEN }?.let { c.show(it, Layout.QUESTION,
                getString(R.string.q_no_postpone, QuestionRules.shortTime(Instant.ofEpochMilli(it.expiresAt), Instant.now(), c.zone()))) }
            // The options again only while a postponement is left; after the last reminder the question
            Refuse.LOCKED -> q?.takeIf { it.state == QState.OPEN }?.let { c.show(it,
                if (tappedAct == Act.POSTPONE && QuestionRules.postponeLeft(it.reminders)) Layout.PICKER else Layout.QUESTION, getString(R.string.q_locked)) }
            Refuse.OLD_MCC -> q?.takeIf { it.state == QState.OPEN }?.let { c.show(it, Layout.QUESTION, getString(R.string.q_old_mcc, MccMin.EXEC_QUESTION)) }
            // the task's current question (a newer plan) is shown again with the line; the old one is never answered
            Refuse.STALE -> tappedTask?.let { store.current(it) }?.takeIf { it.state == QState.OPEN }
                ?.let { c.show(it, Layout.QUESTION, getString(R.string.q_stale)) }
            Refuse.EXPIRED -> q?.let { c.expire(it) }
            Refuse.PAST -> q?.takeIf { it.state == QState.OPEN }?.let { c.show(it, Layout.PICKER, getString(R.string.q_past)) }
            Refuse.ALREADY -> q?.let { c.show(it, Layout.RESULT, getString(R.string.q_already)) }
        }
    }

    companion object {
        const val ACTION_ANSWER = "mcc.app.internal.QUESTION_ANSWER"
        const val EXTRA_CAPTURE = "mcc.q.capture"
        const val EXTRA_QID = "mcc.q.question"
        const val EXTRA_SHA = "mcc.q.plan"
        const val EXTRA_WORDING = "mcc.q.wording"
        const val EXTRA_ACT = "mcc.q.act"
        const val EXTRA_UNTIL = "mcc.q.until"
    }
}
