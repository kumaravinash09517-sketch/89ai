package com.example.vision

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import com.example.service.AssistantAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * On-demand Screen Capture engine for Assistant 89:
 * 1. Uses active MediaProjection when granted by the user (works across all Android versions, games, WebViews, custom canvases).
 * 2. Falls back automatically to AccessibilityService.takeScreenshot() on Android 11+ (API 30+) if MediaProjection isn't active.
 * Scales captured frame and encodes clean JPEG Base64 for Gemini 3.x/4.x Vision analysis.
 */
object ScreenVisionManager {

    private var mediaProjection: MediaProjection? = null

    fun hasMediaProjection(): Boolean = mediaProjection != null

    fun attachMediaProjection(context: Context, resultCode: Int, data: Intent): Boolean {
        return runCatching {
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection?.stop()
            val projection = mgr.getMediaProjection(resultCode, data) ?: return false
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    mediaProjection = null
                    AssistantRuntimeHub.updateScreenVisionProjectionActive(false)
                }
            }, Handler(Looper.getMainLooper()))
            mediaProjection = projection
            AssistantRuntimeHub.updateScreenVisionProjectionActive(true)
            AssistantRuntimeHub.addLog(
                LogLevel.SUCCESS,
                "Screen Vision Active",
                "MediaProjection enabled for full visual screen understanding."
            )
            true
        }.getOrElse { err ->
            AssistantRuntimeHub.addLog(
                LogLevel.WARNING,
                "MediaProjection Error",
                err.message ?: "Could not attach projection"
            )
            false
        }
    }

    fun releaseProjection() {
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        AssistantRuntimeHub.updateScreenVisionProjectionActive(false)
    }

    suspend fun captureScreenJpegBase64(context: Context): String? {
        // 1. Prefer active MediaProjection if user granted it
        val mp = mediaProjection
        if (mp != null) {
            val mpBitmap = captureViaMediaProjection(context, mp)
            if (mpBitmap != null) {
                return encodeBitmapToScaledJpegBase64(mpBitmap)
            }
        }

        // 2. Zero-prompt fallback on Android 11+ via AccessibilityService.takeScreenshot
        val acc = AssistantAccessibilityService.instance
        if (acc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val accBitmap = acc.captureAccessibilityScreenshotBitmap()
            if (accBitmap != null) {
                return encodeBitmapToScaledJpegBase64(accBitmap)
            }
        }
        return null
    }

    private suspend fun captureViaMediaProjection(context: Context, projection: MediaProjection): Bitmap? {
        val dm = context.resources.displayMetrics
        val width = (dm.widthPixels / 2).coerceAtLeast(360)
        val height = (dm.heightPixels / 2).coerceAtLeast(640)
        val densityDpi = dm.densityDpi

        return suspendCancellableCoroutine { cont ->
            var virtualDisplay: VirtualDisplay? = null
            val imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            val handler = Handler(Looper.getMainLooper())
            var completed = false

            val cleanup = {
                runCatching { virtualDisplay?.release() }
                runCatching { imageReader.close() }
            }

            val timeoutRunnable = Runnable {
                if (!completed) {
                    completed = true
                    cleanup()
                    if (cont.isActive) cont.resume(null)
                }
            }
            handler.postDelayed(timeoutRunnable, 1_800L)

            imageReader.setOnImageAvailableListener({ reader ->
                if (completed) return@setOnImageAvailableListener
                val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                completed = true
                handler.removeCallbacks(timeoutRunnable)

                val bitmap = runCatching {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * width
                    val raw = Bitmap.createBitmap(
                        width + rowPadding / pixelStride,
                        height,
                        Bitmap.Config.ARGB_8888
                    )
                    raw.copyPixelsFromBuffer(buffer)
                    Bitmap.createBitmap(raw, 0, 0, width, height)
                }.getOrNull()

                image.close()
                cleanup()
                if (cont.isActive) cont.resume(bitmap)
            }, handler)

            runCatching {
                virtualDisplay = projection.createVirtualDisplay(
                    "Assistant89Vision",
                    width,
                    height,
                    densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imageReader.surface,
                    null,
                    handler
                )
            }.onFailure {
                if (!completed) {
                    completed = true
                    handler.removeCallbacks(timeoutRunnable)
                    cleanup()
                    if (cont.isActive) cont.resume(null)
                }
            }

            cont.invokeOnCancellation {
                handler.removeCallbacks(timeoutRunnable)
                cleanup()
            }
        }
    }

    suspend fun encodeBitmapToScaledJpegBase64(bitmap: Bitmap): String? = withContext(Dispatchers.Default) {
        runCatching {
            val maxDim = 900
            val scale = minOf(
                maxDim.toFloat() / bitmap.width.coerceAtLeast(1),
                maxDim.toFloat() / bitmap.height.coerceAtLeast(1),
                1f
            )
            val targetW = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val targetH = (bitmap.height * scale).toInt().coerceAtLeast(1)
            val scaled = if (scale < 0.99f) {
                Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
            } else {
                bitmap
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 78, out)
            if (scaled !== bitmap) scaled.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }

    fun isValidProjectionResult(resultCode: Int, data: Intent?): Boolean {
        return resultCode == Activity.RESULT_OK && data != null
    }
}
