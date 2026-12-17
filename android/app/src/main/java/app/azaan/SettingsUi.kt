package app.azaan

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/** Settings page, grouped: when to play · each salaah · sound · keep it running. */
class SettingsUi(private val root: View, private val cb: Callbacks) {

    interface Callbacks {
        fun onMode(m: Mode); fun onMaxMin(v: Int); fun onOutput(o: Output)
        fun onSetVolume(on: Boolean); fun onVolume(pct: Int); fun onMute(on: Boolean)
        fun onSalah(key: String, on: Boolean); fun onSalahVol(key: String, pct: Int)
        fun onBackup(on: Boolean); fun onMissedAlert(on: Boolean); fun onBattery()
    }

    private val ctx = root.context
    private val dp = ctx.resources.displayMetrics.density
    private fun c(id: Int) = ctx.getColor(id)
    private fun <T : View> v(id: Int): T = root.findViewById(id)

    private val segMode = Seg(v(R.id.segMode), listOf("ADHAAN" to "Adhaan only", "ALL" to "Everything", "OFF" to "Off")) { cb.onMode(Mode.valueOf(it)) }
    private val segStop = Seg(v(R.id.segStop), listOf("5" to "5 min", "10" to "10 min", "20" to "20 min", "0" to "Until end")) { cb.onMaxMin(it.toInt()) }
    private val segOutput = Seg(v(R.id.segOutput), listOf("AUTO" to "Automatic", "PHONE" to "Phone", "BLUETOOTH" to "Bluetooth")) { cb.onOutput(Output.valueOf(it)) }
    private val volSwitch: Switch = v(R.id.volSwitch)
    private val volume: SeekBar = v(R.id.volume)
    private val mute: Switch = v(R.id.mute)
    private var binding = false

    private val names = mapOf("fajr" to "Fajr", "dhuhr" to "Dhuhr / Jumu'ah", "asr" to "Asr", "maghrib" to "Maghrib", "esha" to "Esha")
    private class Row(val sw: Switch, val bar: SeekBar, val value: TextView, val volLine: View)
    private val rows = LinkedHashMap<String, Row>()

    init {
        v<Switch>(R.id.backup).setOnCheckedChangeListener { _, on -> if (!binding) cb.onBackup(on) }
        v<Switch>(R.id.missed).setOnCheckedChangeListener { _, on -> if (!binding) cb.onMissedAlert(on) }
        v<View>(R.id.batteryBtn).setOnClickListener { cb.onBattery() }
        volSwitch.setOnCheckedChangeListener { _, on -> if (!binding) cb.onSetVolume(on) }
        mute.setOnCheckedChangeListener { _, on -> if (!binding) cb.onMute(on) }
        volume.setOnSeekBarChangeListener(seek { p, user -> v<TextView>(R.id.volValue).text = "$p%"; if (user) cb.onVolume(p) })
        val list: LinearLayout = v(R.id.salahList)
        SALAH_KEYS.forEachIndexed { i, key -> list.addView(salahRow(key, i > 0)) }
    }

    private fun seek(f: (Int, Boolean) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) = f(p, fromUser)
        override fun onStartTrackingTouch(s: SeekBar) {}
        override fun onStopTrackingTouch(s: SeekBar) {}
    }

    private fun salahRow(key: String, divider: Boolean): View {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        if (divider) box.addView(View(ctx).apply {
            setBackgroundColor(c(R.color.stroke))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (1 * dp).toInt())
        })
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = (52 * dp).toInt() }
        top.addView(TextView(ctx).apply {
            text = names[key]; textSize = 16f; setTextColor(c(R.color.ink))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val sw = Switch(ctx).apply {
            thumbTintList = ColorStateList.valueOf(c(R.color.ink)); trackTintList = ColorStateList.valueOf(c(R.color.gold))
            contentDescription = "${names[key]} auto-play"
            setOnCheckedChangeListener { _, on -> if (!binding) cb.onSalah(key, on) }
        }
        top.addView(sw)
        box.addView(top)
        val volLine = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (8 * dp).toInt())
        }
        volLine.addView(TextView(ctx).apply { text = "Volume"; textSize = 13f; setTextColor(c(R.color.muted)) })
        val value = TextView(ctx).apply {
            textSize = 13f; setTextColor(c(R.color.gold)); fontFeatureSettings = "tnum"; gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams((44 * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val bar = SeekBar(ctx).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(c(R.color.gold)); thumbTintList = ColorStateList.valueOf(c(R.color.gold))
            progressBackgroundTintList = ColorStateList.valueOf(c(R.color.stroke))
            layoutParams = LinearLayout.LayoutParams(0, (36 * dp).toInt(), 1f)
            setOnSeekBarChangeListener(seek { p, user -> value.text = "$p%"; if (user) cb.onSalahVol(key, p) })
        }
        volLine.addView(bar); volLine.addView(value)
        box.addView(volLine)
        rows[key] = Row(sw, bar, value, volLine)
        return box
    }

    fun bind(s: Settings, backgroundAllowed: Boolean) {
        binding = true
        segMode.select(s.mode.name)
        segStop.select(s.maxMin.toString())
        segOutput.select(s.output.name)
        val m = Masjids.byId(s.masjid)
        v<TextView>(R.id.modeHelp).text = when (s.mode) {
            Mode.ADHAAN -> "Plays when ${m.short} goes live around each adhaan you've switched on below. Sleeps in between to save battery."
            Mode.ALL -> "Plays everything ${m.short} broadcasts: adhaan, salaah and talks. Uses more battery."
            Mode.OFF -> "Nothing plays by itself. You can still tap Listen now."
        }
        v<View>(R.id.stopBlock).visibility = if (s.mode == Mode.ADHAAN) View.VISIBLE else View.GONE
        v<TextView>(R.id.salahHelp).text = if (s.mode == Mode.ADHAAN) "Choose which adhaans play by themselves, and how loud."
            else "Choose how loud each adhaan plays. The on/off switches apply in \"Adhaan only\"."
        rows.forEach { (k, r) ->
            r.sw.isChecked = s.enabled[k] ?: true
            r.bar.progress = s.vols[k] ?: 80
            r.value.text = "${r.bar.progress}%"
            r.volLine.visibility = if (s.setVolume) View.VISIBLE else View.GONE
            r.bar.isEnabled = r.sw.isChecked || s.mode != Mode.ADHAAN
        }
        v<TextView>(R.id.outputHelp).text = when (s.output) {
            Output.AUTO -> "Plays wherever your phone's sound goes: car or earbuds when connected, otherwise the phone. Play and stop also show on your watch and lock screen."
            Output.PHONE -> "Always plays from the phone's speaker, even when Bluetooth is connected."
            Output.BLUETOOTH -> "Plays on your car or Bluetooth speaker / earbuds. Uses the phone if none is connected."
        }
        volSwitch.isChecked = s.setVolume
        v<View>(R.id.otherVolRow).visibility = if (s.setVolume) View.VISIBLE else View.GONE
        volume.progress = s.volumePct
        v<TextView>(R.id.volValue).text = "${s.volumePct}%"
        mute.isChecked = s.muted
        val o = Masjids.other(s.masjid)
        v<Switch>(R.id.backup).isChecked = s.backup
        v<Switch>(R.id.missed).isChecked = s.missedAlert
        v<TextView>(R.id.backupHelp).text = "At salaah time, if ${m.short} isn't broadcasting but ${o.short} is, play ${o.short}. Switches back to ${m.short} as soon as it comes on."
        v<TextView>(R.id.bgStatus).apply {
            text = if (backgroundAllowed) "Background running is allowed" else "Background running isn't allowed yet"
            setTextColor(c(if (backgroundAllowed) R.color.live else R.color.warn))
        }
        v<View>(R.id.batteryBtn).visibility = if (backgroundAllowed) View.GONE else View.VISIBLE
        binding = false
    }
}
