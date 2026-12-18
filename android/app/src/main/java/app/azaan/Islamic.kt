package app.azaan

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.chrono.HijrahDate
import java.time.temporal.ChronoField
import java.time.temporal.ChronoUnit

/** Hijri dates (Umm al-Qura, moved by the masjid's board and your own correction). */
object Hijri {
    val MONTHS = listOf("Muharram", "Safar", "Rabi' al-Awwal", "Rabi' al-Akhir", "Jumada al-Ula",
        "Jumada al-Akhirah", "Rajab", "Sha'ban", "Ramadaan", "Shawwal", "Dhul Qa'dah", "Dhul Hijjah")

    fun date(d: LocalDate, adjust: Long): HijrahDate = HijrahDate.from(d).plus(adjust, ChronoUnit.DAYS)

    /** Board correction + your own. */
    fun adjust(ctx: Context): Long {
        val p = Prefs(ctx)
        return (TimesRepo.today(ctx, p.current())?.hijriAdjust ?: 0L) + p.hijriUser
    }

    fun parts(h: HijrahDate) = Triple(h.get(ChronoField.DAY_OF_MONTH), h.get(ChronoField.MONTH_OF_YEAR), h.get(ChronoField.YEAR))
    fun text(h: HijrahDate) = parts(h).let { (d, m, y) -> "$d ${MONTHS[m - 1]} $y" }

    /** The Gregorian day on which Hijri day/month/year falls. */
    fun toGregorian(y: Int, m: Int, d: Int, adjust: Long): LocalDate? =
        runCatching { LocalDate.from(HijrahDate.of(y, m, d)).minusDays(adjust) }.getOrNull()

    /** Day of Ramadaan for [d] (1..30), or null outside Ramadaan. */
    fun ramadanDay(d: LocalDate, adjust: Long): Int? = parts(date(d, adjust)).let { (day, m, _) -> if (m == 9) day else null }
}

/** An important date. [night]: it is the night before, starting at maghrib on the previous Gregorian day. */
data class IslamicDay(val month: Int, val day: Int, val name: String, val note: String, val night: Boolean = false)

data class Upcoming(val e: IslamicDay, val date: LocalDate, val hijriYear: Int) {
    /** The Gregorian day to mark: the evening before for a night. */
    val shown: LocalDate get() = if (e.night) date.minusDays(1) else date
}

object Islamic {
    val DAYS = listOf(
        IslamicDay(1, 1, "Islamic New Year", "The start of Muharram."),
        IslamicDay(1, 9, "9 Muharram", "Sunnah to fast with Ashura."),
        IslamicDay(1, 10, "Day of Ashura", "A sunnah fast."),
        IslamicDay(8, 15, "Night of 15 Sha'ban", "Laylatul Bara'ah.", night = true),
        IslamicDay(9, 1, "Ramadaan begins", "Taraweeh starts the night before, insha'Allah."),
        IslamicDay(9, 21, "Last ten nights", "Seek Laylatul Qadr in the odd nights.", night = true),
        IslamicDay(9, 27, "27th night of Ramadaan", "A likely night of Laylatul Qadr.", night = true),
        IslamicDay(10, 1, "Eid ul-Fitr", "Give Sadaqatul Fitr before the Eid salaah."),
        IslamicDay(12, 1, "First ten days of Dhul Hijjah", "The best days of the year."),
        IslamicDay(12, 9, "Day of Arafah", "A sunnah fast for those not on Hajj."),
        IslamicDay(12, 10, "Eid ul-Adha", "Qurbaani after the Eid salaah."),
    )

    /** The next twelve months of dates, soonest first. */
    fun upcoming(today: LocalDate, adjust: Long): List<Upcoming> {
        val y = Hijri.parts(Hijri.date(today, adjust)).third
        return (y..y + 1).flatMap { yy ->
            DAYS.mapNotNull { e -> Hijri.toGregorian(yy, e.month, e.day, adjust)?.let { Upcoming(e, it, yy) } }
        }.filter { !it.shown.isBefore(today) && it.shown.isBefore(today.plusDays(370)) }.sortedBy { it.shown }
    }

    // ---- alerts: calendar (evening before) and Ramadaan (sehri, iftaar) ----
    private const val ID_CAL = 4
    private const val ID_RAM = 5
    private const val NOTE_ID = 43

    fun schedule(ctx: Context) {
        val p = Prefs(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val now = now()
        val adj = Hijri.adjust(ctx)
        // Calendar: 19:00 the evening before a day; 15:00 on the day a night begins.
        set(ctx, am, ID_CAL, if (!p.calendarRemind || p.exited) null else upcoming(now.toLocalDate(), adj).asSequence().map { u ->
            val at = if (u.e.night) ZonedDateTime.of(u.shown, LocalTime.of(15, 0), ZONE)
                else ZonedDateTime.of(u.shown.minusDays(1), LocalTime.of(19, 0), ZONE)
            u to at
        }.firstOrNull { it.second.isAfter(now) }?.let { (u, at) ->
            at to Intent(ctx, IslamicReceiver::class.java).putExtra("kind", "cal")
                .putExtra("title", if (u.e.night) "Tonight: ${u.e.name}" else "Tomorrow: ${u.e.name}").putExtra("text", u.e.note)
        })
        // Ramadaan: 15 min before sehri ends, and iftaar.
        val t = TimesRepo.today(ctx, p.current())
        set(ctx, am, ID_RAM, if (!p.ramadanAlerts || p.exited || t == null) null else (0L..2L).asSequence().flatMap { d ->
            val day = now.toLocalDate().plusDays(d)
            if (Hijri.ramadanDay(day, adj) == null) emptySequence() else sequenceOf(
                t.sehri?.let { ZonedDateTime.of(day, it, ZONE).minusMinutes(15) to ("Sehri ends in 15 min" to "Sehri ends ${it.format(HM)}") },
                t.iftaar?.let { ZonedDateTime.of(day, it, ZONE) to ("Iftaar time" to "Allahumma laka sumtu… · ${it.format(HM)}") },
            ).filterNotNull()
        }.firstOrNull { it.first.isAfter(now) }?.let { (at, tt) ->
            at to Intent(ctx, IslamicReceiver::class.java).putExtra("kind", "ram").putExtra("title", tt.first).putExtra("text", tt.second)
        })
    }

    private fun set(ctx: Context, am: AlarmManager, code: Int, next: Pair<ZonedDateTime, Intent>?) {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        am.cancel(PendingIntent.getBroadcast(ctx, code, Intent(ctx, IslamicReceiver::class.java), flags))
        next ?: return
        val pi = PendingIntent.getBroadcast(ctx, code, next.second, flags)
        val ms = next.first.toInstant().toEpochMilli()
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
    }

    fun show(ctx: Context, i: Intent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val open = PendingIntent.getActivity(ctx, 6, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, Reminders.channel(ctx, nm, Prefs(ctx).remindSound))
            .setSmallIcon(R.drawable.ic_mark).setColor(ctx.col(R.color.gold))
            .setContentTitle(i.getStringExtra("title")).setContentText(i.getStringExtra("text"))
            .setCategory(Notification.CATEGORY_REMINDER).setAutoCancel(true).setContentIntent(open)
            .setTimeoutAfter(3 * 3600_000L).build()
        runCatching { nm.notify(NOTE_ID + if (i.getStringExtra("kind") == "ram") 1 else 0, n) }
    }
}

class IslamicReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        var finished = false
        val finish = { if (!finished) { finished = true; runCatching { pending.finish() } } }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(finish, 9_000)
        Islamic.show(ctx, intent)
        Islamic.schedule(ctx)
        Reminders.ring(ctx, Prefs(ctx).remindSound, finish)
    }
}
