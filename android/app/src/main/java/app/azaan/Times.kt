package app.azaan

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.chrono.HijrahDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoField
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.Executors

val ZONE: ZoneId = ZoneId.of("Africa/Johannesburg")
fun now(): ZonedDateTime = ZonedDateTime.now(ZONE)
val HM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

data class Salah(val key: String, val name: String, val adhaan: LocalTime?, val jamaat: LocalTime?, val playable: Boolean)

data class DayTimes(
    val date: LocalDate,
    val rows: List<Salah>,
    val updated: String,
    val notes: List<String>,
    val hijriAdjust: Long,
    /** True when times are calculated for the area, not the masjid's own board. */
    val calculated: Boolean = false,
    /** Ramadaan: when sehri ends (start of Fajr) and iftaar (sunset). */
    val sehri: LocalTime? = null,
    val iftaar: LocalTime? = null,
) {
    /** Adhaan instants (today and tomorrow) for the five salaah. */
    fun adhaans(only: (String) -> Boolean = { true }): List<Pair<Salah, ZonedDateTime>> =
        listOf(0L, 1L).flatMap { d ->
            // On Fridays Dhuhr is Jumu'ah, which has its own switch ("jumuah").
            rows.filter { it.playable && it.adhaan != null &&
                only(if (it.key == "dhuhr" && date.plusDays(d).dayOfWeek == DayOfWeek.FRIDAY) "jumuah" else it.key) }
                .map { it to ZonedDateTime.of(date.plusDays(d), it.adhaan, ZONE) }
        }

    fun next(at: ZonedDateTime): Pair<Salah, ZonedDateTime>? = adhaans().firstOrNull { it.second.isAfter(at) }

    fun hijri(): String {
        val h = Hijri.date(date, hijriAdjust)
        return "${h.get(ChronoField.DAY_OF_MONTH)} ${HIJRI[h.get(ChronoField.MONTH_OF_YEAR) - 1]} ${h.get(ChronoField.YEAR)}"
    }

    companion object {
        private val HIJRI = listOf("Muharram", "Safar", "Rabi' al-Awwal", "Rabi' al-Akhir", "Jumada al-Ula",
            "Jumada al-Akhirah", "Rajab", "Sha'ban", "Ramadan", "Shawwal", "Dhul Qa'dah", "Dhul Hijjah")
        private val NEXT_DATE = DateTimeFormatter.ofPattern("d MMM yyyy HH:mm", Locale.ENGLISH)
        private val SHORT = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

        private fun time(s: String?): LocalTime? {
            val m = Regex("^\\s*(\\d{1,2}):(\\d{2})").find(s ?: return null) ?: return null
            val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
            return if (h in 0..23 && mi in 0..59) LocalTime.of(h, mi) else null
        }

        /** Parses an Aladhan timings response: calculated start times, no jamaat. */
        fun parseAladhan(raw: String, date: LocalDate, place: String): DayTimes {
            val tm = JSONObject(raw).getJSONObject("data").getJSONObject("timings")
            fun t(k: String) = time(tm.optString(k, ""))
            val friday = date.dayOfWeek == DayOfWeek.FRIDAY
            val rows = listOf(
                Salah("fajr", "Fajr", t("Fajr"), null, true),
                Salah("sunrise", "Sunrise", t("Sunrise"), null, false),
                Salah("dhuhr", if (friday) "Jumu'ah" else "Dhuhr", t("Dhuhr"), null, true),
                Salah("asr", "Asr", t("Asr"), null, true),
                Salah("maghrib", "Maghrib", t("Maghrib"), null, true),
                Salah("esha", "Esha", t("Isha"), null, true),
            )
            return DayTimes(date, rows, "", listOf("Calculated times for $place (Hanafi Asr). The masjid's own times may differ."), 0L, true,
                t("Fajr"), t("Sunset") ?: t("Maghrib"))
        }

        /** Parses a MasjidBoard Live board.php response for one day. */
        fun parse(raw: String, date: LocalDate): DayTimes {
            val d = JSONObject(raw).getJSONObject("data")
            fun t(k: String) = time(d.optString(k, ""))
            val notes = mutableListOf<String>()
            // A board can announce an upcoming jamaat change: <x>NextDate / <x>NextTime.
            fun jamaat(key: String, label: String): LocalTime? {
                var j = t("${key}Jamaah")
                val nd = d.optString("${key}NextDate", "").replace("&nbsp;", "").trim()
                val nt = time(d.optString("${key}NextTime", ""))
                if (nd.isNotEmpty() && nt != null) {
                    val from = runCatching { LocalDateTime.parse(nd, NEXT_DATE).toLocalDate() }.getOrNull()
                    if (from != null) {
                        if (!date.isBefore(from)) j = nt
                        else if (ChronoUnit.DAYS.between(date, from) <= 14)
                            notes += "$label jamaat changes to ${nt.format(HM)} from ${from.format(SHORT)}"
                    }
                }
                return j
            }
            val friday = date.dayOfWeek == DayOfWeek.FRIDAY
            val weekendText = d.optString("sunday_zuhr_text", "").lowercase()
            val sundayZuhr = date.dayOfWeek == DayOfWeek.SUNDAY ||
                (date.dayOfWeek == DayOfWeek.SATURDAY && "weekend" in weekendText)
            val dhuhr = when {
                friday -> Salah("dhuhr", "Jumu'ah", t("jumuahTime1") ?: t("dhuhrAthan"), t("jumuahTime2") ?: jamaat("dhuhr", "Dhuhr"), true)
                sundayZuhr && t("zuhrSundays") != null -> Salah("dhuhr", "Dhuhr", t("dhuhrAthan"), t("zuhrSundays"), true)
                else -> Salah("dhuhr", "Dhuhr", t("dhuhrAthan"), jamaat("dhuhr", "Dhuhr"), true)
            }
            val rows = listOf(
                Salah("fajr", "Fajr", t("fajrAthan") ?: t("fajrStarts"), jamaat("fajr", "Fajr"), true),
                Salah("sunrise", "Sunrise", t("sunrise"), null, false),
                dhuhr,
                Salah("asr", "Asr", t("asrAthan"), jamaat("asr", "Asr"), true),
                Salah("maghrib", "Maghrib", t("maghribAthan") ?: t("sunset"), jamaat("maghrib", "Maghrib"), true),
                Salah("esha", "Esha", t("eshaAthan") ?: t("eshaStarts"), jamaat("esha", "Esha"), true),
            )
            return DayTimes(date, rows, d.optString("last_updated", ""), notes,
                d.optString("islamicDateAdjust", "0").trim().toLongOrNull() ?: 0L, false,
                t("sehriEnds") ?: t("fajrStarts"), t("sunset") ?: t("maghribAthan"))
        }
    }
}

/**
 * Salaah times per saved masjid: its MasjidBoard Live board when known, otherwise calculated
 * for its area by Aladhan. Cached, so the last times keep working without internet.
 */
object TimesRepo {
    private val io = Executors.newSingleThreadExecutor()
    private const val BOARD_REFRESH_MS = 6 * 3600_000L
    private val lastTry = HashMap<String, Long>()
    private val DMY = DateTimeFormatter.ofPattern("dd-MM-yyyy")

    fun today(ctx: Context, m: Masjid): DayTimes? {
        val raw = Prefs(ctx).timesRaw(m.mount) ?: return null
        val d = now().toLocalDate()
        return runCatching {
            if (m.board != null) DayTimes.parse(raw, d) else DayTimes.parseAladhan(raw, d, m.location.ifBlank { m.full })
        }.getOrNull()
    }

    /** Refreshes in the background when stale (or [force]); notifies Bus listeners when done. */
    fun refresh(ctx: Context, m: Masjid, force: Boolean = false) {
        val prefs = Prefs(ctx)
        val at = prefs.timesAt(m.mount)
        val stale = if (m.board != null) System.currentTimeMillis() - at > BOARD_REFRESH_MS
            else java.time.Instant.ofEpochMilli(at).atZone(ZONE).toLocalDate() != now().toLocalDate() // daily
        val recentTry = System.currentTimeMillis() - (lastTry[m.mount] ?: 0) < 10 * 60_000L
        if (!force && (!stale || recentTry)) return
        lastTry[m.mount] = System.currentTimeMillis()
        io.execute {
            runCatching {
                val raw = if (m.board != null) get("https://masjidboardlive.com/boards/api/board.php?id=${URLEncoder.encode(m.board, "UTF-8")}")
                    else aladhan(m.location)
                val ok = if (m.board != null) JSONObject(raw).optBoolean("ok") else JSONObject(raw).optInt("code") == 200
                if (ok) { prefs.saveTimes(m.mount, raw); Bus.notifyAll(); Reminders.schedule(ctx) }
            }
        }
    }

    /** Calculated times for a town. The city lookup is tried first: the address lookup depends on a geocoder that is sometimes down. */
    private fun aladhan(town: String): String {
        val day = now().format(DMY)
        val q = "&method=3&school=1"
        val enc = { v: String -> URLEncoder.encode(v, "UTF-8") }
        val urls = listOfNotNull(
            town.takeIf { it.isNotBlank() }?.let { "https://api.aladhan.com/v1/timingsByCity/$day?city=${enc(it)}&country=${enc("South Africa")}$q" },
            "https://api.aladhan.com/v1/timingsByAddress/$day?address=${enc(listOf(town, "South Africa").filter { it.isNotBlank() }.joinToString(", "))}$q")
        var last: String? = null
        for (u in urls) {
            val raw = runCatching { get(u) }.getOrNull() ?: continue
            last = raw
            if (runCatching { JSONObject(raw).optInt("code") == 200 }.getOrDefault(false)) return raw
        }
        return last ?: error("no times")
    }

    /** Pulls the board id out of a MasjidBoard Live link like .../boards/?kwadukuza-noor */
    fun boardFromLink(link: String): String? {
        val q = link.trim().substringAfter('?', "").substringBefore('#').substringBefore('&')
        val id = q.removePrefix("id=")
        return id.takeIf { Regex("^[a-z0-9-]{3,60}$").matches(it) }
    }

    fun get(url: String, timeoutMs: Int = 10_000): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
            c.useCaches = false
            c.setRequestProperty("User-Agent", "PocketMasjid/1.4 (personal listening)")
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }
}
