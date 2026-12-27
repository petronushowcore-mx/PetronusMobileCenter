package mcc.app.audio

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mcc.app.MccApp
import mcc.app.notify.Notifier
import mcc.core.mcc.RecordMode

/**
 * Foreground service of type microphone that lives ONLY for one recording: started by the user's tap
 * (app or widget, both via the visible activity), stopped by his second tap or after the time limit.
 */
class RecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var recorder: OpusRecorder? = null
    private var limitJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as MccApp
        when (intent?.action) {
            ACTION_START -> start(app, app.settings.recordMode)
            ACTION_START_IDEA -> start(app, RecordMode.IDEA)
            ACTION_STOP -> finish(app, save = true)
            ACTION_CANCEL -> finish(app, save = false)
            else -> stopSelf()
        }
        return START_NOT_STICKY            // never restarted by the system
    }

    private fun start(app: MccApp, mode: RecordMode) {
        if (recorder?.isRunning == true) return
        val n = app.notifier.recording()
        if (android.os.Build.VERSION.SDK_INT >= 30) startForeground(Notifier.ID_RECORDING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(Notifier.ID_RECORDING, n)
        val r = OpusRecorder(this)
        try {
            r.start(mode) { lvl -> app.capture.level.value = lvl }
        } catch (e: Exception) {
            app.capture.onRecordingFailed("Recording could not start · ${e.message}")
            stopSelfClean(); return
        }
        recorder = r
        val limit = app.settings.recordLimitMs   // no 45 s auto-cut; user auto-stop or the 60 min safety cap
        app.capture.onRecordingStarted(limit, mode)
        limitJob = scope.launch { delay(limit); finish(app, save = true) }
    }

    private fun finish(app: MccApp, save: Boolean) {
        limitJob?.cancel()
        val r = recorder ?: run { stopSelfClean(); return }
        recorder = null
        app.capture.onSaving()
        scope.launch {
            var err: String? = null
            val rec = try { r.stop(save) } catch (e: Exception) { err = e.message ?: "error"; null }
            when (mcc.core.audio.StopResult.next(save, err, rec != null)) {   // Report recording failures separately from short clips.
                mcc.core.audio.StopResult.Next.SUBMIT -> app.capture.finishRecording(rec!!)   // Use the mode captured at recording start.
                mcc.core.audio.StopResult.Next.FAILED_SAVE -> app.capture.onRecordingFailed(mcc.core.audio.StopResult.failMessage(err))
                mcc.core.audio.StopResult.Next.TOO_SHORT -> app.capture.onRecordingFailed(mcc.core.audio.StopResult.TOO_SHORT)
                mcc.core.audio.StopResult.Next.CANCELLED -> app.capture.onRecordingCancelled()
            }
            stopSelfClean()
        }
    }

    private fun stopSelfClean() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        recorder?.stop(save = false)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "mcc.app.REC_START"
        const val ACTION_START_IDEA = "mcc.app.REC_START_IDEA"
        const val ACTION_STOP = "mcc.app.REC_STOP"
        const val ACTION_CANCEL = "mcc.app.REC_CANCEL"

        fun intent(ctx: Context, action: String) = Intent(ctx, RecordingService::class.java).setAction(action)
    }
}
