package com.example.mycompose.mouse.capture

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures downscaled JPEG screen frames from MediaProjection + VirtualDisplay + ImageReader.
 * Uses fast sampled pixel diffing to send frames immediately on UI changes without flooding
 * unchanged static frames, keeping Gemini Live responsive and low-bandwidth.
 */
class ScreenCapturer(
    private val context: Context,
    private val resultCode: Int,
    private val projectionData: Intent,
    initialWidth: Int,
    initialHeight: Int,
    private val densityDpi: Int,
    private val onFrame: (jpegBase64: String, width: Int, height: Int) -> Unit,
    private val onProjectionStopped: () -> Unit,
) : AutoCloseable {

    private val closed = AtomicBoolean(false)
    private val thread = HandlerThread("Mouse-ScreenCapture").apply { start() }
    private val handler = Handler(thread.looper)
    private val jpegBuffer = ByteArrayOutputStream(32 * 1024)

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    @Volatile
    private var captureWidth: Int = 0

    @Volatile
    private var captureHeight: Int = 0

    @Volatile
    private var forceNextFrame: Boolean = true

    private var lastSentAtMs: Long = 0L
    private var lastFrameHash: Long = 0L

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (!closed.get()) {
                onProjectionStopped()
            }
        }
    }

    init {
        val scaled = computeCaptureSize(initialWidth, initialHeight)
        captureWidth = scaled.first
        captureHeight = scaled.second
    }

    fun start() {
        handler.post {
            if (closed.get()) return@post
            val manager = context.getSystemService(MediaProjectionManager::class.java)
            val mp = manager?.getMediaProjection(resultCode, projectionData)
            if (mp == null) {
                onProjectionStopped()
                return@post
            }
            projection = mp
            mp.registerCallback(projectionCallback, handler)
            createSurface(captureWidth, captureHeight)
        }
    }

    fun resize(screenWidth: Int, screenHeight: Int) {
        val (w, h) = computeCaptureSize(screenWidth, screenHeight)
        if (w == captureWidth && h == captureHeight) return
        handler.post {
            if (closed.get()) return@post
            captureWidth = w
            captureHeight = h
            lastFrameHash = 0L
            forceNextFrame = true
            teardownDisplayAndReader()
            createSurface(w, h)
        }
    }

    fun requestImmediateFrame(delayMs: Long = 0L) {
        if (closed.get()) return
        if (delayMs <= 0L) {
            forceNextFrame = true
            lastSentAtMs = 0L
        } else {
            handler.postDelayed({
                if (!closed.get()) {
                    forceNextFrame = true
                    lastSentAtMs = 0L
                }
            }, delayMs)
        }
    }

    private fun createSurface(w: Int, h: Int) {
        val mp = projection ?: return
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r -> processAvailableImage(r) }, handler)
        imageReader = reader
        virtualDisplay = mp.createVirtualDisplay(
            "MouseScreen",
            w,
            h,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler,
        )
    }

    private fun processAvailableImage(reader: ImageReader) {
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        try {
            if (closed.get()) return
            val now = SystemClock.elapsedRealtime()
            val forced = forceNextFrame
            if (!forced && now - lastSentAtMs < MIN_CHANGE_INTERVAL_MS) return

            val plane = image.planes.firstOrNull() ?: return
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val rawBitmap = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888,
            )
            rawBitmap.copyPixelsFromBuffer(buffer)
            val cropped = if (rawBitmap.width != image.width || rawBitmap.height != image.height) {
                Bitmap.createBitmap(rawBitmap, 0, 0, image.width, image.height).also {
                    rawBitmap.recycle()
                }
            } else {
                rawBitmap
            }

            val frameHash = sampleHash(cropped)
            val changed = frameHash != lastFrameHash
            val heartbeatDue = now - lastSentAtMs >= HEARTBEAT_INTERVAL_MS
            if (!forced && !changed && !heartbeatDue) {
                cropped.recycle()
                return
            }

            jpegBuffer.reset()
            cropped.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, jpegBuffer)
            val w = cropped.width
            val h = cropped.height
            cropped.recycle()

            val encoded = Base64.encodeToString(jpegBuffer.toByteArray(), Base64.NO_WRAP)
            forceNextFrame = false
            lastFrameHash = frameHash
            lastSentAtMs = now
            onFrame(encoded, w, h)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Frame capture failed: ${e.javaClass.simpleName}")
        } finally {
            image.close()
        }
    }

    private fun sampleHash(bmp: Bitmap): Long {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return 0L
        var hash = 1125899906842597L
        val stepX = maxOf(1, w / 16)
        val stepY = maxOf(1, h / 16)
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                hash = hash * 31L + bmp.getPixel(x, y).toLong()
                x += stepX
            }
            y += stepY
        }
        return hash
    }

    private fun teardownDisplayAndReader() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { imageReader?.close() }
        imageReader = null
    }

    override fun close() {
        if (closed.getAndSet(true)) return
        handler.post {
            teardownDisplayAndReader()
            runCatching { projection?.unregisterCallback(projectionCallback) }
            runCatching { projection?.stop() }
            projection = null
            thread.quitSafely()
        }
    }

    companion object {
        private const val TAG = "MouseScreenCapturer"
        private const val MAX_LONG_EDGE = 512
        private const val MIN_CHANGE_INTERVAL_MS = 600L
        private const val HEARTBEAT_INTERVAL_MS = 4000L
        private const val JPEG_QUALITY = 50

        fun computeCaptureSize(screenWidth: Int, screenHeight: Int): Pair<Int, Int> {
            val w = screenWidth.coerceAtLeast(1)
            val h = screenHeight.coerceAtLeast(1)
            val longEdge = maxOf(w, h)
            val scale = if (longEdge > MAX_LONG_EDGE) MAX_LONG_EDGE.toFloat() / longEdge else 1f
            val targetW = ((w * scale).toInt() and 0xFFFFFFFE.toInt()).coerceAtLeast(2)
            val targetH = ((h * scale).toInt() and 0xFFFFFFFE.toInt()).coerceAtLeast(2)
            return targetW to targetH
        }
    }
}
