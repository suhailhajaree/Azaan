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
    private lateinit var rec: RecordingsUi
    private lateinit var qibla: QiblaUi
    private lateinit var cal: CalendarUi
    private var qiblaAsked = false   // ask for location once per visit
    private var recMount: String? = null
    private var recName = ""
    private lateinit var tabs: Tabs
    private val handler = Handler(Looper.getMainLooper())
    private val listener: () -> Unit = { render() }
    private val clock = object : Runnable { override fun run() { render(); handler.postDelayed(this, 20_000) } }
    private var over: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        Themes.apply(this); shownTheme = Themes.current(this).style
        Prefs(this).exited = false   // opening the app turns everything back on
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Android 15+ draws behind the status and navigation bars: keep content clear of them (and of the keyboard).
        findViewById<View>(R.id.app).setOnApplyWindowInsetsListener { v, ins ->
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val b = ins.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime() or android.view.WindowInsets.Type.displayCutout())
                v.setPadding(b.left, b.top, b.right, b.bottom)
            }
            ins
        }
        if (android.os.Build.VERSION.SDK_INT >= 33)
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
        prefs = Prefs(this)
        dash = MainUi(findViewById(R.id.root), this)
        set = SettingsUi(findViewById(R.id.sroot), this)
        picker = PickerUi(findViewById(R.id.picker), { overlay(null) }, ::onChosen, { prefs.stars }, prefs::setStar, ::nearMe)
        rec = RecordingsUi(findViewById(R.id.rroot), ::onRecMasjid) {
            if (WatchService.instance != null && Bus.state.busy) WatchService.send(this, WatchService.STOP)
        }
        qibla = QiblaUi(findViewById(R.id.qibla))
        findViewById<View>(R.id.qiblaBtn).setOnClickListener { overlay(R.id.qibla) }
        findViewById<View>(R.id.qiblaBack).setOnClickListener { overlay(null) }
        cal = CalendarUi(findViewById(R.id.cal)) { Reminders.schedule(this); render() }
        findViewById<View>(R.id.calBtn).setOnClickListener { overlay(R.id.cal) }
        findViewById<View>(R.id.date).setOnClickListener { overlay(R.id.cal) }
        findViewById<View>(R.id.calBack).setOnClickListener { overlay(null) }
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
        Reminders.schedule(this)
        handler.post(clock)
    }

    // Coming back from a system settings screen: show the new setup state.
    override fun onResume() { super.onResume(); render(); if (over == R.id.qibla) startQibla() }
    override fun onPause() { qibla.stop(); super.onPause() }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (code == 53) { if (results.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) startQibla(); return }
        if (code == 52) {
            if (results.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) nearMe()
            else Toast.makeText(this, "Allow location to see masjids near you. Search still works without it.", Toast.LENGTH_LONG).show()
        }
        render()
    }

    /** Rough position (city level is enough for a 15 km radius); only asked when "Near me" is tapped. */
    private fun nearMe() {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION), 52); return
        }
        val lm = getSystemService(android.location.LocationManager::class.java)
        @Suppress("MissingPermission")
        val last = lm.getProviders(true).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        if (last != null && System.currentTimeMillis() - last.time < 30 * 60_000L) { picker.setHere(last.latitude to last.longitude); return }
        Toast.makeText(this, "Finding your location…", Toast.LENGTH_SHORT).show()
        val provider = if (lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)) android.location.LocationManager.NETWORK_PROVIDER
            else android.location.LocationManager.PASSIVE_PROVIDER
        @Suppress("MissingPermission", "DEPRECATION")
        runCatching {
            lm.requestSingleUpdate(provider, { loc -> picker.setHere(loc.latitude to loc.longitude) }, mainLooper)
        }.onFailure { last?.let { picker.setHere(it.latitude to it.longitude) } ?: Toast.makeText(this, "Couldn't find your location. Turn on Location and try again.", Toast.LENGTH_LONG).show() }
    }

    /** Qibla from where you are; until location is allowed, from your masjid (close enough in town). */
    private fun startQibla() {
        qibla.stop()
        val has = checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val m = prefs.current()
        val masjid = Directory.all(this).firstOrNull { it.mount == m.mount }?.let { e -> e.lat?.let { la -> e.lng?.let { lo -> la to lo } } }
        if (has) {
            val lm = getSystemService(android.location.LocationManager::class.java)
            @Suppress("MissingPermission")
            val last = lm.getProviders(true).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
            if (last != null) { qibla.start(last.latitude to last.longitude, null); return }
            masjid?.let { qibla.start(it, m.short) }
            @Suppress("MissingPermission", "DEPRECATION")
            runCatching {
                lm.requestSingleUpdate(android.location.LocationManager.NETWORK_PROVIDER, { loc ->
                    if (over == R.id.qibla) { qibla.stop(); qibla.start(loc.latitude to loc.longitude, null) }
                }, mainLooper)
            }
            return
        }
        if (masjid != null) qibla.start(masjid, m.short)
        if (qiblaAsked) return
        qiblaAsked = true
        requestPermissions(arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION), 53)
    }

    override fun onStop() {
        Bus.unlisten(listener)
        handler.removeCallbacks(clock)
        super.onStop()
    }

    /** Show the picker or welcome page over the tabs, or null to go back to the tabs. */
    private fun overlay(id: Int?) {
        over = id
        if (id != R.id.qibla) qibla.stop()
        listOf(R.id.picker, R.id.welcome, R.id.qibla, R.id.cal).forEach { findViewById<View>(it).visibility = if (it == id) View.VISIBLE else View.GONE }
        val tabsVis = if (id == null) View.VISIBLE else View.GONE
        findViewById<View>(R.id.tabs).visibility = tabsVis
        findViewById<View>(R.id.tabsLine).visibility = tabsVis
        if (id == null) {
            tabs.select(tabs.current)
            currentFocus?.let { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0) }
        } else listOf(R.id.root, R.id.rroot, R.id.sroot).forEach { findViewById<View>(it).visibility = View.GONE }
        if (id == R.id.qibla) { qiblaAsked = false; startQibla() }
        if (id == R.id.cal) cal.show()
        render()
    }

    @Deprecated("Back closes the picker, then returns to the Dashboard")
    override fun onBackPressed() = back()

    /** Back closes the picker, then returns to the Dashboard, then leaves the app (the service keeps running). */
    private fun back() {
        when {
            over == R.id.picker && prefs.welcomed -> overlay(null)
            over == R.id.qibla || over == R.id.cal -> overlay(null)
            over == null && tabs.current != 0 -> tabs.select(0)
            else -> moveTaskToBack(true)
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
                    MainUi.Extras(steps.count { !it.done }, Net.status(this), update, prefs.hijriUser))
            }
            tabs.current == 1 -> {
                val m = recMount ?: s.current.mount
                rec.show(m, if (recMount == null) s.current.short else recName)
            }
            else -> { set.bind(s, steps); set.recorded(prefs.recordedOn, prefs.recordedName) }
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
    override fun onSettings() = tabs.select(2)
    override fun onSetup() = tabs.select(2)
    private var pickFor = "main"

    /** Dashboard "Change masjid": tap one in the full list. */
    override fun onAddMasjid() {
        pickFor = "main"
        picker.open(entries(listOf(prefs.current())).first(), false, "Change masjid",
            "Tap a masjid to listen to it. Tap ☆ to keep it in your favourites.")
        overlay(R.id.picker)
    }
    override fun onUpdate() { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(prefs.latestUrl))) } }
    override fun onAction() {
        WatchService.send(this, if (Bus.state.busy && WatchService.instance != null) WatchService.STOP else WatchService.PLAY)
    }

    // First start: step 1 choose masjids, step 2 permissions.
    private fun startSetup() {
        pickFor = "main"
        picker.open(if (prefs.hasChosen) entries(listOf(prefs.current())).first() else null, true, "Choose your masjid",
            "Assalamu alaikum! Step 1 of 2 · Pick the masjid you want to hear. Tap ☆ to save favourites for quick switching later.")
        overlay(R.id.picker)
    }

    /** Recordings tab: look at another masjid's recordings (doesn't change your masjid). */
    private fun onRecMasjid() {
        pickFor = "rec"
        picker.open(null, false, "Recordings from…", "Tap a masjid to see its recordings.")
        overlay(R.id.picker)
    }

    private fun onChosen(e: DirEntry) {
        if (pickFor == "rec") {
            recMount = if (e.mount == prefs.current().mount) null else e.mount
            recName = Masjids.shortName(e.name)
            overlay(null); return
        }
        val old = prefs.favs.associateBy { it.mount }
        val picked = old[e.mount] ?: Masjids.fromEntry(e)   // keeps a board link set earlier
        val main = prefs.current()
        val moved = pickFor == "main" && picked.mount != main.mount
        if (pickFor == "backup") prefs.setMasjids(main, picked)
        else {
            // Picking the backup as your masjid swaps the two.
            val b = prefs.backupMasjid()
            prefs.setMasjids(picked, if (b?.mount == picked.mount) main else b)
        }
        TimesRepo.refresh(this, prefs.current(), true)
        Reminders.schedule(this)
        if (moved && picked.board == null)
            Toast.makeText(this, "${picked.short}: prayer times are calculated. Add its masjid board link in Settings for exact jamaat times.", Toast.LENGTH_LONG).show()
        if (!prefs.welcomed) { overlay(R.id.welcome); return }
        overlay(null)
        changed(if (moved) WatchService.MASJID else WatchService.SETTINGS)
    }

    // Picker
    /** Settings "Choose a backup masjid". */
    override fun onAddFav() {
        pickFor = "backup"
        picker.open(entries(listOfNotNull(prefs.backupMasjid())).firstOrNull(), false, "Backup masjid",
            "Plays at salaah time if your masjid isn't broadcasting. Tap one to choose it.")
        overlay(R.id.picker)
    }

    private fun entries(list: List<Masjid>): List<DirEntry> {
        val dir = Directory.all(this).associateBy { it.mount }
        return list.map { dir[it.mount] ?: DirEntry(it.full, it.mount, it.type, it.location) }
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
    override fun onRemind(on: Boolean) { prefs.remind = on; Reminders.schedule(this); render() }
    override fun onRemindAt(key: String, on: Boolean) {
        val cur = prefs.remindAt
        prefs.remindAt = if (key.startsWith("a")) cur.filterNot { it.startsWith("a") }.toSet() + key   // one adhaan choice
            else if (on) cur + key else cur - key
        Reminders.schedule(this); render()
    }
    override fun onRecorded(on: Boolean) {
        prefs.recordedOn = on
        render()
    }
    override fun onPickRecording() {
        runCatching {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*"), 41)
        }.onFailure { Toast.makeText(this, "No file picker found on this phone.", Toast.LENGTH_LONG).show() }
    }
    @Deprecated("Simple one-off file pick")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        val uri = data?.data
        if (code != 41 || result != RESULT_OK || uri == null) { render(); return }
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val name = runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: "Recording"
        prefs.recordedUri = uri.toString(); prefs.recordedName = name; prefs.recordedOn = true
        render()
    }
    /** Settings → Exit and close: stop the service, audio and every alarm, then leave. Opening the app again undoes it. */
    override fun onExit() {
        prefs.exited = true
        if (WatchService.instance != null) WatchService.send(this, WatchService.QUIT)
        runCatching { RecPlayer.close() }
        Reminders.schedule(this)
        runCatching { stopService(Intent(this, CarService::class.java)) }
        finishAndRemoveTask()
    }

    override fun onTheme() { if (Themes.current(this).style != shownTheme) recreate() }
    private var shownTheme = 0
    override fun onRemindTest() {
        Reminders.test(this)
        Toast.makeText(this, "Sent. Check your phone and watch.", Toast.LENGTH_SHORT).show()
    }
    override fun onRemindSound(key: String) { prefs.remindSound = key; Reminders.preview(this, key); render() }
}
