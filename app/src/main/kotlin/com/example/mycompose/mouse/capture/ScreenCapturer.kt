package com.example.mycompose.mouse.capture

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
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
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Captures downscaled JPEG screen frames from MediaProjection + VirtualDisplay + ImageReader.
 * Ignores the top animated overlay pill and tiny cursor sway so idle overlay animations never
 * flood the WebSocket with redundant frames, and yields bandwidth while the user is speaking.
 */
class ScreenCapturer(
    private val context: Context,
    private val resultCode: Int,
    private val projectionData: Intent,
    initialWidth: Int,
    initialHeight: Int,
    private val densityDpi: Int,
    private val isUserSpeaking: () -> Boolean = { false },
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
    private var lastSamples: IntArray? = null
    private val frameSequence = AtomicLong(0L)
    private val frameLock = Object()

    @Volatile
    private var cachedLatestJpeg: String? = null
    @Volatile
    private var cachedLatestWidth: Int = 0
    @Volatile
    private var cachedLatestHeight: Int = 0
    @Volatile
    private var cachedUnflushed: Boolean = false
    private val bitmapLock = Object()
    private var cachedHighResBitmap: Bitmap? = null

    fun currentFrameSequence(): Long = frameSequence.get()

    fun latestFrameBase64(): String? = cachedLatestJpeg

    fun latestHighResBitmapCopy(): Bitmap? {
        synchronized(bitmapLock) {
            val bmp = cachedHighResBitmap ?: return null
            if (bmp.isRecycled) return null
            return runCatching { bmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        }
    }

    /**
     * Waits up to [timeoutMs] for a frame newer than [afterSequence] to be encoded and emitted.
     * Returns true if a fresh frame was sent before timeout.
     */
    fun awaitNextFrame(afterSequence: Long, timeoutMs: Long): Boolean {
        if (closed.get() || timeoutMs <= 0L) return false
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        synchronized(frameLock) {
            while (!closed.get() && frameSequence.get() <= afterSequence) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0L) return false
                runCatching { frameLock.wait(remaining) }
            }
            return frameSequence.get() > afterSequence
        }
    }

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
            lastSamples = null
            forceNextFrame = true
            teardownDisplayAndReader()
            createSurface(w, h)
        }
    }

    fun requestImmediateFrame(delayMs: Long = 0L) {
        if (closed.get()) return
        val trigger = {
            if (!closed.get()) {
                val pendingJpeg = cachedLatestJpeg
                if (cachedUnflushed && pendingJpeg != null) {
                    cachedUnflushed = false
                    forceNextFrame = false
                    lastSentAtMs = SystemClock.elapsedRealtime()
                    onFrame(pendingJpeg, cachedLatestWidth, cachedLatestHeight)
                    synchronized(frameLock) {
                        frameSequence.incrementAndGet()
                        frameLock.notifyAll()
                    }
                } else {
                    forceNextFrame = true
                    lastSentAtMs = 0L
                }
            }
        }
        if (delayMs <= 0L) {
            handler.post(trigger)
        } else {
            handler.postDelayed(trigger, delayMs)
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
            val throttled = !forced && (isUserSpeaking() || (now - lastSentAtMs < MIN_CHANGE_INTERVAL_MS))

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

            val currentSamples = sampleGrid(cropped)
            val changed = hasSignificantChange(lastSamples, currentSamples)
            val heartbeatDue = now - lastSentAtMs >= HEARTBEAT_INTERVAL_MS

            // Always refresh the on-device high-res snapshot when pixels change or frame is forced
            // so See & Trace and Tic-Tac-Toe read crisp screen details even while user is speaking.
            if (forced || changed) {
                val hiCopy = runCatching { cropped.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                if (hiCopy != null) {
                    synchronized(bitmapLock) {
                        val old = cachedHighResBitmap
                        cachedHighResBitmap = hiCopy
                        if (old != null && old !== hiCopy && !old.isRecycled) {
                            old.recycle()
                        }
                    }
                }
            }

            if (!forced && !changed && !heartbeatDue) {
                cropped.recycle()
                return
            }

            val (wsW, wsH) = computeScaledSize(cropped.width, cropped.height, WS_MAX_LONG_EDGE)
            val wsBitmap = if (wsW != cropped.width || wsH != cropped.height) {
                Bitmap.createScaledBitmap(cropped, wsW, wsH, true).also {
                    cropped.recycle()
                }
            } else {
                cropped
            }

            jpegBuffer.reset()
            wsBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, jpegBuffer)
            val w = wsBitmap.width
            val h = wsBitmap.height
            wsBitmap.recycle()

            val encoded = Base64.encodeToString(jpegBuffer.toByteArray(), Base64.NO_WRAP)
            cachedLatestJpeg = encoded
            cachedLatestWidth = w
            cachedLatestHeight = h
            lastSamples = currentSamples

            if (throttled) {
                // Keep fresh compressed frame cached so requestImmediateFrame() flushes it immediately.
                cachedUnflushed = true
                return
            }

            cachedUnflushed = false
            forceNextFrame = false
            lastSentAtMs = now
            onFrame(encoded, w, h)
            synchronized(frameLock) {
                frameSequence.incrementAndGet()
                frameLock.notifyAll()
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Frame capture failed: ${e.javaClass.simpleName}")
        } finally {
            image.close()
        }
    }

    private fun sampleGrid(bmp: Bitmap): IntArray {
        val w = bmp.width
        val h = bmp.height
        val out = IntArray(GRID_COLS * GRID_ROWS)
        if (w <= 0 || h <= 0) return out
        val topStart = (h * 0.06f).toInt()
        val bottomEnd = (h * 0.96f).toInt().coerceAtLeast(topStart + 1)
        val spanY = (bottomEnd - topStart).coerceAtLeast(1)
        var idx = 0
        for (ry in 0 until GRID_ROWS) {
            val y = (topStart + ((ry + 0.5f) / GRID_ROWS) * spanY).toInt().coerceIn(0, h - 1)
            for (rx in 0 until GRID_COLS) {
                val x = (((rx + 0.5f) / GRID_COLS) * w).toInt().coerceIn(0, w - 1)
                val px = bmp.getPixel(x, y)
                // Compute fast luma 0..255
                out[idx++] = (Color.red(px) * 3 + Color.green(px) * 6 + Color.blue(px)) / 10
            }
        }
        return out
    }

    private fun hasSignificantChange(prev: IntArray?, curr: IntArray): Boolean {
        if (prev == null || prev.size != curr.size) return true
        var changedPoints = 0
        for (i in curr.indices) {
            if (abs(curr[i] - prev[i]) > LUMA_DELTA_THRESHOLD) {
                changedPoints++
                if (changedPoints >= MIN_CHANGED_GRID_POINTS) return true
            }
        }
        return false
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
        synchronized(frameLock) {
            frameLock.notifyAll()
        }
        synchronized(bitmapLock) {
            cachedHighResBitmap?.let { if (!it.isRecycled) it.recycle() }
            cachedHighResBitmap = null
        }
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
        private const val MAX_LONG_EDGE = 896
        private const val WS_MAX_LONG_EDGE = 448
        private const val MIN_CHANGE_INTERVAL_MS = 600L
        private const val HEARTBEAT_INTERVAL_MS = 4500L
        private const val JPEG_QUALITY = 42
        private const val GRID_COLS = 10
        private const val GRID_ROWS = 10
        private const val LUMA_DELTA_THRESHOLD = 10
        // Ignore 1 cell changed by tiny cursor idle sway
        private const val MIN_CHANGED_GRID_POINTS = 2

        fun computeCaptureSize(screenWidth: Int, screenHeight: Int): Pair<Int, Int> =
            computeScaledSize(screenWidth, screenHeight, MAX_LONG_EDGE)

        fun computeScaledSize(screenWidth: Int, screenHeight: Int, maxEdge: Int): Pair<Int, Int> {
            val w = screenWidth.coerceAtLeast(1)
            val h = screenHeight.coerceAtLeast(1)
            val longEdge = maxOf(w, h)
            val scale = if (longEdge > maxEdge) maxEdge.toFloat() / longEdge else 1f
            val targetW = ((w * scale).toInt() and 0xFFFFFFFE.toInt()).coerceAtLeast(2)
            val targetH = ((h * scale).toInt() and 0xFFFFFFFE.toInt()).coerceAtLeast(2)
            return targetW to targetH
        }
    }
}
