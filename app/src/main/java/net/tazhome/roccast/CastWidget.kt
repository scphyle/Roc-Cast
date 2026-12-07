package net.tazhome.roccast

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.widget.RemoteViews

/**
 * Home screen widget: last receiver and cast state; tap to start or stop.
 * Resizable from 1x1 (icon only) up; wider sizes add the receiver name and state.
 */
class CastWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        update(context, manager, ids)

    // Android 10-11 pick the layout from the size themselves, so redo it on resize
    override fun onAppWidgetOptionsChanged(
        context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle,
    ) = update(context, manager, intArrayOf(id))

    companion object {
        /** Below this width (dp) only the icon fits. */
        private const val FULL_MIN_WIDTH_DP = 110f

        fun update(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val running = CastService.isRunning
            val full = fullViews(context, running)
            val small = smallViews(context, running)
            for (id in ids) {
                val views = if (Build.VERSION.SDK_INT >= 31) {
                    // The launcher picks the largest layout that fits
                    RemoteViews(
                        mapOf(
                            SizeF(40f, 40f) to small,
                            SizeF(FULL_MIN_WIDTH_DP, 40f) to full,
                        )
                    )
                } else {
                    val w = manager.getAppWidgetOptions(id)
                        .getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, FULL_MIN_WIDTH_DP.toInt())
                    if (w < FULL_MIN_WIDTH_DP) small else full
                }
                manager.updateAppWidget(id, views)
            }
        }

        private fun fullViews(context: Context, running: Boolean): RemoteViews {
            val target = CastControls.quickTargetName(context)
            // Separate layouts so each state's colors follow the system light/dark theme
            val views = RemoteViews(
                context.packageName,
                if (running) R.layout.widget_cast_active else R.layout.widget_cast_idle,
            )
            views.setTextViewText(
                R.id.widget_title,
                (if (running) CastService.currentReceiver else target)
                    ?: context.getString(R.string.launcher_name),
            )
            views.setTextViewText(
                R.id.widget_subtitle,
                when {
                    running -> "Casting, tap to stop"
                    target != null -> "Tap to cast"
                    else -> "Open the app to pick a receiver"
                },
            )
            views.setOnClickPendingIntent(R.id.widget_root, clickIntent(context, running))
            return views
        }

        private fun smallViews(context: Context, running: Boolean): RemoteViews {
            val views = RemoteViews(
                context.packageName,
                if (running) R.layout.widget_cast_active_small else R.layout.widget_cast_idle_small,
            )
            views.setOnClickPendingIntent(R.id.widget_root, clickIntent(context, running))
            return views
        }

        private fun clickIntent(context: Context, running: Boolean): PendingIntent =
            if (running) {
                PendingIntent.getService(
                    context, 1, CastControls.stopIntent(context),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            } else {
                PendingIntent.getActivity(
                    context, 2, CastControls.quickStartIntent(context),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            }
    }
}
