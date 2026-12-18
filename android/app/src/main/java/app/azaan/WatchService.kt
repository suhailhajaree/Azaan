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
        const val OFF = "off"; const val QUIT = "quit"; const val SETTINGS = "settings"; const val MASJID = "masjid"
        private const val POLL_MS = 10_000L
        const val PRE_MIN = 10L
        const val POST_MIN = 20L
        private const val NOTE_ID = 7
        private const val CHANNEL = "status"
        private const val ALERTS = "alerts"
        private const val MISSED_ID = 8

        @Volatile var instance: WatchService? = null
            private set

        fun send(ctx: Context, action: String) {
            val i = Intent(ctx, WatchService::class.java).setAction(action)
            try { ctx.startForegroundService(i) } catch (e: Exception) {
                try { ctx.startService(i) } catch (_: Exception) { }
            }
        }

        /** Window around each adhaan in which the masjid is watched (Adhaan only mode). */
        /** Extra listening time after the jamaat (some masjids only broadcast the salaah). */
        const val JAMAAT_AFTER = 10L

        data class Win(val salah: Salah, val start: ZonedDateTime, val end: ZonedDateTime) {
            val key get() = "${start.toLocalDate()}-${salah.key}"
        }

        /** With only calculated times, the masjid's adhaan can be well after the start time. */
        const val CALC_POST_MIN = 45L

        fun windows(t: DayTimes, only: (String) -> Boolean = { true }): List<Win> = t.adhaans(only).map { (s, a) ->
            val j = s.jamaat?.let { ZonedDateTime.of(a.toLocalDate(), it, ZONE) }?.takeIf { !it.isBefore(a) }
            val post = if (t.calculated) CALC_POST_MIN else POST_MIN
            // Jumu'ah: khutbah, salaah and du'a run long, so keep listening 30 min more.
            val extra = if (s.key == "dhuhr" && a.dayOfWeek == java.time.DayOfWeek.FRIDAY) 30L else 0L
            Win(s, a.minusMinutes(PRE_MIN), maxOf(a.plusMinutes(post), j?.plusMinutes(JAMAAT_AFTER) ?: a).plusMinutes(extra))
        }

        fun currentWindow(t: DayTimes?, at: ZonedDateTime, only: (String) -> Boolean = { true }): Win? =
            t?.let { windows(it, only).firstOrNull { w -> !at.isBefore(w.start) && !at.isAfter(w.end) } }

        fun windowSalah(t: DayTimes?, at: ZonedDateTime, only: (String) -> Boolean = { true }): Salah? =
            currentWindow(t, at, only)?.salah

        /** Minutes after the adhaan time during which a new broadcast still counts as the adhaan. */
        const val ADHAAN_START_MIN = 8L

        /** In "Adhaan only": is now close enough to an adhaan for a new broadcast to start by itself?
         *  Friday's Jumu'ah and calculated (estimated) times keep the whole window. */
        fun adhaanStart(t: DayTimes?, at: ZonedDateTime, only: (String) -> Boolean = { true }): Boolean {
            t ?: return true
            return windows(t, only).any { w ->
                val adhaan = w.start.plusMinutes(PRE_MIN)
                val whole = t.calculated || (w.salah.key == "dhuhr" && adhaan.dayOfWeek == java.time.DayOfWeek.FRIDAY)
                !at.isBefore(w.start) && !at.isAfter(if (whole) w.end else minOf(w.end, adhaan.plusMinutes(ADHAAN_START_MIN)))
            }
        }

        fun inWindow(t: DayTimes?, at: ZonedDateTime, only: (String) -> Boolean = { true }): Boolean =
            t == null || currentWindow(t, at, only) != null // no times yet: better to hear the adhaan than miss it

        fun nextWindow(t: DayTimes?, at: ZonedDateTime, only: (String) -> Boolean = { true }): ZonedDateTime? =
            t?.let { windows(it, only).map { w -> w.start }.firstOrNull { st -> st.isAfter(at) } }

        /**
         * Which broadcast to play. Own masjid first; the other masjid only as a backup during a
         * salaah window while the own masjid isn't live. Returns null when nothing should play.
         */
        fun pick(own: Live?, backup: Live?, mode: Mode, manual: Boolean, inWin: Boolean, backupOn: Boolean,
                 skipped: (Live) -> Boolean): Live? = when {
            own != null && !skipped(own) && (manual || mode == Mode.ALL || (mode == Mode.ADHAAN && inWin)) -> own
            own == null && backupOn && !manual && inWin && mode != Mode.OFF && backup != null && !skipped(backup) -> backup
            else -> null
        }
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
    private var skipKey: String? = null
    // The salaah window being watched, for the "didn't broadcast" alert.
    private var win: Win? = null
    private var winFromStart = false
    private var heardOwn = false
    private var okPolls = 0
    private var playedBackup: Masjid? = null
    private var playStart = 0L
    private var retry = 0
    private var retryPending = false
    private var lastPos = -1L
    private var stalls = 0
    private var polling = false
    private var lastPosted: EngineState? = null

    private val tickR = Runnable { tick() }
    private var src = 0        // which of live.urls is playing
    private var goodSrc = 0    // the last one that worked: tried first next time
    private var lastError = ""
    private val retryR = Runnable { retryPending = false; live?.let { if (want) startAudio((goodSrc + retry) % it.urls.size) } }

    private fun masjid() = prefs.current()
    private fun playing() = prefs.favs.firstOrNull { it.mount == live?.mount } ?: masjid()
    private fun filter(): (String) -> Boolean = if (prefs.mode == Mode.ADHAAN) prefs::enabled else { _ -> true }
    private fun times() = TimesRepo.today(this, masjid())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Pocket Masjid status", NotificationManager.IMPORTANCE_LOW)
            .apply { setShowBadge(false); description = "Shows that Pocket Masjid is waiting or playing" })
        nm.createNotificationChannel(NotificationChannel(ALERTS, "Missed broadcasts", NotificationManager.IMPORTANCE_LOW)
            .apply { description = "Tells you when the masjid didn't broadcast a salaah" })
        session = MediaSession(this, "Pocket Masjid").apply {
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
            QUIT -> { shutdown(); return START_NOT_STICKY }
            PLAY -> { prefs.exited = false; playNow() }
            STOP -> userStop()
            OFF -> { prefs.mode = Mode.OFF; stopAudio() }
            MASJID -> { stopAudio(); live = null; skipKey = null; win = null; TimesRepo.refresh(this, masjid(), true) }
            SETTINGS -> { player?.let { applyOutput(it); it.volume = if (prefs.muted) 0f else 1f }; recorded?.let { val v = if (prefs.muted) 0f else 1f; runCatching { it.setVolume(v, v) } } }
        }
        tick()
        return START_STICKY
    }

    /** Called by AlarmReceiver at the start of a prayer window. */
    fun alarm() = tick()

    // ---------------- decision loop ----------------

    private fun tick() {
        if (dead) return
        if (prefs.exited) { shutdown(); return }
        main.removeCallbacks(tickR)
        if (manual && !want && System.currentTimeMillis() - manualAt > 30 * 60_000L) manual = false
        if (prefs.mode == Mode.OFF && !want && !manual) { post(EngineState.OFF); shutdown(); return }
        val m = masjid()
        TimesRepo.refresh(this, m)
        val t = times()
        val at = now()
        trackWindow(currentWindow(t, at, filter()), at)
        val active = prefs.mode == Mode.ALL || want || manual || inWindow(t, at, prefs::enabled)
        if (!active) {
            releaseWake()
            val next = nextWindow(t, at, prefs::enabled) ?: at.plusMinutes(15)
            scheduleAlarm(next.plusSeconds(1))
            val n = t?.adhaans(prefs::enabled)?.firstOrNull { it.second.isAfter(at) }
            val listen = "Listening for ${m.short} from ${next.format(HM)}"
            post(EngineState(Phase.RESTING, "Waiting for ${n?.first?.name ?: "adhaan"}",
                prefs.recentMissed()?.let { "$it\n$listen" } ?: listen))
            main.postDelayed(tickR, Duration.between(at, next).toMillis().coerceIn(1000, 15 * 60_000L))
            return
        }
        acquireWake()
        if (polling) return
        polling = true
        io.execute {
            val r = runCatching { LiveStatus.fetch() }
            main.post {
                polling = false
                if (dead) return@post
                onStatus(r)
                main.removeCallbacks(tickR)
                main.postDelayed(tickR, POLL_MS)
            }
        }
    }

    private fun onStatus(r: Result<String>) {
        val m = masjid()
        if (r.isFailure) {
            // No way to hear the masjid: at adhaan time play the recorded adhaan straight away.
            if (!want && recorded == null && maybeRecorded(offline = true)) return
            if (recorded != null) return
            if (!want) post(EngineState(Phase.OFFLINE, "No connection",
                if (Net.status(this).online) "Can't reach Livemasjid. Retrying…" else "Your phone is offline. Retrying…"))
            return
        }
        okPolls++
        val json = r.getOrThrow()
        Bus.liveMounts = runCatching { LiveStatus.liveMounts(json) }.getOrDefault(emptySet())
        val own = runCatching { LiveStatus.find(json, m.mount) }.getOrNull()
        val backups = prefs.backups().map { it to runCatching { LiveStatus.find(json, it.mount) }.getOrNull() }
        val cur0 = live
        // Keep the backup that is already playing; otherwise the first saved masjid that is live.
        val (b, bak) = backups.firstOrNull { it.first.mount == cur0?.mount && it.second != null }
            ?: backups.firstOrNull { it.second != null } ?: (null to null)
        if (own != null) heardOwn = true
        if (recorded != null) {
            if (own == null && bak == null) return   // the recording keeps playing
            stopRecorded()                           // the masjid came on: switch to it below
        } else if (!want && own == null && bak == null && maybeRecorded()) return
        if (skipKey != null && skipKey != own?.key && skipKey != bak?.key) skipKey = null // that broadcast ended

        if (want) {
            val cur = live
            val now = when (cur?.mount) { m.mount -> own; b?.mount -> bak; else -> null }
            when {
                now == null || now.start != cur?.start -> stopAudio() // broadcast ended: decide again below
                cur.mount != m.mount && own != null && skipKey != own.key -> { live = own; restart(); return } // own masjid came on
                else -> { watchdog(); limit(); return }
            }
        }
        // "Adhaan only": a broadcast may start by itself only near the adhaan, so a salaah broadcast at jamaat isn't picked up.
        val inWin = if (prefs.mode == Mode.ADHAAN) adhaanStart(times(), now(), filter()) else inWindow(times(), now(), filter())
        val pick = pick(own, bak, prefs.mode, manual, inWin, b != null, { it.key == skipKey })
        if (pick != null) {
            live = pick
            if (pick.mount != m.mount) playedBackup = b
            startAudio(goodSrc)
            return
        }
        live = own
        post(when {
            own == null && manual -> EngineState(Phase.WAITING, "Waiting to play", "${m.short} will play as soon as it goes live")
            own == null -> EngineState(Phase.WAITING, "Not live yet", "${m.short} isn't broadcasting right now")
            own.key == skipKey -> EngineState(Phase.LIVE, "Live now", "Stopped for this broadcast. Tap Listen now to hear it.")
            else -> EngineState(Phase.LIVE, "Live now", "${m.short} is live, but it isn't salaah time")
        })
    }

    /** Opens/closes salaah windows and raises the "didn't broadcast" alert. */
    private fun trackWindow(w: Win?, at: ZonedDateTime) {
        if (w?.key == win?.key) return
        val old = win
        // Only judge a window we watched from its start, with the feed reachable most of the time.
        if (old != null && winFromStart && !heardOwn && okPolls >= 3 && prefs.mode != Mode.OFF) missed(old.salah)
        win = w
        winFromStart = w != null && at.isBefore(w.start.plusMinutes(3))
        heardOwn = false; okPolls = 0; playedBackup = null
    }

    private fun missed(s: Salah) {
        val m = masjid()
        val title = "${m.short} didn't broadcast ${s.name}"
        prefs.setMissed(title)
        if (!prefs.missedAlert) return
        val text = playedBackup?.let { "Nothing came through from ${m.short}, so ${it.short} played instead." }
            ?: "Nothing came through on Livemasjid. This is usually the masjid's equipment or internet, not your phone."
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(MISSED_ID, Notification.Builder(this, ALERTS)
            .setSmallIcon(R.drawable.ic_mark).setColor(getColor(R.color.gold))
            .setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true).build())
    }

    /** Switch to another broadcast without counting it as a new listening session. */
    private fun restart() { retry = 0; startAudio(goodSrc) }

    private fun limit() {
        val max = prefs.maxMin
        if (prefs.mode != Mode.ADHAAN || manual || max <= 0) return
        if (System.currentTimeMillis() - playStart < max * 60_000L) return
        // Jumu'ah plays in full: the khutbah is the point.
        currentWindow(times(), now(), filter())?.let { if (it.salah.key == "dhuhr" && it.start.dayOfWeek == java.time.DayOfWeek.FRIDAY) return }
        val l = live
        stopAudio(); skipKey = l?.key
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
                retry = 0; goodSrc = src; lastError = ""
                val p = playing()
                post(EngineState(Phase.PLAYING, "Playing live",
                    if (p.id != masjid().id) "${p.full} · backup, ${masjid().short} isn't live" else p.full))
                setSessionState()
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            val cause = generateSequence(error.cause) { it.cause }.lastOrNull()
            lastError = error.errorCodeName.removePrefix("ERROR_CODE_") + (cause?.let { " · " + it.javaClass.simpleName } ?: "")
            main.post { drop() }
        }
        override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) main.post { drop() } }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Headphones/car disconnected: stop rather than switch to the loudspeaker.
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) main.post { userStop() }
        }
    }

    private fun startAudio(index: Int) {
        val l = live ?: return
        RecPlayer.pause()   // a live broadcast takes over from a recording
        src = index.coerceIn(0, l.urls.size - 1)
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
        p.setMediaItem(MediaItem.fromUri(l.urls[src]))
        p.prepare()
        p.playWhenReady = true
        player = p
        if (retry == 0) post(EngineState(Phase.CONNECTING, "Connecting…", playing().full))
        setSessionState()
    }

    private fun drop() {
        if (!want || retryPending) return
        retryPending = true
        releasePlayer()
        retry++
        val n = live?.urls?.size ?: 1
        // Try the other servers straight away; back off only once all of them have failed.
        val wait = if (retry % n != 0) 1 else minOf(30, 1 shl minOf(retry / n, 5))
        val why = if (lastError.isNotBlank()) " ($lastError)" else ""
        post(EngineState(Phase.RECONNECTING, "Reconnecting…", "Trying server ${(goodSrc + retry) % n + 1} of $n in $wait s$why"))
        main.postDelayed(retryR, wait * 1000L)
    }

    private fun releasePlayer() {
        player?.let { it.removeListener(listener); it.release() }
        player = null
    }

    // ---------------- recorded adhaan (backup when the masjid is late) ----------------

    private var recorded: android.media.MediaPlayer? = null
    private var recordedKey: String? = null

    /** Plays the recording at adhaan time if the masjid isn't live (or the phone is offline), up to 15 min after; switches to the masjid if it comes on. */
    private fun maybeRecorded(offline: Boolean = false): Boolean {
        if (prefs.mode != Mode.ADHAAN || !prefs.recordedOn) return false
        val at = now()
        val w = currentWindow(times(), at, filter()) ?: return false
        val adhaan = w.start.plusMinutes(PRE_MIN.toLong())
        if (w.key == recordedKey || at.isBefore(adhaan) || at.isAfter(adhaan.plusMinutes(15))) return false
        recordedKey = w.key
        val mp = runCatching {
            android.media.MediaPlayer().apply {
                setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                // The user's own file, or the built-in adhaan (Stanger Jaamia Masjid, used with permission).
                val uri = prefs.recordedUri.ifBlank { "android.resource://$packageName/${R.raw.adhaan_jaamia}" }
                setDataSource(this@WatchService, android.net.Uri.parse(uri))
                setVolume(if (prefs.muted) 0f else 1f, if (prefs.muted) 0f else 1f)
                prepare()
            }
        }.getOrNull() ?: return false
        if (prefs.setVolume) applySystemVolume()
        recorded = mp
        mp.setOnCompletionListener { stopRecorded(); post(EngineState(Phase.WAITING, "Recorded adhaan finished", "${masjid().short} will play if it goes live")) }
        mp.start()
        post(EngineState(Phase.PLAYING, "Recorded adhaan",
            if (offline) "No connection to ${masjid().short}, so your recording is playing"
            else "${masjid().short} isn't live yet, so your recording is playing"))
        return true
    }

    private fun stopRecorded() { recorded?.let { runCatching { it.stop() }; it.release() }; recorded = null }

    private fun stopAudio() {
        stopRecorded()
        want = false; manual = false; retryPending = false
        main.removeCallbacks(retryR)
        releasePlayer()
        setSessionState()
    }

    private fun playNow() {
        manual = true; manualAt = System.currentTimeMillis(); skipKey = null
        if (live?.mount == masjid().mount && !want) startAudio(goodSrc)
        else if (!want) post(EngineState(Phase.WAITING, "Waiting to play", "Checking ${masjid().short}…"))
        tick()
    }

    private fun userStop() {
        val l = live
        stopAudio()
        if (l != null) { skipKey = l.key; post(EngineState(Phase.LIVE, "Stopped", "Plays again at the next broadcast")) }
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
        main.post { runCatching { PrayerWidget.update(this) } }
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
        val m = playing()
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_PLAY_PAUSE)
            .setState(if (want) PlaybackState.STATE_PLAYING else PlaybackState.STATE_STOPPED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
            .build())
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "${m.short} · Live")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, m.full)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "Pocket Masjid")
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
        stopRecorded()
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
