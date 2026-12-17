package app.azaan

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import java.time.Duration

/** Home-screen widget: your masjid, the next salaah with a countdown, and Listen now / Stop. */
class PrayerWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = update(ctx)
    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == REFRESH) update(ctx)
    }

    companion object {
        private const val REFRESH = "app.azaan.WIDGET_REFRESH"

        fun update(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = runCatching { mgr.getAppWidgetIds(ComponentName(ctx, PrayerWidget::class.java)) }.getOrNull() ?: return
            if (ids.isEmpty()) return
            val prefs = Prefs(ctx)
            val m = prefs.current()
            val now = now()
            val next = TimesRepo.today(ctx, m)?.next(now)
            val busy = WatchService.instance != null && Bus.state.busy
            val v = RemoteViews(ctx.packageName, R.layout.widget_next)
            v.setTextViewText(R.id.wMasjid, if (busy) "${m.short} · on air" else m.short)
            if (next != null) {
                val (s, at) = next
                v.setTextViewText(R.id.wSalah, "${s.name} ${at.toLocalTime().format(HM)}")
                val left = Duration.between(now, at).toMillis()
                v.setChronometer(R.id.wLeft, SystemClock.elapsedRealtime() + left, if (left >= 3600_000) "in %s" else "in %s", true)
                v.setChronometerCountDown(R.id.wLeft, true)
                v.setViewVisibility(R.id.wLeft, View.VISIBLE)
                // Refresh just after this adhaan so the widget moves on to the next salaah.
                val am = ctx.getSystemService(AlarmManager::class.java)
                am.set(AlarmManager.RTC, at.toInstant().toEpochMilli() + 60_000, refresh(ctx))
            } else {
                v.setTextViewText(R.id.wSalah, "Open to load times")
                v.setViewVisibility(R.id.wLeft, View.GONE)
            }
            v.setImageViewResource(R.id.wPlay, if (busy) R.drawable.ic_stop else R.drawable.ic_play)
            v.setContentDescription(R.id.wPlay, if (busy) "Stop" else "Listen now")
            val act = Intent(ctx, WatchService::class.java).setAction(if (busy) WatchService.STOP else WatchService.PLAY)
            v.setOnClickPendingIntent(R.id.wPlay, PendingIntent.getForegroundService(ctx, 10, act,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            v.setOnClickPendingIntent(R.id.wRoot, PendingIntent.getActivity(ctx, 11, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE))
            runCatching { mgr.updateAppWidget(ids, v) }
        }

        private fun refresh(ctx: Context) = PendingIntent.getBroadcast(ctx, 12,
            Intent(ctx, PrayerWidget::class.java).setAction(REFRESH), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
