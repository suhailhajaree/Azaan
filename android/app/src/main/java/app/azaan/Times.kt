package app.azaan

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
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
) {
    /** Adhaan instants (today and tomorrow) for the five salaah. */
    fun adhaans(only: (String) -> Boolean = { true }): List<Pair<Salah, ZonedDateTime>> =
        listOf(0L, 1L).flatMap { d ->
            rows.filter { it.playable && it.adhaan != null && only(it.key) }
                .map { it to ZonedDateTime.of(date.plusDays(d), it.adhaan, ZONE) }
        }

    fun next(at: ZonedDateTime): Pair<Salah, ZonedDateTime>? = adhaans().firstOrNull { it.second.isAfter(at) }

    fun hijri(): String {
        val h = HijrahDate.from(date).plus(hijriAdjust, ChronoUnit.DAYS)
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
                d.optString("islamicDateAdjust", "0").trim().toLongOrNull() ?: 0L)
        }
    }
}

/** Fetches and caches each masjid's board. Shared by the screen and the service. */
object TimesRepo {
    private val io = Executors.newSingleThreadExecutor()
    private const val REFRESH_MS = 6 * 3600_000L
    @Volatile private var lastTry = HashMap<String, Long>()

    fun today(ctx: Context, m: Masjid): DayTimes? {
        val raw = Prefs(ctx).board(m.board) ?: return null
        return runCatching { DayTimes.parse(raw, now().toLocalDate()) }.getOrNull()
    }

    /** Refreshes in the background when stale (or [force]); notifies Bus listeners when done. */
    fun refresh(ctx: Context, m: Masjid, force: Boolean = false) {
        val prefs = Prefs(ctx)
        val stale = System.currentTimeMillis() - prefs.boardAt(m.board) > REFRESH_MS
        val recentTry = System.currentTimeMillis() - (lastTry[m.board] ?: 0) < 10 * 60_000L
        if (!force && (!stale || recentTry)) return
        lastTry[m.board] = System.currentTimeMillis()
        io.execute {
            runCatching {
                val raw = get("https://masjidboardlive.com/boards/api/board.php?id=${m.board}")
                if (JSONObject(raw).optBoolean("ok")) { prefs.saveBoard(m.board, raw); Bus.notifyAll() }
            }
        }
    }

    fun get(url: String, timeoutMs: Int = 10_000): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
            c.useCaches = false
            c.setRequestProperty("User-Agent", "AzaanApp/1.0 (personal listening)")
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }
}
