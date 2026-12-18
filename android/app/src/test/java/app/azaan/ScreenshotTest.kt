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
    // STORE=1: full-size 1080 x 1920 images for the Play Store, saved to STORE_DIR instead of the usual snapshots.
    private val store = System.getenv("STORE_DIR")
    @get:Rule val paparazzi = if (store == null) Paparazzi(deviceConfig = DeviceConfig.PIXEL_5, theme = "Theme.Azaan")
        else Paparazzi(deviceConfig = DeviceConfig.PIXEL_5.copy(screenWidth = 1080, screenHeight = 1920), theme = "Theme.Azaan",
            snapshotHandler = object : app.cash.paparazzi.SnapshotHandler {
                override fun newFrameHandler(snapshot: app.cash.paparazzi.Snapshot, frameCount: Int, fps: Int) =
                    java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader,
                        arrayOf(app.cash.paparazzi.SnapshotHandler.FrameHandler::class.java)) { _, m, args ->
                        if (m.name == "handle") Class.forName("javax.imageio.ImageIO")
                            .getMethod("write", Class.forName("java.awt.image.RenderedImage"), String::class.java, java.io.File::class.java)
                            .invoke(null, args!![0], "png", java.io.File(store, snapshot.testName.methodName + ".png"))
                        null
                    } as app.cash.paparazzi.SnapshotHandler.FrameHandler
                override fun close() {}
            })

    private val day = LocalDate.of(2026, 12, 16)
    private fun times(id: String) = DayTimes.parse(javaClass.classLoader!!.getResource("$id.json")!!.readText(), day)
    private val base = Settings("noorstanger", Mode.ADHAAN, 10, Output.AUTO, true, 80, false,
        SALAH_KEYS.associateWith { it != "fajr" }, SALAH_KEYS.associateWith { if (it == "fajr") 40 else 80 })
    private val dashCb = object : MainUi.Callbacks {
        override fun onMasjid(id: String) {}; override fun onAction() {}; override fun onSettings() {}
        override fun onSalah(key: String, on: Boolean) {}
        override fun onSetup() {}; override fun onAddMasjid() {}; override fun onUpdate() {}; override fun onMute(on: Boolean) {}
    }
    private val setCb = object : SettingsUi.Callbacks {
        override fun onMode(m: Mode) {}; override fun onMaxMin(v: Int) {}; override fun onOutput(o: Output) {}
        override fun onSetVolume(on: Boolean) {}; override fun onVolume(pct: Int) {}; override fun onMute(on: Boolean) {}
        override fun onSalah(key: String, on: Boolean) {}; override fun onSalahVol(key: String, pct: Int) {}
        override fun onBackup(on: Boolean) {}; override fun onMissedAlert(on: Boolean) {}
        override fun onRemind(on: Boolean) {}; override fun onRemindAt(key: String, on: Boolean) {}; override fun onRecorded(on: Boolean) {}; override fun onPickRecording() {}; override fun onRemindSound(key: String) {}; override fun onRemindTest() {}; override fun onTheme() {}; override fun onExit() {}
        override fun onStep(key: String) {}; override fun onSamsungDone() {}
        override fun onAddFav() {}; override fun onRemoveFav(mount: String) {}; override fun onTimesLink(m: Masjid) {}
    }

    private val steps = listOf(
        Setup.Step("notif", "Notifications", "Shows that Azaan is waiting or playing, with a Stop button.", true, "Allow"),
        Setup.Step("battery", "Run in the background", "Choose Allow so Android doesn't stop Azaan to save battery.", false, "Allow"),
        Setup.Step("samsung", "Samsung: never sleeping",
            "Opens Battery. Tap Background usage limits → Never sleeping apps → + and pick Azaan. Then come back and tap Done.", false, "Open"))

    private fun app(tab: Int, st: EngineState, s: Settings, setupLeft: Int, scroll: Int = 0, update: String? = if (setupLeft == 0) "1.4" else null) {
        val app = paparazzi.inflate<View>(R.layout.activity_main)
        MainUi(app.findViewById(R.id.root), dashCb).bind(s, st, times(if (s.masjid == "noorstanger") "noor" else "jamia"),
            ZonedDateTime.of(day, LocalTime.of(19, 18), ZONE), MainUi.Extras(setupLeft, Net.Status(true, "Wi-Fi", 2), update))
        SettingsUi(app.findViewById(R.id.sroot), setCb).bind(s, steps)
        Tabs(app) {}.select(tab)
        if (scroll > 0) app.findViewById<View>(if (tab == 0) R.id.root else R.id.sroot).post {
            app.findViewById<View>(if (tab == 0) R.id.root else R.id.sroot).scrollTo(0, scroll)
        }
        paparazzi.snapshot(app)
    }

    @Test fun dashboard() = app(0, EngineState(Phase.RESTING, "Waiting for Esha",
        "Jaamia didn't broadcast Maghrib\nListening for Noor from 20:20"), base, 2)

    @Test fun dashboardBackup() = app(0, EngineState(Phase.PLAYING, "Playing live",
        "Stanger Jamia Masjid · backup, Noor isn't live"), base.copy(mode = Mode.ALL), 0)

    @Test fun storeLive() = app(0, EngineState(Phase.PLAYING, "Playing live", "Musjid-un-Noor · Esha adhaan"), base, 0, update = null)
    @Test fun storeTimes() = app(0, EngineState(Phase.RESTING, "Waiting for Esha", "Plays by itself when Noor goes live"), base, 0, scroll = 900, update = null)

    @Test fun qibla() {
        val app = paparazzi.inflate<View>(R.layout.activity_main)
        listOf(R.id.root, R.id.rroot, R.id.sroot, R.id.tabs, R.id.tabsLine).forEach { app.findViewById<View>(it).visibility = View.GONE }
        val page = app.findViewById<View>(R.id.qibla); page.visibility = View.VISIBLE
        val q = QiblaMath.bearing(-29.33, 31.29).toFloat()   // KwaDukuza
        page.findViewById<QiblaView>(R.id.qiblaDial).apply { qibla = q; heading = q - 2; facing = true }
        page.findViewById<android.widget.TextView>(R.id.qiblaState).apply { text = "You're facing qibla"; setTextColor(context.getColor(R.color.live)) }
        page.findViewById<android.widget.TextView>(R.id.qiblaHint).text = "Hold your phone flat and turn until the Ka'bah is at the top."
        page.findViewById<android.widget.TextView>(R.id.qiblaInfo).text = "Qibla is ${q.toInt()}° ${QiblaMath.compass(q.toDouble())} · Makkah 5,640 km away"
        paparazzi.snapshot(app)
    }

    @Test fun settingsTop() = app(2, EngineState.OFF, base, 2)
    private fun look(t: String, tab: Int = 0) {
        paparazzi.unsafeUpdateConfig(theme = t)
        app(tab, EngineState(Phase.PLAYING, "Playing live", "Musjid-un-Noor · Esha adhaan"), base, 0, update = null)
    }
    @Test fun lookPicker() {
        paparazzi.unsafeUpdateConfig(theme = "Theme.PM.Onyx")
        val root = paparazzi.inflate<View>(R.layout.page_settings)
        SettingsUi(root, setCb).bind(base, steps)
        val card = root.findViewById<View>(R.id.themeGrid).parent as View
        val list = card.parent as android.view.ViewGroup
        for (i in 0 until list.childCount) list.getChildAt(i).let { if (it !== card) it.visibility = View.GONE }
        paparazzi.snapshot(root)
    }
    @Test fun exitButton() {
        paparazzi.unsafeUpdateConfig(theme = "Theme.PM.Onyx")
        val root = paparazzi.inflate<View>(R.layout.page_settings)
        SettingsUi(root, setCb).bind(base, steps)
        val card = root.findViewById<View>(R.id.exitApp).parent as View
        val list = card.parent as android.view.ViewGroup
        val keep = list.indexOfChild(card)
        for (i in 0 until list.childCount) if (i < keep - 3) list.getChildAt(i).visibility = View.GONE
        paparazzi.snapshot(root)
    }
    @Test fun lookOnyx() = look("Theme.PM.Onyx")
    @Test fun lookIvory() = look("Theme.PM.Ivory")
    @Test fun lookSandstone() = look("Theme.PM.Sandstone")
    @Test fun lookDusk() = look("Theme.PM.Dusk")
    @Test fun lookIznik() = look("Theme.PM.Iznik")
    @Test fun lookIvorySettings() { paparazzi.unsafeUpdateConfig(theme = "Theme.PM.Ivory"); app(2, EngineState.OFF, base, 0, scroll = 1500, update = null) }
    @Test fun recordings() {
        val app = paparazzi.inflate<View>(R.layout.activity_main)
        Tabs(app) {}.select(1)
        val t = LocalDate.now(ZONE)
        fun r(d: Long, h: Int, m: Int, secs: Int) = Rec("stangermasjid", "https://x/stangermasjid-20261216-Wed-$d$h$m.mp3",
            ZonedDateTime.of(t.minusDays(d), LocalTime.of(h, m), ZONE), secs * 6000L)
        val recs = listOf(r(0, 13, 0, 248), r(0, 13, 17, 405), r(0, 4, 0, 301), r(0, 4, 20, 557), r(1, 19, 45, 2460), r(1, 18, 54, 190))
        val labels = mapOf(recs[0].id to Label("adhaan", "Dhuhr Adhaan", lang = "ar"), recs[1].id to Label("salaah", "Dhuhr Salaah"),
            recs[2].id to Label("adhaan", "Fajr Adhaan"), recs[3].id to Label("salaah", "Fajr Salaah"),
            recs[4].id to Label("talk", Whisper.topic("Bismillah. Today we will speak about patience in hard times, and how the Prophet remained patient."), "Today we will speak about patience, and how the Prophet ﷺ remained patient in the most difficult times…", "ur"))
        RecordingsUi(app.findViewById(R.id.rroot), {}, {}).preview("Stanger Jaamia", recs, labels)
        paparazzi.snapshot(app)
    }

    @Test fun settingsAll() {
        val root = paparazzi.inflate<View>(R.layout.page_settings)
        SettingsUi(root, setCb).bind(base, steps)
        paparazzi.unsafeUpdateConfig(DeviceConfig.PIXEL_5.copy(screenHeight = 5600))
        paparazzi.snapshot(root)
    }

    @Test fun welcome() {
        val root = paparazzi.inflate<View>(R.layout.page_welcome)
        root.visibility = View.VISIBLE
        SetupList.render(root.findViewById(R.id.welcomeList), steps, {}, {})
        paparazzi.snapshot(root)
    }

    @Test fun picker() {
        val root = paparazzi.inflate<View>(R.layout.page_picker)
        root.visibility = View.VISIBLE
        Bus.liveMounts = setOf("noorstanger")
        val dir = Directory.all(root.context)
        val stars = mutableSetOf("noorstanger", "stangermasjid", dir.first { it.name.startsWith("Al-Miftaah") }.mount)
        PickerUi(root, {}, {}, { stars }, { m, on -> if (on) stars += m else stars -= m })
            .open(dir.first { it.mount == "noorstanger" }, false, "Change masjid", "Tap a masjid to listen to it. Tap ☆ to keep it in your favourites.")
        paparazzi.snapshot(root)
    }

    @Test fun dashboardFourMasjids() {
        val favs = listOf(Masjid("almiftaah", Masjids.shortName("Al-Miftaah"), "Al-Miftaah", "Kenwyn"), Masjids.NOOR)
        app(0, EngineState(Phase.WAITING, "Listening for Esha", "Al-Miftaah isn't live yet"),
            base.copy(masjid = "almiftaah", favs = favs), 0)
    }

    @Test fun setupChooseMasjids() {
        val root = paparazzi.inflate<View>(R.layout.page_picker)
        root.visibility = View.VISIBLE
        Bus.liveMounts = setOf("noorstanger")
        val noor = Directory.all(root.context).first { it.mount == "noorstanger" }
        PickerUi(root, {}, {}, { emptySet() }, { _, _ -> }).open(noor, true, "Choose your masjid",
            "Assalamu alaikum! Step 1 of 2 · Pick the masjid you want to hear. Tap ☆ to save favourites for quick switching later.")
        paparazzi.snapshot(root)
    }

    @Test fun icon() {
        val ctx = paparazzi.context
        val box = android.widget.LinearLayout(ctx).apply {
            setBackgroundColor(0xFF333333.toInt()); setPadding(40, 40, 40, 40)
            addView(android.widget.ImageView(ctx).apply {
                setImageResource(R.drawable.ic_launcher_fg)
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 90f; setColor(ctx.getColor(R.color.surface)) }
                layoutParams = android.widget.LinearLayout.LayoutParams(400, 400)
            })
            addView(android.widget.ImageView(ctx).apply {
                setImageResource(R.drawable.ic_mark_gold); setBackgroundColor(ctx.getColor(R.color.bg))
                layoutParams = android.widget.LinearLayout.LayoutParams(120, 120).apply { leftMargin = 40 }
            })
        }
        paparazzi.snapshot(box)
    }
}
