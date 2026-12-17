package app.azaan

import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Android Auto (and other media browsers): your masjids, playable when live, and your masjid's latest recordings.
 * The automatic adhaan keeps playing through the car's speakers as usual; this is for choosing what to hear.
 */
class CarService : MediaLibraryService() {
    private lateinit var player: ExoPlayer
    private var session: MediaLibrarySession? = null
    private val io = Executors.newSingleThreadExecutor()
    private val known = ConcurrentHashMap<String, MediaItem>()

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true).build()
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) return
                // One thing at a time: the car's choice takes over from the app's live stream and recordings.
                if (WatchService.instance != null && Bus.state.busy) WatchService.send(this@CarService, WatchService.STOP)
                RecPlayer.pause()
            }
        })
        session = MediaLibrarySession.Builder(this, player, Callback()).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        session?.release(); player.release(); io.shutdown()
        super.onDestroy()
    }

    private fun folder(id: String, title: String) = MediaItem.Builder().setMediaId(id).setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build()).build()

    private fun playable(id: String, uri: String, title: String, sub: String, type: Int, canPlay: Boolean = true) =
        MediaItem.Builder().setMediaId(id).setUri(Uri.parse(uri)).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setSubtitle(sub).setArtist(sub).setIsBrowsable(false).setIsPlayable(canPlay)
                .setMediaType(type).build()).build().also { known[id] = it }

    private fun children(parent: String): List<MediaItem> {
        val prefs = Prefs(this)
        val names = Directory.all(this).associate { it.mount to Masjids.shortName(it.name) }
        return when (parent) {
            ROOT -> listOf(folder(MASJIDS, "Masjids"), folder(RECS, "Recordings"))
            MASJIDS -> {
                val json = runCatching { LiveStatus.fetch() }.getOrNull()
                val mounts = (listOf(prefs.current().mount) + listOfNotNull(prefs.backupMasjid()?.mount) + prefs.stars).distinct()
                mounts.map { m ->
                    val live = json?.let { runCatching { LiveStatus.find(it, m) }.getOrNull() }
                    val name = prefs.favs.firstOrNull { it.mount == m }?.short ?: names[m] ?: m
                    playable("live:$m", live?.urls?.last() ?: "http://livemasjid.com:8000/$m", name,
                        if (live != null) "Live now" else "Not on air", MediaMetadata.MEDIA_TYPE_RADIO_STATION, live != null)
                }.sortedByDescending { it.mediaMetadata.isPlayable == true }
            }
            RECS -> {
                val m = prefs.current()
                val labels = Labels.all(this)
                runCatching { Recordings.fetch(this, m.mount) }.getOrDefault(emptyList()).filter { it.secs >= 20 }.take(40).map { r ->
                    val l = labels[r.id]
                    val date = r.start.format(DAY)
                    val title = when (l?.cat) {
                        "talk", "jumuah" -> l.title.ifBlank { "Talk" }
                        "adhaan", "salaah", "dua" -> "${l.title} · $date"
                        "quran" -> "Qur'an recitation · $date"
                        else -> "Recording · $date"
                    }
                    playable("rec:${r.url}", r.url, title, "${m.short} · ${r.start.format(HM)} · ${Recordings.length(r.secs)}",
                        MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                }
            }
            else -> emptyList()
        }
    }

    private inner class Callback : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(s: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?):
            ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT, "Pocket Masjid"), params))

        override fun onGetChildren(s: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int,
                                   params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val f = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            io.execute { f.set(LibraryResult.ofItemList(ImmutableList.copyOf(runCatching { children(parentId) }.getOrDefault(emptyList())), params)) }
            return f
        }

        override fun onGetItem(s: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String):
            ListenableFuture<LibraryResult<MediaItem>> =
            known[mediaId]?.let { Futures.immediateFuture(LibraryResult.ofItem(it, null)) }
                ?: Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))

        // Browsers send only the id: fill in the address.
        override fun onAddMediaItems(s: MediaSession, controller: MediaSession.ControllerInfo, items: MutableList<MediaItem>):
            ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(items.map { i ->
                known[i.mediaId] ?: when {
                    i.mediaId.startsWith("live:") -> playable(i.mediaId, "http://livemasjid.com:8000/" + i.mediaId.removePrefix("live:"),
                        i.mediaId.removePrefix("live:"), "Live", MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                    i.mediaId.startsWith("rec:") -> playable(i.mediaId, i.mediaId.removePrefix("rec:"), "Recording", "", MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                    else -> i
                }
            }.toMutableList())
    }

    companion object {
        private const val ROOT = "root"; private const val MASJIDS = "masjids"; private const val RECS = "recs"
        private val DAY = DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH)
    }
}
