package com.shreyash.orbitclock

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.widget.RemoteViews
import kotlin.math.max
import kotlin.math.min

/**
 * Home-screen widget. An app widget is a RemoteViews tree rendered by the
 * launcher process, and WebView/SurfaceView are not permitted there, so this
 * can only ever be a still bitmap redrawn on a timer. For motion, the live
 * wallpaper in [OrbitWallpaper] is the component that can actually animate.
 */
class OrbitWidget : AppWidgetProvider() {

    companion object {
        private const val ACTION_TICK = "com.shreyash.orbitclock.TICK"
        private const val PERIOD_MS = 60_000L

        /** 360*360*4 ≈ 518KB, comfortably inside the RemoteViews Binder budget. */
        private const val MAX_BITMAP_PX = 360

        private fun widgetIds(context: Context): IntArray =
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, OrbitWidget::class.java))

        fun hasWidgets(context: Context): Boolean = widgetIds(context).isNotEmpty()

        fun redrawAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            for (id in widgetIds(context)) render(context, manager, id)
        }

        private fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val options = manager.getAppWidgetOptions(id)
            val density = context.resources.displayMetrics.density
            val wDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 160)
            val hDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 160)
            var w = (wDp.coerceIn(80, 480) * density).toInt().coerceAtLeast(1)
            var h = (hDp.coerceIn(80, 480) * density).toInt().coerceAtLeast(1)

            // A RemoteViews tree crosses a Binder transaction capped near 1MB, and
            // the bitmap travels inside it. A 3x3 widget at density 3 is ~250dp ->
            // 750px -> 2.1MB, which silently fails to apply and leaves the widget
            // blank. Cap the longest side and scale the render density to match, so
            // the geometry stays proportional; the ImageView scales it back up.
            val shrink = min(1f, MAX_BITMAP_PX.toFloat() / max(w, h))
            w = (w * shrink).toInt().coerceAtLeast(1)
            h = (h * shrink).toInt().coerceAtLeast(1)

            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            // a fresh renderer each time: no spring state carries between frames,
            // so every strand sits at the resting bend for the current moment
            OrbitRenderer().draw(
                canvas = Canvas(bitmap),
                width = w.toFloat(),
                height = h.toFloat(),
                nowSec = System.currentTimeMillis() / 1000.0,
                dt = 0f,
                theme = themeFor(context),
                density = density * shrink,
                animate = false,
                // transparent: the widget sits on the wallpaper, not on a panel
                fillBackground = false
            )

            val views = RemoteViews(context.packageName, R.layout.widget)
            views.setImageViewBitmap(R.id.widget_image, bitmap)
            val launch = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            views.setOnClickPendingIntent(R.id.widget_image, launch)
            manager.updateAppWidget(id, views)
        }

        private fun themeFor(context: Context): OrbitRenderer.Theme =
            when (Prefs.theme(context)) {
                Prefs.THEME_LIGHT -> OrbitRenderer.Theme.LIGHT
                Prefs.THEME_DARK -> OrbitRenderer.Theme.DARK
                else -> {
                    val night = context.resources.configuration.uiMode and
                        Configuration.UI_MODE_NIGHT_MASK
                    if (night == Configuration.UI_MODE_NIGHT_YES) OrbitRenderer.Theme.DARK
                    else OrbitRenderer.Theme.LIGHT
                }
            }

        private fun alarmIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, OrbitWidget::class.java).setAction(ACTION_TICK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        /**
         * One-shot alarm aimed at the next wall-clock minute, re-armed on each
         * tick. setInexactRepeating batches aggressively and drifts away from the
         * :00 boundary, so the displayed minute could be most of a minute stale.
         * This still needs no SCHEDULE_EXACT_ALARM permission; set() may be
         * delayed a little, but it always re-aims at the real boundary rather
         * than compounding the drift.
         */
        fun schedule(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val now = System.currentTimeMillis()
            val untilNextMinute = PERIOD_MS - (now % PERIOD_MS)
            am.set(
                AlarmManager.ELAPSED_REALTIME,
                SystemClock.elapsedRealtime() + untilNextMinute,
                alarmIntent(context)
            )
        }

        fun cancel(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(alarmIntent(context))
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) render(context, manager, id)
        schedule(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        id: Int,
        newOptions: android.os.Bundle
    ) {
        render(context, manager, id)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_TICK ||
            intent.action == Intent.ACTION_TIME_CHANGED ||
            intent.action == Intent.ACTION_TIMEZONE_CHANGED
        ) {
            redrawAll(context)
            // the alarm is one-shot, so arm the next one — but only while a
            // widget is actually placed, otherwise this would tick forever
            if (hasWidgets(context)) schedule(context) else cancel(context)
        }
    }

    override fun onEnabled(context: Context) = schedule(context)

    override fun onDisabled(context: Context) = cancel(context)
}
