package mcc.app.notify

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Job
import mcc.app.QuestionAlarmReceiver
import mcc.app.QuestionAnswerActivity
import mcc.app.R
import mcc.app.data.ExecRepository
import mcc.core.exec.ExecLabels
import mcc.core.exec.ExecReply
import mcc.core.exec.Execution
import mcc.core.exec.Notice
import mcc.core.exec.NotifyIds
import mcc.core.exec.QState
import mcc.core.exec.QuestionRecord
import mcc.core.exec.QuestionRules
import mcc.core.exec.QuestionRules.Act
import mcc.core.mcc.MccResult

/**
 * push buttons: the plan question answered from the notification (Yes / No collapsed; + Postpone / Rephrase expanded).
 * MccApp.postNotice sends a bound plan question here only when the phone has a secure lock; every other notice stays
 * Notifier.execNotice. Here: the store, one command per answer (through ExecRepository), what MCC's reply does to the
 * notification, the postpone alarm and its reminders. The answer buttons start QuestionAnswerActivity (unlock first);
 * “Postpone” and “Back” only redraw (QuestionReceiver); a reminder is QuestionAlarmReceiver.
 */
class QuestionCenter(private val ctx: Context, private val notifier: Notifier, private val exec: ExecRepository, val store: QuestionStore,
                     private val setAlarm: (Long, PendingIntent) -> Unit = { at, intent ->
                         ctx.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
                     }) {
    enum class Layout { QUESTION, PICKER, SENDING, RESULT }

    /** the last answer sent: its job ends with MCC's reply */
    @Volatile var lastSend: Job? = null
        private set

    /** the times are shown and computed in MCC's zone, else the phone's */
    fun zone(): ZoneId = QuestionRules.zone(exec.tz.value?.tz)

    /** a fresh [Notice.answerable] notice: an expired or malformed one goes as every other notice (no answer buttons) */
    @Synchronized fun post(n: Notice): Boolean {
        val now = Instant.now()
        if (!n.answerableAt(now)) return notifier.execNotice(n)
        val r = store.record(n, now.toEpochMilli()) ?: return false
        r.staled.forEach { cancelAlarm(it.questionId) }
        val q = r.record ?: return true
        // MCC's last status of the task (read after the app's own answer) already answers this plan: nothing to ask.
        // Remove superseded questions from the notification shade. Only one notification belongs to each task.
        if (answeredInMcc(q)) {
            store.settle(q.questionId, QState.CLOSED)?.let { cancel(it) } ?: return false
            return true
        }
        return show(q, Layout.QUESTION, alert = true)
    }

    /** positive evidence only: the question of the plan in the task's last status is [q] itself, by question_id (a
     *  plan made again from the same files has the same sha and a new question), and has its answer (yes or no) or its plan
     *  ran; never “it is not waiting” (an old status must not silence a live question) */
    private fun answeredInMcc(q: QuestionRecord): Boolean = exec.statusOf(q.captureId)?.execution?.plan
        ?.let { p -> val pq = p.question; pq != null && pq.questionId == q.questionId && (pq.answered != null || p.executedUtc != null) } == true

    /** Answer buttons only with a secure lock screen (there the system unlocks before an answer); without one
     *  the question and its options are a line without buttons (the answer is in the task) */
    @Synchronized fun show(q: QuestionRecord, layout: Layout, line: String? = null, alert: Boolean = false, silent: Boolean = false): Boolean {
        val current = store.current(q.captureId) ?: return false
        if (current != q) return false
        if (layout == Layout.QUESTION || layout == Layout.PICKER) {
            if (q.state != QState.OPEN || expireIfDue(q, System.currentTimeMillis())) return false
        }
        return render(q, layout, line, alert, silent)
    }

    private fun render(q: QuestionRecord, layout: Layout, line: String?, alert: Boolean = false, silent: Boolean = false): Boolean {
        val secure = secure()
        val hideButtons = !secure && (layout == Layout.QUESTION || layout == Layout.PICKER)
        return notifier.questionPost(q, if (hideButtons) Layout.RESULT else layout, alert,
            if (hideButtons) mcc.app.programs.Language.resource(ctx, R.string.q_insecure) else line, Instant.now(), zone(), silent, secure)
    }

    private fun secure(): Boolean = (ctx.applicationContext as? mcc.app.MccApp)?.keyguardSecure() == true

    /** Claim the action, show sending immediately and update the notification from the MCC reply. */
    fun answer(q: QuestionRecord, act: Act, until: Instant?, wording: Int = q.wording): Job {
        store.get(q.questionId)?.takeIf { it.state == QState.SENDING }?.let { show(it, Layout.SENDING, mcc.app.programs.Language.resource(ctx, R.string.q_sending)) }
        val wire = until?.truncatedTo(ChronoUnit.SECONDS)?.toString()
        return exec.answerQuestion(q.captureId, act, q.planSha, wire, wording, questionId = q.questionId.takeIf { q.bindsQuestionId },
            expectedTaskId = q.taskId) { r -> onReply(q.questionId, act, until, r) }.also { lastSend = it }
    }

    /** MCC's reply (or the failure) to [act]: the question's new state and what the notification says */
    @Synchronized internal fun onReply(qid: String, act: Act, until: Instant?, r: MccResult<ExecReply<Execution>>) {
        val q = store.get(qid) ?: return
        // a newer question of the task came meanwhile (it is STALE now): the notification is the newer one's, left as it is
        if (store.current(q.captureId)?.questionId != qid) { cancelAlarm(qid); return }
        val rep = (r as? MccResult.Ok)?.value
        // MCC ran the plan but reported code 1 without a reason because some operations failed.
        val executed = rep?.value?.plan?.let { p -> p.sha256.startsWith(q.planSha) && (p.executedUtc != null || p.question?.answered?.answer == "yes") } == true
        // Answered meanwhile on this phone (in the app, or expired at a second tap): a refusal or a failure of this
        // answer changes nothing and draws nothing; MCC's done always counts
        if (q.state.isFinal && rep?.ok != true && !executed) return
        if (rep == null) {
            val pending = store.unknown(qid) ?: return
            show(pending, Layout.RESULT, mcc.app.programs.Language.resource(ctx, R.string.q_unknown))
            return
        }
        val before = if (q.state == QState.SENDING) q.prev ?: QState.OPEN else q.state
        val next = QuestionRules.after(act, rep.ok, rep.reason, before, executed)
        val line = rep.error?.takeIf { it.isNotBlank() }
        when {
            rep.ok && act == Act.REPHRASE -> reworded(q, rep)
            next == QState.POSTPONED -> {
                val confirmed = act == Act.POSTPONE && (rep.ok || rep.reason == "repeat")
                val serverN = rep.value?.plan?.question?.takeIf { confirmed && it.questionId == q.questionId }
                    ?.postponements?.maxByOrNull { it.n }?.takeIf { mcc.core.time.MccTime.parse(it.until) == until }?.n
                postponed(q, if (confirmed) until?.toEpochMilli() else q.until, if (rep.ok) null else line, serverN)
            }
            next == QState.YES -> result(store.settle(qid, next), if (rep.ok) mcc.app.programs.Language.resource(ctx, R.string.q_yes_done, ExecLabels.execStatus(rep.value?.status)) else mcc.app.programs.Language.resource(ctx, R.string.q_yes_partial))
            next == QState.NO -> result(store.settle(qid, next), mcc.app.programs.Language.resource(ctx, R.string.q_no_done))
            // If files change, use the service response to decide whether there is a new plan to approve.
            next == QState.STALE -> result(store.settle(qid, next), if (rep.reason == "plan_changed") line ?: mcc.app.programs.Language.resource(ctx, R.string.q_stale) else mcc.app.programs.Language.resource(ctx, R.string.q_stale))
            next == QState.CLOSED -> result(store.settle(qid, next), if (rep.reason == "not_waiting") mcc.app.programs.Language.resource(ctx, R.string.q_already) else line ?: mcc.app.programs.Language.resource(ctx, R.string.q_already))
            next == QState.EXPIRED -> result(store.settle(qid, next), mcc.app.programs.Language.resource(ctx, R.string.q_expired))
            else -> store.settle(qid, next, q.until)?.let { b ->
                val why = line ?: ExecLabels.fail(mcc.app.programs.Language.resource(ctx, R.string.q_title), null, rep.rc)
                if (b.state == QState.OPEN) show(b, Layout.QUESTION, why) else result(b, why)
            }
        }
    }

    /** MCC's next wording of the same plan comes in the reply: drawn at once, and its notice is not posted again */
    private fun reworded(q: QuestionRecord, rep: ExecReply<Execution>) {
        val pq = rep.value?.plan?.question
        val w = pq?.wordings?.maxByOrNull { it.n }
        val same = rep.value?.plan?.sha256?.startsWith(q.planSha) != false && (pq == null || pq.questionId == q.questionId)
        if (w != null && same && w.n > q.wording) {
            val r = store.reworded(q.questionId, w.n, w.text) ?: return
            if (show(r, Layout.QUESTION)) exec.markSeen(listOf("q:${r.questionId}#w${r.wording}"))
        } else store.settle(q.questionId, QState.OPEN)?.let { show(it, Layout.QUESTION, mcc.app.programs.Language.resource(ctx, R.string.q_rephrase_wait)) }
    }

    private fun postponed(q: QuestionRecord, untilMs: Long?, line: String?, serverN: Int?) {
        val p = store.settle(q.questionId, QState.POSTPONED, untilMs, serverN) ?: return
        val at = p.until ?: return
        if (expireIfDue(p, System.currentTimeMillis())) return
        val armed = arm(p.questionId, at)
        val time = QuestionRules.shortTime(Instant.ofEpochMilli(at), Instant.now(), zone())
        show(p, Layout.RESULT, if (!armed) mcc.app.programs.Language.resource(ctx, R.string.q_alarm_failed, time) else line ?: mcc.app.programs.Language.resource(ctx, R.string.q_postponed, time))
    }

    private fun result(q: QuestionRecord?, line: String) {
        q ?: return
        if (q.state.isFinal) cancelAlarm(q.questionId)
        show(q, Layout.RESULT, line)
    }

    /** the alarm of a postponed question: the question again with its four buttons, at most MAX_REMINDERS times, never
     *  after the question expires */
    @Synchronized fun remind(qid: String, now: Long): Boolean {
        val q = store.get(qid) ?: return false
        val at = q.until ?: return false
        if (q.state != QState.POSTPONED || store.current(q.captureId)?.questionId != qid) return false
        if (expireIfDue(q, now) || !QuestionRules.postponeLeft(q.reminders)) return false
        if (now < at) { arm(qid, at); return false }
        val shown = q.copy(reminders = q.reminders + 1, state = QState.OPEN, until = null)
        if (!render(shown, Layout.QUESTION, mcc.app.programs.Language.resource(ctx, R.string.q_reminder, shown.reminders, QuestionRules.MAX_REMINDERS), alert = true)) return false
        return store.reminded(qid) != null
    }

    private fun expireIfDue(q: QuestionRecord, now: Long): Boolean {
        if (now < q.expiresAt) return false
        store.settle(q.questionId, QState.EXPIRED)?.let { cancel(it) }
        return true
    }

    /** a tap on a question that expired meanwhile */
    @Synchronized fun expire(q: QuestionRecord) {
        if (store.current(q.captureId) != q || q.state.isFinal) return
        store.settle(q.questionId, QState.EXPIRED)?.let { cancelAlarm(it.questionId); show(it, Layout.RESULT, mcc.app.programs.Language.resource(ctx, R.string.q_expired)) }
    }

    /** after a reboot or an update the alarms are gone: every postponed question is armed again (no service).
     *  A reboot also empties the shade: each task's current OPEN question that has not expired is drawn again
     *  with its buttons, only with a secure lock screen (without one nothing: the answer is in the task), and without a
     *  sound: alert = false asks to alert only once, which a post into an emptied shade still is, so it is also silent */
    @Synchronized fun rearm() {
        val now = System.currentTimeMillis()
        restoreReminders(now, afterBoot = true)
        if (!secure()) return
        store.all().filter { it.state == QState.OPEN && now < it.expiresAt && store.current(it.captureId)?.questionId == it.questionId }
            .forEach { show(it, Layout.QUESTION, alert = false, silent = true) }
    }

    /** the user answered the plan in the app: the notification question of that task is closed */
    @Synchronized fun closeFor(capture: String, state: QState, answeredQuestionId: String?) {
        val current = store.current(capture) ?: return
        val final = if (answeredQuestionId != null) {
            if (current.questionId != answeredQuestionId) return
            state
        } else {
            // An older reply without a qid cannot identify a generation by capture or plan hash alone.
            if (!answeredInMcc(current)) return
            QState.CLOSED
        }
        store.closeFor(capture, final)?.let { cancel(it) }
    }

    /** No Termux call runs under the notification lock. Re-check the persisted attempt after each status read. */
    suspend fun reconcile() {
        val now = System.currentTimeMillis()
        val pending = store.all().filter { it.state == QState.SENDING && (it.readbackReady || now - (it.sendingAt ?: 0L) >= QuestionRules.SENDING_MAX_MS) }
        for (q in pending) {
            val status = exec.readQuestionStatus(q.captureId) ?: continue
            synchronized(this) {
                if (store.current(q.captureId) == q) recover(q, status)
            }
        }
        synchronized(this) {
            store.all().filter { it.state == QState.OPEN && store.current(it.captureId) == it && answeredInMcc(it) }
                .forEach { q -> store.settle(q.questionId, QState.CLOSED)?.let { cancel(it) } }
            restoreReminders(System.currentTimeMillis(), afterBoot = false)
        }
    }

    private fun recover(q: QuestionRecord, status: mcc.core.exec.ExecTask) {
        val plan = status.execution?.plan ?: return
        val pq = plan.question ?: return
        if (pq.questionId != q.questionId || !plan.sha256.startsWith(q.planSha)) return
        if (pq.answered != null || plan.executedUtc != null) {
            store.settle(q.questionId, QState.CLOSED)?.let { cancel(it) }
            return
        }
        if (expireIfDue(q, System.currentTimeMillis())) return
        if (q.sendingAct == Act.POSTPONE.wire) {
            val last = pq.postponements.maxByOrNull { it.n }
            val until = mcc.core.time.MccTime.parse(last?.until)?.toEpochMilli()
            // Before the attempted time was persisted, use the server's recording time and the attempt's wording.
            val sameAttempt = if (q.sendingUntil != null) until == q.sendingUntil else
                mcc.core.time.MccTime.parse(last?.ts)?.epochSecond?.let { it >= (q.sendingAt ?: Long.MAX_VALUE) / 1000 } == true
            if (last != null && last.wording == (q.sendingWording ?: q.wording) && until != null && sameAttempt) {
                store.settle(q.questionId, QState.POSTPONED, until, last.n)
                return
            }
        }
        if (q.sendingAct == Act.REPHRASE.wire) {
            val wording = pq.wordings.maxByOrNull { it.n }
            if (wording != null && wording.n > (q.sendingWording ?: q.wording)) {
                val restored = if (wording.n > q.wording) store.reworded(q.questionId, wording.n, wording.text)
                    else store.settle(q.questionId, QState.OPEN)
                restored?.let { show(it, Layout.QUESTION) }
                return
            }
        }
        val restored = store.settle(q.questionId, q.prev ?: QState.OPEN, q.until) ?: return
        if (restored.state == QState.OPEN) show(restored, Layout.QUESTION)
    }

    /** Alarm identity is the qid. A fresh read repairs a failed registration or retries one due, undelivered post. */
    private fun restoreReminders(now: Long, afterBoot: Boolean) {
        for (q in store.postponed()) {
            val at = q.until ?: continue
            if (expireIfDue(q, now) || !QuestionRules.postponeLeft(q.reminders)) continue
            if (at > now || afterBoot) arm(q.questionId, maxOf(at, now)) else remind(q.questionId, now)
        }
    }

    private fun cancel(q: QuestionRecord) {
        cancelAlarm(q.questionId)
        runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(NotifyIds.question(q.captureId)) }
    }

    private fun alarmIntent(qid: String): PendingIntent = PendingIntent.getBroadcast(ctx, 0,
        Intent(ctx, QuestionAlarmReceiver::class.java).setAction(QuestionAlarmReceiver.ACTION_REMIND)
            .putExtra(QuestionAnswerActivity.EXTRA_QID, qid).setIdentifier("q:$qid:alarm"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** inexact, so no exact-alarm permission: under Doze a reminder may come some minutes late */
    private fun arm(qid: String, at: Long): Boolean = runCatching { setAlarm(at, alarmIntent(qid)) }
        .onFailure { android.util.Log.w("MCC", "Reminder registration failed", it) }.isSuccess

    private fun cancelAlarm(qid: String) {
        runCatching { ctx.getSystemService(AlarmManager::class.java).cancel(alarmIntent(qid)) }
    }
}
