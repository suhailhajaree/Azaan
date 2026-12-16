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
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5.copy(screenHeight = 3400), theme = "Theme.Azaan")

    private val day = LocalDate.of(2026, 12, 16)
    private fun times(id: String) = DayTimes.parse(javaClass.classLoader!!.getResource("$id.json")!!.readText(), day)
    private val mainCb = object : MainUi.Callbacks {
        override fun onMasjid(id: String) {}; override fun onAction() {}; override fun onSettings() {}
        override fun onSalah(key: String, on: Boolean) {}; override fun onBattery() {}
    }
    private val base = Settings("noor", Mode.ADHAAN, 10, Output.AUTO, true, 80, false,
        SALAH_KEYS.associateWith { it != "fajr" }, SALAH_KEYS.associateWith { if (it == "fajr") 40 else 80 })

    private fun main(st: EngineState, s: Settings, battery: Boolean) {
        val root = paparazzi.inflate<View>(R.layout.activity_main)
        MainUi(root, mainCb).bind(s, st, times(if (s.masjid == "noor") "noor" else "jamia"),
            ZonedDateTime.of(day, LocalTime.of(19, 18), ZONE), battery)
        paparazzi.snapshot(root)
    }

    @Test fun mainWaiting() = main(EngineState(Phase.RESTING, "Waiting for Esha", "Listening for Noor from 20:20"), base, true)

    @Test fun mainPlaying() = main(EngineState(Phase.PLAYING, "Playing live", "Stanger Jamia Masjid"),
        base.copy(masjid = "jamia", mode = Mode.ALL), false)

    @Test fun settings() {
        val root = paparazzi.inflate<View>(R.layout.activity_settings)
        SettingsUi(root, object : SettingsUi.Callbacks {
            override fun onMode(m: Mode) {}; override fun onMaxMin(v: Int) {}; override fun onOutput(o: Output) {}
            override fun onSetVolume(on: Boolean) {}; override fun onVolume(pct: Int) {}; override fun onMute(on: Boolean) {}
            override fun onSalah(key: String, on: Boolean) {}; override fun onSalahVol(key: String, pct: Int) {}
            override fun onBattery() {}; override fun onBack() {}
        }).bind(base, false)
        paparazzi.snapshot(root)
    }
}
