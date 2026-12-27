package mcc.app

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.KeyguardManager
import android.app.TimePickerDialog
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import mcc.app.notify.QuestionCenter.Layout
import mcc.core.exec.QState
import mcc.core.exec.QuestionRules

/** Private date and time pickers for a custom postponement from a notification. */
class QuestionTimeActivity : Activity() {
    private val app get() = application as MccApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val q = intent?.getStringExtra(QuestionAnswerActivity.EXTRA_QID)?.let { app.questions.store.get(it) }
        val now = Instant.now()
        val km = getSystemService(KeyguardManager::class.java)
        if (q == null || q.state != QState.OPEN || q.captureId != intent?.getStringExtra(QuestionAnswerActivity.EXTRA_CAPTURE) ||
            QuestionRules.expired(now, Instant.ofEpochMilli(q.expiresAt)) || !km.isDeviceSecure || km.isDeviceLocked) {
            finishAndRemoveTask(); return
        }
        val zone = app.questions.zone()
        // After the final reminder, show the question with an explanation and skip the time picker.
        if (!QuestionRules.postponeLeft(q.reminders)) {
            app.questions.show(q, Layout.QUESTION, getString(R.string.q_no_postpone, QuestionRules.shortTime(Instant.ofEpochMilli(q.expiresAt), now, zone)))
            finishAndRemoveTask(); return
        }
        val start = now.plusSeconds(3600).atZone(zone)
        val d = withHelp(DatePickerDialog(this, android.R.style.Theme_DeviceDefault_Dialog_Alert,
            { _, y, m, day -> pickTime(LocalDate.of(y, m + 1, day), zone, start.hour) }, start.year, start.monthValue - 1, start.dayOfMonth), help = "task.question_time")
        d.datePicker.minDate = now.toEpochMilli()
        d.datePicker.maxDate = maxOf(q.expiresAt, now.toEpochMilli())
        d.setOnCancelListener { finishAndRemoveTask() }
        d.show()
    }

    private fun pickTime(date: LocalDate, zone: ZoneId, hour: Int) {
        val t = withHelp(TimePickerDialog(this, android.R.style.Theme_DeviceDefault_Dialog_Alert,
            { _, h, min -> send(date.atTime(h, min).atZone(zone).toInstant()) }, hour, 0, true), help = "task.question_time")
        t.setOnCancelListener { finishAndRemoveTask() }
        t.show()
    }

    /** The help button opens [help] in MainActivity and closes the system dialog. */
    private fun <D : AlertDialog> withHelp(d: D, help: String): D = d.apply {
        setButton(DialogInterface.BUTTON_NEUTRAL, "?") { _, _ ->
            app.v080.openHelp(help)
            startActivity(Intent(this@QuestionTimeActivity, MainActivity::class.java).setAction(MainActivity.ACTION_SHOW)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finishAndRemoveTask()
        }
    }

    /** the same door as every answer: QuestionAnswerActivity, in a task of its own */
    private fun send(at: Instant) {
        startActivity(Intent(this, QuestionAnswerActivity::class.java).setAction(QuestionAnswerActivity.ACTION_ANSWER).putExtras(intent)
            .putExtra(QuestionAnswerActivity.EXTRA_ACT, QuestionRules.Act.POSTPONE.wire)
            .putExtra(QuestionAnswerActivity.EXTRA_UNTIL, at.truncatedTo(ChronoUnit.SECONDS).toString())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finishAndRemoveTask()
    }
}
