package app.azaan

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** One Livemasjid recording. Livemasjid records at 48 kbit/s, so the file size gives the length. */
data class Rec(val mount: String, val url: String, val start: ZonedDateTime, val bytes: Long) {
    val id: String get() = url.substringAfterLast('/').removeSuffix(".mp3")
    val secs: Int get() = (bytes * 8 / 48_000).toInt()
}

/** What the speech helper worked out about a recording. */
data class Label(val cat: String, val title: String, val snippet: String = "", val lang: String = "")

object Recordings {
    private val FILE = Regex("""-(\d{8})-\w+-(\d{6})\.mp3$""")
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
    private val cache = HashMap<String, List<Rec>>()

    fun cached(mount: String) = cache[mount]

    /** Newest first. Falls back to the copy saved last time when offline. */
    fun fetch(ctx: Context, mount: String): List<Rec> {
        val saved = File(ctx.cacheDir, "rec_$mount.xml")
        val xml = runCatching {
            val c = URL("https://www.livemasjid.com/api/get_mountrecordings.php?mountname=" + Uri.encode(mount) + "&feeditems=300")
                .openConnection() as HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.inputStream.use { it.readBytes().toString(Charsets.ISO_8859_1) }.also { saved.writeText(it) }
        }.getOrElse { if (saved.exists()) saved.readText() else throw it }
        return parse(mount, xml).also { cache[mount] = it }
    }

    fun parse(mount: String, xml: String): List<Rec> =
        Regex("""<enclosure url='([^']+)' length='(\d+)'""").findAll(xml).mapNotNull { m ->
            val url = m.groupValues[1]
            val f = FILE.find(url) ?: return@mapNotNull null
            val start = runCatching { LocalDateTime.parse(f.groupValues[1] + f.groupValues[2], STAMP).atZone(ZONE) }.getOrNull()
                ?: return@mapNotNull null
            Rec(mount, url, start, m.groupValues[2].toLong())
        }.sortedByDescending { it.start }.toList()

    fun length(secs: Int): String = when {
        secs < 60 -> "${secs}s"
        secs < 3600 -> "${secs / 60} min"
        else -> "${secs / 3600} h ${(secs % 3600) / 60} min"
    }
}

/** Labels kept on the phone (recording id → label). */
object Labels {
    private var map: MutableMap<String, Label>? = null
    private fun file(ctx: Context) = File(ctx.filesDir, "labels2.json")

    @Synchronized fun all(ctx: Context): Map<String, Label> {
        map?.let { return it }
        val m = HashMap<String, Label>()
        runCatching {
            val o = JSONObject(file(ctx).readText())
            o.keys().forEach { k ->
                val j = o.getJSONObject(k)
                m[k] = Label(j.optString("c"), j.optString("t"), j.optString("s"), j.optString("l"))
            }
        }
        map = m; return m
    }

    @Synchronized fun put(ctx: Context, id: String, l: Label) {
        val m = all(ctx) as MutableMap
        m[id] = l
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, JSONObject().put("c", v.cat).put("t", v.title).put("s", v.snippet).put("l", v.lang)) }
        file(ctx).writeText(o.toString())
    }
}

/** Plays one recording at a time; survives page changes. */
object RecPlayer {
    private var player: ExoPlayer? = null
    var rec: Rec? = null; private set
    var title: String = ""; private set
    private val listeners = mutableListOf<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.toList().forEach { it() }

    val playing get() = player?.isPlaying == true
    val loading get() = player?.playbackState == Player.STATE_BUFFERING
    val position get() = player?.currentPosition ?: 0L
    val duration get() = player?.duration?.takeIf { it > 0 } ?: ((rec?.secs ?: 0) * 1000L)

    fun play(ctx: Context, r: Rec, name: String, local: Uri?) {
        if (rec?.id == r.id && player != null) { toggle(); return }
        val p = player ?: ExoPlayer.Builder(ctx.applicationContext).build().also {
            player = it
            it.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = changed()
            })
        }
        rec = r; title = name
        p.setMediaItem(MediaItem.fromUri(local ?: Uri.parse(r.url)))
        p.prepare(); p.play()
        changed()
    }

    fun toggle() { player?.let { if (it.isPlaying) it.pause() else it.play() }; changed() }
    fun pause() { if (playing) { player?.pause(); changed() } }
    fun seekBy(ms: Long) { player?.let { it.seekTo((it.currentPosition + ms).coerceIn(0, duration)) }; changed() }
    fun seekTo(ms: Long) { player?.seekTo(ms); changed() }
    fun close() { player?.release(); player = null; rec = null; changed() }
}

/** Saves recordings to Downloads/Pocket Masjid through the system download manager. */
object RecDownloads {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private fun dm(ctx: Context) = ctx.getSystemService(DownloadManager::class.java)

    fun start(ctx: Context, r: Rec, name: String) {
        val safe = name.replace(Regex("""[\\/:*?"<>|]"""), " ").trim()
        val fname = "$safe ${r.start.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HHmm"))}.mp3"
        val req = DownloadManager.Request(Uri.parse(r.url))
            .setTitle(name).setDescription("Pocket Masjid")
            .setMimeType("audio/mpeg")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        if (Build.VERSION.SDK_INT >= 29) req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Pocket Masjid/$fname")
        else req.setDestinationInExternalFilesDir(ctx, Environment.DIRECTORY_DOWNLOADS, fname)
        prefs(ctx).edit().putLong(r.id, dm(ctx).enqueue(req)).apply()
    }

    /** null = not downloaded; 0..99 = downloading; 100 = done. */
    fun progress(ctx: Context, r: Rec): Int? {
        val id = prefs(ctx).getLong(r.id, -1L).takeIf { it >= 0 } ?: return null
        dm(ctx).query(DownloadManager.Query().setFilterById(id))?.use { c ->
            if (!c.moveToFirst()) { prefs(ctx).edit().remove(r.id).apply(); return null }
            val st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            if (st == DownloadManager.STATUS_SUCCESSFUL) return 100
            if (st == DownloadManager.STATUS_FAILED) { prefs(ctx).edit().remove(r.id).apply(); return null }
            val got = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            return ((got * 100) / r.bytes.coerceAtLeast(1)).toInt().coerceIn(0, 99)
        }
        return null
    }

    fun local(ctx: Context, r: Rec): Uri? {
        if (progress(ctx, r) != 100) return null
        return runCatching { dm(ctx).getUriForDownloadedFile(prefs(ctx).getLong(r.id, -1)) }.getOrNull()
    }
}
