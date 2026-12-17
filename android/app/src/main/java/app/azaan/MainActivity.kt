package app.azaan

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings as AndroidSettings

fun Context.backgroundAllowed() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

/** One screen with two tabs: Dashboard and Settings. */
class MainActivity : Activity(), MainUi.Callbacks, SettingsUi.Callbacks {
    private lateinit var prefs: Prefs
    private lateinit var dash: MainUi
    private lateinit var set: SettingsUi
    private lateinit var tabs: Tabs
    private val handler = Handler(Looper.getMainLooper())
    private val listener: () -> Unit = { render() }
    private val clock = object : Runnable { override fun run() { render(); handler.postDelayed(this, 20_000) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)
        dash = MainUi(findViewById(R.id.root), this)
        set = SettingsUi(findViewById(R.id.sroot), this)
        tabs = Tabs(findViewById(R.id.app)) { render() }
        tabs.select(savedInstanceState?.getInt("tab") ?: 0)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        if (prefs.mode != Mode.OFF) WatchService.send(this, WatchService.TICK)
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putInt("tab", tabs.current) }

    override fun onStart() {
        super.onStart()
        Bus.listen(listener)
        TimesRepo.refresh(this, Masjids.byId(prefs.masjid))
        handler.post(clock)
    }

    override fun onResume() { super.onResume(); render() }

    override fun onStop() {
        Bus.unlisten(listener)
        handler.removeCallbacks(clock)
        super.onStop()
    }

    @Deprecated("Back on the Settings tab returns to the Dashboard")
    override fun onBackPressed() { if (tabs.current != 0) tabs.select(0) else super.onBackPressed() }

    private fun render() {
        if (!::tabs.isInitialized) return
        val s = prefs.settings()
        if (tabs.current == 0) {
            val state = if (WatchService.instance == null) EngineState.OFF else Bus.state
            dash.bind(s, state, TimesRepo.today(this, Masjids.byId(s.masjid)), now(), s.mode != Mode.OFF && !backgroundAllowed())
        } else set.bind(s, backgroundAllowed())
    }

    /** Tell the running service, or start it when auto-play is on. */
    private fun changed(action: String = WatchService.SETTINGS) {
        render()
        if (WatchService.instance != null || prefs.mode != Mode.OFF) WatchService.send(this, action)
    }

    // Dashboard
    override fun onMasjid(id: String) { prefs.masjid = id; TimesRepo.refresh(this, Masjids.byId(id), true); changed(WatchService.MASJID) }
    override fun onSalah(key: String, on: Boolean) { prefs.setEnabled(key, on); changed() }
    override fun onSettings() = tabs.select(1)
    override fun onAction() {
        WatchService.send(this, if (Bus.state.busy && WatchService.instance != null) WatchService.STOP else WatchService.PLAY)
    }
    override fun onBattery() {
        try {
            startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    // Settings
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
