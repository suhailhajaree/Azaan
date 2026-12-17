package app.azaan

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

data class DirEntry(val name: String, val mount: String, val type: String, val location: String,
                    val lat: Double? = null, val lng: Double? = null) {
    /** Distance in km to a point, or null when Livemasjid has no position for this stream. */
    fun km(la: Double, lo: Double): Double? {
        val a = lat ?: return null; val b = lng ?: return null
        val r = Math.toRadians(1.0)
        val h = Math.sin((a - la) * r / 2).let { it * it } + Math.cos(a * r) * Math.cos(la * r) * Math.sin((b - lo) * r / 2).let { it * it }
        return 6371 * 2 * Math.asin(Math.sqrt(h))
    }
    /** Lower-case text used for searching. */
    val hay = "$name $location $mount".lowercase()
}

/**
 * Livemasjid's list of streams (masjids, Ulema, institutions). A copy ships with the app;
 * a fresh copy is read from the Livemasjid home page at most once a week.
 */
object Directory {
    private const val URL = "https://www.livemasjid.com/"
    private const val WEEK = 7 * 24 * 3600_000L
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var cache: List<DirEntry>? = null

    fun all(ctx: Context): List<DirEntry> {
        cache?.let { return it }
        val f = File(ctx.filesDir, "directory.json")
        val bundled = fromJson(ctx.assets.open("directory.json").bufferedReader().use { it.readText() })
        if (!f.exists()) return bundled.also { cache = it }
        // A refreshed list (from the home page) has no positions: take them from the bundled list.
        val pos = bundled.filter { it.lat != null }.associateBy { it.mount }
        val fresh = runCatching { fromJson(f.readText()) }.getOrNull() ?: return bundled.also { cache = it }
        return fresh.map { e -> if (e.lat == null) pos[e.mount]?.let { e.copy(lat = it.lat, lng = it.lng) } ?: e else e }.also { cache = it }
    }

    fun refresh(ctx: Context) {
        val f = File(ctx.filesDir, "directory.json")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < WEEK) return
        io.execute {
            runCatching {
                val list = parse(TimesRepo.get(URL, 20_000))
                if (list.size > 50) { // sanity check before replacing the list
                    val pos = all(ctx).associateBy { it.mount }   // the home page has no positions: keep the ones we have
                    val merged = list.map { e -> pos[e.mount]?.let { e.copy(lat = it.lat, lng = it.lng) } ?: e }
                    f.writeText(toJson(merged)); cache = merged; Bus.notifyAll()
                }
            }
        }
    }

    fun search(list: List<DirEntry>, q: String, type: String?): List<DirEntry> {
        val words = q.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return list.filter { e -> (type == null || e.type == type) && words.all { it in e.hay } }
    }

    private val BLOCK = Regex("""class="location d-none">(.*?)</p>.*?src="\./images/([A-Za-z]+)Logo\.png".*?class="text-muted masjidname" href="/([^"]+)">(.*?)</a>""",
        RegexOption.DOT_MATCHES_ALL)

    fun parse(html: String): List<DirEntry> {
        val seen = HashSet<String>()
        return BLOCK.findAll(html).mapNotNull { m ->
            val (loc, type, mount, name) = m.destructured
            if (!seen.add(mount)) null else DirEntry(unescape(name).trim(), mount, type, unescape(loc).trim())
        }.toList()
    }

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&#039;", "'").replace("&quot;", "\"")
        .replace("&lt;", "<").replace("&gt;", ">")

    fun fromJson(raw: String): List<DirEntry> = JSONArray(raw).let { a ->
        (0 until a.length()).map { a.getJSONObject(it).let { o -> DirEntry(o.getString("n"), o.getString("m"), o.getString("t"), o.optString("l"),
            if (o.has("a")) o.getDouble("a") else null, if (o.has("o")) o.getDouble("o") else null) } }
    }

    fun toJson(list: List<DirEntry>) = JSONArray(list.map { JSONObject().put("n", it.name).put("m", it.mount).put("t", it.type).put("l", it.location)
        .apply { it.lat?.let { v -> put("a", v) }; it.lng?.let { v -> put("o", v) } } }).toString()
}
