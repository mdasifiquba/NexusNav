package com.example.mycompose.mouse

import com.example.mycompose.mouse.live.GeminiLiveProtocol
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveProtocolTest {

    @Test
    fun setupPayloadContainsModelAudioTranscriptionSystemAndTools() {
        val setupMsg = GeminiLiveProtocol.buildSetupMessage(
            GeminiLiveProtocol.SetupOptions(
                modelId = "gemini-2.5-flash-native-audio-preview-12-2025",
                customSystemPrompt = "Be concise",
                languageHint = "Hindi",
                savedRoutinesSummary = "- Morning Brief: Open Gmail and read subjects",
                memoryNotes = "Prefer Chrome",
                activeRoutinePrompt = "Morning Brief: Open Gmail and read subjects",
            ),
        )
        val setup = setupMsg.getJSONObject("setup")
        assertEquals("models/gemini-2.5-flash-native-audio-preview-12-2025", setup.getString("model"))

        val genConfig = setup.getJSONObject("generationConfig")
        assertEquals("AUDIO", genConfig.getJSONArray("responseModalities").getString(0))
        assertEquals(0, genConfig.getJSONObject("thinkingConfig").getInt("thinkingBudget"))
        assertTrue(setup.has("inputAudioTranscription"))
        assertTrue(setup.has("outputAudioTranscription"))
        val vad = setup.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection")
        assertEquals("START_SENSITIVITY_HIGH", vad.getString("startOfSpeechSensitivity"))
        assertEquals(95, vad.getInt("silenceDurationMs"))
        assertEquals(120, vad.getInt("prefixPaddingMs"))

        val noiseSafeSetup = GeminiLiveProtocol.buildSetupMessage(
            GeminiLiveProtocol.SetupOptions(
                modelId = "gemini-2.5-flash-native-audio-preview-12-2025",
                vadIgnoreRoomNoise = true,
            ),
        ).getJSONObject("setup")
        val noiseSafeVad = noiseSafeSetup.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection")
        assertEquals("START_SENSITIVITY_LOW", noiseSafeVad.getString("startOfSpeechSensitivity"))

        val sysText = setup.getJSONObject("systemInstruction")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertTrue(sysText.contains("Hindi"))
        assertTrue(sysText.contains("Be concise"))
        assertTrue(sysText.contains("Morning Brief"))
        assertTrue(sysText.contains("Prefer Chrome"))

        val autoLangSys = noiseSafeSetup.getJSONObject("systemInstruction")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertTrue(autoLangSys.contains("EXACT language"))
        assertTrue(autoLangSys.contains("Hindi"))

        val decls = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        val names = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }.toSet()
        assertTrue(
            names.containsAll(
                listOf(
                    "get_screen_elements",
                    "read_screen_text",
                    "find_and_tap",
                    "tap_element",
                    "open_app",
                    "google_search",
                    "tap",
                    "long_press",
                    "swipe",
                    "scroll",
                    "start_auto_scroll",
                    "stop_auto_scroll",
                    "type_text",
                    "press_key",
                    "draw_annotation",
                    "clear_annotations",
                    "end_session",
                ),
            ),
        )
    }

    @Test
    fun realtimeInputAndToolResponseFormatCorrectly() {
        val audioMsg = GeminiLiveProtocol.buildAudioRealtimeInput("AAAA")
        val audioChunk = audioMsg.getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", audioChunk.getString("mimeType"))
        assertEquals("AAAA", audioChunk.getString("data"))

        val imgMsg = GeminiLiveProtocol.buildImageRealtimeInput("JPEGDATA")
        val imgChunk = imgMsg.getJSONObject("realtimeInput").getJSONObject("video")
        assertEquals("image/jpeg", imgChunk.getString("mimeType"))
        assertEquals("JPEGDATA", imgChunk.getString("data"))

        val toolResp = GeminiLiveProtocol.buildToolResponse(
            callId = "call_1",
            name = "tap",
            success = true,
            message = "Tapped",
            generation = 7L,
            screenWidth = 1080,
            screenHeight = 2400,
            focusedApp = "com.android.settings",
            uiElementsSummary = "#1 btn \"Search\" @(500,120)",
        )
        val fnResp = toolResp.getJSONObject("toolResponse")
            .getJSONArray("functionResponses")
            .getJSONObject(0)
        assertEquals("call_1", fnResp.getString("id"))
        assertEquals("tap", fnResp.getString("name"))
        val body = fnResp.getJSONObject("response")
        assertEquals(true, body.getBoolean("success"))
        assertEquals(7L, body.getLong("generation"))
        assertEquals(1080, body.getInt("screen_width"))
        assertEquals(2400, body.getInt("screen_height"))
        assertEquals("#1 btn \"Search\" @(500,120)", body.getString("ui_elements"))
    }

    @Test
    fun parsesServerContentInterruptedAndToolCalls() {
        val serverMsg = JSONObject().apply {
            put(
                "serverContent",
                JSONObject()
                    .put("interrupted", true)
                    .put("inputTranscription", JSONObject().put("text", "Settings kholo"))
                    .put("outputTranscription", JSONObject().put("text", "Opening Settings"))
                    .put(
                        "modelTurn",
                        JSONObject().put(
                            "parts",
                            JSONArray().put(
                                JSONObject().put(
                                    "inlineData",
                                    JSONObject()
                                        .put("mimeType", "audio/pcm;rate=24000")
                                        .put("data", "PCM24K"),
                                ),
                            ),
                        ),
                    ),
            )
            put(
                "toolCall",
                JSONObject().put(
                    "functionCalls",
                    JSONArray().put(
                        JSONObject()
                            .put("id", "c1")
                            .put("name", "tap")
                            .put("args", JSONObject().put("x", 450).put("y", 720).put("generation", 3)),
                    ),
                ),
            )
        }.toString()

        val events = GeminiLiveProtocol.parseServerMessage(serverMsg)
        assertTrue(events.any { it is GeminiLiveProtocol.ServerEvent.Interrupted })
        assertTrue(events.any { it is GeminiLiveProtocol.ServerEvent.InputTranscription && it.text == "Settings kholo" })
        assertTrue(events.any { it is GeminiLiveProtocol.ServerEvent.OutputTranscription && it.text == "Opening Settings" })
        assertTrue(events.any { it is GeminiLiveProtocol.ServerEvent.AudioChunk && it.pcmBase64 == "PCM24K" })
        val calls = events.filterIsInstance<GeminiLiveProtocol.ServerEvent.ToolCalls>().first().calls
        assertEquals(1, calls.size)
        val parsedAction = GeminiLiveProtocol.parseAndValidateToolCall(calls.first()).getOrThrow()
        assertEquals(GeminiLiveProtocol.ValidatedAction.Tap(450, 720, 3L), parsedAction)
    }

    @Test
    fun rejectsInvalidOrOutOfBoundsToolCalls() {
        val badTap = GeminiLiveProtocol.ToolCallRequest(
            id = "bad1",
            name = "tap",
            args = JSONObject().put("x", 1200).put("y", 500),
        )
        assertTrue(GeminiLiveProtocol.parseAndValidateToolCall(badTap).isFailure)

        val badKey = GeminiLiveProtocol.ToolCallRequest(
            id = "bad2",
            name = "press_key",
            args = JSONObject().put("key", "power"),
        )
        assertTrue(GeminiLiveProtocol.parseAndValidateToolCall(badKey).isFailure)

        val badScroll = GeminiLiveProtocol.ToolCallRequest(
            id = "bad3",
            name = "scroll",
            args = JSONObject().put("direction", "diagonal"),
        )
        assertTrue(GeminiLiveProtocol.parseAndValidateToolCall(badScroll).isFailure)

        val emptyType = GeminiLiveProtocol.ToolCallRequest(
            id = "bad4",
            name = "type_text",
            args = JSONObject().put("text", ""),
        )
        assertTrue(GeminiLiveProtocol.parseAndValidateToolCall(emptyType).isFailure)

        val unknownTool = GeminiLiveProtocol.ToolCallRequest(
            id = "bad5",
            name = "shell_exec",
            args = JSONObject(),
        )
        assertTrue(GeminiLiveProtocol.parseAndValidateToolCall(unknownTool).isFailure)

        val validOpenApp = GeminiLiveProtocol.ToolCallRequest(
            id = "ok1",
            name = "open_app",
            args = JSONObject().put("name", "Files"),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.OpenApp("Files"),
            GeminiLiveProtocol.parseAndValidateToolCall(validOpenApp).getOrThrow(),
        )

        val validSearch = GeminiLiveProtocol.ToolCallRequest(
            id = "ok2",
            name = "google_search",
            args = JSONObject().put("query", "weather today"),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.GoogleSearch("weather today"),
            GeminiLiveProtocol.parseAndValidateToolCall(validSearch).getOrThrow(),
        )

        val validTapEl = GeminiLiveProtocol.ToolCallRequest(
            id = "ok3",
            name = "tap_element",
            args = JSONObject().put("index", 4).put("generation", 2),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.TapElement(4, 2L),
            GeminiLiveProtocol.parseAndValidateToolCall(validTapEl).getOrThrow(),
        )

        val validType = GeminiLiveProtocol.ToolCallRequest(
            id = "ok4",
            name = "type_text",
            args = JSONObject().put("text", "mouse").put("submit", true).put("element_index", 3),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.TypeText("mouse", true, 3, null),
            GeminiLiveProtocol.parseAndValidateToolCall(validType).getOrThrow(),
        )

        val validFindTap = GeminiLiveProtocol.ToolCallRequest(
            id = "ok5",
            name = "find_and_tap",
            args = JSONObject().put("text", "Download").put("max_scrolls", 3),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.FindAndTap("Download", 3, null),
            GeminiLiveProtocol.parseAndValidateToolCall(validFindTap).getOrThrow(),
        )

        val validRead = GeminiLiveProtocol.ToolCallRequest(
            id = "ok6",
            name = "read_screen_text",
            args = JSONObject(),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.ReadScreenText,
            GeminiLiveProtocol.parseAndValidateToolCall(validRead).getOrThrow(),
        )
    }
}
