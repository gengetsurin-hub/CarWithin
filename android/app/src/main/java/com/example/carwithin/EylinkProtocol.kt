package com.example.carwithin

import java.io.ByteArrayOutputStream

/**
 * 凯越 625X 的 EYLink 投屏协议（实测，来自 mcarplay 的 EylinkProtocol）。
 *
 * 两个通道：
 *  - 11113/TCP 消息："EY" + u32 BE JSON 长度 + u32 BE 二进制长度 + JSON + binary
 *  - 8200/TCP  投屏：AA BB CC <func> + 4B 0 + u32 LE 长度 + payload
 *
 * 625X 实际使用 JPEG 模式：仪表 OK 包里 bitRate == 420 表示 JPEG；
 * 分辨率固定 640×480（实测更高分辨率全部黑屏）。
 */
object EylinkProtocol {
    const val DEFAULT_HOST = "192.168.4.1"
    // 这些值来自车辆二维码，构建时从 secret.properties 注入，源码里不保存
    val DEFAULT_SSID: String = BuildConfig.EYLINK_SSID
    val DEFAULT_PASSWORD: String = BuildConfig.EYLINK_PWD
    val DEFAULT_KEY: String = BuildConfig.EYLINK_KEY
    val DEFAULT_MAC: String = BuildConfig.EYLINK_MAC
    const val PORT_MIRROR = 8200
    const val PORT_MESSAGE = 11113

    const val FUNC_VIDEO = 0
    const val FUNC_AUDIO = 1
    const val FUNC_MIRROR_START = 4
    const val FUNC_MIRROR_STOP = 5
    const val FUNC_WIDTH_HEIGHT = 6
    const val FUNC_JPEG = 7
    const val FUNC_ACK = 15

    /** JPEG 模式标记：仪表 OK 包里 bitRate == 420。 */
    const val JPEG_MODE_BITRATE = 420

    fun message(json: String, binary: ByteArray = ByteArray(0)): ByteArray {
        val body = json.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream(2 + 4 + 4 + body.size + binary.size)
        out.write(0x45) // E
        out.write(0x59) // Y
        out.write(be32(body.size))
        out.write(be32(binary.size))
        out.write(body)
        out.write(binary)
        return out.toByteArray()
    }

    fun control(func: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArrayOutputStream(12 + payload.size)
        out.write(0xAA)
        out.write(0xBB)
        out.write(0xCC)
        out.write(func)
        out.write(ByteArray(4))
        out.write(le32(payload.size))
        out.write(payload)
        return out.toByteArray()
    }

    fun mirrorStart(width: Int, height: Int): ByteArray {
        val w = le16(width)
        val h = le16(height)
        return control(FUNC_MIRROR_START, byteArrayOf(w[0], w[1], h[0], h[1]))
    }

    fun widthHeight(width: Int, height: Int): ByteArray {
        val w = le16(width)
        val h = le16(height)
        return control(FUNC_WIDTH_HEIGHT, byteArrayOf(w[0], w[1], h[0], h[1]))
    }

    /** JPEG 帧：AA BB CC 07 | 00000000 | u32 LE(4+jpeg) | u32 LE 时间戳(ms) | JPEG。 */
    fun jpeg(timestampMs: Int, jpeg: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(16 + jpeg.size)
        out.write(0xAA)
        out.write(0xBB)
        out.write(0xCC)
        out.write(FUNC_JPEG)
        out.write(ByteArray(4))
        out.write(le32(4 + jpeg.size))
        out.write(le32(timestampMs))
        out.write(jpeg)
        return out.toByteArray()
    }

    data class OkParams(
        val portraitWidth: Int,
        val portraitHeight: Int,
        val landscapeWidth: Int,
        val landscapeHeight: Int,
        val fpsByte: Int,
        val bitRate: Int,
    ) {
        val isJpegMode: Boolean get() = bitRate == JPEG_MODE_BITRATE
    }

    /** 解析仪表对 MIRROR_START 的应答；成功时前两字节是 "OK"。 */
    fun parseOk(data: ByteArray): OkParams? {
        if (data.size < 13) return null
        if (data[0] != 0x4F.toByte() || data[1] != 0x4B.toByte()) return null
        fun u16(i: Int): Int = (data[i].toInt() and 0xFF) or ((data[i + 1].toInt() and 0xFF) shl 8)
        return OkParams(
            portraitWidth = u16(2),
            portraitHeight = u16(4),
            landscapeWidth = u16(6),
            landscapeHeight = u16(8),
            fpsByte = data[10].toInt() and 0xFF,
            bitRate = u16(11),
        )
    }

    fun le16(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
    )

    fun le32(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte(),
    )

    fun be32(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )
}
