package com.example.carwithin

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import android.util.Size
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
import com.google.zxing.RGBLuminanceSource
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
    val bitmap = proxy.toBitmap()
    val matrix = Matrix().apply { postRotate(proxy.imageInfo.rotationDegrees.toFloat()) }
    val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (upright !== bitmap) bitmap.recycle()
    val width = upright.width
    val height = upright.height
    val pixels = IntArray(width * height)
    upright.getPixels(pixels, 0, width, 0, 0, width, height)
    upright.recycle()
    for (invert in booleanArrayOf(false, true)) {
        val data = if (invert) IntArray(pixels.size) { pixels[it] xor 0x00FFFFFF } else pixels
        val source = RGBLuminanceSource(width, height, data)
        try {
            return qrReader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        } catch (notFound: NotFoundException) {
            // 试反色
        } finally {
            qrReader.reset()
        }
    }
    return null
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
    var frames = 0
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
                                            .setResolutionSelector(
                                                ResolutionSelector.Builder()
                                                    .setResolutionStrategy(
                                                        ResolutionStrategy(
                                                            Size(1280, 720),
                                                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                                                        ),
                                                    )
                                                    .build(),
                                            )
                                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                            .build()
                                        analysis.setAnalyzer(executor) { imageProxy ->
                                            try {
                                                frames++
                                                if (frames == 1 || frames % 40 == 0) {
                                                    val info = "${imageProxy.width}x${imageProxy.height} rot=${imageProxy.imageInfo.rotationDegrees} 第${frames}帧"
                                                    ContextCompat.getMainExecutor(ctx).execute {
                                                        service.record("扫码中 " + info)
                                                    }
                                                }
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
