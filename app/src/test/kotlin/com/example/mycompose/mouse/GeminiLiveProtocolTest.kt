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
                    "draw_strokes",
                    "draw_shape",
                    "copy_visible_drawing",
                    "tic_tac_toe_move",
                    "start_teaching",
                    "finish_teaching",
                    "mimic_task",
                    "execute_autonomous_goal",
                    "batch_actions",
                    "wait_ms",
                    "wait_for_ui",
                    "read_clipboard",
                    "set_clipboard",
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

        val fastTap = GeminiLiveProtocol.ToolCallRequest(
            id = "ok7",
            name = "tap",
            args = JSONObject().put("x", 300).put("y", 400).put("fast", true),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.Tap(300, 400, null, fast = true),
            GeminiLiveProtocol.parseAndValidateToolCall(fastTap).getOrThrow(),
        )

        val drawStrokesObj = GeminiLiveProtocol.ToolCallRequest(
            id = "ok8",
            name = "draw_strokes",
            args = JSONObject()
                .put(
                    "strokes",
                    JSONArray()
                        .put(
                            JSONArray()
                                .put(JSONObject().put("x", 400).put("y", 300))
                                .put(JSONObject().put("x", 500).put("y", 350))
                                .put(JSONObject().put("x", 600).put("y", 300)),
                        )
                        .put(
                            JSONArray()
                                .put(JSONArray().put(450).put(400))
                                .put(JSONArray().put(550).put(400)),
                        ),
                )
                .put("pause_between_ms", 40),
        )
        val parsedDraw = GeminiLiveProtocol.parseAndValidateToolCall(drawStrokesObj).getOrThrow()
            as GeminiLiveProtocol.ValidatedAction.DrawStrokes
        assertEquals(2, parsedDraw.strokes.size)
        assertEquals(3, parsedDraw.strokes[0].size)
        assertEquals(400 to 300, parsedDraw.strokes[0][0])
        assertEquals(450 to 400, parsedDraw.strokes[1][0])
        assertEquals(40L, parsedDraw.pauseBetweenMs)

        val badDraw = GeminiLiveProtocol.ToolCallRequest(
            id = "bad_draw",
            name = "draw_strokes",
            args = JSONObject().put("strokes", JSONArray()),
        )
        assertTrue(GeminiLiveProtocol.parseAndValidateToolCall(badDraw).isFailure)

        val batchReq = GeminiLiveProtocol.ToolCallRequest(
            id = "ok9",
            name = "batch_actions",
            args = JSONObject().put(
                "steps",
                JSONArray()
                    .put(JSONObject().put("action", "tap").put("x", 100).put("y", 200))
                    .put(JSONObject().put("action", "wait").put("duration_ms", 120))
                    .put(
                        JSONObject()
                            .put("action", "swipe")
                            .put("from_x", 500)
                            .put("from_y", 700)
                            .put("to_x", 500)
                            .put("to_y", 300)
                            .put("duration_ms", 80),
                    ),
            ),
        )
        val parsedBatch = GeminiLiveProtocol.parseAndValidateToolCall(batchReq).getOrThrow()
            as GeminiLiveProtocol.ValidatedAction.BatchActions
        assertEquals(3, parsedBatch.steps.size)
        assertEquals(GeminiLiveProtocol.ValidatedAction.BatchStep.Tap(100, 200), parsedBatch.steps[0])

        val waitReq = GeminiLiveProtocol.ToolCallRequest(
            id = "ok10",
            name = "wait_ms",
            args = JSONObject().put("duration_ms", 900),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.WaitMs(900L),
            GeminiLiveProtocol.parseAndValidateToolCall(waitReq).getOrThrow(),
        )

        val shapeReq = GeminiLiveProtocol.ToolCallRequest(
            id = "ok11",
            name = "draw_shape",
            args = JSONObject().put("shape", "billi").put("cx", 500).put("cy", 520).put("size", 320),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.DrawShape("cat", 500, 520, 320, null),
            GeminiLiveProtocol.parseAndValidateToolCall(shapeReq).getOrThrow(),
        )

        val waitUiReq = GeminiLiveProtocol.ToolCallRequest(
            id = "ok12",
            name = "wait_for_ui",
            args = JSONObject().put("appear_text", "Save").put("disappear_text", "Removing").put("timeout_ms", 8000),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.WaitForUi("Save", "Removing", 8000L),
            GeminiLiveProtocol.parseAndValidateToolCall(waitUiReq).getOrThrow(),
        )

        val clipSet = GeminiLiveProtocol.ToolCallRequest(
            id = "ok13",
            name = "set_clipboard",
            args = JSONObject().put("text", "hello nexusnav"),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.SetClipboard("hello nexusnav"),
            GeminiLiveProtocol.parseAndValidateToolCall(clipSet).getOrThrow(),
        )

        val splitKey = GeminiLiveProtocol.ToolCallRequest(
            id = "ok14",
            name = "press_key",
            args = JSONObject().put("key", "split_screen"),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.PressKey("split_screen", null),
            GeminiLiveProtocol.parseAndValidateToolCall(splitKey).getOrThrow(),
        )

        val copyDrawReq = GeminiLiveProtocol.ToolCallRequest(
            id = "ok15",
            name = "copy_visible_drawing",
            args = JSONObject()
                .put("src_left", 100)
                .put("src_top", 100)
                .put("src_right", 900)
                .put("src_bottom", 480)
                .put("save_as_title", "My Tree"),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.CopyVisibleDrawing(
                100, 100, 900, 480,
                120, 220, 880, 840,
                "My Tree", true, null,
            ),
            GeminiLiveProtocol.parseAndValidateToolCall(copyDrawReq).getOrThrow(),
        )

        val tttReq = GeminiLiveProtocol.ToolCallRequest(
            id = "ok16",
            name = "tic_tac_toe_move",
            args = JSONObject().put("ai_mark", "X").put("board", "OO       ").put("action_mode", "draw"),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.TicTacToeMove('X', "OO       ", "draw", null, null, null, null, null),
            GeminiLiveProtocol.parseAndValidateToolCall(tttReq).getOrThrow(),
        )

        val teachStart = GeminiLiveProtocol.ToolCallRequest(
            id = "ok17",
            name = "start_teaching",
            args = JSONObject().put("title", "Cat Sketch").put("mode", "draw"),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.StartTeaching("Cat Sketch", "draw"),
            GeminiLiveProtocol.parseAndValidateToolCall(teachStart).getOrThrow(),
        )

        val mimicReq = GeminiLiveProtocol.ToolCallRequest(
            id = "ok18",
            name = "mimic_task",
            args = JSONObject().put("title", "Cat Sketch"),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.MimicTask("Cat Sketch", null, null, null, null, null),
            GeminiLiveProtocol.parseAndValidateToolCall(mimicReq).getOrThrow(),
        )

        val autoGoalReq = GeminiLiveProtocol.ToolCallRequest(
            id = "ok19",
            name = "execute_autonomous_goal",
            args = JSONObject()
                .put("goal", "Open Settings and enable Dark theme")
                .put("max_steps", 14)
                .put("save_as_title", "Enable Dark Theme"),
        )
        assertEquals(
            GeminiLiveProtocol.ValidatedAction.ExecuteAutonomousGoal(
                "Open Settings and enable Dark theme",
                14,
                "Enable Dark Theme",
            ),
            GeminiLiveProtocol.parseAndValidateToolCall(autoGoalReq).getOrThrow(),
        )
    }
}
