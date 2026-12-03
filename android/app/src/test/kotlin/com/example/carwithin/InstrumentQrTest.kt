package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstrumentQrTest {

    @Test
    fun parsesUrlStyleQr() {
        val text = "https://example.com/open?ssid=KY_ADV_000000000000&pwd=12345678&IP=192.168.4.1&port1=8200&port2=&key=abc123&mac=001122334455"
        val qr = parseInstrumentQr(text)!!
        assertEquals("KY_ADV_000000000000", qr.ssid)
        assertEquals("12345678", qr.password)
        assertEquals("192.168.4.1", qr.ip)
        assertEquals(8200, qr.port1)
        assertEquals(11113, qr.port2)
        assertEquals("abc123", qr.key)
        assertEquals("001122334455", qr.mac)
    }

    @Test
    fun parsesPlainQuery() {
        val qr = parseInstrumentQr("ssid=TEST&pwd=pw&ip=10.0.0.2&key=k&mac=m")!!
        assertEquals("TEST", qr.ssid)
        assertEquals("pw", qr.password)
        assertEquals("10.0.0.2", qr.ip)
    }

    @Test
    fun rejectsQrWithoutSsid() {
        assertNull(parseInstrumentQr("ip=192.168.4.1&pwd=12345678"))
    }

    @Test
    fun isCaseInsensitiveAndUrlsDecoded() {
        val qr = parseInstrumentQr("SSID=My%20Car&PWD=12345678&IP=192.168.4.1")!!
        assertEquals("My Car", qr.ssid)
    }
}
