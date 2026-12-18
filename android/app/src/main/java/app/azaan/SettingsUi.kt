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
        fun onBackup(on: Boolean); fun onMissedAlert(on: Boolean)
        fun onStep(key: String); fun onSamsungDone()
        fun onRemind(on: Boolean); fun onRemindAt(key: String, on: Boolean); fun onRemindSound(key: String); fun onRemindTest(); fun onTheme(); fun onExit()
        fun onRecorded(on: Boolean); fun onPickRecording()
        fun onAddFav(); fun onRemoveFav(mount: String); fun onTimesLink(m: Masjid)
    }

    private val ctx = root.context
    private val dp = ctx.resources.displayMetrics.density
    private fun c(id: Int) = ctx.col(id)
    private fun <T : View> v(id: Int): T = root.findViewById(id)

    private val segMode = Seg(v(R.id.segMode), listOf("ADHAAN" to "Adhaan only", "ALL" to "Everything", "OFF" to "Off")) { cb.onMode(Mode.valueOf(it)) }
    private val segStop = Seg(v(R.id.segStop), listOf("5" to "5 min", "10" to "10 min", "20" to "20 min", "0" to "Until end")) { cb.onMaxMin(it.toInt()) }
    private val segOutput = Seg(v(R.id.segOutput), listOf("AUTO" to "Automatic", "PHONE" to "Phone", "BLUETOOTH" to "Bluetooth")) { cb.onOutput(Output.valueOf(it)) }
    private val segRemindWhen = Seg(v(R.id.segRemindWhen), listOf("a0" to "On time", "a5" to "5 min", "a15" to "15 min")) { cb.onRemindAt(it, true) }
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
        v<View>(R.id.remindTest).setOnClickListener { cb.onRemindTest() }
        v<View>(R.id.exitApp).setOnClickListener { cb.onExit() }
        themes()
        v<Switch>(R.id.remind).setOnCheckedChangeListener { _, on -> if (!binding) cb.onRemind(on) }
        v<Switch>(R.id.remindJamaat).setOnCheckedChangeListener { _, on -> if (!binding) cb.onRemindAt("j5", on) }
        v<Switch>(R.id.recorded).setOnCheckedChangeListener { _, on -> if (!binding) cb.onRecorded(on) }
        v<View>(R.id.recordedPick).setOnClickListener { cb.onPickRecording() }
        v<View>(R.id.addFav).setOnClickListener { cb.onAddFav() }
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
            thumbTintList = ColorStateList.valueOf(c(R.color.ink)); trackTintList = ctx.getColorStateList(R.color.sw_track)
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

    fun bind(s: Settings, steps: List<Setup.Step>) {
        binding = true
        segMode.select(s.mode.name)
        segStop.select(s.maxMin.toString())
        segOutput.select(s.output.name)
        val m = s.current
        favs(s)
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
        v<Switch>(R.id.backup).isChecked = s.backup
        v<Switch>(R.id.missed).isChecked = s.missedAlert
        v<Switch>(R.id.remind).isChecked = s.remind
        v<View>(R.id.remindBlock).visibility = if (s.remind) View.VISIBLE else View.GONE
        segRemindWhen.select(s.remindAt.firstOrNull { it.startsWith("a") } ?: "a5")
        v<Switch>(R.id.remindJamaat).isChecked = "j5" in s.remindAt
        sounds(s.remindSound)
        val others = s.favs.filter { it.mount != m.mount }.map { it.short }
        v<TextView>(R.id.backupHelp).text = if (others.isEmpty())
            "Add another masjid above to use it as a backup."
        else "At salaah time, if ${m.short} isn't broadcasting but ${others.joinToString(" or ")} is, play that instead. Switches back to ${m.short} as soon as it comes on."
        SetupList.render(v(R.id.setupList), steps, cb::onStep, cb::onSamsungDone)
        binding = false
    }

    /** Recorded adhaan row: [name] of the chosen file, or blank. */
    fun recorded(on: Boolean, name: String) {
        binding = true
        v<Switch>(R.id.recorded).isChecked = on
        binding = false
        v<TextView>(R.id.recordedHelp).text = "If the masjid isn't live at the adhaan time, play a recording from your phone. " +
            "Switches to the masjid as soon as it comes on."
        v<TextView>(R.id.recordedPick).text = if (name.isBlank()) "♪ Stanger Jaamia adhaan (built in) · change" else "♪ $name · change"
        v<View>(R.id.recordedPick).visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun sounds(sel: String) {
        val opts = Reminders.SOUNDS.map { (k, v) -> k to v.first } + ("vibrate" to "Vibrate only")
        choices(v(R.id.remindSounds), opts, { it == sel }) { cb.onRemindSound(it) }
    }

    /** Tick rows (one or several can be on). */
    private fun choices(box: LinearLayout, opts: List<Pair<String, String>>, isOn: (String) -> Boolean, tap: (String) -> Unit) {
        box.removeAllViews()
        opts.forEach { (key, label) ->
            val on = isOn(key)
            box.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (48 * dp).toInt(); setBackgroundResource(R.drawable.bg_rowclick)
                addView(android.widget.ImageView(ctx).apply {
                    setImageResource(if (on) R.drawable.ic_check else R.drawable.ic_todo)
                    imageTintList = ColorStateList.valueOf(c(if (on) R.color.gold else R.color.faint))
                    layoutParams = LinearLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt())
                })
                addView(TextView(ctx).apply {
                    text = label; textSize = 16f; setTextColor(c(if (on) R.color.gold else R.color.ink))
                    setPadding((12 * dp).toInt(), 0, 0, 0)
                })
                contentDescription = label + if (on) ", selected" else ""
                setOnClickListener { tap(key) }
            })
        }
    }

    private fun favs(s: Settings) {
        val list: LinearLayout = v(R.id.favList)
        list.removeAllViews()
        val main = s.current
        val shown = listOf(main) + s.favs.filter { it.mount != main.mount }.take(1)
        shown.forEachIndexed { i, f ->
            if (i > 0) list.addView(View(ctx).apply {
                setBackgroundColor(c(R.color.stroke))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (1 * dp).toInt())
            })
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (60 * dp).toInt()
            }
            val texts = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
            }
            texts.addView(TextView(ctx).apply {
                text = if (i == 0) "YOUR MASJID" else "BACKUP"
                textSize = 11f; letterSpacing = 0.08f; setTextColor(c(R.color.faint))
            })
            texts.addView(TextView(ctx).apply {
                text = f.full; textSize = 16f; setTextColor(c(if (i == 0) R.color.gold else R.color.ink))
            })
            texts.addView(TextView(ctx).apply {
                val src = if (f.board != null) "Live times from the masjid board" else "Calculated times · tap to add the masjid board"
                text = listOf(f.location, src).filter { it.isNotBlank() }.joinToString(" · ")
                textSize = 13f; setTextColor(c(R.color.muted))
            })
            texts.setBackgroundResource(R.drawable.bg_rowclick)
            texts.setOnClickListener { cb.onTimesLink(f) }
            row.addView(texts)
            if (i > 0) row.addView(android.widget.ImageView(ctx).apply {
                setImageResource(R.drawable.ic_close)
                imageTintList = ColorStateList.valueOf(c(R.color.muted))
                setPadding((12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt())
                setBackgroundResource(R.drawable.bg_round)
                contentDescription = "Remove ${f.full}"
                setOnClickListener { cb.onRemoveFav(f.mount) }
            })
            list.addView(row)
        }
        v<View>(R.id.addFav).visibility = if (shown.size < 2) View.VISIBLE else View.GONE
    }

    /** Six theme tiles in two rows (dark, then light). With Automatic on, one of each row is picked: night and day. */
    private fun themes() {
        val ctx = root.context
        val prefs = Prefs(ctx)
        val grid = v<LinearLayout>(R.id.themeGrid)
        val auto = v<android.widget.Switch>(R.id.themeAuto)
        val help = v<TextView>(R.id.themeAutoHelp)
        val d = ctx.resources.displayMetrics.density
        fun px(x: Float) = (x * d).toInt()
        fun draw() {
            grid.removeAllViews()
            help.text = if (prefs.themeAuto) "Follows the phone's dark mode. Pick one dark and one light look."
                else "Follow the phone's dark mode"
            Themes.ALL.chunked(3).forEachIndexed { row, looks ->
                val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                looks.forEachIndexed { i, l ->
                    val on = if (prefs.themeAuto) (if (l.light) prefs.themeDay else prefs.themeNight) == l.key else prefs.theme == l.key
                    val tile = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(px(10f), px(10f), px(10f), px(9f))
                        background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(l.bg); cornerRadius = 16 * d
                            setStroke(px(if (on) 2.5f else 1f), if (on) l.accent else 0x33888888)
                        }
                        contentDescription = l.name + if (on) ", selected" else ""
                        setOnClickListener {
                            if (prefs.themeAuto) { if (l.light) prefs.themeDay = l.key else prefs.themeNight = l.key } else prefs.theme = l.key
                            cb.onTheme()
                        }
                    }
                    // A tiny screen: a card with an accent dot and bar
                    val mini = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                        setPadding(px(7f), px(7f), px(7f), px(7f))
                        background = android.graphics.drawable.GradientDrawable().apply { setColor(l.card); cornerRadius = 8 * d }
                        addView(View(ctx).apply {
                            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(l.accent) }
                        }, LinearLayout.LayoutParams(px(9f), px(9f)))
                        addView(View(ctx).apply {
                            background = android.graphics.drawable.GradientDrawable().apply { setColor(l.accent); cornerRadius = 3 * d; alpha = 150 }
                        }, LinearLayout.LayoutParams(0, px(5f), 1f).apply { leftMargin = px(6f) })
                    }
                    tile.addView(mini, LinearLayout.LayoutParams(-1, -2))
                    tile.addView(TextView(ctx).apply {
                        text = l.name; textSize = 12f; setTextColor(l.ink); typeface = MEDIUM; maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, px(8f), 0, 0)
                    })
                    line.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = px(8f) })
                }
                grid.addView(line, LinearLayout.LayoutParams(-1, -2).apply { if (row > 0) topMargin = px(8f) })
            }
        }
        auto.isChecked = prefs.themeAuto
        auto.setOnCheckedChangeListener { _, on ->
            if (on) { val now = Themes.byKey(prefs.theme); if (now.light) prefs.themeDay = now.key else prefs.themeNight = now.key }
            else prefs.theme = Themes.current(ctx).key
            prefs.themeAuto = on
            cb.onTheme()
        }
        draw()
    }
}
