package app.azaan

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.app.Notification

/** Salaah reminders: a notification at (or a few minutes before) each adhaan. Paired watches show it too. */
object Reminders {
    private const val ID = 9
    private const val CH_VIBRATE = "remind_buzz"

    /** Plain alert sounds (no music, no adhaan): key to (label, sound file). */
    val SOUNDS = linkedMapOf(
        "beep" to ("Beep beep" to R.raw.beep),
        "pulse" to ("Quick pulse" to R.raw.pulse),
        "chime" to ("Two-note chime" to R.raw.chime),
        "bell" to ("Soft bell" to R.raw.bell),
        "soft" to ("Gentle tone" to R.raw.soft),
    )

    fun uri(ctx: Context, res: Int): android.net.Uri = android.net.Uri.parse("android.resource://${ctx.packageName}/$res")

    /** Plays a sound once, for choosing in Settings. */
    private var player: android.media.MediaPlayer? = null

    /** Through the media volume, so it is heard even when the phone is on vibrate; kept until it finishes. */
    fun preview(ctx: Context, key: String) {
        player?.release(); player = null
        val res = SOUNDS[key]?.second
        if (res == null) {   // vibrate only: give a short buzz
            runCatching {
                ctx.getSystemService(android.os.Vibrator::class.java)
                    .vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400), -1))
            }
            return
        }
        player = runCatching {
            android.media.MediaPlayer.create(ctx.applicationContext, res,
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(), 0)
        }.getOrNull()?.apply {
            setOnCompletionListener { it.release(); if (player === it) player = null }
            start()
        }
    }

    /**
     * The app plays the reminder sound itself (see ring), so the notification only buzzes. A notification's own sound
     * goes through the notification volume and is lost on vibrate, when a watch takes it, or when the channel was changed.
     */
    fun channel(ctx: Context, nm: NotificationManager, key: String): String {
        (SOUNDS.keys.map { "remind_$it" } + "remind_vibrate").forEach { runCatching { nm.deleteNotificationChannel(it) } } // older versions' channels
        nm.createNotificationChannel(NotificationChannel(CH_VIBRATE, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null); enableVibration(true); vibrationPattern = longArrayOf(0, 400, 200, 400)
        })
        return CH_VIBRATE
    }

    /** Salaah reminders, plus Islamic dates and Ramadaan alerts. */
    fun schedule(ctx: Context) { scheduleSalah(ctx); runCatching { Islamic.schedule(ctx) }; runCatching { PrayerWidget.update(ctx) } }

    /** Sets an alarm for the next reminder, or clears it when reminders are off. */
    private fun scheduleSalah(ctx: Context) {
        val prefs = Prefs(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(ctx, 2, Intent(ctx, ReminderReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        am.cancel(pi)
        if (!prefs.remind || prefs.exited) return
        val m = prefs.current()
        val raw = prefs.timesRaw(m.mount) ?: return
        val at = now()
        val kinds = prefs.remindAt
        val next = (0L..1L).asSequence().mapNotNull { d ->
            val date = at.toLocalDate().plusDays(d)
            runCatching { if (m.board != null) DayTimes.parse(raw, date) else DayTimes.parseAladhan(raw, date, m.location) }.getOrNull()
        }.flatMap { t ->
            t.adhaans().asSequence().flatMap { (s, a) ->
                val j = s.jamaat?.let { a.with(it) }
                // Fridays: also a reminder an hour before Jumu'ah.
                val jm = if (s.key == "dhuhr" && a.dayOfWeek == java.time.DayOfWeek.FRIDAY) a.minusMinutes(60) else null
                sequenceOf("a15" to a.minusMinutes(15), "a5" to a.minusMinutes(5), "a0" to a, "j5" to j?.minusMinutes(5), "jm" to jm)
                    .filter { (k, time) -> (k in kinds || k == "jm") && time != null }
                    .map { (k, time) -> Triple(s, k, time!!) }
            }.sortedBy { it.third }
        }.firstOrNull { it.third.isAfter(at) } ?: return
        val (salah, kind, fire) = next
        val adhaan = fire.plusMinutes(when (kind) { "a15" -> 15L; "a5" -> 5L; "jm" -> 60L; else -> 0L })
        val intent = Intent(ctx, ReminderReceiver::class.java)
            .putExtra("name", salah.name).putExtra("adhaan", adhaan.format(HM))
            .putExtra("jamaat", salah.jamaat?.format(HM) ?: "").putExtra("masjid", m.short).putExtra("kind", kind)
        val p = PendingIntent.getBroadcast(ctx, 2, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val t = fire.toInstant().toEpochMilli()
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, p)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, p)
    }

    fun test(ctx: Context) = show(ctx, Intent().putExtra("name", "Test").putExtra("kind", "test"))

    fun show(ctx: Context, i: Intent, done: () -> Unit = {}) {
        val prefs = Prefs(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val name = i.getStringExtra("name") ?: return done()
        val title = when (i.getStringExtra("kind")) {
            "a15" -> "$name adhaan in 15 min"; "a5" -> "$name adhaan in 5 min"
            "j5" -> "$name jamaat in 5 min"; "jm" -> "Jumu'ah in an hour"; "test" -> "Test reminder"; else -> "Time for $name"
        }
        val jamaat = i.getStringExtra("jamaat").orEmpty()
        val text = if (i.getStringExtra("kind") == "test") "This is how salaah reminders look and sound. They show on your watch too."
            else "Adhaan ${i.getStringExtra("adhaan")}" + (if (jamaat.isNotBlank()) " · Jamaat $jamaat" else "") +
            " · ${i.getStringExtra("masjid")}"
        val open = PendingIntent.getActivity(ctx, 3, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, channel(ctx, nm, prefs.remindSound))
            .setSmallIcon(R.drawable.ic_mark).setColor(ctx.col(R.color.gold))
            .setContentTitle(title).setContentText(text)
            .setCategory(Notification.CATEGORY_REMINDER).setAutoCancel(true).setContentIntent(open)
            .setTimeoutAfter(60 * 60_000L)
            .build()
        runCatching { nm.notify(ID, n) }
        ring(ctx, prefs.remindSound, done)
    }

    private var ringing: android.media.MediaPlayer? = null

    /** Plays the chosen sound at alarm volume, unless the phone is set to silent. Calls done when it finishes. */
    fun ring(ctx: Context, key: String, done: () -> Unit = {}) {
        val res = SOUNDS[key]?.second
        val am = ctx.getSystemService(android.media.AudioManager::class.java)
        if (res == null || am.ringerMode == android.media.AudioManager.RINGER_MODE_SILENT) { done(); return }
        ringing?.release(); ringing = null
        ringing = runCatching {
            android.media.MediaPlayer.create(ctx.applicationContext, res,
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(), 0)
        }.getOrNull()?.apply {
            setOnCompletionListener { it.release(); if (ringing === it) ringing = null; done() }
            start()
        }
        if (ringing == null) done()
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()   // keep the process alive while the sound plays
        val end = android.os.Handler(android.os.Looper.getMainLooper())
        var finished = false
        val finish = { if (!finished) { finished = true; runCatching { pending.finish() } } }
        end.postDelayed(finish, 9_000)
        Reminders.schedule(ctx)
        Reminders.show(ctx, intent, finish)
    }
}
