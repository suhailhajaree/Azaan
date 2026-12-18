package app.azaan

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Main screen: which masjid, what's happening now, and today's times. Settings live on their own page. */
private val ARABIC = mapOf("Fajr" to "الفجر", "Sunrise" to "الشروق", "Dhuhr" to "الظهر", "Jumu'ah" to "الجمعة",
    "Asr" to "العصر", "Maghrib" to "المغرب", "Esha" to "العشاء", "Isha" to "العشاء")

class MainUi(private val root: View, private val cb: Callbacks) {

    interface Callbacks {
        fun onMasjid(id: String); fun onAction(); fun onSettings(); fun onSalah(key: String, on: Boolean)
        fun onSetup(); fun onAddMasjid(); fun onUpdate(); fun onMute(on: Boolean)
    }

    /** What the dashboard shows besides the engine state. */
    data class Extras(val setupLeft: Int = 0, val net: Net.Status = Net.Status(true, "Wi-Fi", 3), val update: String? = null, val hijriUser: Long = 0)

    private val ctx = root.context
    private val dp = ctx.resources.displayMetrics.density
    private fun c(id: Int) = ctx.col(id)
    private fun <T : View> v(id: Int): T = root.findViewById(id)
    private var segMasjid: Seg? = null
    private var segFor: List<String> = emptyList()

    init {
        Fonts.init(ctx)
        pattern()
        v<View>(R.id.action).setOnClickListener { cb.onAction() }
        v<View>(R.id.summary).setOnClickListener { cb.onSettings() }
        v<View>(R.id.setupBtn).setOnClickListener { cb.onSetup() }
        v<View>(R.id.addMasjid).setOnClickListener { cb.onAddMasjid() }
        v<View>(R.id.updateBtn).setOnClickListener { cb.onUpdate() }
    }

    fun bind(s: Settings, st: EngineState, times: DayTimes?, at: ZonedDateTime, x: Extras = Extras()) {
        val m = s.current
        // Saved masjids as a quick switch (rebuilt only when the list changes)
        val box: LinearLayout = v(R.id.segMasjid)
        val keys = s.favs.map { it.mount + "|" + it.short }
        if (keys != segFor) {
            box.removeAllViews(); segFor = keys
            segMasjid = Seg(box, s.favs.map { it.mount to it.short }, if (s.favs.size > 2) 15f else 17f) { cb.onMasjid(it) }
        }
        v<View>(R.id.segScroll).visibility = View.GONE   // one masjid at a time; "Change masjid" switches
        segMasjid?.select(m.mount)
        // Keep the selected masjid in view when the row scrolls.
        val idx = s.favs.indexOfFirst { it.mount == m.mount }
        if (idx >= 0) box.post { box.getChildAt(idx)?.let { v<android.widget.HorizontalScrollView>(R.id.segScroll).smoothScrollTo((it.left - 40).coerceAtLeast(0), 0) } }
        v<TextView>(R.id.masjidName).text = m.full
        val date = at.format(DateTimeFormatter.ofPattern("EEEE d MMM", Locale.ENGLISH))
        val adj = (times?.hijriAdjust ?: 0L) + x.hijriUser
        v<TextView>(R.id.date).text = "$date · ${Hijri.text(Hijri.date(at.toLocalDate(), adj))}"
        ramadan(times, at, adj)

        // Connection: only shown when it needs attention
        v<TextView>(R.id.conn).apply {
            visibility = if (!x.net.online || x.net.bars <= 1) View.VISIBLE else View.GONE
            text = if (!x.net.online) "● Offline" else "● Weak signal"
            setTextColor(c(if (!x.net.online) R.color.danger else R.color.warn))
        }

        // Next salaah, large, with a countdown and how far through the wait we are
        val next = times?.next(at)
        if (next != null) {
            val (salah, a2) = next
            v<TextView>(R.id.nextName).text = salah.name
            v<TextView>(R.id.nextTimes).text = (salah.adhaan?.format(HM) ?: "") + (salah.jamaat?.let { " · Jamaat ${it.format(HM)}" } ?: "")
            v<TextView>(R.id.nextIn).text = "in " + countdown(Duration.between(at, a2))
            val prev = times.rows.mapNotNull { r -> r.adhaan?.let { at.with(it) } }.filter { !it.isAfter(at) }.maxOrNull()
                ?: at.toLocalDate().atStartOfDay(at.zone)
            val total = Duration.between(prev, a2).toMinutes().coerceAtLeast(1)
            val done = Duration.between(prev, at).toMinutes().coerceIn(0, total)
            val f = done.toFloat() / total
            v<View>(R.id.nextBar).layoutParams = (v<View>(R.id.nextBar).layoutParams as LinearLayout.LayoutParams).apply { weight = f }
            v<View>(R.id.nextRest).layoutParams = (v<View>(R.id.nextRest).layoutParams as LinearLayout.LayoutParams).apply { weight = 1 - f }
        } else {
            v<TextView>(R.id.nextName).text = "Salaah"
            v<TextView>(R.id.nextTimes).text = ""
            v<TextView>(R.id.nextIn).text = if (m.board == null) "Loading prayer times…" else "Loading this masjid's times…"
        }

        // The masjid card
        val (label, color) = when (st.phase) {
            Phase.PLAYING -> "On air" to R.color.live
            Phase.CONNECTING -> "Connecting" to R.color.live
            Phase.LIVE -> "Live" to R.color.live
            Phase.RECONNECTING, Phase.OFFLINE -> "Offline" to R.color.warn
            Phase.WAITING -> "Waiting" to R.color.muted
            Phase.RESTING -> "Standby" to R.color.muted
            Phase.OFF -> "Off" to R.color.faint
        }
        v<TextView>(R.id.phase).apply { text = label; setTextColor(c(color)) }
        v<View>(R.id.dot).backgroundTintList = ColorStateList.valueOf(c(color))
        val busy = st.busy
        val on = busy || st.phase == Phase.LIVE
        v<ImageView>(R.id.liveIcon).imageTintList = ColorStateList.valueOf(c(if (on) R.color.live else R.color.muted))
        v<WaveView>(R.id.wave).apply { this.color = c(if (on) R.color.live else R.color.faint); active = busy }
        v<TextView>(R.id.status).text = st.title
        v<TextView>(R.id.detail).text = when {
            busy || st.phase == Phase.LIVE -> listOfNotNull(st.detail.removePrefix("${m.full} · ").removePrefix("${m.short} · ").ifBlank { null },
                m.location.ifBlank { null }).joinToString(" · ")
            else -> listOfNotNull(m.location.ifBlank { null }, st.title).joinToString(" · ")
        }
        v<View>(R.id.action).backgroundTintList = ColorStateList.valueOf(c(R.color.gold))
        val ink = c(R.color.goldInk)
        v<TextView>(R.id.actionText).apply { text = if (busy) "Stop" else "Listen now"; setTextColor(ink) }
        v<ImageView>(R.id.actionIcon).apply { setImageResource(if (busy) R.drawable.ic_stop else R.drawable.ic_play); imageTintList = ColorStateList.valueOf(ink) }
        v<ImageView>(R.id.muteBtn).apply {
            setImageResource(if (s.muted) R.drawable.ic_volume_off else R.drawable.ic_volume)
            imageTintList = ColorStateList.valueOf(c(if (s.muted) R.color.danger else R.color.ink))
            contentDescription = if (s.muted) "Unmute" else "Mute"
            setOnClickListener { cb.onMute(!s.muted) }
        }
        v<TextView>(R.id.summaryText).text = Copy.summary(s)
        v<View>(R.id.setupCard).visibility = if (x.setupLeft > 0 && s.mode != Mode.OFF) View.VISIBLE else View.GONE
        v<TextView>(R.id.setupText).text = "Finish setup so the adhaan always plays · " + x.setupLeft + (if (x.setupLeft == 1) " step left" else " steps left")
        v<View>(R.id.updateCard).visibility = if (x.update != null) View.VISIBLE else View.GONE
        v<TextView>(R.id.updateText).text = "Pocket Masjid " + x.update + " is ready to install"

        // Times
        val list: LinearLayout = v(R.id.timesList)
        list.removeAllViews()
        times?.rows?.forEach { row ->
            list.addView(timeRow(row, row.playable && next?.first == row && next.second.toLocalDate() == at.toLocalDate(), s))
        }
        val notes = mutableListOf<String>()
        notes += when (s.mode) {
            Mode.ADHAAN -> "Tap a bell to choose which adhaans play by themselves."
            Mode.ALL -> "Everything is on, so all broadcasts play. The bells apply in \"Adhaan only\"."
            Mode.OFF -> "Auto-play is off. Turn it on in Settings."
        }
        if (times == null) notes += if (m.board == null) "Loading prayer times…" else "Loading this masjid's times…"
        times?.notes?.let { notes += it }
        v<TextView>(R.id.timesNote).text = notes.joinToString("\n")
    }

    private fun countdown(d: Duration): String {
        val m = d.toMinutes().coerceAtLeast(0) + 1
        return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
    }

    private fun timeRow(r: Salah, isNext: Boolean, s: Settings): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (46 * dp).toInt()
        }
        // A short accent bar marks the next salaah
        row.addView(View(ctx).apply {
            background = android.graphics.drawable.GradientDrawable().apply { setColor(c(R.color.gold)); cornerRadius = 2 * dp }
            visibility = if (isNext) View.VISIBLE else View.INVISIBLE
        }, LinearLayout.LayoutParams((3 * dp).toInt(), (22 * dp).toInt()).apply { marginStart = -(16 * dp).toInt(); marginEnd = (13 * dp).toInt() })
        val dim = !r.playable
        fun cell(text: String, w: Int, weight: Float, color: Int, end: Boolean, size: Float = 15f) = TextView(ctx).apply {
            this.text = text
            textSize = size
            setTextColor(c(color))
            fontFeatureSettings = "tnum"
            typeface = if (isNext) BOLD else MEDIUM
            gravity = if (end) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT, weight)
        }
        val accent = if (isNext) R.color.gold else null
        row.addView(cell(r.name, 0, 1f, accent ?: if (dim) R.color.muted else R.color.ink, false))
        row.addView(TextView(ctx).apply {
            text = ARABIC[r.name] ?: ""; textSize = 13f; setTextColor(c(R.color.faint)); gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = (6 * dp).toInt() }
        })
        row.addView(cell(r.adhaan?.format(HM) ?: "–", (54 * dp).toInt(), 0f, accent ?: if (dim) R.color.muted else R.color.ink, true))
        row.addView(cell(r.jamaat?.format(HM) ?: "", (56 * dp).toInt(), 0f, accent ?: R.color.muted, true))
        val bell = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt())
            setPadding((13 * dp).toInt(), (13 * dp).toInt(), (13 * dp).toInt(), (13 * dp).toInt())
            if (r.playable) {
                val key = if (r.name == "Jumu'ah") "jumuah" else r.key   // Friday has its own switch
                val on = s.enabled[key] ?: true
                setImageResource(if (on) R.drawable.ic_bell else R.drawable.ic_bell_off)
                imageTintList = ColorStateList.valueOf(c(if (on) R.color.gold else R.color.faint))
                setBackgroundResource(R.drawable.bg_round)
                contentDescription = "${r.name} auto-play ${if (on) "on" else "off"}"
                setOnClickListener { cb.onSalah(key, !on) }
            }
        }
        row.addView(bell)
        return row
    }

    /** The faint geometric pattern behind the top, tiled and fading out downwards. */
    private fun pattern() {
        val img: ImageView = v(R.id.pattern)
        val d = ctx.getDrawable(R.drawable.ic_pattern) ?: return
        val size = (48 * dp).toInt()
        val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, size, size); d.setTint(c(R.color.ink)); d.draw(android.graphics.Canvas(bmp))
        val tile = android.graphics.drawable.BitmapDrawable(ctx.resources, bmp).apply {
            setTileModeXY(android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT)
            alpha = if (Themes.current(ctx).light) 22 else 16
        }
        img.setImageDrawable(tile)
    }

    /** In Ramadaan (and the evening before it starts): sehri and iftaar, and a countdown to the next. */
    private fun ramadan(t: DayTimes?, at: ZonedDateTime, adj: Long) {
        val card: View = v(R.id.ramCard)
        val today = at.toLocalDate()
        val day = Hijri.ramadanDay(today, adj)
        val eve = day == null && Hijri.ramadanDay(today.plusDays(1), adj) == 1
        val sehri = t?.sehri; val iftaar = t?.iftaar
        if ((day == null && !eve) || sehri == null || iftaar == null) { card.visibility = View.GONE; return }
        card.visibility = View.VISIBLE
        v<TextView>(R.id.ramTitle).text = if (eve) "RAMADAAN BEGINS TOMORROW" else "RAMADAAN · DAY $day"
        v<TextView>(R.id.ramSehri).text = sehri.format(HM)
        v<TextView>(R.id.ramIftaar).text = iftaar.format(HM)
        val now = at.toLocalTime()
        fun left(to: java.time.LocalTime, nextDay: Boolean): String {
            var mins = java.time.Duration.between(now, to).toMinutes(); if (nextDay) mins += 24 * 60
            return if (mins >= 60) "${mins / 60} h ${mins % 60} min" else "$mins min"
        }
        v<TextView>(R.id.ramNext).text = when {
            eve -> "First sehri ends tomorrow at ${sehri.format(HM)}"
            now.isBefore(sehri) -> "Sehri ends in ${left(sehri, false)}"
            now.isBefore(iftaar) -> "Iftaar in ${left(iftaar, false)}"
            Hijri.ramadanDay(today.plusDays(1), adj) != null -> "Sehri ends in ${left(sehri, true)}"
            else -> "Eid Mubarak tomorrow, insha'Allah"
        }
    }
}
