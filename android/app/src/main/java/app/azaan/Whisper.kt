package app.azaan

import android.app.DownloadManager
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteOrder
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.concurrent.Executors

/**
 * The speech helper: whisper.cpp running on the phone (multilingual "small" model, downloaded once).
 * It listens to the start of each recording and sorts it: Adhaan, Salaah, Qur'an, Jumu'ah or Talk.
 * Nothing is sent anywhere.
 */
object Whisper {
    const val MODEL_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin"
    const val MODEL_MB = 190
    private const val MIN_BYTES = 150_000_000L

    @JvmStatic private external fun nativeInit(path: String): Long
    @JvmStatic private external fun nativeFree(ctx: Long)
    @JvmStatic private external fun nativeRun(ctx: Long, pcm: FloatArray, threads: Int, translate: Boolean): String?

    /** The engine needs a 64-bit ARM phone from about 2018 on (fp16 + dot product). */
    val supported: Boolean by lazy {
        Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a") && runCatching {
            val f = File("/proc/cpuinfo").readText()
            "asimddp" in f && ("fphp" in f || "asimdhp" in f)
        }.getOrDefault(false) && runCatching { System.loadLibrary("pmwhisper"); true }.getOrDefault(false)
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("whisper", Context.MODE_PRIVATE)
    fun modelFile(ctx: Context) = File(ctx.getExternalFilesDir(null), "ggml-small-q5_1.bin")
    fun ready(ctx: Context) = modelFile(ctx).let { it.exists() && it.length() > MIN_BYTES }
    var dismissed: Boolean = false

    fun dismissedFor(ctx: Context) = prefs(ctx).getBoolean("dismissed", false)
    fun dismiss(ctx: Context) = prefs(ctx).edit().putBoolean("dismissed", true).apply()

    /** Model download through the system download manager (Wi-Fi only). */
    fun download(ctx: Context) {
        val f = modelFile(ctx); f.delete()
        val req = DownloadManager.Request(Uri.parse(MODEL_URL))
            .setTitle("Pocket Masjid speech helper")
            .setDescription("One-time download, $MODEL_MB MB")
            .setAllowedOverMetered(false)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationUri(Uri.fromFile(f))
        prefs(ctx).edit().putLong("dl", ctx.getSystemService(DownloadManager::class.java).enqueue(req)).apply()
    }

    /** null = no download running; else 0..100. */
    fun downloadProgress(ctx: Context): Int? {
        val id = prefs(ctx).getLong("dl", -1L).takeIf { it >= 0 } ?: return null
        ctx.getSystemService(DownloadManager::class.java).query(DownloadManager.Query().setFilterById(id))?.use { c ->
            if (!c.moveToFirst()) return null
            val st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            if (st == DownloadManager.STATUS_SUCCESSFUL || st == DownloadManager.STATUS_FAILED) {
                prefs(ctx).edit().remove("dl").apply(); return null
            }
            val got = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)).takeIf { it > 0 } ?: (MODEL_MB * 1_000_000L)
            return ((got * 100) / total).toInt().coerceIn(0, 99)
        }
        return null
    }

    fun remove(ctx: Context) { stop(); modelFile(ctx).delete() }

    // ---- sorting queue ----
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var ctxPtr = 0L
    @Volatile private var queue: List<Rec> = emptyList()
    @Volatile var busy = false; private set
    @Volatile var done = 0; private set
    @Volatile var total = 0; private set
    @Volatile private var running = false
    var onChange: (() -> Unit)? = null

    /** Sort these (newest first), skipping ones already labelled. Replaces any earlier queue. */
    fun sort(ctx: Context, recs: List<Rec>) {
        if (!supported || !ready(ctx)) return
        val known = Labels.all(ctx)
        queue = recs.filter { it.id !in known }
        total = queue.size; done = 0
        if (queue.isEmpty() || running) return
        running = true
        val app = ctx.applicationContext
        io.execute {
            try {
                if (ctxPtr == 0L) ctxPtr = nativeInit(modelFile(app).absolutePath)
                while (ctxPtr != 0L) {
                    val r = queue.firstOrNull() ?: break
                    queue = queue.drop(1)
                    busy = true; post()
                    val l = runCatching { label(app, r) }.getOrNull()
                    if (l != null) Labels.put(app, r.id, l)
                    done++; post()
                }
            } finally { busy = false; running = false; post() }
        }
    }

    fun stop() { queue = emptyList() }
    private fun post() = main.post { onChange?.invoke() }

    private fun threads() = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

    /** Listen to the opening and decide what the recording is. */
    private fun label(ctx: Context, r: Rec): Label {
        if (r.secs < 20) return Label("short", "Short clip")
        val head = pcm(ctx, r, 0, 30) ?: throw IllegalStateException("no audio")
        val out = nativeRun(ctxPtr, head, threads(), false) ?: throw IllegalStateException("whisper failed")
        val lang = out.substringBefore('\n'); val text = out.substringAfter('\n').trim()
        val t = text.lowercase()
        val salah = salahName(ctx, r)
        val adhaan = has(t, "حي على", "حى على", "أشهد", "اشهد", "hayya", "ashhadu", "ash-hadu", "come to prayer", "come to success", "bear witness", "none worthy of worship", "messenger of allah")
        val iqamah = has(t, "قد قامت", "qad qamat")
        val dua = has(t, "برحمتك", "نستغي", "قيوم", "اللهم", "سبحانك إني", "ربنا آتنا", "ربنا اتنا", "o allah", "allahumma")
        val takbeer = t.trimStart().let { it.startsWith("الله أك") || it.startsWith("والله أك") || it.startsWith("اللّه أك") || it.startsWith("allahu akbar") }
        val prayer = has(t, "مالك يوم الدين", "الرحمن الرحيم", "سمع الله", "رب العالمين", "الحمد لله رب", "إياك نعبد", "اياك نعبد", "ولا الضالين", "sami'allah", "samiallah", "rabbil alamin", "lord of the worlds")
        val durood = has(t, "صلى الله عليه", "صل على", "صلي على", "اللهم صل", "على سيدنا محمد", "salawat", "durood")
        val sung = Melody.melodic(head)   // Qur'an and salaah are recited in long held notes; du'a is read like speech
        val arabic = text.count { it in '\u0600'..'\u06FF' } > text.length / 2
        val friday = r.start.dayOfWeek == DayOfWeek.FRIDAY && r.start.toLocalTime().let { it > LocalTime.of(11, 30) && it < LocalTime.of(14, 30) }
        return when {
            adhaan && r.secs < 9 * 60 -> Label("adhaan", listOfNotNull(salah, "Adhaan").joinToString(" "), lang = lang)
            adhaan -> Label("salaah", listOfNotNull(salah, "Adhaan & Salaah").joinToString(" "), lang = lang)
            iqamah -> Label("salaah", listOfNotNull(salah, "Salaah").joinToString(" "), lang = lang)
            durood -> Label("dua", "Dhikr & durood", lang = lang)
            (prayer || takbeer) && sung && !dua -> Label("salaah", listOfNotNull(salah, "Salaah").joinToString(" "), lang = lang)
            arabic && !sung || dua -> Label("dua", listOfNotNull("Du'a", salah?.let { "after $it" }).joinToString(" "), lang = lang)
            arabic && lang == "ar" -> Label("quran", "Qur'an recitation", lang = lang)
            else -> {
                // A talk: get the gist in English from a little later on, where the speaker has settled in.
                // Skip pauses: try later parts until there's real speech.
                var gist = ""
                for (from in listOf(45, 180, 420, 0)) {
                    if (from > 0 && from + 30 > r.secs) continue
                    gist = clean(pcm(ctx, r, from, 75)?.let { nativeRun(ctxPtr, it, threads(), true) }?.substringAfter('\n').orEmpty())
                    if (gist.length >= 40) break
                }
                val snippet = (if (gist.isNotBlank()) gist else clean(text)).take(220)
                Label(if (friday) "jumuah" else "talk",
                    topic(gist.ifBlank { clean(text) }).let { if (it == "Talk" && friday) "Jumu'ah bayaan" else it }, snippet, lang)
            }
        }
    }

    /** Drops Whisper's sound notes like "(clears throat)" or "[Music]". */
    private fun clean(t: String) = t.replace(Regex("""[(\[*][^)\]*]{0,40}[)\]*]"""), " ").replace(Regex("""\s+"""), " ").trim()

    /** A short heading for a talk from its opening words, e.g. "Patience in hard times". */
    fun topic(text: String): String {
        val t = text.replace(Regex("""\s+"""), " ").trim()
        val cue = Regex("""(?i)\b(?:speak(?:ing)? about|talk(?:ing)? about|discuss(?:ing)?|topic (?:is|of)|subject (?:is|of)|lesson (?:is )?(?:on|about)|reflect(?:ing)? on|focus(?:ing)? on|look(?:ing)? at|explain(?:ing)?)\s+(?:the\s+(?:topic|subject|importance)\s+of\s+)?(.+)""")
        val raw = cue.find(t)?.groupValues?.get(1)
            ?: t.split(Regex("""(?<=[.!?])\s+""")).firstOrNull { it.split(" ").size >= 4 && !Regex("""(?i)^(bismillah|in the name|all praise|peace be|assalam|alhamdulillah|respected|my dear|dear)""").containsMatchIn(it) }
            ?: return "Talk"
        val words = raw.split(Regex("""[.,;:!?]""")).first().trim().split(" ").filter { it.isNotBlank() }
            .dropWhile { it.lowercase() in setOf("and", "so", "but", "now", "then", "because", "also", "well", "okay", "ok") }
        if (words.isEmpty()) return "Talk"
        val short = words.take(7).joinToString(" ").trimEnd('-', ' ')
        return short.replaceFirstChar { it.uppercase() } + if (words.size > 7) "…" else ""
    }

    private fun has(t: String, vararg w: String) = w.any { it.lowercase() in t }

    /** Which salaah a recording most likely belongs to, from the time of day. */
    fun salahName(ctx: Context, r: Rec): String? {
        // Match against the masjid's own timetable when we have it: from 10 min before adhaan to 25 min after jamaat.
        val m = Prefs(ctx).favs.firstOrNull { it.mount == r.mount }
        val t = r.start.toLocalTime()
        m?.let { TimesRepo.today(ctx, it) }?.rows?.filter { it.playable && it.adhaan != null }?.firstOrNull { s ->
            val a = s.adhaan!!; val j = s.jamaat ?: a.plusMinutes(15)
            t >= a.minusMinutes(10) && t <= j.plusMinutes(25)
        }?.let { return if (it.key == "dhuhr" && r.start.dayOfWeek == DayOfWeek.FRIDAY) "Jumu'ah" else it.name }
        // Otherwise the usual South African windows.
        val h = r.start.hour + r.start.minute / 60.0
        return when {
            h in 3.0..7.0 -> "Fajr"
            h in 11.5..14.5 -> if (r.start.dayOfWeek == DayOfWeek.FRIDAY) "Jumu'ah" else "Dhuhr"
            h in 14.5..17.6 -> "Asr"
            h in 17.6..19.8 -> "Maghrib"
            h in 19.0..22.5 -> "Esha"
            else -> null
        }
    }

    /** Download [len] seconds starting at [from] seconds and decode to 16 kHz mono floats. */
    private fun pcm(ctx: Context, r: Rec, from: Int, len: Int): FloatArray? {
        val bps = 6000L   // 48 kbit/s
        val a = from * bps; val b = minOf(r.bytes, (from + len) * bps) - 1
        val tmp = File(ctx.cacheDir, "w_${r.id}.mp3")
        try {
            val c = URL(r.url).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.setRequestProperty("Range", "bytes=$a-$b")
            c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            return decode(tmp)
        } finally { tmp.delete() }
    }

    private fun decode(f: File): FloatArray? {
        val ex = MediaExtractor(); ex.setDataSource(f.absolutePath)
        val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0); codec.start()
        val out = ArrayList<Short>(rate * 80)
        val info = MediaCodec.BufferInfo()
        var inDone = false
        try {
            while (true) {
                if (!inDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) ch = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (o >= 0) {
                    val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                    var k = 0
                    while (k + ch <= buf.remaining()) { out.add(buf.get(k)); k += ch }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally { codec.stop(); codec.release(); ex.release() }
        if (out.isEmpty()) return null
        // Resample to 16 kHz by averaging (speech only, so this is plenty).
        val step = rate / 16_000.0
        val n = (out.size / step).toInt()
        return FloatArray(n) { j ->
            val s = (j * step).toInt(); val e = minOf(out.size, ((j + 1) * step).toInt().coerceAtLeast(s + 1))
            var sum = 0f; for (q in s until e) sum += out[q]; sum / (e - s) / 32768f
        }
    }
}

/** Sound-only check, kept apart from the engine so it can be tested on its own. */
object Melody {
    /**
     * True when the voice is held in long notes, as in Qur'an recitation, rather than read like speech.
     * Share of voiced time in notes of 0.4 s or more: du'a measured 5-26 %, recitation 40-79 %, talks 0 %.
     */
    fun melodic(x: FloatArray, sr: Int = 16_000): Boolean {
        val fl = sr * 40 / 1000; val hop = sr / 100; val lo = sr / 400; val hi = sr / 75
        val n = ((x.size - fl) / hop).coerceAtLeast(0)
        if (n < 100) return false
        val en = FloatArray(n); val pitched = BooleanArray(n)
        val fr = FloatArray(fl)
        for (f in 0 until n) {
            val o = f * hop
            var mean = 0f; for (i in 0 until fl) mean += x[o + i]; mean /= fl
            var e = 0f; for (i in 0 until fl) { fr[i] = x[o + i] - mean; e += fr[i] * fr[i] }
            en[f] = kotlin.math.sqrt(e / fl)
            if (e <= 0f) continue
            var best = 0f
            for (k in lo until hi) {
                var a = 0f; for (i in 0 until fl - k) a += fr[i] * fr[i + k]
                if (a > best) best = a
            }
            pitched[f] = best / e > 0.55f
        }
        val thr = en.sorted()[(n * 0.3).toInt()] * 1.5f
        var voiced = 0; var inLong = 0; var run = 0
        for (f in 0..n) {
            val v = f < n && pitched[f] && en[f] > thr
            if (v) { voiced++; run++ } else { if (run >= 40) inLong += run; run = 0 }
        }
        return voiced > 0 && inLong.toFloat() / voiced >= 0.33f
    }

}
