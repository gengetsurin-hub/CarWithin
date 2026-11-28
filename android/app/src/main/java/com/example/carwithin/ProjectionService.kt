package com.example.carwithin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import com.example.carwithin.vendor.carlife.CarLifeLink
import com.example.carwithin.vendor.media.H264Decoder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

internal data class ProjectionState(
    val source: String = "CarLife 未连接",
    val connection: String = "仪表未连接",
    val output: String = "投屏未开始",
    val peers: List<WifiP2pDevice> = emptyList(),
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val carLifeRunning: Boolean = false,
    val width: Int = InstrumentOutput.WIDTH,
    val height: Int = InstrumentOutput.HEIGHT,
    val outputRunning: Boolean = false,
    val testPattern: Boolean = false,
    val fps: Int = 20,
    val model: InstrumentModel = InstrumentModel.NINEBOT_FIVE,
    val sourceApp: SourceApp = SourceApp.OPPO_CARPLUS,
    val koveHost: String = EylinkProtocol.DEFAULT_HOST,
    val koveSsid: String = EylinkProtocol.DEFAULT_SSID,
    val sharpen: Float = 0.55f,
    val kove43: Boolean = false,
    val requestSize: String = "848x480",
    val jpegQuality: Int = 70,
    val fill: FillMode = FillMode.FIT,
    val logs: List<String> = emptyList(),
)

class ProjectionService : Service() {
    internal inner class LocalBinder : Binder() {
        val service get() = this@ProjectionService
    }

    private val main = Handler(Looper.getMainLooper())
    private val receiver = Executors.newSingleThreadExecutor()
    private val sender = Executors.newSingleThreadExecutor()
    private val mutableState = MutableStateFlow(ProjectionState())
    internal val state = mutableState.asStateFlow()
    private val preview = VideoPreview()
    private var previewSurface: Surface? = null
    private lateinit var p2p: P2pController
    private var route: P2pController.Route? = null
    private var source: CarLifeSession? = null
    private var output: InstrumentOutput? = null
    private var eylinkOutput: EylinkOutput? = null
    private var eylinkNetwork: android.net.Network? = null
    private var hotspot: HotspotJoiner? = null
    private var foreground = false
    private var autoOutput = false
    private var joiningKove = false
    /** 向 CarLife 请求的画布尺寸；625X 开「4:3 渲染」时用 640×480，省掉一次缩放和黑边。 */
    private var requestWidth = InstrumentOutput.WIDTH
    private var requestHeight = InstrumentOutput.HEIGHT
    private val settings by lazy { getSharedPreferences("projection", MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()

        val savedModel = InstrumentModel.entries.find { it.name == settings.getString("model", null) }
        mutableState.update {
            it.copy(fps = settings.getInt("fps", 20).takeIf { fps -> fps in listOf(20, 25, 30) } ?: 20,
                model = savedModel ?: it.model,
                sourceApp = SourceApp.fromId(settings.getString("source_app", null)),
                koveHost = settings.getString("kove_host", EylinkProtocol.DEFAULT_HOST) ?: EylinkProtocol.DEFAULT_HOST,
                koveSsid = settings.getString("kove_ssid", EylinkProtocol.DEFAULT_SSID) ?: EylinkProtocol.DEFAULT_SSID,
                sharpen = settings.getFloat("kove_sharpen", 0.55f),
                kove43 = settings.getBoolean("kove_43", false),
                requestSize = settings.getString("request_size", "848x480") ?: "848x480",
                jpegQuality = settings.getInt("jpeg_quality", 70).coerceIn(50, 95),
                fill = FillMode.entries.find { it.name == settings.getString("kove_fill", null) } ?: FillMode.FIT)
        }
        p2p = P2pController(this, object : P2pController.Listener {
            override fun log(message: String) = record(message)
            override fun peers(peers: List<WifiP2pDevice>) = mutableState.update { it.copy(peers = peers) }
            override fun route(next: P2pController.Route?) {
                if (next != route) stopOutput()
                route = next
                mutableState.update { it.copy(
                    connected = next != null,
                    connecting = false,
                    connection = next?.let { "已连接 " + it.target().name() } ?: it.connection,
                    output = if (next == null && autoOutput) "等待连接仪表" else it.output,
                ) }
                if (next != null) {
                    val key = state.value.model.name
                    settings.edit().putString("target_name_" + key, next.target().name())
                        .putString("target_mac_" + key, next.target().mac()).apply()
                    if (autoOutput) startOutput(false)
                }
            }
            override fun connectionStatus(message: String, connecting: Boolean) {
                mutableState.update { it.copy(connection = message, connecting = connecting) }
            }
        })
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "投屏会话", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onBind(intent: Intent): IBinder = LocalBinder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopOutput()
            stopCarLife()
        }
        return START_NOT_STICKY
    }

    internal fun scan() = p2p.scan()

    internal fun selectModel(model: InstrumentModel) {
        if (state.value.connecting || route != null) return
        if (state.value.model != model) stopOutput()
        if (model != InstrumentModel.KOVE_625X) {
            hotspot?.release()
            eylinkNetwork = null
        }
        mutableState.update { it.copy(model = model) }
        settings.edit().putString("model", model.name).apply()
    }

    internal fun connect(device: WifiP2pDevice) {
        if (!state.value.model.matches(device.deviceName)) return
        runCatching { Target(device.deviceName.orEmpty(), device.deviceAddress.orEmpty()) }
            .onSuccess { p2p.connect(it, false) }
            .onFailure { record("设备缺少完整名称或地址") }
    }

    internal fun disconnect() = p2p.disconnect()

    internal fun selectFps(fps: Int) {
        if (source != null || output != null || fps !in listOf(20, 25, 30)) return
        mutableState.update { it.copy(fps = fps) }
        settings.edit().putInt("fps", fps).apply()
    }

    internal fun selectSource(app: SourceApp) {
        if (source != null || output != null) return
        mutableState.update { it.copy(sourceApp = app) }
        settings.edit().putString("source_app", app.id).apply()
        record("车机来源切换为 " + app.title)
    }

    internal fun updateKoveSettings(host: String, ssid: String, password: String, key: String = "", mac: String = "") {
        if (source != null || output != null) return
        val cleanHost = host.trim().ifBlank { EylinkProtocol.DEFAULT_HOST }
        val cleanSsid = ssid.trim()
        val oldPassword = settings.getString("kove_pwd", EylinkProtocol.DEFAULT_PASSWORD)
        val cleanPassword = password.ifBlank { oldPassword ?: EylinkProtocol.DEFAULT_PASSWORD }
        val oldKey = settings.getString("kove_key", EylinkProtocol.DEFAULT_KEY) ?: ""
        val oldMac = settings.getString("kove_mac", EylinkProtocol.DEFAULT_MAC) ?: ""
        settings.edit().putString("kove_host", cleanHost)
            .putString("kove_ssid", cleanSsid)
            .putString("kove_pwd", cleanPassword)
            .putString("kove_key", key.ifBlank { oldKey })
            .putString("kove_mac", mac.ifBlank { oldMac }).apply()
        mutableState.update { it.copy(koveHost = cleanHost, koveSsid = cleanSsid) }
        record("凯越设置已保存：$cleanSsid · $cleanHost")
    }

    /** 文字锐化强度：0=关，0.35 弱，0.55 中，0.8 强。投屏中不允许改。 */
    internal fun setSharpen(value: Float) {
        if (state.value.outputRunning) return
        val clamped = value.coerceIn(0f, 1f)
        settings.edit().putFloat("kove_sharpen", clamped).apply()
        mutableState.update { it.copy(sharpen = clamped) }
        record("文字锐化改为 $clamped")
    }

    /** 625X 专用：向 CarLife 请求 4:3 画布（640×480），省掉 16:9 → 4:3 的黑边与一次缩放。 */
    internal fun setKove43(enabled: Boolean) {
        if (state.value.carLifeRunning || state.value.outputRunning) return
        settings.edit().putBoolean("kove_43", enabled).apply()
        mutableState.update { it.copy(kove43 = enabled) }
        record(if (enabled) "4:3 渲染已开启：CarLife 将按 640×480 协商" else "4:3 渲染已关闭")
    }

    /** 625X 向 CarLife 请求的源分辨率（CarWith 会就近改写成它支持的尺寸）。 */
    internal fun setRequestSize(size: String) {
        if (state.value.carLifeRunning) return
        val parts = size.lowercase().split("x")
        val w = parts.getOrNull(0)?.toIntOrNull() ?: return
        val h = parts.getOrNull(1)?.toIntOrNull() ?: return
        if (w !in 320..1920 || h !in 200..1080 || w % 2 != 0 || h % 2 != 0) return
        val text = "${w}x$h"
        settings.edit().putString("request_size", text).apply()
        mutableState.update { it.copy(requestSize = text) }
        record("源分辨率请求改为 $text")
    }

    /** 625X JPEG 画质：50–95；帧体积越小，仪表 ACK 越快、延迟越低。 */
    internal fun setJpegQuality(value: Int) {
        if (state.value.outputRunning) return
        val q = value.coerceIn(50, 95)
        settings.edit().putInt("jpeg_quality", q).apply()
        mutableState.update { it.copy(jpegQuality = q) }
        record("JPEG 画质改为 q$q")
    }

    /** 625X 画面填充方式：等比黑边 / 裁切填满 / 拉伸填满。 */
    internal fun setFill(mode: FillMode) {
        if (state.value.outputRunning) return
        settings.edit().putString("kove_fill", mode.name).apply()
        mutableState.update { it.copy(fill = mode) }
        record("画面填充改为 " + mode.label)
    }

    /** 手动加入仪表热点（625X 是 KY_ADV_* 普通 AP）。 */
    internal fun connectKove(onJoined: (Boolean) -> Unit = {}) {
        if (mutableState.value.model != InstrumentModel.KOVE_625X) return
        joinKoveHotspot { ok ->
            if (ok && source != null) startEylinkOutput(false)
            onJoined(ok)
        }
    }

    internal fun disconnectKove() {
        hotspot?.release()
        eylinkNetwork = null
        stopOutput("已断开仪表")
        mutableState.update { it.copy(connected = false, connection = "仪表未连接") }
    }

    internal fun startCarLife(withInstrument: Boolean = false, canReconnect: Boolean = false) {
        if (source != null) return
        if (state.value.testPattern) stopOutput()
        keepRunning()
        // 固定请求 848×480；4:3 请在 CarWith「显示设置 → 分辨率 → 自定义」里设 640×480，
        // CarWith 会以用户设置为准（实测最佳）。
        requestWidth = InstrumentOutput.WIDTH
        requestHeight = InstrumentOutput.HEIGHT
        record("CarLife 请求画布 ${requestWidth}×${requestHeight}")
        val session = CarLifeSession(state.value.fps)
        source = session
        autoOutput = withInstrument
        session.attach(previewSurface)
        mutableState.update { it.copy(carLifeRunning = true, source = "等待 " + state.value.sourceApp.title + " 的本机 CarLife 连接") }
        receiver.execute { session.link.connect(90_000) }
        if (autoOutput) prepareInstrument(canReconnect)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                receiver.execute { session.link.requestKeyframe() }
            }
        }, 50_000)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                finishSource(session, "等待 CarLife 首帧超时，请检查 Car+ 版本和车联界面")
            }
        }, 75_000)
    }

    private fun joinKoveHotspot(onDone: (Boolean) -> Unit) {
        if (joiningKove) {
            record("正在加入仪表 Wi-Fi，忽略重复请求")
            return
        }
        joiningKove = true
        fun finish(ok: Boolean) {
            joiningKove = false
            onDone(ok)
        }
        val joiner = hotspot ?: HotspotJoiner(this) { record(it) }.also { hotspot = it }
        val ssid = settings.getString("kove_ssid", EylinkProtocol.DEFAULT_SSID) ?: EylinkProtocol.DEFAULT_SSID
        val password = settings.getString("kove_pwd", EylinkProtocol.DEFAULT_PASSWORD) ?: EylinkProtocol.DEFAULT_PASSWORD
        hotspot?.current()?.let { existing ->
            eylinkNetwork = existing
            mutableState.update { it.copy(connected = true, connecting = false, connection = "已加入 $ssid") }
            finish(true)
            return
        }
        mutableState.update { it.copy(connecting = true, connection = "正在加入仪表 Wi-Fi") }
        joiner.join(
            ssid, password,
            onReady = { network ->
                eylinkNetwork = network
                mutableState.update { it.copy(connected = true, connecting = false, connection = "已加入 $ssid") }
                record("已加入仪表 Wi-Fi：$ssid")
                finish(true)
            },
            onFailed = { message ->
                mutableState.update { it.copy(connected = false, connecting = false, connection = message) }
                record(message)
                finish(false)
            },
        )
    }

    private fun prepareInstrument(canReconnect: Boolean) {
        val model = state.value.model
        if (model == InstrumentModel.KOVE_625X) {
            mutableState.update { it.copy(output = "正在加入仪表 Wi-Fi") }
            joinKoveHotspot { ok -> if (ok && autoOutput) startEylinkOutput(false) }
            return
        }
        if (route != null) {
            startOutput(false)
            return
        }
        val key = model.name
        val name = settings.getString("target_name_" + key, null)
        val mac = settings.getString("target_mac_" + key, null)
        val target = if (name != null && mac != null && model.matches(name)) {
            runCatching { Target(name, mac) }.getOrNull()
        } else null
        val message = when {
            state.value.connecting -> "等待连接仪表"
            target == null -> "请在当前输出中选择仪表"
            !canReconnect -> "请在当前输出中授权并连接仪表"
            else -> "正在重连上次的仪表"
        }
        mutableState.update { it.copy(output = message) }
        record("CarLife 自动输出 · " + message)
        if (target != null && canReconnect && !state.value.connecting) p2p.connect(target, true)
    }

    internal fun stopCarLife() {
        source?.let { finishSource(it, "CarLife 已停止") }
    }

    private fun finishSource(session: CarLifeSession, message: String) {
        if (source !== session) return
        source = null
        autoOutput = false
        if (!state.value.testPattern) {
            stopOutput()
            mutableState.update { it.copy(output = "投屏已停止") }
        }
        session.close()
        mutableState.update { it.copy(carLifeRunning = false, source = message) }
        record(message)
        releaseForegroundIfIdle()
    }

    internal fun startOutput(testPattern: Boolean) {
        if (state.value.model == InstrumentModel.KOVE_625X) {
            startEylinkOutput(testPattern)
            return
        }
        val target = route ?: return
        if ((!testPattern && source == null) || output != null) return
        keepRunning()
        lateinit var session: InstrumentOutput
        val settings = state.value
        val model = settings.model
        val profile = if (model == InstrumentModel.NINEBOT_FIVE) {
            StreamProfile(model.profile.width(), model.profile.height(), settings.fps,
                model.profile.bitrate(), 0, StreamProfile.Scale.FIT)
        } else model.profile
        var failed: String? = null
        session = InstrumentOutput(
            this, target, profile, if (testPattern) null else preview,
            onStatus = { status ->
                main.post {
                    if (output === session) mutableState.update { it.copy(output = status) }
                }
            },
            onLog = { message ->
                main.post {
                    if (output === session) {
                        if (message.contains("失败")) failed = message
                        record(message)
                    }
                }
            },
            onFinished = {
                main.post {
                    if (output === session) stopOutput(failed ?: "仪表投屏会话已结束")
                }
            },
        )
        output = session
        if (!testPattern) source?.enableInstrument(true)
        mutableState.update { it.copy(
            outputRunning = true,
            testPattern = testPattern,
            output = if (testPattern) "正在发送动态测试图" else "等待 CarLife 画面",
        ) }
        sender.execute { session.run() }
    }

    /** 仅调试：在本机跑 100 帧「缩放 + 锐化 + JPEG」，给出手机端每帧耗时。 */
    internal fun runBenchmark() {
        sender.execute {
            try {
                val src = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
                val srcCanvas = Canvas(src)
                srcCanvas.drawColor(0xFF102030.toInt())
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                val out = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
                val outCanvas = Canvas(out)
                val s1 = IntArray(640 * 480)
                val s2 = IntArray(640 * 480)
                val rect = android.graphics.RectF(0f, 0f, 640f, 480f)
                fun oneFrame(sharpen: Float) {
                    outCanvas.drawColor(android.graphics.Color.BLACK)
                    outCanvas.drawBitmap(src, null, rect, paint)
                    if (sharpen > 0f) TextSharpener.sharpen(out, sharpen, s1, s2)
                    out.compress(Bitmap.CompressFormat.JPEG, 85, java.io.ByteArrayOutputStream(64 * 1024))
                }
                repeat(10) { oneFrame(0f) }
                repeat(10) { oneFrame(0.55f) }
                val n = 100
                var t = SystemClock.elapsedRealtimeNanos()
                repeat(n) { oneFrame(0f) }
                val plain = (SystemClock.elapsedRealtimeNanos() - t) / 1_000_000.0 / n
                t = SystemClock.elapsedRealtimeNanos()
                repeat(n) { oneFrame(0.55f) }
                val sharp = (SystemClock.elapsedRealtimeNanos() - t) / 1_000_000.0 / n
                record(String.format(java.util.Locale.ROOT, "BENCH: 1280→640 + JPEG85 无锐化 %.1fms/帧，锐化0.55 %.1fms/帧", plain, sharp))
                src.recycle(); out.recycle()
            } catch (error: Exception) {
                record("BENCH 失败：" + error.message)
            }
        }
    }

    internal fun pauseOutput() {
        autoOutput = false
        stopOutput()
    }

    /** 凯越 625X：JPEG 640×480 走 8200，控制走 11113。 */
    private fun startEylinkOutput(testPattern: Boolean) {
        if ((!testPattern && source == null) || eylinkOutput != null) return
        val network = eylinkNetwork ?: hotspot?.current()
        if (network == null) {
            mutableState.update { it.copy(output = "请先加入仪表 Wi-Fi") }
            record("尚未加入仪表 Wi-Fi，无法连接 625X")
            return
        }
        keepRunning()
        val host = settings.getString("kove_host", EylinkProtocol.DEFAULT_HOST) ?: EylinkProtocol.DEFAULT_HOST
        lateinit var session: EylinkOutput
        session = EylinkOutput(
            host = host,
            network = network,
            ssid = settings.getString("kove_ssid", EylinkProtocol.DEFAULT_SSID)
                ?.ifBlank { EylinkProtocol.DEFAULT_SSID } ?: EylinkProtocol.DEFAULT_SSID,
            password = settings.getString("kove_pwd", EylinkProtocol.DEFAULT_PASSWORD)
                ?.ifBlank { EylinkProtocol.DEFAULT_PASSWORD } ?: EylinkProtocol.DEFAULT_PASSWORD,
            key = settings.getString("kove_key", EylinkProtocol.DEFAULT_KEY)
                ?.ifBlank { EylinkProtocol.DEFAULT_KEY } ?: EylinkProtocol.DEFAULT_KEY,
            mac = settings.getString("kove_mac", EylinkProtocol.DEFAULT_MAC)
                ?.ifBlank { EylinkProtocol.DEFAULT_MAC } ?: EylinkProtocol.DEFAULT_MAC,
            preview = if (testPattern) null else preview,
            quality = 80,
            sharpen = 0.175f,
            fillScale = StreamProfile.Scale.FIT,
            targetFps = state.value.fps,
            onStatus = { status ->
                main.post {
                    if (eylinkOutput === session) mutableState.update { it.copy(output = status) }
                }
            },
            onLog = { message ->
                main.post { if (eylinkOutput === session) record(message) }
            },
            onFinished = {
                main.post {
                    if (eylinkOutput === session) stopOutput("EYLink 投屏已结束")
                }
            },
        )
        eylinkOutput = session
        if (!testPattern) source?.enableInstrument(true)
        mutableState.update {
            it.copy(
                outputRunning = true,
                testPattern = testPattern,
                output = if (testPattern) "正在发送动态测试图" else "等待 CarLife 画面",
            )
        }
        sender.execute { session.run() }
    }

    private fun stopOutput(message: String = "投屏已停止") {
        val eylink = eylinkOutput
        if (eylink != null) {
            eylinkOutput = null
            eylink.stop()
            source?.enableInstrument(false)
            mutableState.update { it.copy(outputRunning = false, testPattern = false, output = message) }
            releaseForegroundIfIdle()
            return
        }
        val session = output ?: return
        output = null
        session.stop()
        source?.enableInstrument(false)
        mutableState.update { it.copy(outputRunning = false, testPattern = false, output = message) }
        releaseForegroundIfIdle()
    }

    internal fun attachPreview(surface: Surface) {
        previewSurface = surface
        source?.let { session ->
            session.attach(surface)
            receiver.execute { session.requestFrame() }
        }
    }

    internal fun detachPreview(surface: Surface) {
        if (previewSurface !== surface) return
        previewSurface = null
        source?.attach(null)
    }

    internal fun touch(action: Int, x: Float, y: Float): Boolean {
        val session = source ?: return false
        val width = session.link.canvasWidth
        val height = session.link.canvasHeight
        if (!session.hasPicture || width <= 0 || height <= 0) return false
        return session.link.touch(action, (x * width).toInt(), (y * height).toInt())
    }

    internal fun record(message: String) {
        if (message.isBlank()) return
        android.util.Log.i("CarWithin", message)
        mutableState.update { it.copy(logs = (listOf(message) + it.logs).take(30)) }
    }

    private fun keepRunning() {
        if (foreground) return
        startService(Intent(this, ProjectionService::class.java))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, ProjectionService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setContentTitle("CarWithin")
            .setContentText("车联会话运行中")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
        startForeground(1, notification)
        foreground = true
    }

    private fun releaseForegroundIfIdle() {
        if (source == null && output == null && foreground) {
            foreground = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        output?.stop()
        output = null
        eylinkOutput?.stop()
        eylinkOutput = null
        hotspot?.release()
        val session = source
        source = null
        session?.close()
        p2p.close()
        receiver.shutdownNow()
        sender.shutdown()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private inner class CarLifeSession(fps: Int) : CarLifeLink.Callback, H264Decoder.Listener {
        val link = CarLifeLink(this, requestWidth, requestHeight, fps)
        private val surfaceDecoder = SurfaceAvcDecoder(main)
        private var instrumentDecoder: H264Decoder? = null
        private var instrumentWaitingForKey = false
        private var sps: ByteArray? = null
        private var pps: ByteArray? = null
        private var received = 0L
        private var lastReceived = 0L
        private var lastRendered = 0L
        private var lastRequested = 0L
        private var width = InstrumentOutput.WIDTH
        private var height = InstrumentOutput.HEIGHT
        private var lastPts = 0L
        private var lastReport = 0L
        private var closed = false
        @Volatile var hasPicture = false
            private set

        override fun onState(message: String) = dispatch {
            mutableState.update { it.copy(source = message) }
            record(message)
        }

        @Synchronized
        override fun onVideoInit(width: Int, height: Int, fps: Int) {
            if (width !in 16..3840 || height !in 16..2160) {
                dispatch { finishSource(this, "收到不支持的 CarLife 画布 " + width + "×" + height) }
                return
            }
            this.width = width
            this.height = height
            dispatch { mutableState.update { it.copy(width = width, height = height) } }
            onState("CarLife 已协商 " + width + "×" + height + " · " + fps + " FPS，等待画面")
            dispatch {
                if (state.value.kove43 && width * 3 != height * 4) {
                    record("CarWith 未按 4:3 协商（${width}×${height}）；可把「画面填充」设为裁切/拉伸，或在 CarWith 设置→分辨率→自定义")
                }
            }
        }

        @Synchronized
        override fun onVideoFrame(data: ByteArray, timestampSec: Long) {
            if (closed) return
            try {
                val bytes = Avc.annexB(data)
                lastPts = maxOf(lastPts + 1, SystemClock.elapsedRealtimeNanos() / 1000)
                received++
                val key = Avc.hasNal(bytes, 5)
                sps = Avc.parameterSet(bytes, 7) ?: sps
                pps = Avc.parameterSet(bytes, 8) ?: pps
                if (key && sps != null && pps != null && !hasPicture) {
                    hasPicture = true
                    dispatch { record("CarLife 已接收首个完整关键帧") }
                }
                surfaceDecoder.feed(bytes, key, sps, pps, lastPts, width, height)
                feedInstrument(bytes, key)
                report()
            } catch (error: Exception) {
                dispatch { finishSource(this, "CarLife 视频格式异常 · " + error.message) }
            }
        }

        override fun onClosed(reason: String) = dispatch { finishSource(this, reason) }
        override fun onDecoderReady(width: Int, height: Int) = Unit
        override fun onDecoderError(message: String) = dispatch {
            stopOutput("仪表转码失败 · " + message)
            record(message)
        }

        override fun onBitmap(bitmap: Bitmap) = preview.update(bitmap)
        override fun onFrameRendered(totalFrames: Long, luminance: Int) = Unit

        @Synchronized
        fun attach(surface: Surface?) {
            if (!closed) surfaceDecoder.attach(surface)
        }

        fun requestFrame() {
            if (!link.isClosed) link.requestKeyframe()
        }

        @Synchronized
        fun enableInstrument(enabled: Boolean) {
            instrumentDecoder?.release()
            instrumentDecoder = if (enabled) H264Decoder(this) else null
            instrumentWaitingForKey = enabled
            preview.clear()
            if (enabled) receiver.execute { requestFrame() }
        }

        private fun feedInstrument(bytes: ByteArray, key: Boolean) {
            val decoder = instrumentDecoder ?: return
            var frame = bytes
            if (instrumentWaitingForKey) {
                if (!key) return
                val serial = sps ?: return
                val picture = pps ?: return
                frame = Avc.join(Avc.join(serial, picture), bytes)
                instrumentWaitingForKey = false
            }
            decoder.feed(frame, 0, frame.size, lastPts, width, height)
        }

        private fun report() {
            val now = SystemClock.elapsedRealtime()
            if (lastReport == 0L) {
                lastReport = now
                return
            }
            val duration = now - lastReport
            if (duration < 1000) return
            val rendered = surfaceDecoder.framesRendered
            val actualWidth = surfaceDecoder.width.takeIf { it > 0 } ?: width
            val actualHeight = surfaceDecoder.height.takeIf { it > 0 } ?: height
            val description = String.format(
                java.util.Locale.ROOT,
                "CarLife %d×%d · 接收 %.1f / 预览 %.1f FPS",
                actualWidth, actualHeight,
                (received - lastReceived) * 1000.0 / duration,
                (rendered - lastRendered) * 1000.0 / duration,
            )
            lastReport = now
            lastReceived = received
            lastRendered = rendered
            android.util.Log.i("CarWithinPreview", description + " · 解码输入丢帧 " + surfaceDecoder.dropped)
            dispatch { mutableState.update { it.copy(source = description, width = actualWidth, height = actualHeight) } }
            if (surfaceDecoder.needsKeyFrame && now - lastRequested >= 3000) {
                lastRequested = now
                receiver.execute { requestFrame() }
            }
        }

        private fun dispatch(block: () -> Unit) {
            main.post { if (source === this) block() }
        }

        @Synchronized
        fun close() {
            closed = true
            link.stop()
            surfaceDecoder.closeCodec()
            instrumentDecoder?.release()
            instrumentDecoder = null
            preview.clear()
        }
    }

    companion object {
        private const val CHANNEL = "projection"
        private const val STOP = "com.example.carwithin.STOP_PROJECTION"
    }
}
