package com.example.mycompose.mouse

import com.example.mycompose.mouse.accessibility.SafetyGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyGuardTest {

    @Test
    fun normalizedCoordinatesMapAndRejectOutOfBounds() {
        val center = SafetyGuard.mapNormalized(500, 500, 1080, 2400)
        assertNotNull(center)
        assertEquals(539.5f, center!!.x, 0.5f)
        assertEquals(1199.5f, center.y, 0.5f)

        val topLeft = SafetyGuard.mapNormalized(0, 0, 1080, 2400)
        assertEquals(0f, topLeft!!.x, 0.01f)
        assertEquals(0f, topLeft.y, 0.01f)

        val bottomRight = SafetyGuard.mapNormalized(1000, 1000, 1080, 2400)
        assertEquals(1079f, bottomRight!!.x, 0.01f)
        assertEquals(2399f, bottomRight.y, 0.01f)

        assertNull(SafetyGuard.mapNormalized(-1, 500, 1080, 2400))
        assertNull(SafetyGuard.mapNormalized(1001, 500, 1080, 2400))
        assertNull(SafetyGuard.mapNormalized(500, 1001, 1080, 2400))
        assertNull(SafetyGuard.mapNormalized(500, 500, 0, 2400))
    }

    @Test
    fun framePixelCoordinatesMapAndRejectOutOfBounds() {
        val mapped = SafetyGuard.mapFramePixel(240, 500, 480, 1000, 1080, 2400)
        assertNotNull(mapped)
        assertEquals(540f, mapped!!.x, 0.1f)
        assertEquals(1200f, mapped.y, 0.1f)

        assertNull(SafetyGuard.mapFramePixel(480, 100, 480, 1000, 1080, 2400))
        assertNull(SafetyGuard.mapFramePixel(-1, 100, 480, 1000, 1080, 2400))
    }

    @Test
    fun generationIncrementsOnTouchWindowAndOrientationAndRejectsStaleActions() {
        val guard = SafetyGuard()
        assertFalse(guard.isGenerationValid(null))

        guard.updateScreenSize(1080, 2400)
        assertTrue(guard.updateTarget(safe = true, windowId = 10, packageName = "com.example.target"))
        val gen1 = guard.captureGeneration()
        assertTrue(gen1 > 0L)
        assertTrue(guard.isGenerationValid(gen1))

        // User touches the screen -> generation increments, stale gen1 is rejected
        val gen2 = guard.onUserTouch()
        assertTrue(gen2 > gen1)
        assertFalse(guard.isGenerationValid(gen1))
        assertTrue(guard.isGenerationValid(gen2))

        // Window focus changes -> generation increments, stale gen2 is rejected
        assertTrue(guard.updateTarget(safe = true, windowId = 11, packageName = "com.example.other"))
        val gen3 = guard.captureGeneration()
        assertTrue(gen3 > gen2)
        assertFalse(guard.isGenerationValid(gen2))
        assertTrue(guard.isGenerationValid(gen3))

        // Orientation / resolution changes -> generation increments, stale gen3 is rejected
        assertTrue(guard.updateScreenSize(2400, 1080))
        val gen4 = guard.captureGeneration()
        assertTrue(gen4 > gen3)
        assertFalse(guard.isGenerationValid(gen3))
        assertTrue(guard.isGenerationValid(gen4))

        // Unsafe / locked target -> invalidates all actions
        assertTrue(guard.updateTarget(safe = false))
        assertFalse(guard.isGenerationValid(null))
        assertFalse(guard.isGenerationValid(gen4))
    }

    @Test
    fun deduplicatesRepeatedToolCallIds() {
        val guard = SafetyGuard()
        assertTrue(guard.markCallIdIfNew("call_1"))
        assertFalse(guard.markCallIdIfNew("call_1"))
        assertTrue(guard.markCallIdIfNew("call_2"))
        guard.reset()
        assertTrue(guard.markCallIdIfNew("call_1"))
    }
}
