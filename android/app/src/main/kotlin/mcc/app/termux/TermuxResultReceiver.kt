package mcc.app.termux

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import mcc.app.MccApp

/** Non-exported: only our own PendingIntent (filled in by Termux) can reach it. */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(TermuxIntentRunner.EXTRA_EXEC_ID, -1)
        val kind = intent.getStringExtra(TermuxIntentRunner.EXTRA_KIND) ?: "plain"
        @Suppress("DEPRECATION")
        val result = TermuxIntentRunner.parseBundle(intent.getBundleExtra("result"))
        val waited = TermuxIntentRunner.complete(id, result)
        // a capture reply that nobody waits for any more (app process was restarted, or the wait timed out):
        // still store it and notify, so a voice note is never lost silently
        if (!waited && kind == "capture") {
            (context.applicationContext as MccApp).capture.onLateCaptureResult(result)
        }
    }
}
