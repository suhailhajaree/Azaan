package app.azaan

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings as AndroidSettings

class MainActivity : Activity(), MainUi.Callbacks {
    private lateinit var prefs: Prefs
    private lateinit var ui: MainUi
    private val handler = Handler(Looper.getMainLooper())
    private val listener: () -> Unit = { render() }
    private val clock = object : Runnable { override fun run() { render(); handler.postDelayed(this, 30_000) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)
        ui = MainUi(findViewById(R.id.root), this)
        ui.bindSettings(prefs.settings())
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        if (prefs.mode != Mode.OFF) WatchService.send(this, WatchService.TICK)
    }

    override fun onStart() {
        super.onStart()
        Bus.listen(listener)
        TimesRepo.refresh(this, Masjids.byId(prefs.masjid))
        handler.post(clock)
    }

    override fun onStop() {
        Bus.unlisten(listener)
        handler.removeCallbacks(clock)
        super.onStop()
    }

    private fun render() {
        val state = if (WatchService.instance == null) EngineState.OFF else Bus.state
        ui.bindState(state, TimesRepo.today(this, Masjids.byId(prefs.masjid)), now())
        ui.showBattery(!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))
    }

    private fun changed(action: String = WatchService.SETTINGS) {
        ui.bindSettings(prefs.settings())
        if (WatchService.instance != null || prefs.mode != Mode.OFF) WatchService.send(this, action)
        render()
    }

    override fun onMasjid(id: String) { prefs.masjid = id; TimesRepo.refresh(this, Masjids.byId(id), true); changed(WatchService.MASJID) }
    override fun onMode(m: Mode) { prefs.mode = m; changed() }
    override fun onMaxMin(v: Int) { prefs.maxMin = v; changed() }
    override fun onOutput(o: Output) { prefs.output = o; changed() }
    override fun onSetVolume(on: Boolean) { prefs.setVolume = on }
    override fun onVolume(pct: Int) { prefs.volumePct = pct }
    override fun onMute(on: Boolean) { prefs.muted = on; changed() }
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
}
