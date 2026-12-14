package com.example.vision

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.FaceDetector
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import com.example.service.ServiceStatusHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

data class CameraCaptureAnalysis(
    val bitmapBase64: String,
    val faceCount: Int,
    val usedFrontCamera: Boolean,
    val width: Int,
    val height: Int
)

/**
 * Play-compliant on-demand Camera2 snapshot + Android SDK FaceDetector helper.
 * Opens the front camera (or back fallback) only while capturing a single frame, then releases hardware cleanly.
 */
object CameraFaceRecognizer {

    @SuppressLint("MissingPermission")
    suspend fun captureSingleFrame(
        context: Context,
        preferFront: Boolean = true,
        timeoutMs: Long = 5_500L
    ): Result<CameraCaptureAnalysis> = withContext(Dispatchers.IO) {
        if (!ServiceStatusHelper.isCameraPermissionGranted(context)) {
            return@withContext Result.failure(
                IllegalStateException("Camera permission not granted. Allow Camera permission in Setup first.")
            )
        }

        val manager = runCatching {
            context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        }.getOrNull() ?: return@withContext Result.failure(
            IllegalStateException("CameraManager unavailable on this device.")
        )

        val selected = selectCameraId(manager, preferFront)
            ?: return@withContext Result.failure(IllegalStateException("No camera hardware found on device."))

        val thread = HandlerThread("Assistant89CameraThread").apply { start() }
        val handler = Handler(thread.looper)

        var cameraDevice: CameraDevice? = null
        var captureSession: CameraCaptureSession? = null
        var imageReader: ImageReader? = null

        try {
            val jpegBytes = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<ByteArray?> { cont ->
                    val reader = ImageReader.newInstance(640, 480, ImageFormat.JPEG, 2)
                    imageReader = reader

                    reader.setOnImageAvailableListener({ r ->
                        val img = runCatching { r.acquireLatestImage() }.getOrNull()
                        if (img != null) {
                            val bytes = runCatching {
                                val buffer = img.planes[0].buffer
                                ByteArray(buffer.remaining()).also { buffer.get(it) }
                            }.getOrNull()
                            runCatching { img.close() }
                            if (bytes != null && cont.isActive) {
                                cont.resume(bytes)
                            }
                        }
                    }, handler)

                    manager.openCamera(
                        selected.first,
                        object : CameraDevice.StateCallback() {
                            override fun onOpened(camera: CameraDevice) {
                                cameraDevice = camera
                                val surface = reader.surface
                                runCatching {
                                    @Suppress("DEPRECATION")
                                    camera.createCaptureSession(
                                        listOf(surface),
                                        object : CameraCaptureSession.StateCallback() {
                                            override fun onConfigured(session: CameraCaptureSession) {
                                                captureSession = session
                                                runCatching {
                                                    val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                                        addTarget(surface)
                                                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                                        set(CaptureRequest.JPEG_ORIENTATION, selected.third)
                                                    }
                                                    session.capture(req.build(), null, handler)
                                                }.onFailure {
                                                    if (cont.isActive) cont.resume(null)
                                                }
                                            }

                                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                                if (cont.isActive) cont.resume(null)
                                            }
                                        },
                                        handler
                                    )
                                }.onFailure {
                                    if (cont.isActive) cont.resume(null)
                                }
                            }

                            override fun onDisconnected(camera: CameraDevice) {
                                runCatching { camera.close() }
                                if (cont.isActive) cont.resume(null)
                            }

                            override fun onError(camera: CameraDevice, error: Int) {
                                runCatching { camera.close() }
                                if (cont.isActive) cont.resume(null)
                            }
                        },
                        handler
                    )
                }
            }

            if (jpegBytes == null || jpegBytes.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Timed out capturing camera frame.")
                )
            }

            val decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
                ?: return@withContext Result.failure(IllegalStateException("Unable to decode camera image."))

            val oriented = if (selected.second) {
                val matrix = Matrix().apply { preScale(-1f, 1f) }
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                    .also { if (it !== decoded) decoded.recycle() }
            } else {
                decoded
            }

            // Ensure even width for Android FaceDetector RGB_565 requirement
            val safeWidth = (oriented.width and 1.inv()).coerceAtLeast(2)
            val safeHeight = oriented.height.coerceAtLeast(2)
            val evenBitmap = if (safeWidth != oriented.width) {
                Bitmap.createBitmap(oriented, 0, 0, safeWidth, safeHeight)
            } else {
                oriented
            }

            val rgb565 = evenBitmap.copy(Bitmap.Config.RGB_565, false)
            val facesFound = runCatching {
                val detector = FaceDetector(rgb565.width, rgb565.height, 4)
                val faces = arrayOfNulls<FaceDetector.Face>(4)
                detector.findFaces(rgb565, faces)
            }.getOrDefault(0)
            if (rgb565 !== evenBitmap) rgb565.recycle()

            val out = ByteArrayOutputStream()
            evenBitmap.compress(Bitmap.CompressFormat.JPEG, 78, out)
            val w = evenBitmap.width
            val h = evenBitmap.height
            if (evenBitmap !== oriented) evenBitmap.recycle()
            oriented.recycle()

            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            Result.success(
                CameraCaptureAnalysis(
                    bitmapBase64 = b64,
                    faceCount = facesFound,
                    usedFrontCamera = selected.second,
                    width = w,
                    height = h
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching { captureSession?.close() }
            runCatching { cameraDevice?.close() }
            runCatching { imageReader?.close() }
            runCatching { thread.quitSafely() }
        }
    }

    private fun selectCameraId(
        manager: CameraManager,
        preferFront: Boolean
    ): Triple<String, Boolean, Int>? {
        val ids = runCatching { manager.cameraIdList }.getOrNull().orEmpty()
        if (ids.isEmpty()) return null

        val wantedFacing = if (preferFront) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }

        val candidates = ids.mapNotNull { id ->
            runCatching {
                val chars = manager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                Triple(id, facing == CameraCharacteristics.LENS_FACING_FRONT, sensorOrientation)
            }.getOrNull()
        }

        return candidates.firstOrNull {
            if (preferFront) it.second else !it.second
        } ?: candidates.firstOrNull()
    }
}
