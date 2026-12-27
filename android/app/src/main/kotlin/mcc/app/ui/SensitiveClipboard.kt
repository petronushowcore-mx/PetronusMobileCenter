package mcc.app.ui

import android.content.ClipData
import android.content.ClipDescription
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString

/**
 * the idea text can be selected and copied. Through the plain Compose clipboard the copy was an ordinary clip:
 * Android 13+ shows it in the clipboard preview and keyboards keep it in their history. This clipboard marks the clip
 * sensitive (ClipDescription.EXTRA_IS_SENSITIVE; the same extra name on older Android, where keyboards read it too).
 */
class SensitiveClipboard(private val cm: android.content.ClipboardManager) : ClipboardManager {
    override fun setText(annotatedString: AnnotatedString) = cm.setPrimaryClip(clip(annotatedString.text))

    override fun getText(): AnnotatedString? =
        cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.let { AnnotatedString(it.toString()) }

    companion object {
        /** = ClipDescription.EXTRA_IS_SENSITIVE (API 33) */
        const val EXTRA = "android.content.extra.IS_SENSITIVE"

        fun clip(text: String): ClipData = ClipData.newPlainText("MCC", text).apply {
            description.extras = PersistableBundle().apply {
                putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else EXTRA, true)
            }
        }
    }
}

/** a SelectionContainer whose copy goes through [SensitiveClipboard]: for the idea text and the kept unsaved text */
@Composable
fun SensitiveSelection(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val cb = remember(ctx) { SensitiveClipboard(ctx.getSystemService(android.content.ClipboardManager::class.java)) }
    CompositionLocalProvider(LocalClipboardManager provides cb) { SelectionContainer { content() } }
}
