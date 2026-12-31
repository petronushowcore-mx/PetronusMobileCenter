package mcc.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.Instant
import mcc.app.notify.QuestionCenter.Layout
import mcc.core.exec.QState
import mcc.core.exec.QuestionRules

/**
 * push buttons “Postpone” and “Back” in the shade: they only redraw the question notification (the postpone options, or the
 * question again), so they need no unlock and answer nothing. Choosing an option is an activity (QuestionAnswerActivity,
 * unlock first). NOT exported: only this app's own PendingIntents reach it.
 */
class QuestionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext as? MccApp ?: return
        val qid = intent.getStringExtra(QuestionAnswerActivity.EXTRA_QID) ?: return
        val q = app.questions.store.get(qid)?.takeIf { it.captureId == intent.getStringExtra(QuestionAnswerActivity.EXTRA_CAPTURE) } ?: return
        if (app.questions.store.current(q.captureId)?.questionId != qid || q.state != QState.OPEN) return
        val now = Instant.now()
        val zone = app.questions.zone()
        val expires = Instant.ofEpochMilli(q.expiresAt)
        // Show the question again if less than a minute remains or all reminders have been used.
        // with the reason, nothing else changes (the question ends at its door or by its alarm, not here)
        if (intent.action == ACTION_PICKER && (!QuestionRules.postponeLeft(q.reminders) || QuestionRules.options(now, zone, expires).isEmpty())) {
            app.questions.show(q, Layout.QUESTION, mcc.app.programs.Language.resource(ctx, R.string.q_no_postpone, QuestionRules.shortTime(expires, now, zone))); return
        }
        when (intent.action) {
            ACTION_PICKER -> app.questions.show(q, Layout.PICKER)
            ACTION_BACK -> app.questions.show(q, Layout.QUESTION)
        }
    }

    companion object {
        const val ACTION_PICKER = "mcc.app.internal.QUESTION_PICKER"
        const val ACTION_BACK = "mcc.app.internal.QUESTION_BACK"
    }
}

/**
 * push buttons: the reminder of a postponed plan question (AlarmManager, inexact, RTC_WAKEUP). NOT exported. At most
 * QuestionRules.MAX_REMINDERS, never after the question expires; BootReceiver arms them again after a reboot.
 */
class QuestionAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ACTION_REMIND) return
        val app = ctx.applicationContext as? MccApp ?: return
        val qid = intent.getStringExtra(QuestionAnswerActivity.EXTRA_QID) ?: return
        app.questions.remind(qid, System.currentTimeMillis())
    }

    companion object {
        const val ACTION_REMIND = "mcc.app.internal.QUESTION_REMIND"
    }
}
