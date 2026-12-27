package mcc.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import mcc.app.ActionTrampoline
import mcc.app.R

/**
 * The widget opens the app through the non-exported ActionTrampoline.
 * MainActivity starts the microphone service when visible, as required on Android 14 and later.
 * No periodic updates (updatePeriodMillis = 0), no background work.
 */
class RecordWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        val pi = PendingIntent.getActivity(ctx, 20,
            Intent(ctx, ActionTrampoline::class.java).setAction(ActionTrampoline.ACTION_RECORD)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        for (id in ids) {
            val v = RemoteViews(ctx.packageName, R.layout.widget_record)
            v.setOnClickPendingIntent(R.id.widget_button, pi)
            v.setOnClickPendingIntent(R.id.widget_root, pi)
            mgr.updateAppWidget(id, v)
        }
    }

    companion object {
    /** Reissue the widget’s PendingIntent after an app update. */
        fun refreshAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, RecordWidgetProvider::class.java))
            if (ids.isNotEmpty()) RecordWidgetProvider().onUpdate(ctx, mgr, ids)
        }
    }
}
