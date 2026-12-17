package app.azaan

import android.view.View
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** Renders the screens without a phone, to check the design. */
class ScreenshotTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5, theme = "Theme.Azaan")

    private val day = LocalDate.of(2026, 12, 16)
    private fun times(id: String) = DayTimes.parse(javaClass.classLoader!!.getResource("$id.json")!!.readText(), day)
    private val base = Settings("noor", Mode.ADHAAN, 10, Output.AUTO, true, 80, false,
        SALAH_KEYS.associateWith { it != "fajr" }, SALAH_KEYS.associateWith { if (it == "fajr") 40 else 80 })
    private val dashCb = object : MainUi.Callbacks {
        override fun onMasjid(id: String) {}; override fun onAction() {}; override fun onSettings() {}
        override fun onSalah(key: String, on: Boolean) {}; override fun onBattery() {}
    }
    private val setCb = object : SettingsUi.Callbacks {
        override fun onMode(m: Mode) {}; override fun onMaxMin(v: Int) {}; override fun onOutput(o: Output) {}
        override fun onSetVolume(on: Boolean) {}; override fun onVolume(pct: Int) {}; override fun onMute(on: Boolean) {}
        override fun onSalah(key: String, on: Boolean) {}; override fun onSalahVol(key: String, pct: Int) {}
        override fun onBackup(on: Boolean) {}; override fun onMissedAlert(on: Boolean) {}; override fun onBattery() {}
    }

    private fun app(tab: Int, st: EngineState, s: Settings, battery: Boolean, scroll: Int = 0) {
        val app = paparazzi.inflate<View>(R.layout.activity_main)
        MainUi(app.findViewById(R.id.root), dashCb).bind(s, st, times(if (s.masjid == "noor") "noor" else "jamia"),
            ZonedDateTime.of(day, LocalTime.of(19, 18), ZONE), battery)
        SettingsUi(app.findViewById(R.id.sroot), setCb).bind(s, false)
        Tabs(app) {}.select(tab)
        if (scroll > 0) app.findViewById<View>(if (tab == 0) R.id.root else R.id.sroot).post {
            app.findViewById<View>(if (tab == 0) R.id.root else R.id.sroot).scrollTo(0, scroll)
        }
        paparazzi.snapshot(app)
    }

    @Test fun dashboard() = app(0, EngineState(Phase.RESTING, "Waiting for Esha",
        "Jaamia didn't broadcast Maghrib\nListening for Noor from 20:20"), base, true)

    @Test fun dashboardBackup() = app(0, EngineState(Phase.PLAYING, "Playing live",
        "Stanger Jamia Masjid · backup, Noor isn't live"), base.copy(mode = Mode.ALL), false)

    @Test fun settingsTop() = app(1, EngineState.OFF, base, false)
    @Test fun settingsAll() {
        val root = paparazzi.inflate<View>(R.layout.page_settings)
        SettingsUi(root, setCb).bind(base, false)
        paparazzi.unsafeUpdateConfig(DeviceConfig.PIXEL_5.copy(screenHeight = 5600))
        paparazzi.snapshot(root)
    }
}
