package app.azaan

import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Livemasjid recordings for one masjid: newest first, grouped by day, with search, filters,
 * play, download and share. With the speech helper they are also sorted into Adhaan, Salaah, Talks…
 */
class RecordingsUi(private val root: View, private val onPickMasjid: () -> Unit, private val stopLive: () -> Unit) {
    private val ctx = root.context
    private val dp = ctx.resources.displayMetrics.density
    private fun c(id: Int) = ctx.getColor(id)
    private fun px(v: Int) = (v * dp).toInt()
    private fun <T : View> v(id: Int): T = root.findViewById(id)
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var mount = ""
    private var masjidName = ""
    private var all: List<Rec> = emptyList()
    private var loading = false
    private var failed = false
    private var filter = "all"
    private var query = ""

    private sealed class Item {
        data class Head(val text: String) : Item()
        data class Row(val r: Rec) : Item()
    }
    private var items: List<Item> = emptyList()

    private val list: ListView = v(R.id.recList)
    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(i: Int) = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(i: Int) = if (items[i] is Item.Head) 0 else 1
        override fun isEnabled(i: Int) = false
        override fun getView(i: Int, convert: View?, parent: ViewGroup): View = when (val it = items[i]) {
            is Item.Head -> ((convert as? TextView) ?: TextView(ctx).apply {
                textSize = 12f; letterSpacing = 0.08f; typeface = MEDIUM; setTextColor(c(R.color.gold))
                setPadding(px(4), px(14), 0, px(2))
            }).apply { text = it.text }
            is Item.Row -> bind((convert as? LinearLayout) ?: newRow(), it.r)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (root.visibility != View.VISIBLE) return
            renderPlayer(); smartCard()
            if (busyDownloads) adapter.notifyDataSetChanged()
            main.postDelayed(this, 1000)
        }
    }
    private var busyDownloads = false

    init {
        list.adapter = adapter
        v<View>(R.id.recMasjid).setOnClickListener { onPickMasjid() }
        v<EditText>(R.id.recSearch).addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { query = s.toString().trim().lowercase(); refresh() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        v<View>(R.id.recSmart).setOnClickListener { smartSetup() }
        v<View>(R.id.recSmartClose).setOnClickListener { Whisper.dismiss(ctx); smartCard() }
        v<View>(R.id.recToggle).setOnClickListener { RecPlayer.toggle() }
        v<View>(R.id.recBack).setOnClickListener { RecPlayer.seekBy(-15_000) }
        v<View>(R.id.recFwd).setOnClickListener { RecPlayer.seekBy(15_000) }
        v<View>(R.id.recNowClose).setOnClickListener { RecPlayer.close() }
        v<SeekBar>(R.id.recSeek).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, user: Boolean) { if (user) RecPlayer.seekTo(p * 1000L) }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        RecPlayer.listen { renderPlayer(); adapter.notifyDataSetChanged() }
        Whisper.onChange = { smartCard(); refresh() }
    }

    /** Called when the tab is shown. */
    fun show(m: String, name: String) {
        masjidName = name
        v<TextView>(R.id.recMasjid).text = name
        if (m != mount) { mount = m; all = Recordings.cached(m) ?: emptyList(); load() }
        else if (all.isEmpty() && !loading) load()
        refresh(); smartCard(); renderPlayer()
        main.removeCallbacks(tick); main.post(tick)
    }

    private fun load() {
        loading = true; failed = false; refresh()
        val m = mount
        io.execute {
            val got = runCatching { Recordings.fetch(ctx, m) }
            main.post {
                if (m != mount) return@post
                loading = false
                got.onSuccess { all = it }.onFailure { failed = all.isEmpty() }
                refresh(); sortSome()
            }
        }
    }

    private fun sortSome() { if (Whisper.supported && Whisper.ready(ctx)) Whisper.sort(ctx, all.filter { it.secs >= 20 }.take(60)) }

    // ---- filters ----
    private var fixed: Map<String, Label>? = null
    private val labels get() = fixed ?: Labels.all(ctx)

    /** For screenshots: show these without going online. */
    fun preview(name: String, recs: List<Rec>, l: Map<String, Label>) {
        masjidName = name; mount = "preview"; all = recs; fixed = l
        v<TextView>(R.id.recMasjid).text = name
        refresh()
    }
    private fun cat(r: Rec) = labels[r.id]?.cat

    private fun chips() {
        val box: LinearLayout = v(R.id.recChips)
        val have = all.mapNotNull { cat(it) }.toSet()
        val opts = mutableListOf("all" to "All", "today" to "Today", "week" to "This week")
        if ("adhaan" in have) opts += "adhaan" to "Adhaan"
        if ("salaah" in have) opts += "salaah" to "Salaah"
        if ("talk" in have || "jumuah" in have) opts += "talk" to "Talks"
        if ("quran" in have) opts += "quran" to "Qur'an"
        if ("dua" in have) opts += "dua" to "Du'a"
        opts += "long" to "15 min +"
        opts += "saved" to "Downloaded"
        if (opts.none { it.first == filter }) filter = "all"
        box.removeAllViews()
        opts.forEachIndexed { i, (k, label) ->
            val on = k == filter
            box.addView(TextView(ctx).apply {
                text = label; textSize = 14f; typeface = MEDIUM; gravity = Gravity.CENTER
                setTextColor(c(if (on) R.color.goldInk else R.color.ink))
                background = ctx.getDrawable(if (on) R.drawable.bg_pill_round else R.drawable.bg_chip)
                setPadding(px(16), 0, px(16), 0)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT)
                    .apply { if (i > 0) marginStart = px(8) }
                setOnClickListener { filter = k; refresh() }
            })
        }
    }

    private fun matches(r: Rec): Boolean {
        val today = LocalDate.now(ZONE)
        val ok = when (filter) {
            "today" -> r.start.toLocalDate() == today
            "week" -> ChronoUnit.DAYS.between(r.start.toLocalDate(), today) < 7
            "long" -> r.secs >= 15 * 60
            "saved" -> RecDownloads.progress(ctx, r) != null
            "talk" -> cat(r) == "talk" || cat(r) == "jumuah"
            "all" -> true
            else -> cat(r) == filter
        }
        if (!ok) return false
        if (r.secs < 20 && filter != "saved") return false   // clicks and test blips
        if (query.isEmpty()) return true
        val l = labels[r.id]
        val hay = listOf(title(r), l?.snippet, l?.cat, day(r.start.toLocalDate()),
            r.start.format(FULL), r.start.format(DateTimeFormatter.ofPattern("HH:mm")), langName(l?.lang))
            .joinToString(" ").lowercase()
        return query.split(" ").all { it in hay }
    }

    private fun refresh() {
        chips()
        val rows = all.filter(::matches)
        val out = ArrayList<Item>()
        var last: LocalDate? = null
        rows.forEach { r ->
            val d = r.start.toLocalDate()
            if (d != last) { out += Item.Head(day(d).uppercase()); last = d }
            out += Item.Row(r)
        }
        items = out
        busyDownloads = rows.any { RecDownloads.progress(ctx, it)?.let { p -> p < 100 } == true }
        adapter.notifyDataSetChanged()
        v<TextView>(R.id.recEmpty).apply {
            text = when {
                loading && all.isEmpty() -> "Loading recordings…"
                failed -> "Couldn't load recordings. Check your internet and try again."
                all.isEmpty() -> "$masjidName has no recordings yet."
                out.isEmpty() -> "Nothing matches. Try another filter or search."
                else -> ""
            }
            visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    // ---- rows ----
    /** Whisper's verdict: "Esha Salaah · 15 Dec", or a talk's own heading. Not listened to yet: "Recording · 15 Dec". */
    private fun title(r: Rec): String {
        val l = labels[r.id]
        val date = r.start.format(DAY)
        return when (l?.cat) {
            "talk", "jumuah" -> l.title.ifBlank { "Talk" }
            "adhaan", "salaah" -> "${l.title} · $date"
            "quran" -> "Qur'an recitation · $date"
            "dua" -> "${l.title} · $date"
            "short" -> "Short clip · $date"
            else -> "Recording · $date"
        }
    }

    private fun newRow(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(px(12), px(12), px(4), px(12))
        // 0 play
        addView(ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(px(46), px(46))
            setPadding(px(12), px(12), px(12), px(12))
        })
        // 1 texts
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(14) }
            addView(TextView(ctx).apply { textSize = 16f; typeface = MEDIUM; setTextColor(c(R.color.ink)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            addView(TextView(ctx).apply { textSize = 13f; setTextColor(c(R.color.muted)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                setPadding(0, px(2), 0, 0) })
            addView(TextView(ctx).apply { textSize = 13f; setTextColor(c(R.color.faint)); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setTypeface(typeface, Typeface.ITALIC); setPadding(0, px(4), 0, 0); setLineSpacing(0f, 1.15f) })
        })
        // 2 download (icon + percentage)
        addView(FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(px(44), px(48))
            background = ctx.getDrawable(R.drawable.bg_round)
            addView(ImageView(ctx).apply { layoutParams = FrameLayout.LayoutParams(px(22), px(22), Gravity.CENTER) })
            addView(TextView(ctx).apply { layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
                textSize = 11f; typeface = MEDIUM; setTextColor(c(R.color.gold)) })
        })
        // 3 share
        addView(ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(px(44), px(48))
            setPadding(px(12), px(13), px(12), px(13))
            setImageResource(R.drawable.ic_share); imageTintList = ColorStateList.valueOf(c(R.color.muted))
            background = ctx.getDrawable(R.drawable.bg_round)
        })
    }

    private fun bind(row: LinearLayout, r: Rec): LinearLayout {
        val l = labels[r.id]
        val now = RecPlayer.rec?.id == r.id
        val playing = now && RecPlayer.playing
        val name = title(r)
        row.background = ctx.getDrawable(if (now) R.drawable.bg_rec_on else R.drawable.bg_rec)
        row.setOnClickListener { play(r) }
        (row.getChildAt(0) as ImageView).apply {
            background = ctx.getDrawable(if (now) R.drawable.bg_playbtn else R.drawable.bg_playbtn_soft)
            setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            imageTintList = ColorStateList.valueOf(c(if (now) R.color.goldInk else R.color.gold))
            contentDescription = (if (playing) "Pause " else "Play ") + name
            setOnClickListener { play(r) }
        }
        val texts = row.getChildAt(1) as LinearLayout
        (texts.getChildAt(0) as TextView).apply { text = name; setTextColor(c(if (now) R.color.gold else R.color.ink)) }
        val sub = SpannableStringBuilder()
        catTag(l?.cat)?.takeIf { (t, _) -> !name.contains(t) }?.let { (t, col) ->
            sub.append(t); sub.setSpan(ForegroundColorSpan(c(col)), 0, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); sub.append("  ·  ")
        }
        sub.append(r.start.format(DateTimeFormatter.ofPattern("HH:mm"))).append("  ·  ")
        sub.append(Recordings.length(r.secs))
        langName(l?.lang)?.takeIf { l?.cat == "talk" || l?.cat == "jumuah" }?.let { sub.append("  ·  ").append(it) }
        (texts.getChildAt(1) as TextView).text = sub
        (texts.getChildAt(2) as TextView).apply {
            text = l?.snippet?.takeIf { it.isNotBlank() }?.let { "“$it”" } ?: ""
            visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }
        val dl = row.getChildAt(2) as FrameLayout
        val p = RecDownloads.progress(ctx, r)
        (dl.getChildAt(0) as ImageView).apply {
            visibility = if (p == null || p == 100) View.VISIBLE else View.GONE
            setImageResource(if (p == 100) R.drawable.ic_done else R.drawable.ic_download)
            imageTintList = ColorStateList.valueOf(c(if (p == 100) R.color.live else R.color.muted))
        }
        (dl.getChildAt(1) as TextView).apply { text = if (p != null && p < 100) "$p%" else ""; }
        dl.contentDescription = when (p) { null -> "Download $name"; 100 -> "$name is downloaded"; else -> "Downloading $p%" }
        dl.setOnClickListener {
            if (p == null) {
                RecDownloads.start(ctx, r, "$name · $masjidName")
                Toast.makeText(ctx, "Downloading to Downloads › Pocket Masjid", Toast.LENGTH_SHORT).show()
                refresh()
            } else if (p == 100) Toast.makeText(ctx, "Saved in Downloads › Pocket Masjid", Toast.LENGTH_SHORT).show()
        }
        row.getChildAt(3).apply { contentDescription = "Share $name"; setOnClickListener { share(r, name) } }
        return row
    }

    private fun catTag(cat: String?): Pair<String, Int>? = when (cat) {
        "adhaan" -> "Adhaan" to R.color.gold
        "salaah" -> "Salaah" to R.color.live
        "quran" -> "Qur'an" to R.color.live
        "dua" -> "Du'a" to R.color.live
        "talk" -> "Talk" to R.color.warn
        "jumuah" -> "Jumu'ah" to R.color.warn
        else -> null
    }

    private fun play(r: Rec) {
        if (RecPlayer.rec?.id != r.id) stopLive()
        RecPlayer.play(ctx, r, "${title(r)} · $masjidName", RecDownloads.local(ctx, r))
    }

    private fun share(r: Rec, name: String) {
        val text = "$name · $masjidName, ${r.start.format(FULL)} (${Recordings.length(r.secs)})\n${r.url}"
        runCatching {
            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share recording")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    // ---- now playing ----
    private fun renderPlayer() {
        val r = RecPlayer.rec
        val box: View = v(R.id.recPlayer)
        box.visibility = if (r == null) View.GONE else View.VISIBLE
        if (r == null) return
        v<TextView>(R.id.recNowTitle).text = RecPlayer.title
        v<TextView>(R.id.recNowSub).text = if (RecPlayer.loading) "Loading…" else r.start.format(FULL)
        v<ImageView>(R.id.recToggle).setImageResource(if (RecPlayer.playing) R.drawable.ic_pause else R.drawable.ic_play)
        val dur = RecPlayer.duration; val pos = RecPlayer.position
        v<SeekBar>(R.id.recSeek).apply { max = (dur / 1000).toInt().coerceAtLeast(1); progress = (pos / 1000).toInt() }
        v<TextView>(R.id.recPos).text = clock(pos)
        v<TextView>(R.id.recDur).text = "-" + clock((dur - pos).coerceAtLeast(0))
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
        else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    // ---- speech helper card ----
    private fun smartCard() {
        val card: View = v(R.id.recSmart)
        val t: TextView = v(R.id.recSmartText)
        val close: View = v(R.id.recSmartClose)
        if (!Whisper.supported || all.isEmpty()) { card.visibility = View.GONE; return }
        val dl = Whisper.downloadProgress(ctx)
        val ready = Whisper.ready(ctx)
        when {
            dl != null -> { t.text = "Downloading the speech helper… $dl%"; close.visibility = View.GONE; card.visibility = View.VISIBLE }
            ready && Whisper.busy -> {
                t.text = "Sorting recordings · ${Whisper.done} of ${Whisper.total}"; close.visibility = View.GONE; card.visibility = View.VISIBLE
            }
            ready -> card.visibility = View.GONE
            Whisper.dismissedFor(ctx) -> card.visibility = View.GONE
            else -> {
                val gold = "Set up"
                val s = SpannableStringBuilder("Sort these into Adhaan, Salaah and Talks, in any language.  ")
                val a = s.length; s.append(gold)
                s.setSpan(ForegroundColorSpan(c(R.color.gold)), a, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                t.text = s; close.visibility = View.VISIBLE; card.visibility = View.VISIBLE
            }
        }
        if (ready && dl == null && !Whisper.busy && all.isNotEmpty() && all.take(60).any { it.secs >= 20 && it.id !in labels }) sortSome()
    }

    private fun smartSetup() {
        if (Whisper.ready(ctx) || Whisper.downloadProgress(ctx) != null) return
        AlertDialog.Builder(ctx)
            .setTitle("Sort recordings")
            .setMessage("Pocket Masjid can listen to the start of each recording, right here on your phone, and label it: " +
                "Adhaan, Salaah, Qur'an, Jumu'ah or Talk, with a short line from the talk in English.\n\n" +
                "It understands English, Arabic, Urdu and many more languages. Nothing is sent anywhere.\n\n" +
                "It needs a one-time ${Whisper.MODEL_MB} MB download over Wi-Fi.")
            .setPositiveButton("Download") { _, _ ->
                Whisper.download(ctx); smartCard()
                Toast.makeText(ctx, "Downloading on Wi-Fi. Sorting starts by itself when it's done.", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    companion object {
        private val FULL = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm", Locale.ENGLISH)
        private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
        private val SHORT = DateTimeFormatter.ofPattern("EEEE d MMM", Locale.ENGLISH)
        fun day(d: LocalDate): String {
            val today = LocalDate.now(ZONE)
            return when (d) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> d.format(SHORT) }
        }
        fun langName(code: String?): String? = when (code) {
            null, "" -> null
            "en" -> "English"; "ar" -> "Arabic"; "ur" -> "Urdu"; "gu" -> "Gujarati"; "hi" -> "Urdu"
            "af" -> "Afrikaans"; "sw" -> "Swahili"; "so" -> "Somali"; "fr" -> "French"; "tr" -> "Turkish"
            else -> Locale(code).getDisplayLanguage(Locale.ENGLISH).takeIf { it.isNotBlank() }
        }
    }
}
