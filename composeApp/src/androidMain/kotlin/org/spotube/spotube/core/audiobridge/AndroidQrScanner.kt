/*
 * Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.spotube.spotube.core.audiobridge

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.CompletableDeferred
import java.util.EnumMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * FOSS QR scanner entry point for Android LAN Audio Bridge pairing using AndroidX CameraX
 * and `com.google.zxing:core` (Apache 2.0, zero Google Play Services dependency).
 *
 * `CAMERA` permission is strictly optional: if denied or unavailable, [scanQrUri] returns `null`
 * so the UI falls back cleanly to manual IP entry.
 */
object AndroidQrScanner {
    const val EXTRA_QR_URI = "extra_audio_bridge_qr_uri"
    const val EXTRA_HINT_TEXT = "extra_audio_bridge_hint_text"
    const val EXTRA_CANCEL_TEXT = "extra_audio_bridge_cancel_text"

    private val activeCallback = AtomicReference<CompletableDeferred<String?>?>(null)

    fun hasCameraFeature(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    fun hasCameraPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /**
     * Launches [AudioBridgeQrScannerActivity] and suspends until a valid `spotube-bridge://connect`
     * QR code is scanned, or returns `null` if cancelled or camera permission is denied.
     */
    suspend fun scanQrUri(
        context: Context,
        hintText: String? = null,
        cancelText: String? = null,
    ): String? {
        if (!hasCameraFeature(context)) return null
        val deferred = CompletableDeferred<String?>()
        activeCallback.getAndSet(deferred)?.complete(null)

        val intent = Intent(context, AudioBridgeQrScannerActivity::class.java).apply {
            if (hintText != null) putExtra(EXTRA_HINT_TEXT, hintText)
            if (cancelText != null) putExtra(EXTRA_CANCEL_TEXT, cancelText)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching { context.startActivity(intent) }.isSuccess
        if (!launched) {
            activeCallback.compareAndSet(deferred, null)
            return null
        }
        return deferred.await()
    }

    internal fun deliverResult(uri: String?) {
        activeCallback.getAndSet(null)?.complete(uri)
    }
}

/**
 * Self-contained CameraX + ZXing QR scanner Activity.
 */
class AudioBridgeQrScannerActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private var analysisExecutor: ExecutorService? = null
    private val finishedOnce = AtomicBoolean(false)

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startCamera()
        } else {
            Log.i(TAG, "CAMERA permission denied; returning to manual IP fallback")
            finishWithResult(null)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val hintText = intent.getStringExtra(AndroidQrScanner.EXTRA_HINT_TEXT)
            ?: "Scan the Spotube Audio Bridge QR code"
        val cancelText = intent.getStringExtra(AndroidQrScanner.EXTRA_CANCEL_TEXT)
            ?: "Cancel"

        setContentView(buildScannerLayout(hintText, cancelText))
        analysisExecutor = Executors.newSingleThreadExecutor()

        if (AndroidQrScanner.hasCameraPermission(this)) {
            startCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onDestroy() {
        analysisExecutor?.shutdownNow()
        analysisExecutor = null
        if (!isChangingConfigurations && finishedOnce.compareAndSet(false, true)) {
            AndroidQrScanner.deliverResult(null)
        }
        super.onDestroy()
    }

    private fun buildScannerLayout(hintText: String, cancelText: String): FrameLayout {
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val reticleSize = (240 * density).toInt()

        val root = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.BLACK)
        }

        previewView = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        root.addView(previewView)

        val reticle = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(reticleSize, reticleSize, Gravity.CENTER)
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke((2.5f * density).toInt(), Color.WHITE)
                cornerRadius = 16f * density
            }
        }
        root.addView(reticle)

        val hintView = TextView(this).apply {
            text = hintText
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setPadding(pad, pad / 2, pad, pad / 2)
            background = GradientDrawable().apply {
                setColor(0xAA000000.toInt())
                cornerRadius = 12f * density
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ).apply {
                topMargin = (56 * density).toInt()
                marginStart = pad
                marginEnd = pad
            }
        }
        root.addView(hintView)

        val cancelButton = Button(this).apply {
            text = cancelText
            isAllCaps = false
            setOnClickListener { finishWithResult(null) }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply {
                bottomMargin = (48 * density).toInt()
            }
        }
        root.addView(cancelButton)

        return root
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener(
            {
                val cameraProvider = runCatching { providerFuture.get() }.getOrElse { err ->
                    Log.e(TAG, "Failed to obtain ProcessCameraProvider", err)
                    finishWithResult(null)
                    return@addListener
                }

                val preview = Preview.Builder().build().apply {
                    surfaceProvider = previewView.surfaceProvider
                }

                val executor = analysisExecutor ?: return@addListener
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()
                    .apply {
                        setAnalyzer(executor, ZxingQrAnalyzer { scannedUri ->
                            runOnUiThread { finishWithResult(scannedUri) }
                        })
                    }

                runCatching {
                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(
                        this,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis,
                    )
                }.onFailure { err ->
                    Log.e(TAG, "Failed binding CameraX use cases", err)
                    finishWithResult(null)
                }
            },
            ContextCompat.getMainExecutor(this),
        )
    }

    private fun finishWithResult(uri: String?) {
        if (!finishedOnce.compareAndSet(false, true)) return
        if (uri != null) {
            setResult(Activity.RESULT_OK, Intent().putExtra(AndroidQrScanner.EXTRA_QR_URI, uri))
        } else {
            setResult(Activity.RESULT_CANCELED)
        }
        AndroidQrScanner.deliverResult(uri)
        finish()
    }

    private class ZxingQrAnalyzer(
        private val onValidUri: (String) -> Unit,
    ) : ImageAnalysis.Analyzer {
        private val reader = QRCodeReader()
        private val hints: Map<DecodeHintType, Any> = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
            put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
            put(DecodeHintType.TRY_HARDER, true)
        }
        private val matched = AtomicBoolean(false)
        private var packedY = ByteArray(0)
        private var rotatedY = ByteArray(0)

        override fun analyze(image: ImageProxy) {
            try {
                if (matched.get()) return
                val width = image.width
                val height = image.height
                if (width <= 0 || height <= 0 || image.planes.isEmpty()) return

                val yPlane = image.planes[0]
                val ySize = width * height
                if (packedY.size < ySize) {
                    packedY = ByteArray(ySize)
                }
                extractLuminancePlane(
                    plane = yPlane,
                    width = width,
                    height = height,
                    out = packedY,
                )

                val decoded = decodeYuv(packedY, width, height)
                    ?: run {
                        // Also check 90-degree rotated luminance for portrait camera sensors.
                        if (rotatedY.size < ySize) {
                            rotatedY = ByteArray(ySize)
                        }
                        rotate90Cw(packedY, width, height, rotatedY)
                        decodeYuv(rotatedY, height, width)
                    }

                if (decoded != null && AudioBridgeQrUri.parse(decoded).isSuccess) {
                    if (matched.compareAndSet(false, true)) {
                        onValidUri(decoded)
                    }
                }
            } finally {
                image.close()
            }
        }

        private fun decodeYuv(luminance: ByteArray, width: Int, height: Int): String? {
            return try {
                val source = PlanarYUVLuminanceSource(
                    luminance,
                    width,
                    height,
                    0,
                    0,
                    width,
                    height,
                    false,
                )
                val bitmap = BinaryBitmap(HybridBinarizer(source))
                reader.decode(bitmap, hints).text
            } catch (_: ReaderException) {
                null
            } finally {
                reader.reset()
            }
        }

        private fun extractLuminancePlane(
            plane: ImageProxy.PlaneProxy,
            width: Int,
            height: Int,
            out: ByteArray,
        ) {
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            if (pixelStride == 1 && rowStride == width) {
                buffer.rewind()
                buffer.get(out, 0, width * height)
                return
            }
            var dst = 0
            for (row in 0 until height) {
                val rowStart = row * rowStride
                if (pixelStride == 1) {
                    buffer.position(rowStart)
                    buffer.get(out, dst, width)
                    dst += width
                } else {
                    for (col in 0 until width) {
                        out[dst++] = buffer.get(rowStart + col * pixelStride)
                    }
                }
            }
        }

        private fun rotate90Cw(src: ByteArray, width: Int, height: Int, dst: ByteArray) {
            var dstIdx = 0
            for (x in 0 until width) {
                for (y in height - 1 downTo 0) {
                    dst[dstIdx++] = src[y * width + x]
                }
            }
        }
    }

    private companion object {
        const val TAG = "AudioBridgeQrScanner"
    }
}
