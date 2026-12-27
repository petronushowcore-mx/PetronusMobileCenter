package mcc.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** This private activity handles task completion and microphone actions. The exported launcher never executes them. Finish in onCreate. */
class ActionTrampoline : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as MccApp
        val next = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        when (intent?.action) {
            ACTION_DONE -> intent.getStringExtra(MainActivity.EXTRA_TASK)?.let { task ->
                app.exec.confirm(task)
                next.setAction(MainActivity.ACTION_OPEN_TASK).putExtra(MainActivity.EXTRA_TASK, task)
            }
            // MainActivity starts the microphone in onResume, once it is visible (Android 14+ forbids a mic service from the background)
            ACTION_RECORD -> app.recordRequest.set(true)
        }
        startActivity(next)
        finish()
    }

    companion object {
        const val ACTION_DONE = "mcc.app.internal.DONE_TASK"
        const val ACTION_RECORD = "mcc.app.internal.RECORD"
    }
}
