package com.likhon.brokenphone.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.util.ToastHelper
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Built-in offline CameraX + ZXing QR Code Scanner for instant PC Pairing.
 * Uses Clear Liquid Glass HUD controls over the live camera feed with Flashlight toggle.
 */
class QrScannerActivity : ComponentActivity() {
    companion object {
        const val EXTRA_QR_JSON = "com.likhon.brokenphone.QR_JSON"
    }

    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val handled = AtomicBoolean(false)
    private var hasCameraPerm by mutableStateOf(false)
    private var boundCamera by mutableStateOf<Camera?>(null)
    private var torchEnabled by mutableStateOf(false)

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCameraPerm = granted
        if (!granted) {
            ToastHelper.showNow(this, "Camera permission is required to scan PC QR code")
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        val prefs = PrefsManager(this)
        hasCameraPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (!hasCameraPerm) {
            permLauncher.launch(Manifest.permission.CAMERA)
        }

        setContent {
            BrokenPhoneTheme(prefs.themeId, prefs.fontId, prefs.accentHex) {
                val clearGlassBg = Color(0x8F18181C)
                val clearGlassBorder = Color(0x38FFFFFF)

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                ) {
                    if (hasCameraPerm) {
                        CameraQrPreview(
                            onCameraBound = { boundCamera = it },
                            onDecoded = { raw ->
                                if (isValidPairingPayload(raw) && handled.compareAndSet(false, true)) {
                                    runOnUiThread {
                                        setResult(RESULT_OK, Intent().putExtra(EXTRA_QR_JSON, raw))
                                        finish()
                                    }
                                }
                            }
                        )
                    }

                    // Crisp White Rounded Corner Viewfinder Reticle (Apple Camera style, zero neon laser line)
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Canvas(modifier = Modifier.size(236.dp)) {
                            val sw = 4.dp.toPx()
                            val r = 20.dp.toPx()
                            val arm = 36.dp.toPx()
                            val w = size.width
                            val h = size.height
                            val path = Path().apply {
                                // Top-left
                                moveTo(0f, arm); lineTo(0f, r)
                                arcTo(Rect(0f, 0f, r * 2f, r * 2f), 180f, 90f, false)
                                lineTo(arm, 0f)
                                // Top-right
                                moveTo(w - arm, 0f); lineTo(w - r, 0f)
                                arcTo(Rect(w - r * 2f, 0f, w, r * 2f), 270f, 90f, false)
                                lineTo(w, arm)
                                // Bottom-right
                                moveTo(w, h - arm); lineTo(w, h - r)
                                arcTo(Rect(w - r * 2f, h - r * 2f, w, h), 0f, 90f, false)
                                lineTo(w - arm, h)
                                // Bottom-left
                                moveTo(arm, h); lineTo(r, h)
                                arcTo(Rect(0f, h - r * 2f, r * 2f, h), 90f, 90f, false)
                                lineTo(0f, h - arm)
                            }
                            drawPath(path, Color.White, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                    }

                    // Top Floating Clear Liquid Glass HUD Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .align(Alignment.TopCenter),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(clearGlassBg)
                                .border(1.dp, clearGlassBorder, CircleShape)
                                .padding(horizontal = 15.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            QrScanVectorIcon(Color(0xFF4DA3FF), 16)
                            Text(
                                text = "Pair with PC",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            // Flashlight / Torch Clear Glass Circle Button (44dp)
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(if (torchEnabled) Color(0xCCFFFFFF) else clearGlassBg)
                                    .border(1.dp, clearGlassBorder, CircleShape)
                                    .applePressClickable(pressedScale = 0.92f) {
                                        val next = !torchEnabled
                                        try {
                                            boundCamera?.cameraControl?.enableTorch(next)
                                            torchEnabled = next
                                        } catch (_: Throwable) {}
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                TorchVectorIcon(if (torchEnabled) Color.Black else Color.White, 17)
                            }

                            // Close Clear Glass Circle Button (44dp)
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(clearGlassBg)
                                    .border(1.dp, clearGlassBorder, CircleShape)
                                    .applePressClickable(pressedScale = 0.92f) { finish() },
                                contentAlignment = Alignment.Center
                            ) {
                                CloseVectorIcon(Color.White, 15)
                            }
                        }
                    }

                    // Bottom Frosted Liquid Glass Instruction Card
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 28.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(clearGlassBg)
                            .border(1.dp, clearGlassBorder, RoundedCornerShape(20.dp))
                            .padding(horizontal = 18.dp, vertical = 15.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Scan BrokenPhone PC QR Code",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Open the Core tab on Windows to import LAN, Tailscale, and Bluetooth automatically.",
                            color = Color(0xCCEBEBF5),
                            fontSize = 12.5.sp,
                            textAlign = TextAlign.Center,
                            lineHeight = 18.sp
                        )
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    @Composable
    private fun CameraQrPreview(
        onCameraBound: (Camera) -> Unit,
        onDecoded: (String) -> Unit
    ) {
        val reader = remember {
            MultiFormatReader().apply {
                setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
            }
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val pv = PreviewView(ctx)
                val future = ProcessCameraProvider.getInstance(ctx)
                future.addListener({
                    try {
                        val provider = future.get()
                        val preview = Preview.Builder().build().also {
                            it.setSurfaceProvider(pv.surfaceProvider)
                        }
                        val analysis = ImageAnalysis.Builder()
                            .setTargetResolution(Size(1280, 720))
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                        analysis.setAnalyzer(cameraExecutor) { proxy ->
                            decodeProxy(proxy, reader, onDecoded)
                        }
                        provider.unbindAll()
                        val cam = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                        onCameraBound(cam)
                    } catch (_: Throwable) {}
                }, ContextCompat.getMainExecutor(ctx))
                pv
            }
        )
    }

    private fun decodeProxy(image: ImageProxy, reader: MultiFormatReader, onDecoded: (String) -> Unit) {
        try {
            if (handled.get()) return
            val plane = image.planes.firstOrNull() ?: return
            val buf = plane.buffer
            val data = ByteArray(buf.remaining())
            buf.get(data)
            val width = image.width
            val height = image.height
            val source = PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false)
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val result = try { reader.decodeWithState(bitmap) } catch (_: Throwable) { null }
            reader.reset()
            val text = result?.text?.trim()
            if (!text.isNullOrBlank()) {
                onDecoded(text)
            }
        } catch (_: Throwable) {
        } finally {
            image.close()
        }
    }

    private fun isValidPairingPayload(raw: String): Boolean {
        return try {
            val obj = JSONObject(raw)
            obj.has("lanIp") || obj.has("tailscaleIp") || obj.has("btMac") || obj.has("pcName")
        } catch (_: Throwable) {
            false
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdownNow()
    }
}
