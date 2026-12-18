package app.azaan

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

/**
 * A Livemasjid stream the user has saved. [board] is the MasjidBoard Live board id when known
 * (exact adhaan + jamaat times); otherwise times are calculated for [location].
 */
data class Masjid(val mount: String, val short: String, val full: String, val location: String,
                  val type: String = "Masjid", val board: String? = null) {
    val id get() = mount
    fun json() = JSONObject().put("m", mount).put("s", short).put("f", full).put("l", location).put("t", type).put("b", board ?: "")
    companion object {
        fun from(o: JSONObject): Masjid {
            val full = o.optString("f")
            // 1.3 cut long names ("Accaciavile Mus…"); tidy those when read.
            val short = o.optString("s").let { if (it.endsWith("…") && full.isNotBlank()) Masjids.shortName(full) else it }
            return Masjid(o.getString("m"), short, full, o.optString("l"), o.optString("t", "Masjid"), o.optString("b").ifBlank { null })
        }
    }
}

object Masjids {
    val NOOR = Masjid("noorstanger", "Noor", "Musjid-un-Noor", "KwaDukuza", board = "kwadukuza-noor")
    val JAMIA = Masjid("stangermasjid", "Jaamia", "Stanger Jamia Masjid", "KwaDukuza", board = "kwadukuza-jamia")
    val defaults = listOf(NOOR, JAMIA)
    private val known = defaults.associateBy { it.mount }

    private val WORD = Regex("^(masjid|musjid|masjed|musjed|mosque)(-un-|-ul-|-e-)?$", RegexOption.IGNORE_CASE)

    /** "Accaciavile Musjid" → "Accaciavile", "Musjid-un-Noor" → "Noor", "Abdullah Bin Salaam Masjid - Kelvin" → "Abdullah Bin Salaam". */
    fun shortName(full: String): String {
        val base = full.substringBefore(" - ").trim()
        val words = base.replace(Regex("^(Masjid|Musjid|Masjed|Musjed)-(un|ul|e)-", RegexOption.IGNORE_CASE), "")
            .split(Regex("\\s+")).filter { it.isNotEmpty() && !WORD.matches(it) }
        return words.joinToString(" ").ifBlank { base }
    }

    /** Builds a saved masjid from a directory entry, using a known board where we have one. */
    fun fromEntry(e: DirEntry): Masjid = known[e.mount] ?: run {
        val parts = e.name.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val first = parts.firstOrNull() ?: e.mount
        val short = shortName(first)
        val town = parts.drop(1).firstOrNull { !it.equals("RSA", true) && !it.equals("KZN", true) && it.length > 2 }
            ?: e.location.split(',').map { it.trim() }.getOrNull(1) ?: ""
        Masjid(e.mount, short, first, town, e.type)
    }
}

enum class Mode { ADHAAN, ALL, OFF }
enum class Output { AUTO, PHONE, BLUETOOTH }

data class Settings(
    val masjid: String, val mode: Mode, val maxMin: Int, val output: Output,
    val setVolume: Boolean, val volumePct: Int, val muted: Boolean,
    val enabled: Map<String, Boolean> = SALAH_KEYS.associateWith { true },
    val vols: Map<String, Int> = SALAH_KEYS.associateWith { 80 },
    val backup: Boolean = true,
    val missedAlert: Boolean = true,
    val favs: List<Masjid> = Masjids.defaults,
    val remind: Boolean = false,
    val remindAt: Set<String> = setOf("a5"),
    val remindSound: String = "beep",
) {
    val current get() = favs.firstOrNull { it.mount == masjid } ?: favs.first()
}

val SALAH_KEYS = listOf("fajr", "dhuhr", "asr", "maghrib", "esha")

class Prefs(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("azaan", Context.MODE_PRIVATE)

    /** Selected stream (Livemasjid mount). Migrates the 1.0–1.2 ids. */
    var masjid: String
        get() = when (val v = p.getString("masjid", "noorstanger")!!) { "noor" -> "noorstanger"; "jamia" -> "stangermasjid"; else -> v }
        set(v) = p.edit().putString("masjid", v).apply()

    var favs: List<Masjid>
        get() = p.getString("favs", null)?.let { s ->
            runCatching { JSONArray(s).let { a -> (0 until a.length()).map { Masjid.from(a.getJSONObject(it)) } } }.getOrNull()
        }?.takeIf { it.isNotEmpty() } ?: Masjids.defaults
        set(v) = p.edit().putString("favs", JSONArray(v.map { it.json() }).toString()).apply()

    fun current() = favs.firstOrNull { it.mount == masjid } ?: favs.first()
    /** ★ favourites (Livemasjid mounts), shown at the top of the masjid list. Starts with the masjids saved in 1.3. */
    var stars: Set<String>
        get() = p.getString("stars", null)?.let { s -> runCatching { JSONArray(s).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrNull() }?.toSet()
            ?: emptySet()
        set(v) = p.edit().putString("stars", JSONArray(v.toList()).toString()).apply()
    fun setStar(mount: String, on: Boolean) { stars = if (on) stars + mount else stars - mount }

    /** The optional backup: the one saved masjid that isn't the current one (1.3 allowed up to four). */
    fun backupMasjid() = favs.firstOrNull { it.mount != current().mount }
    /** Your masjid, then the backup if any. */
    fun setMasjids(main: Masjid, backup: Masjid?) {
        favs = listOfNotNull(main, backup?.takeIf { it.mount != main.mount }); masjid = main.mount
    }
    fun backups() = if (backup) listOfNotNull(backupMasjid()) else emptyList()

    var mode: Mode
        get() = runCatching { Mode.valueOf(p.getString("mode", "ADHAAN")!!) }.getOrDefault(Mode.ADHAAN)
        set(v) = p.edit().putString("mode", v.name).apply()
    var maxMin: Int
        get() = p.getInt("maxMin", 10)
        set(v) = p.edit().putInt("maxMin", v).apply()
    var output: Output
        get() = runCatching { Output.valueOf(p.getString("output", "AUTO")!!) }.getOrDefault(Output.AUTO)
        set(v) = p.edit().putString("output", v.name).apply()
    var setVolume: Boolean
        get() = p.getBoolean("setVolume", true)
        set(v) = p.edit().putBoolean("setVolume", v).apply()
    var volumePct: Int
        get() = p.getInt("volumePct", 80)
        set(v) = p.edit().putInt("volumePct", v).apply()
    var muted: Boolean
        get() = p.getBoolean("muted", false)
        set(v) = p.edit().putBoolean("muted", v).apply()
    var backup: Boolean
        get() = p.getBoolean("backup", true)
        set(v) = p.edit().putBoolean("backup", v).apply()
    // Salaah reminders (notifications, also shown on a paired watch)
    var remind: Boolean
        get() = p.getBoolean("remind", true)
        set(v) = p.edit().putBoolean("remind", v).apply()
    /** Which moments to remind: a15, a5, a0 (before/at the adhaan), j5 (5 min before jamaat). */
    var remindAt: Set<String>
        get() {
            // One adhaan choice, plus "5 min before jamaat" (on unless switched off).
            val a = p.getString("remindAdhaan", null) ?: (p.getStringSet("remindAt", null)?.firstOrNull { it.startsWith("a") })
                ?: when (p.getInt("remindMin", 5)) { 0 -> "a0"; 15 -> "a15"; else -> "a5" }
            return if (p.getBoolean("remindJamaat", true)) setOf(a, "j5") else setOf(a)
        }
        set(v) {
            p.edit().putString("remindAdhaan", v.firstOrNull { it.startsWith("a") } ?: "a5")
                .putBoolean("remindJamaat", "j5" in v).apply()
        }
    /** One of [Reminders.SOUNDS] keys, or "vibrate". */
    var remindSound: String
        get() = p.getString("remindSound", "beep")!!
        set(v) = p.edit().putString("remindSound", v).apply()

    // Recorded adhaan, played when the masjid isn't live 2 minutes after the adhaan time
    /** Set by Settings → Exit: nothing runs in the background until the app is opened again. */
    var exited: Boolean
        get() = p.getBoolean("exited", false)
        set(v) = p.edit().putBoolean("exited", v).commit().let { }
    var theme: String
        get() = p.getString("theme", "onyx")!!
        set(v) = p.edit().putString("theme", v).apply()
    var themeAuto: Boolean
        get() = p.getBoolean("themeAuto", false)
        set(v) = p.edit().putBoolean("themeAuto", v).apply()
    var themeDay: String
        get() = p.getString("themeDay", "ivory")!!
        set(v) = p.edit().putString("themeDay", v).apply()
    var themeNight: String
        get() = p.getString("themeNight", "onyx")!!
        set(v) = p.edit().putString("themeNight", v).apply()
    var recordedOn: Boolean
        get() = p.getBoolean("recordedOn", true)   // on by default: a recording is built in
        set(v) = p.edit().putBoolean("recordedOn", v).apply()
    var recordedUri: String
        get() = p.getString("recordedUri", "")!!
        set(v) = p.edit().putString("recordedUri", v).apply()
    var recordedName: String
        get() = p.getString("recordedName", "")!!
        set(v) = p.edit().putString("recordedName", v).apply()

    var missedAlert: Boolean
        get() = p.getBoolean("missedAlert", true)
        set(v) = p.edit().putBoolean("missedAlert", v).apply()

    fun enabled(key: String) = p.getBoolean("on_$key", true)
    /** Ramadaan sehri and iftaar alerts. */
    var ramadanAlerts: Boolean
        get() = p.getBoolean("ramadanAlerts", true)
        set(v) = p.edit().putBoolean("ramadanAlerts", v).apply()
    /** Reminders the evening before important Islamic dates. */
    var calendarRemind: Boolean
        get() = p.getBoolean("calendarRemind", true)
        set(v) = p.edit().putBoolean("calendarRemind", v).apply()
    /** Your own moon-sighting correction to the Hijri date: -1, 0 or +1 day. */
    var hijriUser: Long
        get() = p.getLong("hijriUser", 0L)
        set(v) = p.edit().putLong("hijriUser", v).apply()
    fun setEnabled(key: String, on: Boolean) = p.edit().putBoolean("on_$key", on).apply()
    fun vol(key: String) = p.getInt("vol_$key", 80)
    fun setVol(key: String, pct: Int) = p.edit().putInt("vol_$key", pct).apply()

    // First start (1.4): choose masjids, then the setup checklist
    var welcomed: Boolean
        get() = p.getBoolean("onboarded", false)
        set(v) = p.edit().putBoolean("onboarded", v).apply()
    /** True once masjids were chosen (or carried over from an earlier version). */
    val hasChosen get() = p.contains("favs") || p.contains("masjid")
    var samsungDone: Boolean
        get() = p.getBoolean("samsungDone", false)
        set(v) = p.edit().putBoolean("samsungDone", v).apply()

    // Update check
    var latestCode: Int
        get() = p.getInt("latestCode", 0)
        set(v) = p.edit().putInt("latestCode", v).apply()
    var latestName: String
        get() = p.getString("latestName", "")!!
        set(v) = p.edit().putString("latestName", v).apply()
    var latestUrl: String
        get() = p.getString("latestUrl", "")!!
        set(v) = p.edit().putString("latestUrl", v).apply()
    var updateCheckedAt: Long
        get() = p.getLong("updAt", 0)
        set(v) = p.edit().putLong("updAt", v).apply()

    // Cached times per masjid (MasjidBoard Live board or calculated)
    fun timesRaw(m: String): String? = p.getString("times_$m", null)
    fun timesAt(m: String): Long = p.getLong("timesAt_$m", 0)
    fun saveTimes(m: String, raw: String) =
        p.edit().putString("times_$m", raw).putLong("timesAt_$m", System.currentTimeMillis()).apply()

    /** Last "didn't broadcast" message, shown on the dashboard for 6 hours. */
    fun setMissed(text: String) = p.edit().putString("missed", text).putLong("missedAt", System.currentTimeMillis()).apply()
    fun recentMissed(): String? =
        if (System.currentTimeMillis() - p.getLong("missedAt", 0) < 6 * 3600_000L) p.getString("missed", null) else null

    fun settings() = Settings(masjid, mode, maxMin, output, setVolume, volumePct, muted,
        (SALAH_KEYS + "jumuah").associateWith { enabled(it) }, SALAH_KEYS.associateWith { vol(it) }, backup, missedAlert, favs,
        remind, remindAt, remindSound)

    init {
        runCatching {
            // 1.3/1.4 kept up to four masjids: they become favourites; one masjid plus one backup stay selected.
            if (!p.contains("stars") && hasChosen) stars = favs.map { it.mount }.toSet()
            if (favs.size > 2) setMasjids(current(), backupMasjid())
            // 1.8.1: the 1.5 trim could leave an unrelated backup; Noor and Jaamia back each other up.
            if (!p.getBoolean("backupFix", false)) {
                val pair = when (current().mount) { Masjids.NOOR.mount -> Masjids.JAMIA; Masjids.JAMIA.mount -> Masjids.NOOR; else -> null }
                if (pair != null && backupMasjid()?.mount != pair.mount) setMasjids(current(), pair)
                p.edit().putBoolean("backupFix", true).apply()
            }
        }
    }
}

enum class Phase { OFF, RESTING, WAITING, LIVE, CONNECTING, PLAYING, RECONNECTING, OFFLINE }

data class EngineState(val phase: Phase, val title: String, val detail: String) {
    val busy get() = phase == Phase.PLAYING || phase == Phase.CONNECTING || phase == Phase.RECONNECTING
    companion object { val OFF = EngineState(Phase.OFF, "Auto-play is off", "Tap Listen now to hear it live") }
}

/** Tiny main-thread event bus between the service and the screen. */
object Bus {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()
    @Volatile var state: EngineState = EngineState.OFF
        private set
    /** Mounts seen live in the last status check (for "Live" badges in the masjid list). */
    @Volatile var liveMounts: Set<String> = emptySet()

    fun post(s: EngineState) { state = s; notifyAll() }
    fun notifyAll() = main.post { listeners.toList().forEach { it() } }
    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
}
