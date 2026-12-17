package app.azaan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

class LogicTest {
    private fun res(n: String) = javaClass.classLoader!!.getResource(n)!!.readText()
    private val wed = LocalDate.of(2026, 12, 16)

    @Test fun adhaanOnlyIgnoresSalaahBroadcast() {
        val t = DayTimes.parse(res("noor.json"), wed)
        val esha = t.rows.first { it.key == "esha" }
        val adhaan = java.time.ZonedDateTime.of(wed, esha.adhaan!!, ZONE)
        assertTrue(WatchService.adhaanStart(t, adhaan.minusMinutes(5)))
        assertTrue(WatchService.adhaanStart(t, adhaan.plusMinutes(3)))
        assertFalse(WatchService.adhaanStart(t, java.time.ZonedDateTime.of(wed, esha.jamaat!!, ZONE)))
    }

    @Test fun parsesNoorBoard() {
        val t = DayTimes.parse(res("noor.json"), wed)
        assertEquals(listOf("Fajr", "Sunrise", "Dhuhr", "Asr", "Maghrib", "Esha"), t.rows.map { it.name })
        assertEquals(LocalTime.of(20, 30), t.rows.last().adhaan)
        assertEquals(LocalTime.of(20, 45), t.rows.last().jamaat)
    }

    @Test fun fridayIsJumuah() {
        val t = DayTimes.parse(res("noor.json"), LocalDate.of(2026, 12, 18))
        assertEquals("Jumu'ah", t.rows[2].name)
        assertEquals(LocalTime.of(12, 10), t.rows[2].adhaan)
    }

    @Test fun upcomingChangeIsAnnouncedThenApplied() {
        val before = DayTimes.parse(res("jamia.json"), wed)
        assertEquals(LocalTime.of(20, 40), before.rows.last().jamaat)
        assertTrue(before.notes.any { "20:45" in it })
        val after = DayTimes.parse(res("jamia.json"), LocalDate.of(2026, 12, 18))
        assertEquals(LocalTime.of(20, 45), after.rows.last().jamaat)
    }

    @Test fun windows() {
        val t = DayTimes.parse(res("noor.json"), wed)
        fun at(h: Int, m: Int) = ZonedDateTime.of(wed, LocalTime.of(h, m), ZONE)
        assertTrue(WatchService.inWindow(t, at(20, 25)))   // Esha 20:30 - 5
        assertTrue(WatchService.inWindow(t, at(20, 50)))
        assertTrue(WatchService.inWindow(t, at(20, 55)))    // Esha jamaat 20:45 + 10
        assertFalse(WatchService.inWindow(t, at(20, 56)))
        // Noor only goes live at Fajr jamaat (04:20): the window must still be open then
        assertTrue(WatchService.inWindow(t, at(4, 25)))
        assertFalse(WatchService.inWindow(t, at(4, 31)))
        assertFalse(WatchService.inWindow(t, at(14, 0)))
        assertEquals(at(17, 5), WatchService.nextWindow(t, at(14, 0)))           // Asr 17:15 - 10
        assertEquals(at(3, 50).plusDays(1), WatchService.nextWindow(t, at(21, 0))) // tomorrow's Fajr
        assertTrue(WatchService.inWindow(null, at(14, 0)))
        // Esha switched off: no window at 20:25, and after Asr the next window is tomorrow's Fajr
        val noEsha = { k: String -> k != "esha" }
        assertFalse(WatchService.inWindow(t, at(20, 25), noEsha))
        assertEquals(at(3, 50).plusDays(1), WatchService.nextWindow(t, at(18, 0).plusMinutes(60), noEsha))
        assertEquals("esha", WatchService.windowSalah(t, at(20, 25))!!.key)
    }

    @Test fun backupOnlyWhenOwnMasjidSilentAtSalaahTime() {
        val own = Live(listOf("o"), "1", "noorstanger"); val bak = Live(listOf("b"), "2", "stangermasjid")
        val none = { _: Live -> false }
        fun pick(o: Live?, b: Live?, mode: Mode = Mode.ADHAAN, manual: Boolean = false, inWin: Boolean = true, on: Boolean = true, skip: (Live) -> Boolean = none) =
            WatchService.pick(o, b, mode, manual, inWin, on, skip)
        assertEquals(own, pick(own, bak))                    // own masjid always wins
        assertEquals(bak, pick(null, bak))                   // own silent at salaah time: backup
        assertNull(pick(null, bak, inWin = false))           // never outside salaah time
        assertNull(pick(null, bak, on = false))              // backup switched off
        assertNull(pick(null, bak, mode = Mode.OFF))
        assertNull(pick(null, bak, manual = true))           // "Listen now" means my masjid
        assertNull(pick(own, bak, inWin = false))            // Adhaan only: not outside the window
        assertEquals(own, pick(own, null, mode = Mode.ALL, inWin = false))
        assertEquals(own, pick(own, null, mode = Mode.OFF, manual = true))
        assertNull(pick(null, bak, skip = { it == bak }))    // user stopped that broadcast
    }

    @Test fun findsLiveMountAndPrefersMp3() {
        val json = """{"icestats":{"source":[
            {"listenurl":"http://livemasjid.com:8000/other","server_type":"audio/mpeg","stream_start":"x"},
            {"listenurl":"http://livemasjid.com:8000/noorstanger","server_type":"application/ogg","stream_start":"a"},
            {"listenurl":"http://livemasjid.com:8000/noorstanger.mp3","server_type":"audio/mpeg","stream_start":"a"}]}}"""
        val l = LiveStatus.find(json, "noorstanger")!!
        assertEquals("https://relay.livemasjid.com:8443/noorstanger.mp3", l.urls[0])
        assertEquals("http://livemasjid.com:8000/noorstanger.mp3", l.urls.last())
        assertNull(LiveStatus.find(json, "stangermasjid"))
        assertNull(LiveStatus.find("""{"icestats":{}}""", "noorstanger"))
        assertEquals("a", LiveStatus.find("""{"icestats":{"source":{"listenurl":"http://x:8000/noorstanger","server_type":"audio/ogg","stream_start":"a"}}}""", "noorstanger")!!.start)
    }

    @Test fun directoryParsesLivemasjidHomePage() {
        val list = Directory.parse(res("lm_snippet.html"))
        val noor = list.first { it.mount == "noorstanger" }
        assertEquals("Masjid", noor.type)
        assertTrue(Directory.search(list, "stanger", "Masjid").any { it.mount == "noorstanger" })
        assertTrue(Directory.search(list, "stanger", "Aalim").none { it.mount == "noorstanger" })
    }

    @Test fun calculatedTimesFromAladhan() {
        val t = DayTimes.parseAladhan(res("aladhan.json"), LocalDate.of(2026, 12, 16), "KwaDukuza")
        assertTrue(t.calculated)
        val fajr = t.rows.first { it.key == "fajr" }
        assertEquals(LocalTime.of(3, 15), fajr.adhaan)
        assertNull(fajr.jamaat)
        // No jamaat: listen for 45 minutes after the adhaan.
        val esha = WatchService.windows(t).first { it.salah.key == "esha" }
        assertEquals(LocalTime.of(21, 5), esha.end.toLocalTime())
    }

    @Test fun boardLinks() {
        assertEquals("kwadukuza-noor", TimesRepo.boardFromLink("https://masjidboardlive.com/boards/?kwadukuza-noor"))
        assertEquals("kwadukuza-jamia", TimesRepo.boardFromLink(" masjidboardlive.com/boards/?id=kwadukuza-jamia "))
        assertNull(TimesRepo.boardFromLink("https://example.com/"))
    }

    @Test fun shortNamesFromDirectory() {
        val m = Masjids.fromEntry(DirEntry("Masjid-un-Noor, Ladysmith, KZN", "noorlady", "Masjid", "Ladysmith"))
        assertEquals("Noor", m.short)
        assertEquals("Accaciavile", Masjids.shortName("Accaciavile Musjid"))
        assertEquals("Noor", Masjids.shortName("Musjid-un-Noor"))
        assertEquals("Abdullah Bin Salaam", Masjids.shortName("Abdullah Bin Salaam Masjid - Kelvin"))
        assertEquals("Al-Miftaah", Masjids.shortName("Al-Miftaah"))
        assertEquals("Accaciavile", Masjid.from(org.json.JSONObject().put("m", "a").put("s", "Accaciavile Mus…").put("f", "Accaciavile Musjid")).short)
        assertEquals(Masjids.NOOR, Masjids.fromEntry(DirEntry("x", "noorstanger", "Masjid", "")))
    }
}
