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
class MainUi(private val root: View, private val cb: Callbacks) {

    interface Callbacks {
        fun onMasjid(id: String); fun onAction(); fun onSettings(); fun onSalah(key: String, on: Boolean)
        fun onSetup(); fun onAddMasjid(); fun onUpdate()
    }

    /** What the dashboard shows besides the engine state. */
    data class Extras(val setupLeft: Int = 0, val net: Net.Status = Net.Status(true, "Wi-Fi", 3), val update: String? = null, val hijriUser: Long = 0)

    private val ctx = root.context
    private val dp = ctx.resources.displayMetrics.density
    private fun c(id: Int) = ctx.getColor(id)
    private fun <T : View> v(id: Int): T = root.findViewById(id)
    private var segMasjid: Seg? = null
    private var segFor: List<String> = emptyList()

    init {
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
        val date = at.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
        val adj = (times?.hijriAdjust ?: 0L) + x.hijriUser
        v<TextView>(R.id.date).text = listOfNotNull(m.location.ifBlank { null }, date, Hijri.text(Hijri.date(at.toLocalDate(), adj))).joinToString(" · ")
        ramadan(times, at, adj)

        // Connection
        v<TextView>(R.id.conn).apply {
            val q = when (x.net.bars) { 3 -> "strong"; 2 -> "good"; else -> "weak" }
            text = when {
                !x.net.online -> "● Offline"
                x.net.label == "Wi-Fi" -> "● Wi-Fi · $q"
                else -> "● " + x.net.label
            }
            setTextColor(c(when { !x.net.online -> R.color.danger; x.net.bars <= 1 -> R.color.warn; else -> R.color.live }))
        }

        // Now
        val (label, color) = when (st.phase) {
            Phase.PLAYING -> "On air" to R.color.live
            Phase.CONNECTING -> "Connecting" to R.color.live
            Phase.LIVE -> "Masjid is live" to R.color.gold
            Phase.RECONNECTING, Phase.OFFLINE -> "Connection problem" to R.color.warn
            Phase.WAITING -> "Watching for the broadcast" to R.color.muted
            Phase.RESTING -> "Standing by" to R.color.muted
            Phase.OFF -> "Auto-play off" to R.color.faint
        }
        v<TextView>(R.id.phase).apply { text = label; setTextColor(c(color)) }
        v<View>(R.id.dot).backgroundTintList = ColorStateList.valueOf(c(color))

        val next = times?.next(at)
        val resting = st.phase == Phase.RESTING || st.phase == Phase.OFF
        if (resting && next != null) {
            // Calm state: lead with the next salaah and a countdown.
            val (salah, a) = next
            v<TextView>(R.id.status).text = "${salah.name} in ${countdown(Duration.between(at, a))}"
            v<TextView>(R.id.detail).text = "Adhaan ${salah.adhaan?.format(HM)}" +
                (salah.jamaat?.let { " · Jamaat ${it.format(HM)}" } ?: "") +
                if (st.phase == Phase.OFF) "" else "\n${st.detail}"
        } else {
            v<TextView>(R.id.status).text = st.title
            v<TextView>(R.id.detail).text = st.detail
        }

        val busy = st.busy
        v<View>(R.id.action).backgroundTintList = ColorStateList.valueOf(c(if (busy) R.color.surface2 else R.color.gold))
        val ink = c(if (busy) R.color.ink else R.color.goldInk)
        v<TextView>(R.id.actionText).apply { text = if (busy) "Stop" else "Listen now"; setTextColor(ink) }
        v<ImageView>(R.id.actionIcon).apply { setImageResource(if (busy) R.drawable.ic_stop else R.drawable.ic_play); imageTintList = ColorStateList.valueOf(ink) }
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
            minimumHeight = (48 * dp).toInt()
            setPadding((12 * dp).toInt(), 0, 0, 0)
            if (isNext) setBackgroundResource(R.drawable.bg_row_next)
        }
        val dim = !r.playable
        fun cell(text: String, w: Int, weight: Float, color: Int, end: Boolean) = TextView(ctx).apply {
            this.text = text
            textSize = 16f
            setTextColor(c(color))
            fontFeatureSettings = "tnum"
            if (isNext) typeface = MEDIUM
            gravity = if (end) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT, weight)
        }
        row.addView(cell(if (isNext) "${r.name}  ·  next" else r.name, 0, 1f, if (isNext) R.color.gold else if (dim) R.color.muted else R.color.ink, false))
        row.addView(cell(r.adhaan?.format(HM) ?: "–", (60 * dp).toInt(), 0f, if (dim) R.color.muted else R.color.ink, true))
        row.addView(cell(r.jamaat?.format(HM) ?: "", (60 * dp).toInt(), 0f, if (isNext) R.color.gold else R.color.muted, true))
        val bell = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams((52 * dp).toInt(), (48 * dp).toInt())
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            if (r.playable) {
                val key = if (r.name == "Jumu'ah") "jumuah" else r.key   // Friday has its own switch
                val on = s.enabled[key] ?: true
                setImageResource(if (on) R.drawable.ic_bell else R.drawable.ic_bell_off)
                val col = if (on) R.color.gold else R.color.faint
                imageTintList = ColorStateList.valueOf(c(col))
                setBackgroundResource(R.drawable.bg_round)
                contentDescription = "${r.name} auto-play ${if (on) "on" else "off"}"
                setOnClickListener { cb.onSalah(key, !on) }
            }
        }
        row.addView(bell)
        return row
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
