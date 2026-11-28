package com.example.carwithin

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors

private val qrReader = MultiFormatReader().apply {
    setHints(
        mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true,
        ),
    )
}

private data class Rotated(val data: ByteArray, val width: Int, val height: Int)

private fun rotateLuminance(data: ByteArray, width: Int, height: Int, degrees: Int): Rotated = when (degrees) {
    90 -> Rotated(ByteArray(data.size).also { out ->
        var i = 0
        for (x in 0 until width) for (y in height - 1 downTo 0) out[i++] = data[y * width + x]
    }, height, width)
    180 -> Rotated(ByteArray(data.size).also { out ->
        for (i in data.indices) out[i] = data[data.size - 1 - i]
    }, width, height)
    270 -> Rotated(ByteArray(data.size).also { out ->
        var i = 0
        for (x in width - 1 downTo 0) for (y in 0 until height) out[i++] = data[y * width + x]
    }, height, width)
    else -> Rotated(data, width, height)
}

private fun decodeQr(proxy: ImageProxy): String? {
    val image = proxy.image ?: return null
    val plane = image.planes[0]
    val buffer = plane.buffer
    val width = proxy.width
    val height = proxy.height
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    if (width <= 0 || height <= 0 || rowStride <= 0) return null
    val data = ByteArray(width * height)
    val row = ByteArray(rowStride)
    var out = 0
    for (y in 0 until height) {
        if (y * rowStride >= buffer.limit()) break
        buffer.position(y * rowStride)
        val n = minOf(rowStride, buffer.remaining())
        buffer.get(row, 0, n)
        var x = 0
        while (x < width) {
            data[out++] = row[x * pixelStride]
            x++
        }
    }
    val rotated = rotateLuminance(data, width, height, proxy.imageInfo.rotationDegrees)
    return try {
        val source = PlanarYUVLuminanceSource(
            rotated.data, rotated.width, rotated.height, 0, 0, rotated.width, rotated.height, false,
        )
        qrReader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
    } catch (notFound: NotFoundException) {
        null
    } finally {
        qrReader.reset()
    }
}

/**
 * 扫描仪表二维码：识别后把 SSID/密码/IP/key/mac 写入设置。
 * 识别失败或不便扫码时可切「手动输入」。
 */
@Composable
internal fun QrScanDialog(
    service: ProjectionService,
    onDismiss: () -> Unit,
    onManual: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted = it }
    LaunchedEffect(Unit) {
        if (!granted) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    var error by remember { mutableStateOf<String?>(null) }
    var handled by remember { mutableStateOf(false) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val provider = remember { arrayOfNulls<ProcessCameraProvider>(1) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { provider[0]?.unbindAll() }
            executor.shutdown()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("扫描仪表二维码") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (granted) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                val view = PreviewView(ctx)
                                val future = ProcessCameraProvider.getInstance(ctx)
                                future.addListener({
                                    runCatching {
                                        val cameraProvider = future.get()
                                        provider[0] = cameraProvider
                                        val preview = Preview.Builder().build().also {
                                            it.setSurfaceProvider(view.surfaceProvider)
                                        }
                                        val analysis = ImageAnalysis.Builder()
                                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                            .build()
                                        analysis.setAnalyzer(executor) { imageProxy ->
                                            try {
                                                if (!handled) {
                                                    val text = runCatching { decodeQr(imageProxy) }
                                                        .onFailure { failure ->
                                                            ContextCompat.getMainExecutor(ctx).execute {
                                                                service.record("扫码分析异常：" + failure.message)
                                                            }
                                                        }
                                                        .getOrNull()
                                                    if (text != null) {
                                                        val qr = parseInstrumentQr(text)
                                                        if (qr != null) {
                                                            handled = true
                                                            ContextCompat.getMainExecutor(ctx).execute {
                                                                service.updateKoveSettings(
                                                                    qr.ip, qr.ssid, qr.password, qr.key, qr.mac,
                                                                )
                                                                service.record("已从二维码读取仪表参数")
                                                                onDismiss()
                                                            }
                                                        } else {
                                                            ContextCompat.getMainExecutor(ctx).execute {
                                                                error = "二维码里没有识别到 Wi-Fi 参数"
                                                            }
                                                        }
                                                    }
                                                }
                                            } finally {
                                                imageProxy.close()
                                            }
                                        }
                                        cameraProvider.unbindAll()
                                        cameraProvider.bindToLifecycle(
                                            lifecycleOwner,
                                            CameraSelector.DEFAULT_BACK_CAMERA,
                                            preview,
                                            analysis,
                                        )
                                    }.onFailure { failure ->
                                        ContextCompat.getMainExecutor(ctx).execute {
                                            error = "相机启动失败：" + failure.message
                                        }
                                    }
                                }, ContextCompat.getMainExecutor(ctx))
                                view
                            },
                        )
                    }
                    Text("把仪表/车辆上的二维码放进取景框", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("需要相机权限才能扫码；也可以先手动输入。")
                }
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onManual) { Text("手动输入") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
