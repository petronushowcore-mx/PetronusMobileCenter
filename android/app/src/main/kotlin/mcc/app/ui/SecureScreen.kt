package mcc.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext

/** Protect idea screens from screenshots, recording and recent-app previews until the last protected screen leaves. */
object SecureWindow {
    private val holders = HashMap<Window, Int>()
    @Synchronized fun acquire(w: Window) {
        val n = (holders[w] ?: 0) + 1; holders[w] = n
        if (n == 1) w.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    @Synchronized fun release(w: Window) {
        val n = (holders[w] ?: 1) - 1
        if (n <= 0) { holders.remove(w); w.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) } else holders[w] = n
    }
    fun isSecure(w: Window) = w.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
}

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}

/** Call whenever a screen displays idea text. */
@Composable
fun SecureScreen() {
    val act = LocalContext.current.findActivity() ?: return
    DisposableEffect(act) {
        SecureWindow.acquire(act.window)
        onDispose { SecureWindow.release(act.window) }
    }
}
