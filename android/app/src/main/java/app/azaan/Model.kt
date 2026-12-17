package app.azaan

import android.content.Context
import android.os.Handler
import android.os.Looper

data class Masjid(val id: String, val short: String, val full: String, val board: String, val mount: String)

object Masjids {
    val all = listOf(
        Masjid("noor", "Noor", "Musjid-un-Noor", "kwadukuza-noor", "noorstanger"),
        Masjid("jamia", "Jaamia", "Stanger Jamia Masjid", "kwadukuza-jamia", "stangermasjid"),
    )
    fun byId(id: String) = all.firstOrNull { it.id == id } ?: all[0]
    fun byMount(mount: String?) = all.firstOrNull { it.mount == mount }
    fun other(id: String) = all.first { it.id != id }
}

enum class Mode { ADHAAN, ALL, OFF }
enum class Output { AUTO, PHONE, BLUETOOTH }

val SALAH_KEYS = listOf("fajr", "dhuhr", "asr", "maghrib", "esha")

data class Settings(
    val masjid: String, val mode: Mode, val maxMin: Int, val output: Output,
    val setVolume: Boolean, val volumePct: Int, val muted: Boolean,
    val enabled: Map<String, Boolean> = SALAH_KEYS.associateWith { true },
    val vols: Map<String, Int> = SALAH_KEYS.associateWith { 80 },
    val backup: Boolean = true,
    val missedAlert: Boolean = true,
)

class Prefs(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("azaan", Context.MODE_PRIVATE)
    var masjid: String
        get() = p.getString("masjid", "noor")!!
        set(v) = p.edit().putString("masjid", v).apply()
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

    fun board(id: String): String? = p.getString("board_$id", null)
    fun boardAt(id: String): Long = p.getLong("boardAt_$id", 0)
    fun saveBoard(id: String, raw: String) =
        p.edit().putString("board_$id", raw).putLong("boardAt_$id", System.currentTimeMillis()).apply()

    fun enabled(key: String) = p.getBoolean("on_$key", true)
    fun setEnabled(key: String, on: Boolean) = p.edit().putBoolean("on_$key", on).apply()
    fun vol(key: String) = p.getInt("vol_$key", 80)
    fun setVol(key: String, pct: Int) = p.edit().putInt("vol_$key", pct).apply()

    var backup: Boolean
        get() = p.getBoolean("backup", true)
        set(v) = p.edit().putBoolean("backup", v).apply()
    var missedAlert: Boolean
        get() = p.getBoolean("missedAlert", true)
        set(v) = p.edit().putBoolean("missedAlert", v).apply()

    /** Last "didn't broadcast" message, shown on the dashboard for 6 hours. */
    fun setMissed(text: String) = p.edit().putString("missed", text).putLong("missedAt", System.currentTimeMillis()).apply()
    fun recentMissed(): String? =
        if (System.currentTimeMillis() - p.getLong("missedAt", 0) < 6 * 3600_000L) p.getString("missed", null) else null

    fun settings() = Settings(masjid, mode, maxMin, output, setVolume, volumePct, muted,
        SALAH_KEYS.associateWith { enabled(it) }, SALAH_KEYS.associateWith { vol(it) }, backup, missedAlert)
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

    fun post(s: EngineState) { state = s; notifyAll() }
    fun notifyAll() = main.post { listeners.toList().forEach { it() } }
    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
}
