package mcc.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import mcc.app.MainActivity
import mcc.app.MccApp
import mcc.app.R
import mcc.core.v080.Watchdog

/**
 * The app can start automatically when enabled. Its foreground service starts the stack
 * (“Start all” = the same stack-up the button does) and keeps it up with a watchdog (15/30/60/120/300 s backoff;
 * sound + vibration after 3 failures in a row). Started by the user (Settings / the checkbox on “Voice”) or after
 * a reboot by [BootReceiver], and only when “Remember auto-start” is on. Stop = the notification action or Settings.
 * It never records audio (the microphone service stays separate).
 */
class MccService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loop: Job? = null

    private var agendaLoop: kotlinx.coroutines.Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { state.value = "service stopped"; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        val n = notification("Keeping the local model and Termux bridge running")
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n)
        if (agendaLoop?.isActive != true) agendaLoop = scope.launch { watchAgendaWaits() }
        if (loop?.isActive != true) loop = scope.launch { watch() }
        return START_STICKY
    }

    private suspend fun watchAgendaWaits() {
        val app = application as mcc.app.MccApp
        val alerts = mcc.app.notify.AgendaWaitAlerts(getSharedPreferences("agenda_wait_alerts", MODE_PRIVATE),
            app.notifier::agendaWaits, app.notifier::clearAgendaWaits, app.notifier::focusExistingAgendaWait)
        while (scope.isActive) {
            try {
                alerts.poll(::appVisible, app.board::pollConfirmedWaits)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("MccService", "Could not check Agenda notifications")
            }
            delay(30_000L)
        }
    }

    private suspend fun appVisible(): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    }

    private suspend fun watch() {
        val app = application as MccApp
        var failures = 0
        while (scope.isActive) {
            app.repo.refreshStatusNow()
            val st = app.repo.status.value
            val down = buildList {
                if (st.llm?.running != true) add("model (8080)")
                if (app.settings.mcpWithStack && st.mcp?.running != true) add("MCC (8765)")
            }
            if (down.isNotEmpty()) {
                app.repo.stack(mcc.core.mcc.MccCommand.StackUp(app.settings.mcpWithStack), "Service starting " + down.joinToString(", "))
                delay(20_000); app.repo.refreshStatusNow()
            }
            val still = buildList {
                if (app.repo.status.value.llm?.running != true) add("model (8080)")
                if (app.settings.mcpWithStack && app.repo.status.value.mcp?.running != true) add("MCC (8765)")
            }
            val step = Watchdog.next(if (still.isEmpty()) 0 else failures, still)
            failures = if (still.isEmpty()) 0 else failures + 1
            state.value = step.text
            notify(step.text)
            if (still.isNotEmpty() && step.alarm) alarm()
            delay((if (still.isEmpty()) 60L else step.waitS) * 1000)
        }
    }

    private fun alarm() {
        runCatching { RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))?.play() }
        runCatching {
            @Suppress("DEPRECATION") val v = getSystemService(VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 200, 300), -1))
        }
    }

    private fun channel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(serviceChannel(this))
    }

    private fun notification(text: String): Notification {
        channel()
        val open = PendingIntent.getActivity(this, 40, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 41, Intent(this, MccService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CH).setSmallIcon(R.mipmap.ic_launcher).setContentTitle(getString(R.string.app_name))
            .setContentText(text).setOngoing(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop service", stop).build()).build()
    }

    private fun notify(text: String) = runCatching { getSystemService(NotificationManager::class.java).notify(ID, notification(text)) }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        const val CH = "mcc_service"
        fun serviceChannel(ctx: android.content.Context): NotificationChannel =
            NotificationChannel(CH, ctx.getString(mcc.app.R.string.ch_service), NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, AudioAttributes.Builder().build()) }
        const val ID = mcc.core.exec.NotifyIds.SERVICE
        const val ACTION_STOP = "mcc.app.SERVICE_STOP"
        /** the last watchdog line (Settings shows it) */
        val state = MutableStateFlow("service not running")
        fun start(ctx: Context) { ctx.startForegroundService(Intent(ctx, MccService::class.java)); state.value = "service starting" }
        fun stop(ctx: Context) { ctx.startService(Intent(ctx, MccService::class.java).setAction(ACTION_STOP)) }
    }
}

/** after a reboot: start the service only when the user ticked “Remember auto-start” (off by default) */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // after an update the widget still holds the old PendingIntent; give it the ActionTrampoline one
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) runCatching { mcc.app.widget.RecordWidgetProvider.refreshAll(ctx) }
        // push buttons: alarms do not survive a reboot or an update: the postponed plan questions are armed again (always, no service)
        runCatching { (ctx.applicationContext as MccApp).questions.rearm() }
        if (mcc.app.data.Settings(ctx.applicationContext).rememberAutostart) runCatching { MccService.start(ctx) }
    }
}
