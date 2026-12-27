package mcc.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File
import mcc.app.BuildConfig
import mcc.app.audio.RecordingTrashAndroid

/** Debug only. Shift trash and expiry times back by the specified number of days for the selected recordings. */
class TrashAgeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!BuildConfig.DEBUG) return
        val shift = intent.getIntExtra("days", 0).coerceIn(0, 3650) * 86_400_000L
        val n = ageAll(RecordingTrashAndroid.dir(ctx), shift)
        resultData = "aged=$n"
    }

    companion object {
        fun ageAll(dir: File, shiftMs: Long): Int = dir.listFiles { f -> f.isFile && f.name.endsWith(".meta") }.orEmpty().count { m ->
            val l = m.readLines()
            if (l.size < 4) return@count false
            val a = l[2].toLongOrNull() ?: return@count false; val u = l[3].toLongOrNull() ?: return@count false
            m.writeText("${l[0]}\n${l[1]}\n${a - shiftMs}\n${u - shiftMs}\n"); true
        }
    }
}
