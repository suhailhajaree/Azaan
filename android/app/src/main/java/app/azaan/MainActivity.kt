package app.azaan

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** One screen with two tabs (Dashboard, Settings) plus the masjid picker and the first-run welcome. */
class MainActivity : Activity(), MainUi.Callbacks, SettingsUi.Callbacks {
    private lateinit var prefs: Prefs
    private lateinit var dash: MainUi
    private lateinit var set: SettingsUi
    private lateinit var picker: PickerUi
    private lateinit var tabs: Tabs
    private val handler = Handler(Looper.getMainLooper())
    private val listener: () -> Unit = { render() }
    private val clock = object : Runnable { override fun run() { render(); handler.postDelayed(this, 20_000) } }
    private var over: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)
        dash = MainUi(findViewById(R.id.root), this)
        set = SettingsUi(findViewById(R.id.sroot), this)
        picker = PickerUi(findViewById(R.id.picker), ::onPicked, { overlay(null) }, ::onChosen)
        tabs = Tabs(findViewById(R.id.app)) { render() }
        tabs.select(savedInstanceState?.getInt("tab") ?: 0)
        findViewById<View>(R.id.welcomeStart).setOnClickListener {
            prefs.welcomed = true; overlay(null)
            if (prefs.mode != Mode.OFF) WatchService.send(this, WatchService.TICK)
        }
        if (!prefs.welcomed) startSetup()
        else if (prefs.mode != Mode.OFF) WatchService.send(this, WatchService.TICK)
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putInt("tab", tabs.current) }

    override fun onStart() {
        super.onStart()
        Bus.listen(listener)
        TimesRepo.refresh(this, prefs.current())
        Directory.refresh(this)
        Updates.check(this)
        handler.post(clock)
    }

    // Coming back from a system settings screen: show the new setup state.
    override fun onResume() { super.onResume(); render() }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) = render()

    override fun onStop() {
        Bus.unlisten(listener)
        handler.removeCallbacks(clock)
        super.onStop()
    }

    /** Show the picker or welcome page over the tabs, or null to go back to the tabs. */
    private fun overlay(id: Int?) {
        over = id
        listOf(R.id.picker, R.id.welcome).forEach { findViewById<View>(it).visibility = if (it == id) View.VISIBLE else View.GONE }
        val tabsVis = if (id == null) View.VISIBLE else View.GONE
        findViewById<View>(R.id.tabs).visibility = tabsVis
        findViewById<View>(R.id.tabsLine).visibility = tabsVis
        if (id == null) {
            tabs.select(tabs.current)
            currentFocus?.let { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0) }
        } else listOf(R.id.root, R.id.sroot).forEach { findViewById<View>(it).visibility = View.GONE }
        render()
    }

    @Deprecated("Back closes the picker, then returns to the Dashboard")
    override fun onBackPressed() {
        when {
            over == R.id.picker && !prefs.welcomed -> super.onBackPressed()
            over == R.id.picker -> overlay(null)
            over == R.id.welcome -> super.onBackPressed()
            tabs.current != 0 -> tabs.select(0)
            else -> super.onBackPressed()
        }
    }

    private fun render() {
        if (!::tabs.isInitialized) return
        val s = prefs.settings()
        val steps = Setup.steps(this, prefs)
        when {
            over == R.id.welcome -> {
                SetupList.render(findViewById(R.id.welcomeList), steps, ::onStep, ::onSamsungDone)
                findViewById<TextView>(R.id.welcomeStart).text = if (steps.all { it.done }) "Start" else "Skip for now"
            }
            over != null -> {}
            tabs.current == 0 -> {
                val state = if (WatchService.instance == null) EngineState.OFF else Bus.state
                val update = if (Updates.available(this, prefs)) prefs.latestName.ifBlank { "update" } else null
                dash.bind(s, state, TimesRepo.today(this, s.current), now(),
                    MainUi.Extras(steps.count { !it.done }, Net.status(this), update))
            }
            else -> set.bind(s, steps)
        }
    }

    /** Tell the running service, or start it when auto-play is on. */
    private fun changed(action: String = WatchService.SETTINGS) {
        render()
        if (WatchService.instance != null || prefs.mode != Mode.OFF) WatchService.send(this, action)
    }

    private fun select(m: Masjid) {
        prefs.masjid = m.mount
        TimesRepo.refresh(this, m, true)
        changed(WatchService.MASJID)
    }

    // Dashboard
    override fun onMasjid(id: String) { prefs.favs.firstOrNull { it.mount == id }?.let(::select) }
    override fun onSalah(key: String, on: Boolean) { prefs.setEnabled(key, on); changed() }
    override fun onSettings() = tabs.select(1)
    override fun onSetup() = tabs.select(1)
    override fun onAddMasjid() = onAddFav()
    override fun onUpdate() { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(prefs.latestUrl))) } }
    override fun onAction() {
        WatchService.send(this, if (Bus.state.busy && WatchService.instance != null) WatchService.STOP else WatchService.PLAY)
    }

    // First start: step 1 choose masjids, step 2 permissions.
    private fun startSetup() {
        val dir = Directory.all(this).associateBy { it.mount }
        val already = if (prefs.hasChosen) prefs.favs.map { dir[it.mount] ?: DirEntry(it.full, it.mount, it.type, it.location) } else emptyList()
        picker.openSetup(already)
        overlay(R.id.picker)
    }

    private fun onChosen(list: List<DirEntry>) {
        val old = prefs.favs.associateBy { it.mount }
        val favs = list.map { old[it.mount] ?: Masjids.fromEntry(it) }   // keeps a board link set earlier
        prefs.favs = favs
        if (favs.none { it.mount == prefs.masjid }) prefs.masjid = favs.first().mount
        TimesRepo.refresh(this, prefs.current(), true)
        overlay(R.id.welcome)
    }

    // Picker
    override fun onAddFav() {
        picker.open(prefs.favs.map { it.mount }.toSet())
        overlay(R.id.picker)
    }

    private fun onPicked(e: DirEntry) {
        val favs = prefs.favs
        val m = favs.firstOrNull { it.mount == e.mount } ?: Masjids.fromEntry(e).also {
            // Full list: the oldest one that isn't playing makes room.
            val keep = if (favs.size >= MAX_FAVS) favs.toMutableList().apply { remove(firstOrNull { f -> f.mount != prefs.masjid }) } else favs
            prefs.favs = keep + it
        }
        overlay(null)
        tabs.select(0)
        select(m)
        if (m.board == null) Toast.makeText(this, "Added ${m.short}. Prayer times are calculated; add its masjid board link in Settings for exact jamaat times.", Toast.LENGTH_LONG).show()
    }

    // Settings
    override fun onRemoveFav(mount: String) {
        val favs = prefs.favs.filter { it.mount != mount }
        if (favs.isEmpty()) return
        prefs.favs = favs
        if (prefs.masjid == mount) select(favs.first()) else changed()
    }

    override fun onTimesLink(m: Masjid) {
        val dp = resources.displayMetrics.density
        val input = EditText(this).apply {
            hint = "masjidboardlive.com/boards/?…"
            setText(m.board?.let { "https://masjidboardlive.com/boards/?$it" } ?: "")
            setSingleLine()
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (8 * dp).toInt(), (22 * dp).toInt(), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Prayer times for ${m.short}")
            .setMessage("If this masjid has a MasjidBoard Live screen, paste its link to show its exact adhaan and jamaat times. Leave it empty to use calculated times.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val text = input.text.toString().trim()
                val board = if (text.isEmpty()) null else TimesRepo.boardFromLink(text)
                if (text.isNotEmpty() && board == null) {
                    Toast.makeText(this, "That doesn't look like a MasjidBoard Live link.", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val updated = m.copy(board = board)
                prefs.favs = prefs.favs.map { if (it.mount == m.mount) updated else it }
                TimesRepo.refresh(this, updated, true)
                changed()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onStep(key: String) = Setup.run(this, key)
    override fun onSamsungDone() { prefs.samsungDone = true; render() }

    override fun onMode(m: Mode) { prefs.mode = m; changed() }
    override fun onMaxMin(v: Int) { prefs.maxMin = v; changed() }
    override fun onOutput(o: Output) { prefs.output = o; changed() }
    override fun onSetVolume(on: Boolean) { prefs.setVolume = on; render() }
    override fun onVolume(pct: Int) { prefs.volumePct = pct }
    override fun onMute(on: Boolean) { prefs.muted = on; changed() }
    override fun onSalahVol(key: String, pct: Int) { prefs.setVol(key, pct) }
    override fun onBackup(on: Boolean) { prefs.backup = on; changed() }
    override fun onMissedAlert(on: Boolean) { prefs.missedAlert = on; render() }
}
