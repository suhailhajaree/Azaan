package app.azaan

import android.view.View
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** Renders the main screen without a phone, to check the design. */
class ScreenshotTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5.copy(screenHeight = 4200), theme = "Theme.Azaan")

    private val noop = object : MainUi.Callbacks {
        override fun onMasjid(id: String) {}; override fun onMode(m: Mode) {}; override fun onMaxMin(v: Int) {}
        override fun onOutput(o: Output) {}; override fun onSetVolume(on: Boolean) {}; override fun onVolume(pct: Int) {}
        override fun onMute(on: Boolean) {}; override fun onAction() {}; override fun onBattery() {}
    }

    private fun shot(st: EngineState, s: Settings, battery: Boolean) {
        val day = LocalDate.of(2026, 12, 16)
        val raw = javaClass.classLoader!!.getResource(if (s.masjid == "noor") "noor.json" else "jamia.json")!!.readText()
        val root = paparazzi.inflate<View>(R.layout.activity_main)
        val ui = MainUi(root, noop)
        ui.bindSettings(s)
        ui.bindState(st, DayTimes.parse(raw, day), ZonedDateTime.of(day, LocalTime.of(19, 18), ZONE))
        ui.showBattery(battery)
        paparazzi.snapshot(root)
    }

    @Test fun waiting() = shot(EngineState(Phase.RESTING, "Waiting for Esha", "Listening for Noor from 20:20"),
        Settings("noor", Mode.ADHAAN, 10, Output.AUTO, true, 80, false), true)

    @Test fun playing() = shot(EngineState(Phase.PLAYING, "Playing live", "Stanger Jamia Masjid"),
        Settings("jamia", Mode.ALL, 10, Output.BLUETOOTH, true, 80, false), false)
}
