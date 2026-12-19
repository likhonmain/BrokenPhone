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
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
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
 * Scans the QR code shown in BrokenPhone for Windows (Core tab) with zero Google Play Services dependency.
 */
class QrScannerActivity : ComponentActivity() {
    companion object {
        const val EXTRA_QR_JSON = "com.likhon.brokenphone.QR_JSON"
    }

    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val handled = AtomicBoolean(false)
    private var hasCameraPerm by mutableStateOf(false)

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
                val p = LocalBpPalette.current
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                ) {
                    if (hasCameraPerm) {
                        CameraQrPreview(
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

                    // Viewfinder overlay + corner brackets
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Canvas(modifier = Modifier.size(250.dp)) {
                            val sw = 4.dp.toPx()
                            val corner = 34.dp.toPx()
                            val w = size.width
                            val h = size.height
                            val path = Path().apply {
                                moveTo(0f, corner); lineTo(0f, 0f); lineTo(corner, 0f)
                                moveTo(w - corner, 0f); lineTo(w, 0f); lineTo(w, corner)
                                moveTo(w, h - corner); lineTo(w, h); lineTo(w - corner, h)
                                moveTo(corner, h); lineTo(0f, h); lineTo(0f, h - corner)
                            }
                            drawPath(path, p.accent, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                            drawLine(
                                color = p.secondary.copy(alpha = 0.55f),
                                start = Offset(18.dp.toPx(), h / 2f),
                                end = Offset(w - 18.dp.toPx(), h / 2f),
                                strokeWidth = 1.6.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }
                    }

                    // Top bar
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
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xB8060D12))
                                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp))
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            QrScanVectorIcon(p.accent, 16)
                            Text(
                                text = "Scan BrokenPhone PC QR",
                                color = Color.White,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color(0xB8060D12))
                                .border(1.dp, Color(0x33FFFFFF), CircleShape)
                                .clickable { finish() },
                            contentAlignment = Alignment.Center
                        ) {
                            CloseVectorIcon(Color.White, 16)
                        }
                    }

                    // Bottom instruction glass card
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 28.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xCC060D12))
                            .border(1.dp, p.accentBorder, RoundedCornerShape(18.dp))
                            .padding(horizontal = 18.dp, vertical = 14.dp)
                    ) {
                        Text(
                            text = "Point at the QR code on BrokenPhone for Windows (Core tab) to import LAN, Tailscale & Bluetooth instantly.",
                            color = Color(0xFFEAF7F2),
                            fontSize = 12.5.sp
                        )
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    @Composable
    private fun CameraQrPreview(onDecoded: (String) -> Unit) {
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
                        provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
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
