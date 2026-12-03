package com.bargames.venuebox

import com.bargames.venuebox.client.AnnouncementPlace
import com.bargames.venuebox.client.announcementBarMetrics
import com.bargames.venuebox.client.announcementData
import com.bargames.venuebox.client.announcementPlace
import com.bargames.venuebox.client.cssColor
import com.bargames.venuebox.client.announcementScript
import com.bargames.venuebox.client.captionFrame
import com.bargames.venuebox.client.captionScript
import com.bargames.venuebox.protocol.BoxMsg
import com.bargames.venuebox.protocol.CaptionStyle
import com.bargames.venuebox.protocol.ClientMsg
import com.bargames.venuebox.protocol.DeviceInfo
import com.bargames.venuebox.protocol.Screen
import com.bargames.venuebox.protocol.hexColor
import com.bargames.venuebox.protocol.isoMillis
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Box 0.40.0 live captions and box 0.47.0 announcements aimed at chosen screens. */
class OverlaysTest {
    private fun caption(raw: String) = BoxMsg.parse(raw) as BoxMsg.Caption
    private fun announcement(raw: String) = BoxMsg.parse(raw) as BoxMsg.Announcement

    @Test
    fun helloSaysSoOnlyWhenAsked() {
        val dev = DeviceInfo("TV", "androidtv", null, null)
        val screens = listOf(Screen("main", "TV", 1920, 1080))
        val on = JSONObject(ClientMsg.hello("tok", dev, screens, captions = true, announcements = true))
        assertTrue(on.getBoolean("captions"))
        assertTrue(on.getBoolean("announcements"))
        val off = JSONObject(ClientMsg.hello("tok", dev, screens))
        assertFalse(off.has("captions"))
        assertFalse(off.has("announcements"))
    }

    @Test
    fun helloSaysOverVideoOnlyWithAnnouncements() {
        val dev = DeviceInfo("TV", "androidtv", null, null)
        val screens = listOf(Screen("main", "TV", 1920, 1080))
        val both = JSONObject(ClientMsg.hello("tok", dev, screens, announcements = true, announcementsOverVideo = true))
        assertTrue(both.getBoolean("announcementsOverVideo"))
        assertFalse(JSONObject(ClientMsg.hello("tok", dev, screens, announcementsOverVideo = true)).has("announcementsOverVideo"))
        assertFalse(JSONObject(ClientMsg.hello("tok", dev, screens, announcements = true)).has("announcementsOverVideo"))
    }

    @Test
    fun theBarGoesAboveTheVideoOnlyWhileOneIsOpen() {
        val now = 1_800_000_000_000L
        val up = BoxMsg.parse("""{"type":"announcement","screen":"main","text":"x","remaining":60}""", now) as BoxMsg.Announcement
        val cleared = BoxMsg.parse("""{"type":"announcement","screen":"main","clear":true}""", now) as BoxMsg.Announcement
        assertEquals(AnnouncementPlace.PAGE, announcementPlace(up, now, videoOpen = false))
        assertEquals(AnnouncementPlace.OVER_VIDEO, announcementPlace(up, now, videoOpen = true))
        // Its end time passes during the video: gone from both.
        assertEquals(AnnouncementPlace.NONE, announcementPlace(up, now + 60_000, videoOpen = true))
        assertEquals(AnnouncementPlace.NONE, announcementPlace(cleared, now, videoOpen = true))
        assertEquals(AnnouncementPlace.NONE, announcementPlace(null, now, videoOpen = true))
        assertEquals(AnnouncementPlace.NONE, announcementPlace(null, now, videoOpen = false))
    }

    @Test
    fun cssColoursBecomeAndroidColours() {
        assertEquals(0xFF101528.toInt(), cssColor("#101528"))
        assertEquals(0xFFF2B33D.toInt(), cssColor("#F2B33D"))
        assertEquals(0xFF112233.toInt(), cssColor("#123"))
        assertEquals(0x80112233.toInt(), cssColor("#11223380")) // CSS alpha is last
        assertEquals(0x44112233.toInt(), cssColor("#1234"))
        assertNull(cssColor("#12345"))
        assertNull(cssColor("red"))
        assertNull(cssColor(null))
    }

    @Test
    fun theNativeBarIsSizedLikeThePageBar() {
        val hd = announcementBarMetrics(1920)
        assertEquals(49.92f, hd.textPx, 0.01f) // 2.6vw of 1920
        assertEquals(22, hd.padV) // .45em
        assertEquals(77, hd.padH) // 4vw
        assertEquals(99.84f, announcementBarMetrics(3840).textPx, 0.01f) // the same share of a 4K panel
    }

    @Test
    fun captionParsesAndNeverPrintsItsText() {
        val c = caption("""{"type":"caption","screen":"main","lines":["SECRET ONE","SECRET TWO",5],"partial":"SECRET THREE","style":{"caps":true,"size":"small"}}""")
        assertEquals("main", c.screen)
        assertEquals(listOf("SECRET ONE", "SECRET TWO"), c.lines)
        assertEquals("SECRET THREE", c.partial)
        assertEquals(CaptionStyle(caps = true, size = "small"), c.style)
        assertFalse(c.empty)
        assertFalse(c.toString().contains("SECRET"))
        // No style, an unknown size: the usual size.
        assertNull(caption("""{"type":"caption","screen":"main","lines":["a"]}""").style)
        assertNull(caption("""{"type":"caption","screen":"main","lines":["a"],"style":{"size":"huge"}}""").style!!.size)
    }

    @Test
    fun anEmptyOrClearCaptionTakesTheBarDown() {
        assertTrue(caption("""{"type":"caption","screen":"main","lines":[]}""").empty)
        assertTrue(caption("""{"type":"caption","screen":"main","lines":["x"],"clear":true}""").empty)
        assertTrue(caption("""{"type":"caption","screen":"main"}""").empty)
        assertFalse(caption("""{"type":"caption","screen":"main","lines":[],"partial":"so"}""").empty)
        val down = captionFrame(caption("""{"type":"caption","screen":"main","lines":[]}"""), 5)
        assertTrue(down.getBoolean("clear"))
        assertEquals(0, down.getJSONArray("lines").length())
        assertTrue(captionFrame(null, 5).getBoolean("clear"))
    }

    @Test
    fun theCaptionFrameIsWhatPagesGet() {
        val f = captionFrame(caption("""{"type":"caption","screen":"main","lines":["B 12","O 71"],"partial":"N 4","style":{"caps":true,"size":"large"}}"""), 1234)
        assertEquals(listOf("B 12", "O 71"), (0 until 2).map { f.getJSONArray("lines").getString(it) })
        assertEquals("N 4", f.getString("partial"))
        assertFalse(f.has("clear"))
        assertEquals(1234L, f.getLong("at"))
        assertTrue(f.getJSONObject("style").getBoolean("caps"))
        assertEquals("large", f.getJSONObject("style").getString("size"))
    }

    @Test
    fun theCaptionScriptDispatchesTheEventAndRespectsPagesThatPlaceCaptions() {
        val js = captionScript(caption("""{"type":"caption","screen":"main","lines":["</script><b>hi"]}"""), 1)
        assertTrue(js.contains("new CustomEvent(\"bargames:caption\""))
        assertTrue(js.contains("getAttribute(\"data-bargames-captions\")===\"place\""))
        assertTrue(js.contains("bottom:var(--bargames-announcement-bottom,0px)"))
        assertTrue(js.contains("setTimeout(gone,8000)"))
        assertFalse("the text can't close a script tag", js.contains("</script>"))
        assertTrue(js.contains("\\u003c"))
    }

    @Test
    fun announcementParsesAndNeverPrintsItsText() {
        val a = announcement("""{"type":"announcement","screen":"main","text":"SECRET bingo","position":"bottom","until":"2026-12-03T21:00:00.000Z","colors":{"background":"#f2b33d","text":"#111"}}""")
        assertEquals("SECRET bingo", a.text)
        assertTrue(a.bottom)
        assertEquals(isoMillis("2026-12-03T21:00:00Z"), a.until)
        assertEquals("#f2b33d", a.background)
        assertEquals("#111", a.textColor)
        assertFalse(a.toString().contains("SECRET"))
        val top = announcement("""{"type":"announcement","screen":"main","text":"x","position":"top"}""")
        assertFalse(top.bottom)
        assertNull(top.until)
    }

    @Test
    fun onlyHashHexColoursAreTaken() {
        assertEquals("#abc", hexColor("#abc"))
        assertEquals("#A1B2C3D4", hexColor("#A1B2C3D4"))
        assertNull(hexColor("red"))
        assertNull(hexColor("#12"))
        assertNull(hexColor("#123456789"))
        assertNull(hexColor("#fff;background:url(x)"))
        assertNull(hexColor("rgb(1,2,3)"))
        val a = announcement("""{"type":"announcement","screen":"main","text":"x","colors":{"background":"red","text":"#zzz"}}""")
        val d = announcementData(a, 0)!!
        assertEquals("#101528", d.getString("bg"))
        assertEquals("#f4f6ff", d.getString("fg"))
    }

    @Test
    fun untilIsAnIsoTime() {
        assertEquals(1796331600000L, isoMillis("2026-12-03T21:00:00.000Z"))
        assertEquals(1796331600000L, isoMillis("2026-12-03T22:00:00+01:00"))
        assertNull(isoMillis("tonight"))
        assertNull(isoMillis(""))
        assertNull(isoMillis(null))
        // A bad until means no end, as in the box's script (Date.parse gives NaN there).
        assertNull(announcement("""{"type":"announcement","screen":"main","text":"x","until":"soon"}""").until)
    }

    @Test
    fun remainingWinsOverAWrongUntil() {
        val now = 1_800_000_000_000L
        // The device clock is off: until says it ended last year, the box says 600 s are left.
        val a = BoxMsg.parse("""{"type":"announcement","screen":"main","text":"x","until":"2025-01-01T00:00:00Z","remaining":600}""", now) as BoxMsg.Announcement
        assertEquals(now + 600_000, a.until)
        assertTrue(a.live(now + 599_999))
        assertFalse(a.live(now + 600_000))
        // The page script ends it at the same time.
        assertEquals(now + 600_000, announcementData(a, now)!!.getLong("until"))
        // Fractions of a second count.
        assertEquals(now + 1500, (BoxMsg.parse("""{"type":"announcement","screen":"main","text":"x","remaining":1.5}""", now) as BoxMsg.Announcement).until)
    }

    @Test
    fun remainingZeroTakesItDownAndBadRemainingFallsBackToUntil() {
        val now = 1_800_000_000_000L
        val zero = BoxMsg.parse("""{"type":"announcement","screen":"main","text":"x","remaining":0}""", now) as BoxMsg.Announcement
        assertFalse(zero.live(now))
        assertNull(announcementData(zero, now))
        for (bad in listOf("-5", "\"600\"", "null")) {
            val a = BoxMsg.parse("""{"type":"announcement","screen":"main","text":"x","until":"2026-12-03T21:00:00Z","remaining":$bad}""", now) as BoxMsg.Announcement
            assertEquals("remaining $bad", isoMillis("2026-12-03T21:00:00Z"), a.until)
        }
        // Neither: up until cleared.
        assertNull((BoxMsg.parse("""{"type":"announcement","screen":"main","text":"x"}""", now) as BoxMsg.Announcement).until)
    }

    @Test
    fun clearedOrPastAnnouncementsComeDown() {
        val until = isoMillis("2026-12-03T21:00:00Z")!!
        val a = announcement("""{"type":"announcement","screen":"main","text":"x","until":"2026-12-03T21:00:00Z"}""")
        assertTrue(a.live(until - 1))
        assertFalse(a.live(until))
        assertNull(announcementData(a, until))
        assertFalse(announcement("""{"type":"announcement","screen":"main","clear":true}""").live(0))
        assertFalse(announcement("""{"type":"announcement","screen":"main","text":""}""").live(0))
        val js = announcementScript(a, until)
        assertTrue("past until: the script takes it down", js.trimEnd().endsWith("(null)"))
        assertTrue(announcementScript(null, 0).trimEnd().endsWith("(null)"))
    }

    @Test
    fun drawingTheSameAnnouncementTwiceIsTheSameScript() {
        val raw = """{"type":"announcement","screen":"main","text":"Bingo at 9","position":"bottom"}"""
        val one = announcementScript(announcement(raw), 1000)
        val two = announcementScript(announcement(raw), 2000)
        assertEquals("a reconnect's repeat changes nothing", one, two)
        assertTrue(one.contains("\"text\":\"Bingo at 9\""))
        assertTrue(one.contains("\"bottom\":true"))
        assertTrue(one.contains("bargames-tv-announcement"))
        assertTrue(one.contains("if(el.textContent!==a.text)"))
        assertTrue(one.contains("--bargames-announcement-bottom"))
    }
}
