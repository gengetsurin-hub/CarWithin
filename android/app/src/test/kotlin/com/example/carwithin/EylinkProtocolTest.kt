package com.example.carwithin

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用 625X 实测报文校验 EYLink 封包，避免移植时字节序写反。 */
class EylinkProtocolTest {

    private fun hex(text: String): ByteArray {
        val clean = text.replace(" ", "")
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    @Test
    fun mirrorStartMatchesCapture() {
        // 实测 AA BB CC 04 | 00000000 | 04000000(LE) | 8002 E001
        assertArrayEquals(
            hex("AABBCC04 00000000 04000000 8002E001"),
            EylinkProtocol.mirrorStart(640, 480),
        )
    }

    @Test
    fun jpegFrameUsesLittleEndianLengthAndTimestamp() {
        val jpeg = hex("FFD8FFDB0000FFD9")
        val frame = EylinkProtocol.jpeg(0x01020304, jpeg)
        val expectedPrefix = hex("AABBCC07 00000000 0C000000 04030201")
        assertArrayEquals(expectedPrefix, frame.copyOfRange(0, expectedPrefix.size))
        assertEquals(16 + jpeg.size, frame.size)
        assertArrayEquals(jpeg, frame.copyOfRange(16, frame.size))
    }

    @Test
    fun parsesInstrumentOkPacket() {
        // 实测 36 字节应答的前 13 字节：OK + 640×480 竖 + 640×480 横 + 0x87 + 420
        val params: EylinkProtocol.OkParams? = EylinkProtocol.parseOk(hex("4F4B 8002E001 8002E001 87 A401"))
        assertNotNull(params)
        params!!
        assertEquals(640, params.portraitWidth)
        assertEquals(480, params.portraitHeight)
        assertEquals(640, params.landscapeWidth)
        assertEquals(480, params.landscapeHeight)
        assertEquals(135, params.fpsByte)
        assertEquals(420, params.bitRate)
        assertTrue(params.isJpegMode)
    }

    @Test
    fun messageUsesBigEndianLengthsAndEyMagic() {
        val message = EylinkProtocol.message("{}")
        assertEquals(0x45, message[0].toInt() and 0xFF)
        assertEquals(0x59, message[1].toInt() and 0xFF)
        assertEquals(0, message[2].toInt())
        assertEquals(0, message[3].toInt())
        assertEquals(0, message[4].toInt())
        assertEquals(2, message[5].toInt())
        assertEquals(12, message.size)
    }
}
