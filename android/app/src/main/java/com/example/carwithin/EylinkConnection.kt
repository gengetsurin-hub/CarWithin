package com.example.carwithin

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

/**
 * 625X 投屏连接：先 11113 消息握手，再 8200 投屏通道，之后持续发 JPEG 帧。
 *
 * [bind] 用于把 socket 绑到仪表 Wi-Fi 的 Network（Android 上由调用方传
 * `{ socket -> network.bindSocket(socket) }` 进来）；未加入热点时为 null。
 */
class EylinkConnection(
    private val host: String = EylinkProtocol.DEFAULT_HOST,
    private val messagePort: Int = EylinkProtocol.PORT_MESSAGE,
    private val mirrorPort: Int = EylinkProtocol.PORT_MIRROR,
    private val ssid: String = EylinkProtocol.DEFAULT_SSID,
    private val password: String = EylinkProtocol.DEFAULT_PASSWORD,
    private val key: String = EylinkProtocol.DEFAULT_KEY,
    private val mac: String = EylinkProtocol.DEFAULT_MAC,
    private val bind: ((Socket) -> Unit)? = null,
    private val log: (String) -> Unit = {},
    private val onClosed: (String) -> Unit = {},
) : Closeable {

    private var messageSocket: Socket? = null
    private var mirrorSocket: Socket? = null
    private var mirrorOut: OutputStream? = null
    private val sentFrames = AtomicLong()
    @Volatile private var closed = false
    private val ackCounter = java.util.concurrent.atomic.AtomicLong()

    fun connectAndStart(width: Int = 640, height: Int = 480): EylinkProtocol.OkParams {
        // close() 会把 closed 置 true；重连必须复位，否则 sendJpeg 会直接丢弃所有帧
        close()
        closed = false

        val msg = Socket()
        bind?.invoke(msg)
        msg.connect(InetSocketAddress(host, messagePort), 3000)
        msg.soTimeout = 3000
        messageSocket = msg
        write(msg, EylinkProtocol.message(qrJson()))
        write(msg, EylinkProtocol.message("""{"fun":"activate","type":"1"}"""))
        write(msg, EylinkProtocol.message("""{"fun":"mirrorControl","type":"1"}"""))
        log("EYLink 消息通道已连接 $host:$messagePort")

        val mir = Socket()
        bind?.invoke(mir)
        mir.connect(InetSocketAddress(host, mirrorPort), 3000)
        mir.soTimeout = 4000
        mirrorSocket = mir
        mirrorOut = mir.getOutputStream()
        write(mir, EylinkProtocol.mirrorStart(width, height))

        val resp = readAvailable(mir.getInputStream(), 4000)
        val ok = EylinkProtocol.parseOk(resp)
        if (ok == null) {
            log("EYLink MIRROR_START 未收到 OK（${resp.size}B）")
            throw IllegalStateException("EYLink MIRROR_START failed")
        }
        log(
            "EYLink OK 竖=${ok.portraitWidth}x${ok.portraitHeight} " +
                "横=${ok.landscapeWidth}x${ok.landscapeHeight} " +
                "fpsByte=${ok.fpsByte} bitRate=${ok.bitRate} jpeg=${ok.isJpegMode}",
        )
        startReaders()
        return ok
    }

    /** 仪表可能在 11113 上发 JSON（手把按键/心跳），在 8200 上发 ACK；起线程持续读取并记日志。 */
    private fun startReaders() {
        Thread({ readMessageLoop() }, "eylink-msg-read").apply { isDaemon = true; start() }
        Thread({ readMirrorLoop() }, "eylink-mirror-read").apply { isDaemon = true; start() }
    }

    private fun readMessageLoop() {
        val socket = messageSocket ?: return
        try {
            val input = socket.getInputStream()
            val head = ByteArray(2)
            while (!socket.isClosed) {
                readFully(input, head)
                if (head[0] != 0x45.toByte() || head[1] != 0x59.toByte()) {
                    log("EYLink msg raw: " + hex(head))
                    break
                }
                val lens = ByteArray(8)
                readFully(input, lens)
                val jsonLen = beInt(lens, 0)
                val binLen = beInt(lens, 4)
                if (jsonLen !in 0..1_000_000 || binLen !in 0..1_000_000) {
                    log("EYLink msg bad len json=$jsonLen bin=$binLen")
                    break
                }
                val json = ByteArray(jsonLen)
                readFully(input, json)
                if (binLen > 0) readFully(input, ByteArray(binLen))
                log("EYLink msg: " + String(json, Charsets.UTF_8))
            }
        } catch (t: Throwable) {
            if (!closed && !socket.isClosed) log("EYLink msg read end: $t")
        }
    }

    private fun readMirrorLoop() {
        val socket = mirrorSocket ?: return
        try {
            val input = socket.getInputStream()
            val head = ByteArray(4)
            while (!socket.isClosed) {
                readFully(input, head)
                if (head[0] != 0xAA.toByte() || head[1] != 0xBB.toByte()) {
                    log("EYLink mirror raw: " + hex(head))
                    break
                }
                val func = head[3].toInt() and 0xFF
                readFully(input, ByteArray(4))
                val lenBytes = ByteArray(4)
                readFully(input, lenBytes)
                val len = leInt(lenBytes)
                if (len !in 0..1_000_000) {
                    log("EYLink frame bad len func=$func len=$len")
                    break
                }
                val payload = ByteArray(len)
                readFully(input, payload)
                if (func == EylinkProtocol.FUNC_ACK) {
                    // 仪表每帧都回 {"ack":"1"}，逐条记录会刷屏；只报次数
                    val count = ackCounter.incrementAndGet()
                    if (count == 1L || count % 30L == 0L) log("EYLink ACK 累计 $count 帧")
                } else {
                    log("EYLink frame func=$func len=$len")
                }
            }
        } catch (t: Throwable) {
            if (!closed && !socket.isClosed) log("EYLink mirror read end: $t")
        }
        if (!closed) onClosed("EYLink 仪表通道已断开")
    }

    private fun write(socket: Socket, data: ByteArray) {
        socket.getOutputStream().apply { write(data); flush() }
    }

    private fun readAvailable(input: InputStream, timeoutMs: Int): ByteArray {
        val deadline = System.currentTimeMillis() + timeoutMs
        val buffer = ByteArray(4096)
        val out = java.io.ByteArrayOutputStream()
        while (System.currentTimeMillis() < deadline) {
            if (input.available() > 0) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() >= 13) break
            } else {
                Thread.sleep(20)
            }
        }
        return out.toByteArray()
    }

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var off = 0
        while (off < buffer.size) {
            val n = input.read(buffer, off, buffer.size - off)
            if (n < 0) throw IllegalStateException("EOF")
            off += n
        }
    }

    private fun beInt(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private fun leInt(b: ByteArray): Int =
        (b[0].toInt() and 0xFF) or
            ((b[1].toInt() and 0xFF) shl 8) or
            ((b[2].toInt() and 0xFF) shl 16) or
            ((b[3].toInt() and 0xFF) shl 24)

    private fun hex(b: ByteArray): String = b.joinToString(" ") { "%02X".format(it) }

    @Synchronized
    fun sendJpeg(timestampMs: Int, jpeg: ByteArray) {
        if (closed) return
        val out = mirrorOut ?: return
        out.write(EylinkProtocol.jpeg(timestampMs, jpeg))
        out.flush()
        sentFrames.incrementAndGet()
    }

    fun sentFrames(): Long = sentFrames.get()

    /** 仪表已确认的帧数，用于单帧在途限流。 */
    fun acks(): Long = ackCounter.get()

    fun isConnected(): Boolean = mirrorOut != null && !closed

    private fun qrJson(): String = buildString {
        append("{\"jpegDevice\":\"").append(esc(ssid)).append("\",")
        append("\"ip\":\"").append(esc(host)).append("\",")
        append("\"key\":\"").append(esc(key)).append("\",")
        append("\"mac\":\"").append(esc(mac)).append("\"," )
        append("\"ssid\":\"").append(esc(ssid)).append("\",")
        append("\"pwd\":\"").append(esc(password)).append("\",")
        append("\"port1\":\"").append(mirrorPort).append("\",")
        append("\"port2\":\"").append(messagePort).append("\",")
        append("\"device\":\"CarWithin\"}")
    }

    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { mirrorSocket?.close() }
        runCatching { messageSocket?.close() }
        mirrorSocket = null
        messageSocket = null
        mirrorOut = null
    }
}
