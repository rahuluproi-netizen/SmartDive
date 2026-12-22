package inc.`fun`.joyride

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.RemoteViews

class StartWidget : AppWidgetProvider() {
    companion object {
        internal fun refresh(context: Context) {
            try {
                val provider = ComponentName(context, StartWidget::class.java)
                AppWidgetManager.getInstance(context).updateAppWidget(provider, views(context))
            } catch (e: RuntimeException) {
                // The launcher must never prevent a session from starting or stopping.
                Log.w("SmartDive", "Could not update the home screen widget", e)
            }
        }

        internal fun views(context: Context, live: Boolean = ClaudeForeground.active != null): RemoteViews {
            val start = Intent(context, MainActivity::class.java)
                .putExtra("autostart", !live)
                .putExtra("push_to_talk", !live)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pending = PendingIntent.getActivity(
                context, 0, start,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return RemoteViews(context.packageName, R.layout.start_widget).apply {
                setContentDescription(R.id.widget_start,
                    context.getString(if (live) R.string.stop_session else R.string.widget_name))
                setOnClickPendingIntent(R.id.widget_start, pending)
            }
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, views(context))
    }
}
