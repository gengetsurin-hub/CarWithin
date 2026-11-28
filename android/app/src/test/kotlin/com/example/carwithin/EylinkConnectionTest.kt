package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * 用本机假仪表验证 EYLink 会话：11113 收三条消息，8200 回 OK 后必须能收到 JPEG。
 *
 * 这条用例专门防「connectAndStart 里 close() 把 closed 置 true、sendJpeg 静默丢弃所有帧」
 * 这类回归——现象正是仪表一直停在「加载中...」。
 */
class EylinkConnectionTest {

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var off = 0
        while (off < buffer.size) {
            val n = input.read(buffer, off, buffer.size - off)
            if (n < 0) throw IllegalStateException("EOF")
            off += n
        }
    }

    private fun okPacket(): ByteArray = byteArrayOf(
        0x4F, 0x4B, // "OK"
        0x80.toByte(), 0x02, 0xE0.toByte(), 0x01, // 640×480 竖
        0x80.toByte(), 0x02, 0xE0.toByte(), 0x01, // 640×480 横
        0x87.toByte(), // fps byte
        0xA4.toByte(), 0x01, // 420 = JPEG
    )

    @Test
    fun sendsJpegAfterHandshake() {
        val messageServer = ServerSocket(0)
        val mirrorServer = ServerSocket(0)
        val frameReceived = CountDownLatch(1)
        val firstFrame = AtomicReference<ByteArray>()
        val messageText = AtomicReference<String>("")

        val messageThread = thread {
            runCatching {
                messageServer.accept().use { socket ->
                    val input = socket.getInputStream()
                    val collected = StringBuilder()
                    val buffer = ByteArray(256)
                    repeat(3) {
                        readFully(input, ByteArray(2))
                        val lengths = ByteArray(8)
                        readFully(input, lengths)
                        var jsonLen = 0
                        for (i in 0 until 4) jsonLen = (jsonLen shl 8) or (lengths[i].toInt() and 0xFF)
                        val json = ByteArray(jsonLen)
                        readFully(input, json)
                        collected.append(String(json, Charsets.UTF_8)).append('\n')
                    }
                    messageText.set(collected.toString())
                    Thread.sleep(5_000)
                }
            }
        }

        val mirrorThread = thread {
            runCatching {
                mirrorServer.accept().use { socket ->
                    val input = socket.getInputStream()
                    val head = ByteArray(16)
                    readFully(input, head)
                    assertEquals("MIRROR_START func", 4, head[3].toInt())
                    socket.getOutputStream().apply {
                        write(okPacket())
                        flush()
                    }
                    val buffer = ByteArray(128)
                    val n = input.read(buffer)
                    if (n > 0) {
                        firstFrame.set(buffer.copyOf(n))
                        frameReceived.countDown()
                    }
                }
            }
        }

        val connection = EylinkConnection(
            host = "127.0.0.1",
            messagePort = messageServer.localPort,
            mirrorPort = mirrorServer.localPort,
            bind = null,
            log = {},
            onClosed = {},
        )
        val ok = connection.connectAndStart(640, 480)
        assertEquals(640, ok.portraitWidth)
        assertEquals(480, ok.portraitHeight)
        assertEquals(420, ok.bitRate)

        connection.sendJpeg(0x01020304, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x11, 0x22, 0xFF.toByte(), 0xD9.toByte()))

        assertTrue("仪表未收到 JPEG 帧", frameReceived.await(5, TimeUnit.SECONDS))
        val frame = firstFrame.get()
        assertEquals(0xAA, frame[0].toInt() and 0xFF)
        assertEquals(0xBB, frame[1].toInt() and 0xFF)
        assertEquals(0xCC, frame[2].toInt() and 0xFF)
        assertEquals(7, frame[3].toInt())
        // 帧头 16 字节后应是 JPEG 数据
        assertEquals(0xFF, frame[16].toInt() and 0xFF)
        assertEquals(0xD8, frame[17].toInt() and 0xFF)

        // 11113 上应先发设备 JSON（含 key/mac），再发 activate / mirrorControl
        val messages = messageText.get()
        assertTrue(messages.contains("jpegDevice"))
        if (BuildConfig.EYLINK_KEY.isNotEmpty()) {
            assertTrue(messages.contains(BuildConfig.EYLINK_KEY))
        }
        assertTrue(messages.contains("activate"))
        assertTrue(messages.contains("mirrorControl"))

        connection.close()
        messageServer.close()
        mirrorServer.close()
        messageThread.join(2_000)
        mirrorThread.join(2_000)
    }
}
