package com.beamdeck.app.qr

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Camera
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.beamdeck.app.net.PairingQrCodec
import com.beamdeck.app.ui.theme.BeamColors
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Lightweight pure-JVM QR scanner for pairing Phone to TV without bundling heavy native ML binaries.
 * Decodes frames on a dedicated background thread at <=1280px preview size to keep UI 100% responsive.
 */
@Suppress("DEPRECATION")
class QrScannerActivity : ComponentActivity() {

    private var hasCameraPermission by mutableStateOf(false)
    private var cameraError by mutableStateOf<String?>(null)
    private var camera: Camera? = null
    private val found = AtomicBoolean(false)
    private val isDecoding = AtomicBoolean(false)
    private val decodeExecutor = Executors.newSingleThreadExecutor()
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true
            )
        )
    }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (!granted) {
            cameraError = "Camera permission is needed to scan your TV's QR code. You can also connect by tapping your TV or entering its 4-digit code."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasCameraPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasCameraPermission) {
            permLauncher.launch(Manifest.permission.CAMERA)
        }

        setContent {
            com.beamdeck.app.ui.theme.BeamDeckTheme(forceDark = true) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(BeamColors.Canvas)
                ) {
                if (hasCameraPermission && cameraError == null) {
                    AndroidView(
                        factory = { ctx ->
                            SurfaceView(ctx).apply {
                                holder.addCallback(object : SurfaceHolder.Callback {
                                    override fun surfaceCreated(holder: SurfaceHolder) {
                                        startCameraPreview(holder)
                                    }

                                    override fun surfaceChanged(
                                        holder: SurfaceHolder,
                                        format: Int,
                                        width: Int,
                                        height: Int
                                    ) = Unit

                                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                                        releaseCamera()
                                    }
                                })
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(240.dp)
                            .border(3.dp, BeamColors.Accent, RoundedCornerShape(18.dp))
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text(
                            text = cameraError ?: "Requesting camera access…",
                            color = BeamColors.InkPrimary,
                            fontSize = 16.sp,
                            textAlign = TextAlign.Center
                        )
                        Button(
                            onClick = { finish() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = BeamColors.Accent,
                                contentColor = BeamColors.OnAccent
                            )
                        ) {
                            Text("Go Back", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(BeamColors.Surface1.copy(alpha = 0.94f))
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Point your camera at the QR code on your TV",
                        color = BeamColors.InkPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { finish() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BeamColors.Surface2,
                            contentColor = BeamColors.InkPrimary
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Cancel")
                    }
                }
            }
            }
        }
    }

    private fun startCameraPreview(holder: SurfaceHolder) {
        try {
            val cam = Camera.open()
            if (cam == null) {
                cameraError = "No camera found on this device."
                return
            }
            camera = cam
            cam.setDisplayOrientation(90)
            val params = cam.parameters
            if (params.supportedFocusModes?.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE) == true) {
                params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            }
            // Pick modest preview resolution <= 1280px for fast, cool QR decoding
            val bestSize = params.supportedPreviewSizes
                ?.filter { it.width <= 1280 }
                ?.minByOrNull { abs(it.width - 960) + abs(it.height - 540) }
                ?: params.previewSize
            if (bestSize != null) {
                params.setPreviewSize(bestSize.width, bestSize.height)
            }
            cam.parameters = params
            val width = cam.parameters.previewSize.width
            val height = cam.parameters.previewSize.height

            cam.setPreviewDisplay(holder)
            cam.setPreviewCallback { data, _ ->
                if (found.get() || data == null || data.size < width * height) return@setPreviewCallback
                if (!isDecoding.compareAndSet(false, true)) return@setPreviewCallback
                val frameCopy = data.copyOf()
                runCatching {
                    decodeExecutor.execute {
                        try {
                            val source = PlanarYUVLuminanceSource(
                                frameCopy, width, height,
                                0, 0, width, height, false
                            )
                            val bitmap = BinaryBitmap(HybridBinarizer(source))
                            val text = reader.decodeWithState(bitmap)?.text
                            if (text != null && PairingQrCodec.decode(text) != null) {
                                if (found.compareAndSet(false, true)) {
                                    runOnUiThread {
                                        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_QR_RESULT, text))
                                        finish()
                                    }
                                }
                            }
                        } catch (_: Throwable) {
                            // No QR in frame
                        } finally {
                            reader.reset()
                            isDecoding.set(false)
                        }
                    }
                }.onFailure {
                    isDecoding.set(false)
                }
            }
            cam.startPreview()
        } catch (_: Throwable) {
            cameraError = "Could not start camera preview. You can still connect by tapping your TV."
        }
    }

    private fun releaseCamera() {
        runCatching {
            camera?.setPreviewCallback(null)
            camera?.stopPreview()
            camera?.release()
        }
        camera = null
    }

    override fun onDestroy() {
        releaseCamera()
        runCatching { decodeExecutor.shutdownNow() }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_QR_RESULT = "qr_result"
    }
}
