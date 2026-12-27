package mcc.app.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import mcc.app.BuildConfig
import mcc.app.debug.cardcolor.CardColor
import mcc.app.debug.cardcolor.CardColorPrefs
import mcc.app.ui.theme.MccTheme

/** Debug task card. Use --es card q, b or a, with optional section and backdrop. */
class TaskPreviewActivity : ComponentActivity() {
    /** Detach only this activity’s persistence binding in onDestroy. */
    private var persist: ((String, CardColor) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG) { finish(); return }
        val card = TaskPreviewSamples.byKey(intent.getStringExtra("card"))
        val section = intent.getStringExtra("section")
        // Share the Agenda palette and preferences through the application context.
        val colors = CardColorPrefs(applicationContext).repo
        TaskPreviewBackdrop.preload(card.taskId, colors.color(card.taskId))
        val p: (String, CardColor) -> Unit = { id, c -> colors.set(id, c) }
        persist = p; TaskPreviewBackdrop.persist = p
        CardColor.byIdOrNull(intent.getStringExtra("backdrop"))?.let { TaskPreviewBackdrop.pick(card.taskId, it) }
        setContent { MccTheme { TaskPreviewScreen(card, section) } }
    }

    override fun onDestroy() {
        if (TaskPreviewBackdrop.persist === persist) TaskPreviewBackdrop.persist = null
        persist = null
        super.onDestroy()
    }
}
