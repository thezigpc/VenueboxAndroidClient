package com.bargames.venuebox

import com.bargames.venuebox.client.checkPin
import com.bargames.venuebox.client.hashPin
import com.bargames.venuebox.client.kioskAllows
import com.bargames.venuebox.client.origin
import com.bargames.venuebox.client.validPin
import com.bargames.venuebox.protocol.BoxMsg
import com.bargames.venuebox.protocol.ClientMsg
import com.bargames.venuebox.protocol.DeviceInfo
import com.bargames.venuebox.protocol.Screen
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Box 0.36.0 kiosks: touch, the screen cookie, staying on the page's origin, the lock's PIN. */
class KioskTest {
    private val cookieJson = """{"url":"https://checkin.example.com","name":"bg_screen","value":"SECRETVALUE","path":"/","httpOnly":true,"secure":true,"sameSite":"Lax","expires":1795000000}"""

    @Test
    fun theScreenReportsTouchOnlyWhenItHasIt() {
        val hello = JSONObject(ClientMsg.hello("tok", DeviceInfo("Tab", "android", null, null), listOf(Screen("main", "Tab", 2560, 1600, 60, touch = true))))
        assertTrue(hello.getJSONArray("screens").getJSONObject(0).getBoolean("touch"))
        val tv = JSONObject(ClientMsg.screens(listOf(Screen("main", "TV", 1920, 1080))))
        assertFalse(tv.getJSONArray("screens").getJSONObject(0).has("touch"))
    }

    @Test
    fun showCarriesTouchAndTheCookie() {
        val m = BoxMsg.parse("""{"type":"show","screen":"main","url":"https://checkin.example.com/counter","kind":"native-url","touch":true,"cookie":$cookieJson}""") as BoxMsg.Show
        assertTrue(m.touch)
        val c = m.cookie!!
        assertEquals("https://checkin.example.com", c.url)
        assertEquals("bg_screen", c.name)
        assertEquals("SECRETVALUE", c.value)
        assertFalse("the value never prints", m.toString().contains("SECRETVALUE"))
        val plain = BoxMsg.parse("""{"type":"show","screen":"main","url":"http://box/idle","kind":"native-url"}""") as BoxMsg.Show
        assertFalse(plain.touch)
        assertNull(plain.cookie)
    }

    @Test
    fun aRenewedCookieParses() {
        val m = BoxMsg.parse("""{"type":"cookie","screen":"main","cookie":$cookieJson}""") as BoxMsg.Cookie
        assertEquals("main", m.screen)
        assertEquals("SECRETVALUE", m.cookie.value)
        assertFalse(m.toString().contains("SECRETVALUE"))
        assertTrue("a broken cookie is ignored", BoxMsg.parse("""{"type":"cookie","screen":"main","cookie":{"url":"ftp://x","name":"a","value":"b"}}""") is BoxMsg.Unknown)
    }

    @Test
    fun theCookieHeaderHasEveryAttribute() {
        val c = (BoxMsg.parse("""{"type":"cookie","screen":"main","cookie":$cookieJson}""") as BoxMsg.Cookie).cookie
        assertEquals(
            "bg_screen=SECRETVALUE; Path=/; Expires=Wed, 18 Nov 2026 11:06:40 GMT; HttpOnly; Secure; SameSite=Lax",
            c.header(),
        )
        val insecure = (BoxMsg.parse("""{"type":"cookie","screen":"main","cookie":{"url":"http://box.local","name":"bg","value":"v","path":"/","httpOnly":true,"secure":false,"sameSite":"Lax","expires":0}}""") as BoxMsg.Cookie).cookie
        assertEquals("bg=v; Path=/; HttpOnly; SameSite=Lax", insecure.header())
        assertTrue(
            "a value that would add attributes is refused",
            BoxMsg.parse("""{"type":"cookie","screen":"main","cookie":{"url":"http://box.local","name":"bg","value":"v; Domain=evil","path":"/"}}""") is BoxMsg.Unknown,
        )
    }

    @Test
    fun originsFillInDefaultPorts() {
        assertEquals("https://checkin.example.com:443", origin("https://CheckIn.example.com/counter?x=1"))
        assertEquals("http://192.168.1.20:7210", origin("http://192.168.1.20:7210/client"))
        assertEquals("http://box.local:80", origin("http://box.local"))
        assertNull(origin("data:text/html,hi"))
        assertNull(origin("intent://x"))
    }

    @Test
    fun aKioskStaysOnTheShownPagesOrigin() {
        val shown = "https://checkin.example.com/counter"
        assertTrue(kioskAllows("https://checkin.example.com/guest/42", shown, null))
        assertTrue(kioskAllows("https://checkin.example.com:443/x", shown, null))
        assertFalse("another site", kioskAllows("https://evil.example/", shown, null))
        assertFalse("another port", kioskAllows("https://checkin.example.com:8443/", shown, null))
        assertFalse("http instead of https", kioskAllows("http://checkin.example.com/", shown, null))
        assertFalse("a sibling subdomain", kioskAllows("https://menu.example.com/", shown, null))
        assertFalse("not a web page", kioskAllows("data:text/html,x", shown, null))
        // The box's data: idle page has no origin: only the box itself.
        assertTrue(kioskAllows("http://192.168.1.20:7210/x", "data:text/html,idle", "http://192.168.1.20:7210"))
        assertFalse(kioskAllows("https://evil.example/", "data:text/html,idle", "http://192.168.1.20:7210"))
    }

    @Test
    fun thePinIsCheckedNotStored() {
        assertTrue(validPin("1234"))
        assertTrue(validPin("12345678"))
        assertFalse(validPin("123"))
        assertFalse(validPin("123456789"))
        assertFalse(validPin("12a4"))
        val stored = hashPin("4321")
        assertFalse(stored.contains("4321"))
        assertTrue(checkPin("4321", stored))
        assertFalse(checkPin("1234", stored))
        assertFalse(checkPin("4321", null))
        assertTrue("salted", hashPin("4321") != stored)
    }
}
