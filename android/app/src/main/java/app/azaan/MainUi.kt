package app.azaan

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** All drawing of the main screen. Kept free of Android services so it can be rendered in tests. */
class MainUi(private val root: View, private val cb: Callbacks) {

    interface Callbacks {
        fun onMasjid(id: String); fun onMode(m: Mode); fun onMaxMin(v: Int); fun onOutput(o: Output)
        fun onSetVolume(on: Boolean); fun onVolume(pct: Int); fun onMute(on: Boolean)
        fun onAction(); fun onBattery()
    }

    private val ctx = root.context
    private val dp = ctx.resources.displayMetrics.density
    private fun c(id: Int) = ctx.getColor(id)
    private fun <T : View> v(id: Int): T = root.findViewById(id)

    private val segMasjid = Seg(v(R.id.segMasjid), Masjids.all.map { it.id to it.short }, 17f) { cb.onMasjid(it) }
    private val segMode = Seg(v(R.id.segMode), listOf("ADHAAN" to "Adhaan only", "ALL" to "Everything", "OFF" to "Off")) { cb.onMode(Mode.valueOf(it)) }
    private val segStop = Seg(v(R.id.segStop), listOf("5" to "5 min", "10" to "10 min", "20" to "20 min", "0" to "Until end")) { cb.onMaxMin(it.toInt()) }
    private val segOutput = Seg(v(R.id.segOutput), listOf("AUTO" to "Automatic", "PHONE" to "Phone", "BLUETOOTH" to "Bluetooth")) { cb.onOutput(Output.valueOf(it)) }

    private val volSwitch: Switch = v(R.id.volSwitch)
    private val volume: SeekBar = v(R.id.volume)
    private val volValue: TextView = v(R.id.volValue)
    private val mute: Switch = v(R.id.mute)
    private var binding = false

    init {
        v<View>(R.id.action).setOnClickListener { cb.onAction() }
        v<View>(R.id.batteryBtn).setOnClickListener { cb.onBattery() }
        volSwitch.setOnCheckedChangeListener { _, on -> if (!binding) { volume.isEnabled = on; cb.onSetVolume(on) } }
        mute.setOnCheckedChangeListener { _, on -> if (!binding) cb.onMute(on) }
        volume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { volValue.text = "$p%"; if (fromUser) cb.onVolume(p) }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
    }

    fun bindSettings(s: Settings) {
        binding = true
        val m = Masjids.byId(s.masjid)
        v<TextView>(R.id.masjidName).text = m.full
        segMasjid.select(s.masjid)
        segMode.select(s.mode.name)
        segStop.select(s.maxMin.toString())
        segOutput.select(s.output.name)
        val adhaan = s.mode == Mode.ADHAAN
        v<View>(R.id.stopLabel).visibility = if (adhaan) View.VISIBLE else View.GONE
        v<View>(R.id.segStop).visibility = if (adhaan) View.VISIBLE else View.GONE
        v<TextView>(R.id.modeHelp).text = when (s.mode) {
            Mode.ADHAAN -> "Plays when ${m.short} goes live within ${WatchService.PRE_MIN} min before to ${WatchService.POST_MIN} min after each adhaan, then stops. Sleeps in between to save battery."
            Mode.ALL -> "Plays everything ${m.short} broadcasts: adhaan, salaah and talks. Uses more battery."
            Mode.OFF -> "Nothing plays by itself. You can still tap Play now."
        }
        v<TextView>(R.id.outputHelp).text = when (s.output) {
            Output.AUTO -> "Plays wherever your phone's sound goes: car or earbuds when connected, otherwise the phone. Your watch shows the play and stop controls."
            Output.PHONE -> "Always plays from the phone's own speaker, even when Bluetooth is connected."
            Output.BLUETOOTH -> "Prefers your car or Bluetooth speaker / earbuds. Falls back to the phone if none is connected."
        }
        volSwitch.isChecked = s.setVolume
        volume.isEnabled = s.setVolume
        volume.progress = s.volumePct
        volValue.text = "${s.volumePct}%"
        mute.isChecked = s.muted
        binding = false
    }

    fun bindState(st: EngineState, times: DayTimes?, at: ZonedDateTime) {
        // Header
        val date = at.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
        v<TextView>(R.id.date).text = if (times != null) "$date · ${times.hijri()}" else date

        // Status
        val (label, color) = when (st.phase) {
            Phase.PLAYING -> "On air" to R.color.live
            Phase.CONNECTING -> "Connecting" to R.color.live
            Phase.LIVE -> "Live" to R.color.gold
            Phase.RECONNECTING, Phase.OFFLINE -> "Reconnecting" to R.color.warn
            Phase.WAITING -> "Watching" to R.color.muted
            Phase.RESTING -> "Standing by" to R.color.muted
            Phase.OFF -> "Off" to R.color.faint
        }
        v<TextView>(R.id.phase).apply { text = label; setTextColor(c(color)) }
        v<View>(R.id.dot).backgroundTintList = ColorStateList.valueOf(c(color))
        v<TextView>(R.id.status).text = st.title
        v<TextView>(R.id.detail).text = st.detail

        val busy = st.busy
        v<View>(R.id.action).backgroundTintList = ColorStateList.valueOf(c(if (busy) R.color.surface2 else R.color.gold))
        val ink = c(if (busy) R.color.ink else R.color.goldInk)
        v<TextView>(R.id.actionText).apply { text = if (busy) "Stop" else "Play now"; setTextColor(ink) }
        v<ImageView>(R.id.actionIcon).apply { setImageResource(if (busy) R.drawable.ic_stop else R.drawable.ic_play); imageTintList = ColorStateList.valueOf(ink) }

        // Next salaah + countdown
        val next = times?.next(at)
        if (next != null) {
            val (s, a) = next
            v<TextView>(R.id.nextName).text = s.name
            v<TextView>(R.id.nextTimes).text = "Adhaan ${s.adhaan?.format(HM)}" + (s.jamaat?.let { " · Jamaat ${it.format(HM)}" } ?: "")
            v<TextView>(R.id.countdown).text = countdown(Duration.between(at, a))
        } else {
            v<TextView>(R.id.nextName).text = "—"
            v<TextView>(R.id.nextTimes).text = "Loading times…"
            v<TextView>(R.id.countdown).text = ""
        }

        // Times table
        val list: LinearLayout = v(R.id.timesList)
        list.removeAllViews()
        times?.rows?.forEach { row -> list.addView(timeRow(row, row.playable && next?.first == row && next.second.toLocalDate() == at.toLocalDate())) }
        val notes = (times?.notes ?: emptyList()).toMutableList()
        if (times != null && times.updated.isNotBlank()) notes += "Board updated ${times.updated}"
        if (times == null) notes += "Salaah times will appear once the masjid board has loaded."
        v<TextView>(R.id.timesNote).text = notes.joinToString("\n")
    }

    fun showBattery(show: Boolean) { v<View>(R.id.batteryCard).visibility = if (show) View.VISIBLE else View.GONE }

    private fun countdown(d: Duration): String {
        val m = d.toMinutes().coerceAtLeast(0)
        return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
    }

    private fun timeRow(s: Salah, isNext: Boolean): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (46 * dp).toInt()
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            if (isNext) setBackgroundResource(R.drawable.bg_row_next)
        }
        val dim = !s.playable
        fun cell(text: String, w: Int, weight: Float, color: Int, bold: Boolean, end: Boolean) = TextView(ctx).apply {
            this.text = text
            textSize = 16f
            setTextColor(c(color))
            fontFeatureSettings = "tnum"
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = if (end) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT, weight)
        }
        val main = if (isNext) R.color.gold else if (dim) R.color.muted else R.color.ink
        row.addView(cell(s.name, 0, 1f, main, isNext, false))
        row.addView(cell(s.adhaan?.format(HM) ?: "–", (64 * dp).toInt(), 0f, if (dim) R.color.muted else R.color.ink, isNext, true))
        row.addView(cell(s.jamaat?.format(HM) ?: "", (64 * dp).toInt(), 0f, if (isNext) R.color.gold else R.color.muted, isNext, true))
        return row
    }

    /** A segmented control drawn into an empty LinearLayout. */
    private inner class Seg(box: LinearLayout, private val items: List<Pair<String, String>>, size: Float = 14f, pick: (String) -> Unit) {
        private val views: List<TextView> = items.map { (key, label) ->
            TextView(ctx).apply {
                text = label
                textSize = size
                gravity = Gravity.CENTER
                minHeight = (44 * dp).toInt()
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                isClickable = true
                setOnClickListener { if (!isSelected) { select(key); pick(key) } }
            }
        }
        init { views.forEach(box::addView) }
        fun select(key: String) {
            views.forEachIndexed { i, t ->
                val on = items[i].first == key
                t.isSelected = on
                t.setTextColor(c(if (on) R.color.goldInk else R.color.muted))
                if (on) t.setBackgroundResource(R.drawable.bg_pill) else t.background = null
            }
        }
    }
}
