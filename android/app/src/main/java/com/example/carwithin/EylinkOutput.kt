package com.example.carwithin

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Network
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.util.Locale

/**
 * 把 CarLife 预览画面转成 625X 要的 640×480 JPEG，走 EYLink 推给仪表。
 *
 * 帧源复用 [VideoPreview]（CarLife H.264 解码后的最新位图），因此不需要
 * MediaCodec 再编码一次；JPEG 质量与帧率按 625X 实测值（q35 / 30fps 上限）。
 */
internal class EylinkOutput(
    private val host: String,
    private val network: Network?,
    private val ssid: String = EylinkProtocol.DEFAULT_SSID,
    private val password: String = EylinkProtocol.DEFAULT_PASSWORD,
    private val key: String = EylinkProtocol.DEFAULT_KEY,
    private val mac: String = EylinkProtocol.DEFAULT_MAC,
    private val preview: VideoPreview?,
    private val profile: StreamProfile = StreamProfile.kove625x(),
    private val quality: Int = profile.jpegQuality(),
    private val sharpen: Float = 0f,
    private val fillScale: StreamProfile.Scale = StreamProfile.Scale.FIT,
    private val targetFps: Int = 30,
    private val onStatus: (String) -> Unit,
    private val onLog: (String) -> Unit,
    private val onFinished: () -> Unit,
) {
    @Volatile private var stopped = false
    private var connection: EylinkConnection? = null

    fun stop() {
        stopped = true
        connection?.close()
    }

    fun run() {
        val bind: ((Socket) -> Unit)? = network?.let { n -> { socket: Socket -> n.bindSocket(socket) } }
        val conn = EylinkConnection(
            host = host,
            ssid = ssid,
            password = password,
            key = key,
            mac = mac,
            bind = bind,
            log = { message -> onLog(message) },
            onClosed = { reason -> if (!stopped) onFinished() },
        )
        connection = conn
        try {
            val ok = conn.connectAndStart(profile.width(), profile.height())
            if (!ok.isJpegMode) {
                onLog("EYLink 仪表未进入 JPEG 模式（bitRate=${ok.bitRate}），仍按 JPEG 尝试")
            }
        } catch (error: Exception) {
            onLog("EYLink 连接失败：" + error.message)
            if (!stopped) onFinished()
            return
        }
        onStatus("EYLink 已连接 $host · 640×480 JPEG q$quality" + if (sharpen > 0f) " · 锐化 $sharpen" else "")

        val bitmap = Bitmap.createBitmap(profile.width(), profile.height(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val drawProfile = StreamProfile(
            profile.width(), profile.height(), profile.fps(), profile.bitrate(), 0, fillScale,
            StreamProfile.Codec.JPEG, quality, StreamProfile.Transport.EYLINK_TCP,
        )
        val source = preview?.source(drawProfile)
        val scratchSrc = IntArray(profile.width() * profile.height())
        val scratchOut = IntArray(profile.width() * profile.height())
        var sharpenMsTotal = 0L
        var sharpenFrames = 0L
        val intervalMs = 1000L / targetFps.coerceAtLeast(1)
        var frame = 0
        var sent = 0L
        var lastSend = 0L
        var lastJpegSize = 0
        var lastReport = SystemClock.elapsedRealtime()
        var reported = 0L
        var reports = 0
        var qualityNow = quality
        var lastAckCount = 0L
        var lastSentCount = 0L
        val connectedAt = lastReport
        var warnedNoFrame = false

        try {
            while (!stopped) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastSend < intervalMs) {
                    Thread.sleep(2)
                    continue
                }
                canvas.drawColor(Color.BLACK)
                if (source != null) {
                    if (!source.hasFreshFrame()) {
                        if (!warnedNoFrame && now - connectedAt > 10_000) {
                            warnedNoFrame = true
                            onLog("EYLink 已连接但 10 秒没有新画面：确认 CarWith 已进入 CarLife，且手机预览有画面")
                        }
                        Thread.sleep(5)
                        continue
                    }
                    if (!source.draw(canvas, paint, frame)) {
                        Thread.sleep(5)
                        continue
                    }
                    source.submitted()
                } else {
                    canvas.save()
                    canvas.scale(profile.width() / 848f, 1f)
                    TestPattern.draw(canvas, paint, frame, targetFps)
                    canvas.restore()
                }

                if (sharpen > 0f && source != null) {
                    sharpenMsTotal += TextSharpener.sharpen(bitmap, sharpen, scratchSrc, scratchOut)
                    sharpenFrames++
                }

                val jpeg = ByteArrayOutputStream(64 * 1024)
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, qualityNow, jpeg)) {
                    onLog("JPEG 压缩失败")
                    break
                }
                conn.sendJpeg((now and 0x7FFFFFFF).toInt(), jpeg.toByteArray())
                sent++
                lastJpegSize = jpeg.size()
                if (sent == 1L) onLog("EYLink 首帧已发送（${jpeg.size()}B）")
                frame++
                lastSend = now

                if (now - lastReport >= 1000) {
                    val fps = (sent - reported) * 1000.0 / (now - lastReport)
                    var status = String.format(
                        Locale.ROOT,
                        "EYLink %d×%d q%d · 发送 %.1f FPS · 累计 %d 帧 · %dKB/帧",
                        profile.width(), profile.height(), qualityNow, fps, sent, lastJpegSize / 1024,
                    )
                    val ackNow = conn.acks()
                    val ackDelta = ackNow - lastAckCount
                    val sentDelta = sent - lastSentCount
                    val behind = sentDelta - ackDelta
                    if (behind > 0) status += " · 仪表未确认 $behind"
                    if (behind > 3 && qualityNow > 50) {
                        qualityNow = (qualityNow - 10).coerceAtLeast(50)
                        onLog("仪表确认落后 $behind 帧，自动降画质到 q$qualityNow")
                    }
                    lastAckCount = ackNow
                    lastSentCount = sent
                    if (sharpen > 0f && sharpenFrames > 0) {
                        status += String.format(
                            Locale.ROOT, " · 锐化 %.1fms", sharpenMsTotal.toDouble() / sharpenFrames,
                        )
                        sharpenMsTotal = 0L
                        sharpenFrames = 0L
                    }
                    onStatus(status)
                    reports++
                    if (reports % 5 == 0) onLog(status)
                    lastReport = now
                    reported = sent
                }
            }
        } catch (error: Exception) {
            if (!stopped) onLog("EYLink 发送中断：" + error.message)
        } finally {
            bitmap.recycle()
            conn.close()
            if (!stopped) onFinished()
        }
    }
}
