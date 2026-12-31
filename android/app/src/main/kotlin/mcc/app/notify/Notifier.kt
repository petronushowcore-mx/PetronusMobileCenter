package mcc.app.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import mcc.app.MainActivity
import mcc.app.QuestionAnswerActivity
import mcc.app.R
import mcc.app.audio.RecordingService
import mcc.core.exec.NotifyIds
import mcc.core.exec.QuestionRecord
import mcc.core.exec.QuestionRules
import mcc.core.mcc.CaptureItem
import mcc.core.mcc.NotifyText
import mcc.core.mcc.RuText

class Notifier(private val ctx: Context) {
    private val nm = ctx.getSystemService(NotificationManager::class.java)

    fun createChannels() {
        nm.createNotificationChannels(listOf(
            NotificationChannel(CH_REC, mcc.app.programs.Language.resource(ctx, R.string.ch_recording), NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(CH_SAVED, mcc.app.programs.Language.resource(ctx, R.string.ch_saved), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(CH_ANSWER, mcc.app.programs.Language.resource(ctx, R.string.ch_answer), NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(CH_EXEC, mcc.app.programs.Language.resource(ctx, R.string.ch_exec), NotificationManager.IMPORTANCE_HIGH),
            // Use a dedicated vault channel controlled by Android and keep private content off the lock screen.
            vaultChannel(CH_VAULT, mcc.app.programs.Language.resource(ctx, R.string.ch_vault)),
            // Fallback channel when the primary channel is disabled or muted.
            vaultChannel(CH_VAULT_2, mcc.app.programs.Language.resource(ctx, R.string.ch_vault_2)),
            // Create the service channel before the service first starts.
            mcc.app.service.MccService.serviceChannel(ctx),
        ))
    }

    private fun openApp(action: String, req: Int): PendingIntent = PendingIntent.getActivity(ctx, req,
        Intent(ctx, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun recording(): Notification {
        val stop = PendingIntent.getService(ctx, 11, RecordingService.intent(ctx, RecordingService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(ctx, CH_REC)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(mcc.app.programs.Language.resource(ctx, R.string.notification_recording, mcc.app.programs.Language.resource(ctx, R.string.app_name)))
            .setContentText("Tap Stop when finished")
            .setOngoing(true)
            .setContentIntent(openApp(MainActivity.ACTION_SHOW, 10))
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun canPost() = Build.VERSION.SDK_INT < 33 ||
        ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun captureSaved(item: CaptureItem?, said: String?) {
        if (!canPost()) return
        val m = NotifyText.saved(item, said)   // Redact idea text.
        nm.notify(ID_SAVED, Notification.Builder(ctx, CH_SAVED)
            .setSmallIcon(R.drawable.ic_notify).setContentTitle(m.title).setContentText(RuText.clean(m.text))
            .setStyle(Notification.BigTextStyle().bigText(RuText.clean(m.big)))
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setAutoCancel(true).setContentIntent(openApp(MainActivity.ACTION_SHOW_RESULT, 12)).build())
    }

    fun needsAnswer(item: CaptureItem, said: String?) {
        if (!canPost()) return
        val m = NotifyText.answer(item, said)  // Redact idea text.
        nm.notify(ID_ANSWER, Notification.Builder(ctx, CH_ANSWER)
            .setSmallIcon(R.drawable.ic_notify).setContentTitle(m.title).setContentText(RuText.clean(m.text))
            .setStyle(Notification.BigTextStyle().bigText(RuText.clean(m.big)))
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setAutoCancel(true).setContentIntent(openApp(MainActivity.ACTION_SHOW_RESULT, 13)).build())
    }

    fun failed(message: String) {
        if (!canPost()) return
        nm.notify(ID_FAILED, Notification.Builder(ctx, CH_ANSWER)   // Use a separate ID to preserve the saved notification.
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(mcc.app.programs.Language.resource(ctx, R.string.notification_capture_failed, mcc.app.programs.Language.resource(ctx, R.string.app_name)))
            .setContentText(RuText.clean(message)).setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_SECRET)          // Keep error text off the lock screen.
            .setContentIntent(openApp(MainActivity.ACTION_SHOW, 14)).build())
    }

    /** Notify on each incorrect vault password using the available channel and track unseen alerts. */
    private fun vaultChannel(id: String, name: String) = NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH).apply {
        setBypassDnd(true); lockscreenVisibility = Notification.VISIBILITY_PUBLIC; enableVibration(true); enableLights(true)
    }
    private fun chOn(id: String) = nm.getNotificationChannel(id)?.importance.let { it != null && it != NotificationManager.IMPORTANCE_NONE }
    private fun dndBlocks() = nm.currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }
    private fun bypass(id: String) = nm.getNotificationChannel(id)?.canBypassDnd() == true
    /** Resolve the current vault notification route. */
    fun vaultRoute(): mcc.core.ideas.VaultAlert.Route = runCatching {
        mcc.core.ideas.VaultAlert.route(nm.areNotificationsEnabled() && canPost(), chOn(CH_VAULT), chOn(CH_VAULT_2), bypass(CH_VAULT), dndBlocks())
    }.getOrDefault(mcc.core.ideas.VaultAlert.Route.IN_APP_ONLY)
    /** Tell the user when system alerts are disabled or muted. */
    fun vaultDegraded(): Boolean = runCatching { mcc.core.ideas.VaultAlert.degraded(vaultRoute(), dndBlocks(), bypass(CH_VAULT)) }.getOrDefault(true)

    /** Count every unseen event. Claim system delivery only after a successful post to an active route. */
    fun vaultWrongPassword(): Boolean = run {
        runCatching { createChannels() }
        // Keep the unread count even when all notifications are off.
        runCatching { mcc.core.ideas.VaultAlert.Unseen(java.io.File(ctx.noBackupFilesDir, UNSEEN_FILE)).add() }
        val ch = if (vaultRoute() == mcc.core.ideas.VaultAlert.Route.FALLBACK) CH_VAULT_2 else CH_VAULT
        val route = vaultRoute()
        runCatching { nm.notify(ID_VAULT_FAIL, Notification.Builder(ctx, ch)
            .setCategory(Notification.CATEGORY_ALARM).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(mcc.app.programs.Language.resource(ctx, R.string.notification_vault_title, mcc.app.programs.Language.resource(ctx, R.string.app_name)))
            .setContentText(mcc.core.ideas.VaultAttempts.NOTICE).setStyle(Notification.BigTextStyle().bigText(mcc.core.ideas.VaultAttempts.NOTICE))
            .setAutoCancel(true).setContentIntent(openApp(MainActivity.ACTION_SHOW, 15)).build()) }.isSuccess && route != mcc.core.ideas.VaultAlert.Route.IN_APP_ONLY
    }

    /** one notification per new mcc-notify-1 item; the tap opens that task (its question / “Done”) */
    fun execNotice(n: mcc.core.exec.Notice): Boolean {
        if (!canPost() || !nm.areNotificationsEnabled() || !chOn(CH_EXEC)) return false
        val target = n.captureId ?: n.taskId ?: return false
        val id = mcc.core.exec.NotifyDedupe.androidId(n)
        val open = PendingIntent.getActivity(ctx, id, Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_TASK)
            .putExtra(MainActivity.EXTRA_TASK, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = RuText.clean(n.text)
        val b = Notification.Builder(ctx, CH_EXEC)
            .setSmallIcon(R.drawable.ic_notify).setContentTitle(RuText.clean(n.title.ifBlank { if (n.isQuestion) "Agent question" else "Action required" }))
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setVisibility(Notification.VISIBILITY_SECRET)   // the agent's question is not shown on the lock screen, as the others
            .setAutoCancel(true).setContentIntent(open)
        // MCC offers confirm (label “Confirm”) for done_pending_confirm: “Done” opens the task and runs confirm --by=user
        if (n.offersConfirmation) {
            // “Done” acts for the user, so it goes to the non-exported ActionTrampoline, not to the exported MainActivity
            val done = PendingIntent.getActivity(ctx, id + 1, Intent(ctx, mcc.app.ActionTrampoline::class.java).setAction(mcc.app.ActionTrampoline.ACTION_DONE)
                .putExtra(MainActivity.EXTRA_TASK, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(Notification.Action.Builder(null, "Done", done).build())
        }
        nm.notify(id, b.build())
        return true
    }

    // ---- push buttons: the plan question answered from the notification ------------------------------------------------
    /** one button of the question notification: the view it sits on, its text and what it starts */
    data class QButton(val viewId: Int, val label: String, val intent: PendingIntent)
    /** the buttons of the collapsed ([small]) and of the expanded ([big]) view */
    data class QButtons(val small: List<QButton>, val big: List<QButton>)

    /** Notification actions show the plan, postponement options, sending state and result. */
    fun questionPost(q: QuestionRecord, layout: QuestionCenter.Layout, alert: Boolean, line: String?, now: Instant, zone: ZoneId,
                     silent: Boolean = false, secure: Boolean = ctx.getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure): Boolean {
        if (!canPost() || !nm.areNotificationsEnabled() || !chOn(CH_EXEC)) return false
        val title = RuText.clean(q.title.ifBlank { mcc.app.programs.Language.resource(ctx, R.string.q_title) })
        val picker = layout == QuestionCenter.Layout.PICKER
        val text = RuText.clean(line ?: if (picker) mcc.app.programs.Language.resource(ctx, R.string.q_picker) else q.brief.ifBlank { q.question })
        val buttons = questionButtons(q, layout, now, zone)
        val b = Notification.Builder(ctx, CH_EXEC)
            .setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text)
            .setVisibility(if (secure) Notification.VISIBILITY_PUBLIC else Notification.VISIBILITY_SECRET)
            .setLocalOnly(true).setOnlyAlertOnce(!alert).setAutoCancel(false).setContentIntent(openQuestionTask(q))
        if (silent) b.setGroup(SILENT_GROUP).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        // collapsed: what will be done stays in sight before any answer; a status line goes to the expanded view
        val brief = if (picker) text else RuText.clean(q.brief.ifBlank { q.question })
        when (layout) {
            QuestionCenter.Layout.QUESTION, QuestionCenter.Layout.PICKER -> b.setStyle(Notification.DecoratedCustomViewStyle())
                .setCustomContentView(smallView(title, brief, buttons.small))
                .setCustomBigContentView(bigView(q, picker, title, line, buttons.big, now, zone))
                .setTimeoutAfter((q.expiresAt - now.toEpochMilli()).coerceAtLeast(1000L))
            QuestionCenter.Layout.SENDING -> b.setStyle(Notification.BigTextStyle().bigText(text)).setTimeoutAfter(QuestionRules.SENDING_MAX_MS)
            QuestionCenter.Layout.RESULT -> b.setStyle(Notification.BigTextStyle().bigText(text)).setTimeoutAfter(QuestionRules.RESULT_MS)
                .setAutoCancel(true)
        }
        return runCatching { nm.notify(NotifyIds.question(q.captureId), b.build()) }.isSuccess
    }

    /** what each button of the question notification starts; [questionPost] draws exactly these */
    fun questionButtons(q: QuestionRecord, layout: QuestionCenter.Layout, now: Instant, zone: ZoneId): QButtons = when (layout) {
        QuestionCenter.Layout.QUESTION -> {
            val yes = answerIntent(q, QuestionRules.Act.YES, null, null)
            val no = answerIntent(q, QuestionRules.Act.NO, null, null)
            QButtons(listOf(QButton(R.id.q_b1, mcc.app.programs.Language.resource(ctx, R.string.q_yes), yes), QButton(R.id.q_b2, mcc.app.programs.Language.resource(ctx, R.string.q_no), no)),
                listOfNotNull(QButton(R.id.q_yes, mcc.app.programs.Language.resource(ctx, R.string.q_yes), yes), QButton(R.id.q_no, mcc.app.programs.Language.resource(ctx, R.string.q_no), no),
                    // Postpone opens options without unlocking or submitting an answer. Hide them after the last reminder.
                    QButton(R.id.q_postpone, mcc.app.programs.Language.resource(ctx, R.string.q_postpone), receiverIntent(q, mcc.app.QuestionReceiver.ACTION_PICKER, "postpone"))
                        .takeIf { QuestionRules.postponeLeft(q.reminders) },
                    // Offer another wording only while MCC can provide one.
                    QButton(R.id.q_rephrase, mcc.app.programs.Language.resource(ctx, R.string.q_rephrase), answerIntent(q, QuestionRules.Act.REPHRASE, null, null))
                        .takeIf { q.wording < q.wordingsMax }))
        }
        QuestionCenter.Layout.PICKER -> {
            // Keep Back available after the final reminder and hide all postponement options.
            val opts = if (QuestionRules.postponeLeft(q.reminders)) QuestionRules.options(now, zone, Instant.ofEpochMilli(q.expiresAt)) else emptyList()
            val big = opts.map { (o, at) -> option(q, o, at, now, zone) } +
                QButton(R.id.q_back, mcc.app.programs.Language.resource(ctx, R.string.q_back), receiverIntent(q, mcc.app.QuestionReceiver.ACTION_BACK, "back"))
            val small = big.filter { it.viewId == R.id.q_opt_hour || it.viewId == R.id.q_opt_tomorrow }
                .map { it.copy(viewId = if (it.viewId == R.id.q_opt_hour) R.id.q_b1 else R.id.q_b2) }
            QButtons(small, big)
        }
        QuestionCenter.Layout.SENDING, QuestionCenter.Layout.RESULT -> QButtons(emptyList(), emptyList())
    }

    private fun option(q: QuestionRecord, o: QuestionRules.Option, at: Instant?, now: Instant, zone: ZoneId): QButton = when (o) {
        QuestionRules.Option.HOUR -> QButton(R.id.q_opt_hour, mcc.app.programs.Language.resource(ctx, R.string.q_hour, at?.let { QuestionRules.hhmm(it, zone) } ?: ""),
            answerIntent(q, QuestionRules.Act.POSTPONE, at, "hour"))
        QuestionRules.Option.EVENING -> QButton(R.id.q_opt_evening, ctx.getString(
            if (at != null && at.atZone(zone).toLocalDate() == now.atZone(zone).toLocalDate()) R.string.q_today_at else R.string.q_tomorrow_at,
            QuestionRules.hourLabel(QuestionRules.EVENING_HOUR)), answerIntent(q, QuestionRules.Act.POSTPONE, at, "evening"))
        QuestionRules.Option.TOMORROW -> QButton(R.id.q_opt_tomorrow, mcc.app.programs.Language.resource(ctx, R.string.q_tomorrow_at, QuestionRules.hourLabel(QuestionRules.TOMORROW_HOUR)),
            answerIntent(q, QuestionRules.Act.POSTPONE, at, "tomorrow"))
        QuestionRules.Option.DAY -> QButton(R.id.q_opt_day, mcc.app.programs.Language.resource(ctx, R.string.q_day), answerIntent(q, QuestionRules.Act.POSTPONE, at, "day"))
        QuestionRules.Option.CUSTOM -> QButton(R.id.q_opt_custom, mcc.app.programs.Language.resource(ctx, R.string.q_custom), timeIntent(q))
    }

    private fun smallView(title: String, text: String, buttons: List<QButton>) = RemoteViews(ctx.packageName, R.layout.notif_question_small).apply {
        setTextViewText(R.id.q_title, title)
        setTextViewText(R.id.q_brief, text)
        draw(buttons)
    }

    /** The one place a button of the question views gets its text and its PendingIntent (both views) */
    private fun RemoteViews.draw(buttons: List<QButton>) =
        buttons.forEach { setTextViewText(it.viewId, it.label); setOnClickPendingIntent(it.viewId, it.intent); setViewVisibility(it.viewId, View.VISIBLE) }

    private fun bigView(q: QuestionRecord, picker: Boolean, title: String, line: String?, buttons: List<QButton>, now: Instant, zone: ZoneId) =
        RemoteViews(ctx.packageName, if (picker) R.layout.notif_question_picker else R.layout.notif_question_big).apply {
            setTextViewText(R.id.q_title, title)
            (line ?: if (picker) mcc.app.programs.Language.resource(ctx, R.string.q_picker) else null)?.let { setTextViewText(R.id.q_line, RuText.clean(it)); setViewVisibility(R.id.q_line, View.VISIBLE) }
            if (!picker) {
                setTextViewText(R.id.q_question, RuText.clean(q.question))
                if (q.summary.isNotBlank()) { setTextViewText(R.id.q_summary, RuText.clean(q.summary)); setViewVisibility(R.id.q_summary, View.VISIBLE) }
                setTextViewText(R.id.q_text, RuText.clean(q.text))
                setTextViewText(R.id.q_meta, mcc.app.programs.Language.resource(ctx, R.string.q_wording, q.wording, q.wordingsMax) + " · " +
                    mcc.app.programs.Language.resource(ctx, R.string.q_until, QuestionRules.shortTime(Instant.ofEpochMilli(q.expiresAt), now, zone)))
            }
            draw(buttons)
        }

    private fun questionExtras(q: QuestionRecord) = android.os.Bundle().apply {
        putString(QuestionAnswerActivity.EXTRA_CAPTURE, q.captureId); putString(QuestionAnswerActivity.EXTRA_QID, q.questionId)
        putString(QuestionAnswerActivity.EXTRA_SHA, q.planSha); putInt(QuestionAnswerActivity.EXTRA_WORDING, q.wording)
    }

    /** distinct PendingIntents by identifier (not by request codes): one per question, wording, answer and option */
    private fun tag(q: QuestionRecord, what: String) = "q:${q.questionId}:w${q.wording}:$what"

    /** an answer: the non-exported, UI-less QuestionAnswerActivity, started by the system only after unlock */
    private fun answerIntent(q: QuestionRecord, act: QuestionRules.Act, until: Instant?, opt: String?): PendingIntent {
        val i = Intent(ctx, mcc.app.QuestionAnswerActivity::class.java).setAction(QuestionAnswerActivity.ACTION_ANSWER)
        i.putExtras(questionExtras(q)).putExtra(QuestionAnswerActivity.EXTRA_ACT, act.wire)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        until?.let { i.putExtra(QuestionAnswerActivity.EXTRA_UNTIL, it.truncatedTo(ChronoUnit.SECONDS).toString()) }
        i.setIdentifier(tag(q, listOfNotNull(act.wire, opt, until?.epochSecond?.toString()).joinToString(":")))
        return PendingIntent.getActivity(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** “Postpone” and “Back”: a broadcast to the non-exported QuestionReceiver, which only redraws */
    private fun receiverIntent(q: QuestionRecord, action: String, what: String): PendingIntent = PendingIntent.getBroadcast(ctx, 0,
        Intent(ctx, mcc.app.QuestionReceiver::class.java).setAction(action).putExtras(questionExtras(q)).setIdentifier(tag(q, what)),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Custom time uses system pickers after unlock. */
    private fun timeIntent(q: QuestionRecord): PendingIntent = PendingIntent.getActivity(ctx, 0,
        Intent(ctx, mcc.app.QuestionTimeActivity::class.java).setAction(QuestionAnswerActivity.ACTION_ANSWER).putExtras(questionExtras(q))
            .putExtra(QuestionAnswerActivity.EXTRA_ACT, QuestionRules.Act.POSTPONE.wire).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .setIdentifier(tag(q, "postpone:custom")),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** the body of the question opens the task (MainActivity only navigates) */
    private fun openQuestionTask(q: QuestionRecord): PendingIntent = PendingIntent.getActivity(ctx, 0,
        Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_TASK).putExtra(MainActivity.EXTRA_TASK, q.captureId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).setIdentifier("q:${q.questionId}:open"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun agendaWaitIntent(qid: String?, tapId: String) =
        Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_AGENDA_DECISIONS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .setIdentifier(tapId)
            .apply { if (qid != null) putExtra(MainActivity.EXTRA_AGENDA_DECISION_QID, qid) }

    /** Retarget the existing tap in place. Never call notify, even if dismissed mid-poll. */
    internal fun focusExistingAgendaWait(qid: String): Boolean {
        val active = try {
            nm.activeNotifications.singleOrNull { it.tag == AGENDA_WAITS_TAG && it.id == ID_ANSWER }
        } catch (_: SecurityException) {
            null
        } ?: return false
        // Version 50 used both keys: a formerly unconfirmed sibling may outlive the focused row.
        val keys = active.notification.extras.getString(AGENDA_TAP_ID)?.let { listOf(it) }
            ?: listOf("agenda-waits:list", "agenda-waits:question")
        for (key in keys) {
            val open = agendaWaitIntent(qid, key)
            val token = PendingIntent.getActivity(ctx, ID_ANSWER, open,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE) ?: continue
            if (token != active.notification.contentIntent) continue
            return token == PendingIntent.getActivity(ctx, ID_ANSWER, open,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return false
    }

    internal fun agendaWaits(qid: String?): Boolean {
        if (!canPost() || !nm.areNotificationsEnabled() || !chOn(CH_EXEC)) return false
        // Until notify succeeds the old tap must still work. Do not cancel or mutate its token.
        val tapId = "agenda-waits:" + java.util.UUID.randomUUID()
        val pending = PendingIntent.getActivity(ctx, ID_ANSWER, agendaWaitIntent(qid, tapId),
            PendingIntent.FLAG_IMMUTABLE)
        val notice = Notification.Builder(ctx, CH_EXEC).setSmallIcon(R.drawable.ic_notify)
            .addExtras(android.os.Bundle().apply { putString(AGENDA_TAP_ID, tapId) })
            .setContentTitle("Agenda · Waiting for you").setContentText("Open the questions awaiting your reply.")
            .setVisibility(Notification.VISIBILITY_SECRET).setAutoCancel(true).setLocalOnly(true)
            .setContentIntent(pending).build()
        return runCatching { nm.notify(AGENDA_WAITS_TAG, ID_ANSWER, notice) }.isSuccess
    }

    internal fun clearAgendaWaits() = nm.cancel(AGENDA_WAITS_TAG, ID_ANSWER)

    fun clearAnswer() = nm.cancel(ID_ANSWER)

    companion object {
        private const val AGENDA_TAP_ID = "mcc.agenda_waits.tap_id"
        private const val AGENDA_WAITS_TAG = "agenda_confirmed_waits"
        const val CH_REC = "recording"
        const val CH_SAVED = "saved"
        const val CH_ANSWER = "answer"
        const val CH_EXEC = "exec_waiting_user"
        /** The group of a silent question redraw (the key Notification.Builder.setSilent uses) */
        const val SILENT_GROUP = "silent"
        const val CH_VAULT = "vault_alert"
        const val CH_VAULT_2 = "vault_alert_backup"
        const val UNSEEN_FILE = "vault-alerts-unseen.v1"
        /** Notification channels shared by all notification types. */
        val CHANNEL_IDS: List<String> = listOf(CH_REC, CH_SAVED, CH_ANSWER, CH_EXEC, CH_VAULT, CH_VAULT_2, mcc.app.service.MccService.CH)
        // Use only NotifyIds for identifiers.
        const val ID_RECORDING = mcc.core.exec.NotifyIds.RECORDING
        const val ID_SAVED = mcc.core.exec.NotifyIds.SAVED
        const val ID_ANSWER = mcc.core.exec.NotifyIds.ANSWER
        const val ID_FAILED = mcc.core.exec.NotifyIds.FAILED
        const val ID_VAULT_FAIL = mcc.core.exec.NotifyIds.VAULT_FAIL
    }
}
