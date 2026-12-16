package app.azaan

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.time.Duration
import java.time.ZonedDateTime
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Always-on engine. In "Adhaan only" mode it sleeps between prayer windows and is woken by an
 * exact alarm shortly before each adhaan; inside a window (or in "Everything" mode) it checks
 * Livemasjid every 10 s and plays the stream as soon as the masjid is live.
 */
class WatchService : Service() {

    companion object {
        const val TICK = "tick"; const val PLAY = "play"; const val STOP = "stop"
        const val OFF = "off"; const val SETTINGS = "settings"; const val MASJID = "masjid"
        private const val POLL_MS = 10_000L
        const val PRE_MIN = 10L
        const val POST_MIN = 20L
        private const val NOTE_ID = 7
        private const val CHANNEL = "status"

        @Volatile var instance: WatchService? = null
            private set

        fun send(ctx: Context, action: String) {
            val i = Intent(ctx, WatchService::class.java).setAction(action)
            try { ctx.startForegroundService(i) } catch (e: Exception) {
                try { ctx.startService(i) } catch (_: Exception) { }
            }
        }

        /** Window around each adhaan in which the masjid is watched (Adhaan only mode). */
        fun windowSalah(t: DayTimes?, at: ZonedDateTime, only: (String) -> Boolean = { true }): Salah? =
            t?.adhaans(only)?.firstOrNull { (_, a) -> !at.isBefore(a.minusMinutes(PRE_MIN)) && !at.isAfter(a.plusMinutes(POST_MIN)) }?.first

        fun inWindow(t: DayTimes?, at: ZonedDateTime, only: (String) -> Boolean = { true }): Boolean =
            t == null || windowSalah(t, at, only) != null // no times yet: better to hear the adhaan than miss it

        fun nextWindow(t: DayTimes?, at: ZonedDateTime, only: (String) -> Boolean = { true }): ZonedDateTime? =
            t?.adhaans(only)?.map { it.second.minusMinutes(PRE_MIN) }?.firstOrNull { it.isAfter(at) }
    }

    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var session: MediaSession
    private lateinit var nm: NotificationManager
    private var wake: PowerManager.WakeLock? = null
    private var player: ExoPlayer? = null
    private var dead = false

    private var live: Live? = null
    private var want = false
    private var manual = false
    private var manualAt = 0L
    private var skipStart: String? = null
    private var playStart = 0L
    private var retry = 0
    private var retryPending = false
    private var lastPos = -1L
    private var stalls = 0
    private var polling = false
    private var lastPosted: EngineState? = null

    private val tickR = Runnable { tick() }
    private val retryR = Runnable { retryPending = false; if (want && live != null) startAudio(retry % 2 == 0) }

    private fun masjid() = Masjids.byId(prefs.masjid)
    private fun times() = TimesRepo.today(this, masjid())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Azaan status", NotificationManager.IMPORTANCE_LOW)
            .apply { setShowBadge(false); description = "Shows that Azaan is waiting or playing" })
        session = MediaSession(this, "Azaan").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = playNow()
                override fun onPause() = userStop()
                override fun onStop() = userStop()
            })
            isActive = true
        }
        setSessionState()
        goForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        when (intent?.action) {
            PLAY -> playNow()
            STOP -> userStop()
            OFF -> { prefs.mode = Mode.OFF; stopAudio() }
            MASJID -> { stopAudio(); live = null; skipStart = null; TimesRepo.refresh(this, masjid(), true) }
            SETTINGS -> player?.let { applyOutput(it); it.volume = if (prefs.muted) 0f else 1f }
        }
        tick()
        return START_STICKY
    }

    /** Called by AlarmReceiver at the start of a prayer window. */
    fun alarm() = tick()

    // ---------------- decision loop ----------------

    private fun tick() {
        if (dead) return
        main.removeCallbacks(tickR)
        if (manual && !want && System.currentTimeMillis() - manualAt > 30 * 60_000L) manual = false
        if (prefs.mode == Mode.OFF && !want && !manual) { post(EngineState.OFF); shutdown(); return }
        val m = masjid()
        TimesRepo.refresh(this, m)
        val t = times()
        val at = now()
        val active = prefs.mode == Mode.ALL || want || manual || inWindow(t, at, prefs::enabled)
        if (!active) {
            releaseWake()
            val next = nextWindow(t, at, prefs::enabled) ?: at.plusMinutes(15)
            scheduleAlarm(next.plusSeconds(1))
            val n = t?.adhaans(prefs::enabled)?.firstOrNull { it.second.isAfter(at) }
            post(EngineState(Phase.RESTING, "Waiting for ${n?.first?.name ?: "adhaan"}",
                "Listening for ${m.short} from ${next.format(HM)}"))
            main.postDelayed(tickR, Duration.between(at, next).toMillis().coerceIn(1000, 15 * 60_000L))
            return
        }
        acquireWake()
        if (polling) return
        polling = true
        io.execute {
            val r = runCatching { LiveStatus.check(m.mount) }
            main.post {
                polling = false
                if (dead) return@post
                onStatus(r)
                main.removeCallbacks(tickR)
                main.postDelayed(tickR, POLL_MS)
            }
        }
    }

    private fun onStatus(r: Result<Live?>) {
        val m = masjid()
        if (r.isFailure) {
            if (!want) post(EngineState(Phase.OFFLINE, "No connection", "Can't reach Livemasjid. Retrying…"))
            return
        }
        val l = r.getOrNull()
        live = l
        if (l == null) {
            if (want) stopAudio()
            post(if (manual) EngineState(Phase.WAITING, "Waiting to play", "${m.short} will play as soon as it goes live")
                 else EngineState(Phase.WAITING, "Not live yet", "${m.short} isn't broadcasting right now"))
            return
        }
        if (skipStart != null && skipStart != l.start) skipStart = null // a new broadcast
        if (want) { watchdog(); limit(); return }
        when {
            skipStart == l.start -> post(EngineState(Phase.LIVE, "Live now", "Stopped for this broadcast. Tap Play now to listen."))
            manual || prefs.mode == Mode.ALL || inWindow(times(), now(), prefs::enabled) -> startAudio(false)
            else -> post(EngineState(Phase.LIVE, "Live now", "${m.short} is live, but it isn't adhaan time"))
        }
    }

    private fun limit() {
        val max = prefs.maxMin
        if (prefs.mode != Mode.ADHAAN || manual || max <= 0) return
        if (System.currentTimeMillis() - playStart < max * 60_000L) return
        val l = live
        stopAudio(); skipStart = l?.start
        post(EngineState(Phase.LIVE, "Adhaan finished", "Stopped after $max min. Plays again at the next adhaan."))
    }

    /** Reconnects if the stream silently stops moving. */
    private fun watchdog() {
        val p = player ?: return
        if (!p.playWhenReady || p.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) { lastPos = -1; return }
        val pos = p.currentPosition
        stalls = if (lastPos >= 0 && pos == lastPos) stalls + 1 else 0
        lastPos = pos
        if (stalls >= 2) drop()
    }

    // ---------------- playback ----------------

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && want) {
                retry = 0
                post(EngineState(Phase.PLAYING, "Playing live", masjid().full + if (manual) " · Play now" else ""))
                setSessionState()
            }
        }
        override fun onPlayerError(error: PlaybackException) { main.post { drop() } }
        override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) main.post { drop() } }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Headphones/car disconnected: stop rather than switch to the loudspeaker.
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) main.post { userStop() }
        }
    }

    private fun startAudio(alt: Boolean) {
        val l = live ?: return
        main.removeCallbacks(retryR)
        if (!want) { playStart = System.currentTimeMillis(); retry = 0; if (prefs.setVolume) applySystemVolume() }
        want = true; lastPos = -1; stalls = 0
        releasePlayer()
        val p = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        p.addListener(listener)
        applyOutput(p)
        p.volume = if (prefs.muted) 0f else 1f
        p.setMediaItem(MediaItem.fromUri(if (alt) l.fallback else l.url))
        p.prepare()
        p.playWhenReady = true
        player = p
        if (retry == 0) post(EngineState(Phase.CONNECTING, "Connecting…", masjid().full))
        setSessionState()
    }

    private fun drop() {
        if (!want || retryPending) return
        retryPending = true
        releasePlayer()
        retry++
        val wait = minOf(30, 1 shl minOf(retry, 5))
        post(EngineState(Phase.RECONNECTING, "Reconnecting…", "Stream dropped. Trying again in $wait s"))
        main.postDelayed(retryR, wait * 1000L)
    }

    private fun releasePlayer() {
        player?.let { it.removeListener(listener); it.release() }
        player = null
    }

    private fun stopAudio() {
        want = false; manual = false; retryPending = false
        main.removeCallbacks(retryR)
        releasePlayer()
        setSessionState()
    }

    private fun playNow() {
        manual = true; manualAt = System.currentTimeMillis(); skipStart = null
        if (live != null && !want) startAudio(false)
        else if (!want) post(EngineState(Phase.WAITING, "Waiting to play", "Checking ${masjid().short}…"))
        tick()
    }

    private fun userStop() {
        val l = live
        stopAudio()
        if (l != null) { skipStart = l.start; post(EngineState(Phase.LIVE, "Stopped", "Plays again at the next broadcast")) }
        tick()
    }

    private fun applyOutput(p: ExoPlayer) {
        val am = getSystemService(AudioManager::class.java)
        val devs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        p.setPreferredAudioDevice(when (prefs.output) {
            Output.PHONE -> devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            Output.BLUETOOTH -> devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            Output.AUTO -> null
        })
    }

    private fun applySystemVolume() {
        try {
            val am = getSystemService(AudioManager::class.java)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val s = windowSalah(times(), now())
            val pct = if (s != null) prefs.vol(s.key) else prefs.volumePct
            am.setStreamVolume(AudioManager.STREAM_MUSIC, (max * pct / 100.0).roundToInt().coerceIn(0, max), 0)
        } catch (_: Exception) { } // e.g. Do Not Disturb
    }

    // ---------------- power, alarms, notification ----------------

    private fun acquireWake() {
        val w = wake ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "azaan:watch").apply { setReferenceCounted(false) }
        wake = w
        w.acquire(60 * 60_000L) // re-armed every tick; the timeout is only a safety net
    }

    private fun releaseWake() { wake?.let { if (it.isHeld) it.release() } }

    private fun alarmIntent() = PendingIntent.getBroadcast(this, 1, Intent(this, AlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun scheduleAlarm(at: ZonedDateTime) {
        val am = getSystemService(AlarmManager::class.java)
        val ms = at.toInstant().toEpochMilli()
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, alarmIntent())
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, alarmIntent())
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, alarmIntent())
        }
    }

    private fun post(s: EngineState) {
        Bus.post(s)
        if (s != lastPosted && !dead) { lastPosted = s; nm.notify(NOTE_ID, notification()) }
        if (::session.isInitialized) setSessionState()
    }

    private fun goForeground() {
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(NOTE_ID, notification())
    }

    private fun action(a: String, label: String, icon: Int) = Notification.Action.Builder(
        Icon.createWithResource(this, icon), label,
        PendingIntent.getForegroundService(this, a.hashCode(), Intent(this, WatchService::class.java).setAction(a),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()

    private fun notification(): Notification {
        val s = Bus.state
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mark)
            .setColor(getColor(R.color.gold))
            .setContentTitle(s.title)
            .setContentText(s.detail)
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
        if (want) {
            b.addAction(action(STOP, "Stop", R.drawable.ic_stop))
            if (::session.isInitialized)
                b.setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0))
        } else {
            b.addAction(action(PLAY, "Play now", R.drawable.ic_play))
            b.addAction(action(OFF, "Turn off", R.drawable.ic_off))
        }
        return b.build()
    }

    /** Keeps the watch / lock-screen / car controls in step. */
    private fun setSessionState() {
        if (!::session.isInitialized) return
        val m = masjid()
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_PLAY_PAUSE)
            .setState(if (want) PlaybackState.STATE_PLAYING else PlaybackState.STATE_STOPPED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
            .build())
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "${m.short} · Live")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, m.full)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "Azaan")
            .build())
    }

    private fun shutdown() {
        stopAudio()
        releaseWake()
        getSystemService(AlarmManager::class.java).cancel(alarmIntent())
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        dead = true
        instance = null
        main.removeCallbacksAndMessages(null)
        releasePlayer()
        releaseWake()
        session.release()
        io.shutdownNow()
        Bus.post(EngineState.OFF)
        super.onDestroy()
    }
}
