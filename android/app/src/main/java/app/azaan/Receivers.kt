package app.azaan

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val s = WatchService.instance
        if (Prefs(ctx).exited) return
        if (s != null) s.alarm() else if (Prefs(ctx).mode != Mode.OFF) WatchService.send(ctx, WatchService.TICK)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Reminders.schedule(ctx)
        if (!Prefs(ctx).exited && Prefs(ctx).mode != Mode.OFF) WatchService.send(ctx, WatchService.TICK)
    }
}
