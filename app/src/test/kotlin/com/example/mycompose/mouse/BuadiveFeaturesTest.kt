package com.example.mycompose.mouse

import com.example.mycompose.mouse.accessibility.ShapeGenerator
import com.example.mycompose.mouse.live.GeminiLiveProtocol
import com.example.mycompose.mouse.live.HttpVisionAgentClient
import com.example.mycompose.mouse.live.LocalCommandRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuadiveFeaturesTest {

    @Test
    fun localCommandRouterDetectsHindiAndEnglishFastIntents() {
        val apps = listOf("PicsArt", "YouTube", "Chrome", "WhatsApp")

        val openPicsArt = LocalCommandRouter.detectFastIntent("PicsArt kholo aur ek photo edit karo", apps)
        assertEquals(LocalCommandRouter.LocalIntent.OpenAppFast("PicsArt", hasTrailingClause = true), openPicsArt)

        val openYt = LocalCommandRouter.detectFastIntent("hey NexusNav open YouTube", apps)
        assertEquals(LocalCommandRouter.LocalIntent.OpenAppFast("YouTube", hasTrailingClause = false), openYt)

        val stopHindi = LocalCommandRouter.detectFastIntent("arey ruko band karo", apps)
        assertTrue(stopHindi is LocalCommandRouter.LocalIntent.StopRun)

        val devanagariOpen = LocalCommandRouter.detectFastIntent("पिक्सआर्ट खोलो और बैकग्राउंड हटाओ", apps)
        assertEquals(LocalCommandRouter.LocalIntent.OpenAppFast("PicsArt", hasTrailingClause = true), devanagariOpen)

        val devanagariStop = LocalCommandRouter.detectFastIntent("अरे रुको बंद करो", apps)
        assertTrue(devanagariStop is LocalCommandRouter.LocalIntent.StopRun)

        assertNull(LocalCommandRouter.detectFastIntent("draw a cute cat on my board", apps))
    }

    @Test
    fun shapeGeneratorBuildsValidNormalizedOutlines() {
        val cat = ShapeGenerator.generate("cat", 500, 520, 320)
        assertNotNull(cat)
        assertTrue(cat!!.strokes.size >= 8)
        assertTrue(cat.strokes.any { it.smooth } && cat.strokes.any { !it.smooth })
        assertTrue(cat.strokes.flatMap { it.points }.all { (x, y) ->
            x in 0..GeminiLiveProtocol.NORMALIZED_MAX && y in 0..GeminiLiveProtocol.NORMALIZED_MAX
        })

        val house = ShapeGenerator.generate("ghar", 500, 500, 300)
        assertNotNull(house)
        assertTrue(house!!.strokes.all { !it.smooth })
        assertEquals(5, house.strokes.size)
    }

    @Test
    fun httpVisionClientParsesWrappedJsonDecisions() {
        val raw = """
            Here is the next action:
            ```json
            {"thought":"Tap Remove BG","steps":[{"tool":"tap","args":{"x":420,"y":880,"fast":true}},{"tool":"wait_for_ui","args":{"appear_text":"Save","timeout_ms":7000}}]}
            ```
        """.trimIndent()
        val parsed = HttpVisionAgentClient.parseDecisionJson(raw, turnIndex = 2)
        assertTrue(parsed is HttpVisionAgentClient.Decision.Batch)
        val batch = parsed as HttpVisionAgentClient.Decision.Batch
        assertEquals("Tap Remove BG", batch.thought)
        assertEquals(2, batch.calls.size)
        assertEquals("wait_for_ui", batch.calls[1].name)

        val done = HttpVisionAgentClient.parseDecisionJson("""{"done":"Photo saved"}""", turnIndex = 3)
        assertEquals(HttpVisionAgentClient.Decision.Done("Photo saved"), done)
    }
}
