package com.example.mycompose.mouse.accessibility

import com.example.mycompose.mouse.live.GeminiLiveProtocol

/**
 * Pure JVM-testable safety state and coordinate mapping for shared human + AI device control.
 * Any user touch, focused window change, or screen geometry change bumps [generation]
 * so stale AI tool calls targeting an older frame are rejected.
 */
class SafetyGuard {

    data class ScreenPoint(val x: Float, val y: Float)

    @Volatile
    var generation: Long = -1L
        private set

    @Volatile
    var screenWidth: Int = 0
        private set

    @Volatile
    var screenHeight: Int = 0
        private set

    @Volatile
    var focusedWindowId: Int = -1
        private set

    @Volatile
    var focusedPackage: String? = null
        private set

    @Volatile
    var hasSafeTarget: Boolean = false
        private set

    private var serial: Long = 0L
    private val seenCallIds = ArrayDeque<String>(64)

    @Synchronized
    fun reset() {
        serial = 0L
        generation = -1L
        screenWidth = 0
        screenHeight = 0
        focusedWindowId = -1
        focusedPackage = null
        hasSafeTarget = false
        seenCallIds.clear()
    }

    /**
     * Deduplicates tool call IDs (BUADive execution-gate invariant) so streamed or
     * retried tool calls are never executed twice.
     */
    @Synchronized
    fun markCallIdIfNew(callId: String): Boolean {
        if (callId.isBlank()) return true
        if (seenCallIds.contains(callId)) return false
        if (seenCallIds.size >= 64) {
            seenCallIds.removeFirst()
        }
        seenCallIds.addLast(callId)
        return true
    }

    @Synchronized
    fun updateScreenSize(width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        if (screenWidth == width && screenHeight == height) return false
        screenWidth = width
        screenHeight = height
        if (hasSafeTarget) {
            generation = ++serial
        }
        return true
    }

    @Synchronized
    fun updateTarget(safe: Boolean, windowId: Int = -1, packageName: String? = null): Boolean {
        val changed = hasSafeTarget != safe || focusedWindowId != windowId || focusedPackage != packageName
        if (!changed) return false
        hasSafeTarget = safe
        focusedWindowId = if (safe) windowId else -1
        focusedPackage = if (safe) packageName else null
        generation = if (safe) ++serial else -1L
        return true
    }

    @Synchronized
    fun onUserTouch(): Long {
        if (!hasSafeTarget) {
            generation = -1L
            return generation
        }
        generation = ++serial
        return generation
    }

    @Synchronized
    fun captureGeneration(): Long = generation

    @Synchronized
    fun isGenerationValid(expectedGeneration: Long?): Boolean {
        if (!hasSafeTarget || generation <= 0L) return false
        if (expectedGeneration == null) return true
        return expectedGeneration == generation
    }

    companion object {
        /**
         * Maps normalized 0..1000 coordinates to physical screen pixels.
         * Rejects any coordinate outside [0, 1000].
         */
        fun mapNormalized(
            normX: Int,
            normY: Int,
            screenWidth: Int,
            screenHeight: Int,
        ): ScreenPoint? {
            if (screenWidth <= 0 || screenHeight <= 0) return null
            if (normX !in 0..GeminiLiveProtocol.NORMALIZED_MAX ||
                normY !in 0..GeminiLiveProtocol.NORMALIZED_MAX
            ) {
                return null
            }
            val px = (normX.toFloat() / GeminiLiveProtocol.NORMALIZED_MAX) * (screenWidth - 1)
            val py = (normY.toFloat() / GeminiLiveProtocol.NORMALIZED_MAX) * (screenHeight - 1)
            return ScreenPoint(
                x = px.coerceIn(0f, (screenWidth - 1).toFloat()),
                y = py.coerceIn(0f, (screenHeight - 1).toFloat()),
            )
        }

        /**
         * Maps captured frame pixel coordinates to physical screen pixels.
         * Rejects out-of-bounds coordinates relative to the captured frame dimensions.
         */
        fun mapFramePixel(
            frameX: Int,
            frameY: Int,
            frameWidth: Int,
            frameHeight: Int,
            screenWidth: Int,
            screenHeight: Int,
        ): ScreenPoint? {
            if (frameWidth <= 0 || frameHeight <= 0 || screenWidth <= 0 || screenHeight <= 0) return null
            if (frameX !in 0 until frameWidth || frameY !in 0 until frameHeight) return null
            val px = frameX.toFloat() * screenWidth / frameWidth
            val py = frameY.toFloat() * screenHeight / frameHeight
            return ScreenPoint(
                x = px.coerceIn(0f, (screenWidth - 1).toFloat()),
                y = py.coerceIn(0f, (screenHeight - 1).toFloat()),
            )
        }
    }
}
