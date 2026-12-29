package com.example.mycompose.mouse.live

import org.json.JSONArray
import org.json.JSONObject

/**
 * Serialization and parsing for Google Gemini Multimodal Live API (BidiGenerateContent WebSocket).
 * Pure JVM/org.json implementation so protocol formatting and validation are directly unit-testable.
 */
object GeminiLiveProtocol {

    const val WS_BASE_URL =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    const val NORMALIZED_MAX = 1000
    const val INPUT_AUDIO_MIME = "audio/pcm;rate=16000"
    const val OUTPUT_AUDIO_SAMPLE_RATE = 24000

    val VALID_PRESS_KEYS = setOf(
        "back",
        "home",
        "recents",
        "notifications",
        "enter",
        "backspace",
        "split_screen",
        "switch_app",
    )

    val VALID_SCROLL_DIRECTIONS = setOf("up", "down", "left", "right")

    data class SetupOptions(
        val modelId: String,
        val customSystemPrompt: String = "",
        val languageHint: String = "",
        val voiceName: String = "Aoede",
        val personaHint: String = "",
        val savedRoutinesSummary: String = "",
        val memoryNotes: String = "",
        val activeRoutinePrompt: String = "",
        val vadIgnoreRoomNoise: Boolean = false,
    )

    data class ToolCallRequest(
        val id: String,
        val name: String,
        val args: JSONObject,
    )

    sealed class ServerEvent {
        data object SetupComplete : ServerEvent()
        data class AudioChunk(val pcmBase64: String, val mimeType: String) : ServerEvent()
        data class InputTranscription(val text: String) : ServerEvent()
        data class OutputTranscription(val text: String) : ServerEvent()
        data object Interrupted : ServerEvent()
        data object TurnComplete : ServerEvent()
        data class ToolCalls(val calls: List<ToolCallRequest>) : ServerEvent()
        data class Error(val message: String) : ServerEvent()
    }

    sealed class ValidatedAction {
        data class Tap(val x: Int, val y: Int, val generation: Long?, val fast: Boolean = false) : ValidatedAction()
        data class TapElement(val index: Int, val generation: Long?, val fast: Boolean = false) : ValidatedAction()
        data class LongPress(val x: Int, val y: Int, val durationMs: Long, val generation: Long?) : ValidatedAction()
        data class Swipe(
            val fromX: Int,
            val fromY: Int,
            val toX: Int,
            val toY: Int,
            val durationMs: Long,
            val generation: Long?,
            val fast: Boolean = false,
        ) : ValidatedAction()

        sealed class BatchStep {
            data class Tap(val x: Int, val y: Int) : BatchStep()
            data class LongPress(val x: Int, val y: Int, val durationMs: Long) : BatchStep()
            data class Swipe(
                val fromX: Int,
                val fromY: Int,
                val toX: Int,
                val toY: Int,
                val durationMs: Long,
            ) : BatchStep()
            data class Wait(val durationMs: Long) : BatchStep()
        }

        data class BatchActions(val steps: List<BatchStep>, val generation: Long?) : ValidatedAction()
        data class DrawStrokes(
            val strokes: List<List<Pair<Int, Int>>>,
            val strokeDurationMs: Long?,
            val pauseBetweenMs: Long,
            val generation: Long?,
            val smooth: Boolean = true,
        ) : ValidatedAction()
        data class DrawShape(
            val shape: String,
            val cx: Int,
            val cy: Int,
            val size: Int,
            val generation: Long?,
        ) : ValidatedAction()
        data class CopyVisibleDrawing(
            val srcLeft: Int?,
            val srcTop: Int?,
            val srcRight: Int?,
            val srcBottom: Int?,
            val dstLeft: Int,
            val dstTop: Int,
            val dstRight: Int,
            val dstBottom: Int,
            val saveAsTitle: String?,
            val drawNow: Boolean,
            val generation: Long?,
        ) : ValidatedAction()
        data class TicTacToeMove(
            val aiMark: Char,
            val board: String?,
            val actionMode: String,
            val gridLeft: Int?,
            val gridTop: Int?,
            val gridRight: Int?,
            val gridBottom: Int?,
            val generation: Long?,
        ) : ValidatedAction()
        data class StartTeaching(
            val title: String?,
            val mode: String,
        ) : ValidatedAction()
        data class FinishTeaching(
            val title: String?,
        ) : ValidatedAction()
        data class MimicTask(
            val title: String?,
            val dstLeft: Int?,
            val dstTop: Int?,
            val dstRight: Int?,
            val dstBottom: Int?,
            val generation: Long?,
        ) : ValidatedAction()
        data class ExecuteAutonomousGoal(
            val goal: String,
            val maxSteps: Int,
            val saveAsTitle: String?,
        ) : ValidatedAction()
        data class WaitMs(val durationMs: Long) : ValidatedAction()
        data class WaitForUi(
            val appearText: String?,
            val disappearText: String?,
            val timeoutMs: Long,
        ) : ValidatedAction()
        data object ReadClipboard : ValidatedAction()
        data class SetClipboard(val text: String) : ValidatedAction()

        data class Scroll(val direction: String, val distanceRatio: Double, val generation: Long?) : ValidatedAction()
        data class StartAutoScroll(val direction: String, val speed: String) : ValidatedAction()
        data object StopAutoScroll : ValidatedAction()
        data class TypeText(
            val text: String,
            val submit: Boolean,
            val elementIndex: Int?,
            val generation: Long?,
        ) : ValidatedAction()
        data class PressKey(val key: String, val generation: Long?) : ValidatedAction()
        data class OpenApp(val appName: String) : ValidatedAction()
        data class GoogleSearch(val query: String) : ValidatedAction()
        data object GetScreenElements : ValidatedAction()
        data object ReadScreenText : ValidatedAction()
        data class FindAndTap(val text: String, val maxScrolls: Int, val generation: Long?) : ValidatedAction()
        data class DrawAnnotation(
            val kind: String,
            val x: Int,
            val y: Int,
            val radiusOrEndX: Int,
            val endY: Int,
            val label: String,
            val color: String,
        ) : ValidatedAction()

        data object ClearAnnotations : ValidatedAction()
        data class EndSession(val reason: String) : ValidatedAction()
    }

    fun buildEndpointUrl(apiKey: String): String =
        "$WS_BASE_URL?key=${apiKey.trim()}"

    fun normalizeModelName(modelId: String): String {
        val trimmed = modelId.trim()
        return if (trimmed.startsWith("models/")) trimmed else "models/$trimmed"
    }

    fun buildDefaultSystemInstruction(
        customPrompt: String = "",
        languageHint: String = "",
        savedRoutinesSummary: String = "",
        memoryNotes: String = "",
        activeRoutinePrompt: String = "",
        personaHint: String = "",
    ): String {
        val base = buildString {
            append(
                "You are NexusNav, an ultra-fast Android screen & voice agent (coords 0..1000). " +
                    "SPEED: Emit tool calls IMMEDIATELY with ZERO spoken preamble. " +
                    "Single-step: speak 2-4 words ONLY after toolResponse. " +
                    "Multi-step (e.g. WhatsApp messaging, app settings, PicsArt edit, shopping/search): For complex multi-screen app workflows, call execute_autonomous_goal(goal=...) to run a verified step-by-step planner with stuck-recovery; or chain tool calls from fresh screen/ui_elements/user_steering; use wait_for_ui for loading. " +
                    "Games: NEVER tap once and stop—use tap/swipe(fast=true) or batch_actions continuously on fresh frames until stopped. For Tic-Tac-Toe / X-and-O box games, ALWAYS call tic_tac_toe_move so on-device Minimax blocks opponent threats and plays the winning move accurately. " +
                    "Drawing/Smartboard: NEVER use draw_annotation for canvas drawing; tap Pencil/color first. If the user shows ANY reference drawing/image/sketch to copy or recreate, ALWAYS call copy_visible_drawing (never guess complex drawings with draw_strokes or crude presets). Only use draw_shape for simple named presets when no image is shown. " +
                    "Teach & Mimic: When the user wants to teach you a task or drawing to repeat/mimic, call start_teaching (mode='draw' for Teach Pad strokes, 'ui' for app steps), finish_teaching when done, and mimic_task to replay it anytime. " +
                    "Tools: open_app, google_search, tap_element/find_and_tap, tap(x,y), start_auto_scroll/stop_auto_scroll, read_clipboard/set_clipboard, press_key(split_screen/switch_app). " +
                    "Confirm only before deleting data, sending messages, or payments. Stop on user touch.",
            )
            if (languageHint.isNotBlank() && !languageHint.startsWith("Auto", ignoreCase = true)) {
                append(
                    "\nLANGUAGE RULE (STRICT): Always respond in natural ${languageHint.trim()}, " +
                        "even when phone screen labels or tool responses are in English.",
                )
            } else {
                append(
                    "\nLANGUAGE RULE (STRICT): Always reply in the EXACT language the user just spoke. " +
                        "If the user speaks Hindi or Hinglish, ALWAYS speak back in natural conversational Hindi/Hinglish—" +
                        "never switch to English unless the user speaks English, even though screen UI and tool results are in English.",
                )
            }
            if (memoryNotes.isNotBlank()) {
                append("\nSaved user preferences/memory: ").append(memoryNotes.trim())
            }
            if (savedRoutinesSummary.isNotBlank()) {
                append("\nSaved user routines (run when requested by name):\n").append(savedRoutinesSummary.trim())
            }
            if (activeRoutinePrompt.isNotBlank()) {
                append("\nActive routine launched by user for this session: ").append(activeRoutinePrompt.trim())
            }
            if (personaHint.isNotBlank()) {
                append("\n").append(personaHint.trim())
            }
            if (customPrompt.isNotBlank()) {
                append("\nAdditional user instructions: ").append(customPrompt.trim())
            }
        }
        return base
    }

    fun buildSetupMessage(options: SetupOptions): JSONObject {
        val systemText = buildDefaultSystemInstruction(
            customPrompt = options.customSystemPrompt,
            languageHint = options.languageHint,
            savedRoutinesSummary = options.savedRoutinesSummary,
            memoryNotes = options.memoryNotes,
            activeRoutinePrompt = options.activeRoutinePrompt,
            personaHint = options.personaHint,
        )

        val generationConfig = JSONObject().apply {
            put("responseModalities", JSONArray().put("AUDIO"))
            if (options.modelId.contains("2.5", ignoreCase = true)) {
                put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            } else if (options.modelId.contains("3.", ignoreCase = true) ||
                options.modelId.contains("-3-", ignoreCase = true)
            ) {
                put("thinkingConfig", JSONObject().put("thinkingLevel", "MINIMAL"))
            }
            put(
                "speechConfig",
                JSONObject().put(
                    "voiceConfig",
                    JSONObject().put(
                        "prebuiltVoiceConfig",
                        JSONObject().put("voiceName", options.voiceName),
                    ),
                ),
            )
        }

        val startSensitivity = if (options.vadIgnoreRoomNoise) {
            "START_SENSITIVITY_LOW"
        } else {
            "START_SENSITIVITY_HIGH"
        }
        val realtimeInputConfig = JSONObject().put(
            "automaticActivityDetection",
            JSONObject()
                .put("disabled", false)
                .put("startOfSpeechSensitivity", startSensitivity)
                .put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                .put("prefixPaddingMs", 120)
                .put("silenceDurationMs", 95),
        )

        val setup = JSONObject().apply {
            put("model", normalizeModelName(options.modelId))
            put("generationConfig", generationConfig)
            put("realtimeInputConfig", realtimeInputConfig)
            put("inputAudioTranscription", JSONObject())
            put("outputAudioTranscription", JSONObject())
            put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemText)),
                ),
            )
            put(
                "tools",
                JSONArray().put(
                    JSONObject().put("functionDeclarations", buildToolDeclarations()),
                ),
            )
        }

        return JSONObject().put("setup", setup)
    }

    fun buildToolDeclarations(): JSONArray {
        val declarations = JSONArray()

        declarations.put(
            functionDecl(
                name = "get_screen_elements",
                description = "Read the exact list of visible interactive UI elements (#index, role, label, normalized coordinates) on the current screen. Call this before tapping a specific file or button.",
                properties = JSONObject(),
                required = emptyList(),
            ),
        )

        declarations.put(
            functionDecl(
                name = "read_screen_text",
                description = "Extract all readable text visible on the current screen (articles, messages, file names, settings, errors) for accurate reading or summarizing.",
                properties = JSONObject(),
                required = emptyList(),
            ),
        )

        declarations.put(
            functionDecl(
                name = "find_and_tap",
                description = "Find a UI element matching text/label (auto-scrolling down if not immediately visible) and tap its exact center.",
                properties = JSONObject()
                    .put("text", stringProp("Visible label or partial text of the button, file, or item to tap"))
                    .put("max_scrolls", intProp("Max downward scrolls if not visible yet (0..4, default 2)"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = listOf("text"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "tap_element",
                description = "Tap the exact center of UI element #index returned by get_screen_elements or ui_elements.",
                properties = JSONObject()
                    .put("index", intProp("Element #index to tap (1-based)"))
                    .put("fast", boolProp("Set true to skip cursor travel animation for instant tapping"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = listOf("index"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "open_app",
                description = "Launch an installed Android app directly by name (e.g., Chrome, Files, Settings, YouTube, WhatsApp).",
                properties = JSONObject()
                    .put("name", stringProp("App name to open")),
                required = listOf("name"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "google_search",
                description = "Perform a Google web search directly for the given query.",
                properties = JSONObject()
                    .put("query", stringProp("Search query text")),
                required = listOf("query"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "tap",
                description = "Tap at normalized screen coordinates (0..1000). Prefer tap_element when an element index is available, or set fast=true for games and rapid taps.",
                properties = JSONObject()
                    .put("x", intProp("Horizontal coordinate in 0..1000"))
                    .put("y", intProp("Vertical coordinate in 0..1000"))
                    .put("fast", boolProp("Set true for instant tap without cursor animation delay (best for games)"))
                    .put("generation", intProp("Optional frame generation counter to guard against stale screens")),
                required = listOf("x", "y"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "long_press",
                description = "Long-press at normalized screen coordinates (0..1000).",
                properties = JSONObject()
                    .put("x", intProp("Horizontal coordinate in 0..1000"))
                    .put("y", intProp("Vertical coordinate in 0..1000"))
                    .put("duration_ms", intProp("Hold duration in milliseconds (300..2500)"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = listOf("x", "y"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "swipe",
                description = "Swipe from (from_x, from_y) to (to_x, to_y) in normalized 0..1000 coordinates.",
                properties = JSONObject()
                    .put("from_x", intProp("Start X in 0..1000"))
                    .put("from_y", intProp("Start Y in 0..1000"))
                    .put("to_x", intProp("End X in 0..1000"))
                    .put("to_y", intProp("End Y in 0..1000"))
                    .put("duration_ms", intProp("Swipe duration in milliseconds (40..2500)"))
                    .put("fast", boolProp("Set true to skip cursor arrival delay (best for games)"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = listOf("from_x", "from_y", "to_x", "to_y"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "draw_strokes",
                description = "Draw real touch strokes/outlines on any drawing app, canvas, or smartboard in normalized 0..1000 coordinates. Pass an array of strokes, where each stroke is an array of {x, y} points.",
                properties = JSONObject()
                    .put("strokes", strokesProp())
                    .put("smooth", boolProp("True (default) for smooth curved outlines; false for crisp straight walls/polygons"))
                    .put("stroke_duration_ms", intProp("Optional duration per stroke in ms (140..2500); auto-computed from path length if omitted"))
                    .put("pause_between_ms", intProp("Pause between strokes in ms (40..250, default 65)"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = listOf("strokes"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "draw_shape",
                description = "Draw a clean multi-stroke outline preset directly on a drawing canvas/smartboard: cat, dog, house, car, fish, cloud, star, heart, circle, square, triangle, smiley, tree, sun, flower, arrow.",
                properties = JSONObject()
                    .put("shape", stringProp("Shape name: cat, dog, house, car, fish, cloud, star, heart, circle, square, triangle, smiley, tree, sun, flower, or arrow"))
                    .put("cx", intProp("Center X inside blank canvas in 0..1000 (default 500)"))
                    .put("cy", intProp("Center Y inside blank canvas in 0..1000 (default 520)"))
                    .put("size", intProp("Overall width/height inside blank canvas in 0..1000 units (100..450, default 300)"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = listOf("shape"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "copy_visible_drawing",
                description = "Analyze any drawing, photo, or hand-drawn sketch currently visible on screen, extract its exact visual pattern/outlines on-device, and draw it cleanly onto the canvas (and/or save it as a learned drawing to mimic later).",
                properties = JSONObject()
                    .put("src_left", intProp("Optional reference drawing left edge in 0..1000"))
                    .put("src_top", intProp("Optional reference drawing top edge in 0..1000"))
                    .put("src_right", intProp("Optional reference drawing right edge in 0..1000"))
                    .put("src_bottom", intProp("Optional reference drawing bottom edge in 0..1000"))
                    .put("dst_left", intProp("Target canvas left edge in 0..1000 (default 120)"))
                    .put("dst_top", intProp("Target canvas top edge in 0..1000 (default 220)"))
                    .put("dst_right", intProp("Target canvas right edge in 0..1000 (default 880)"))
                    .put("dst_bottom", intProp("Target canvas bottom edge in 0..1000 (default 840)"))
                    .put("save_as_title", stringProp("Optional name to save the extracted pattern for future mimic_task replay"))
                    .put("draw_now", boolProp("True (default) to draw onto target canvas now; false to only learn/save the pattern"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = emptyList(),
            ),
        )

        declarations.put(
            functionDecl(
                name = "tic_tac_toe_move",
                description = "Read a 3x3 Tic-Tac-Toe (X and O) board on screen, compute the optimal Minimax winning or blocking move, and draw/tap the mark in the chosen empty cell.",
                properties = JSONObject()
                    .put("ai_mark", stringProp("Mark for AI to play: X (default) or O"))
                    .put("board", stringProp("Optional 9-char row-major board e.g. 'O___X____' or 'auto' to read from screen"))
                    .put("action_mode", stringProp("'draw' (default for whiteboard/canvas) or 'tap' (for tap-based games)"))
                    .put("grid_left", intProp("Optional board left X in 0..1000"))
                    .put("grid_top", intProp("Optional board top Y in 0..1000"))
                    .put("grid_right", intProp("Optional board right X in 0..1000"))
                    .put("grid_bottom", intProp("Optional board bottom Y in 0..1000"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = emptyList(),
            ),
        )

        declarations.put(
            functionDecl(
                name = "start_teaching",
                description = "Start watching and recording the user's demonstration so NexusNav can learn and mimic it later. Use mode='draw' for finger stroke Teach Pad or mode='ui' for app/button workflows.",
                properties = JSONObject()
                    .put("title", stringProp("Optional name for the task or drawing being taught"))
                    .put("mode", stringProp("'ui' (default, observes app taps/navigation) or 'draw' (opens Teach Pad to capture exact finger strokes)")),
                required = emptyList(),
            ),
        )

        declarations.put(
            functionDecl(
                name = "finish_teaching",
                description = "Stop teaching mode and save the recorded steps or strokes into Saved Routines for mimicking/repeating.",
                properties = JSONObject()
                    .put("title", stringProp("Optional final title for the learned task or drawing")),
                required = emptyList(),
            ),
        )

        declarations.put(
            functionDecl(
                name = "mimic_task",
                description = "Replay and mimic a previously learned drawing or multi-step UI task by name (or the most recently learned demonstration if title is omitted).",
                properties = JSONObject()
                    .put("title", stringProp("Saved routine/drawing name to mimic"))
                    .put("dst_left", intProp("Optional target area left X in 0..1000 for drawing replay"))
                    .put("dst_top", intProp("Optional target area top Y in 0..1000 for drawing replay"))
                    .put("dst_right", intProp("Optional target area right X in 0..1000 for drawing replay"))
                    .put("dst_bottom", intProp("Optional target area bottom Y in 0..1000 for drawing replay"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = emptyList(),
            ),
        )

        declarations.put(
            functionDecl(
                name = "execute_autonomous_goal",
                description = "Autonomously execute a complex multi-step task across any Android app with screen verification, stuck-loop recovery, and optional workflow saving (ideal for messaging, settings, forms, shopping, or multi-app flows).",
                properties = JSONObject()
                    .put("goal", stringProp("Full clear user goal to complete across apps"))
                    .put("max_steps", intProp("Max autonomous steps (4..18, default 12)"))
                    .put("save_as_title", stringProp("Optional routine name to auto-save the successful steps for future mimic_task replay")),
                required = listOf("goal"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "batch_actions",
                description = "Execute up to 16 rapid touch actions (tap, swipe, long_press, wait) sequentially with zero cursor delay—ideal for games and multi-tap combos.",
                properties = JSONObject()
                    .put("steps", batchStepsProp())
                    .put("generation", intProp("Optional frame generation counter")),
                required = listOf("steps"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "wait_ms",
                description = "Wait briefly for an app launch, animation, or processing spinner to complete, then return a fresh screen state.",
                properties = JSONObject()
                    .put("duration_ms", intProp("Wait duration in milliseconds (100..4000, default 600)")),
                required = emptyList(),
            ),
        )

        declarations.put(
            functionDecl(
                name = "wait_for_ui",
                description = "Locally watch the screen until target UI text appears or a loading text disappears (zero wasted turns), then return fresh ui_elements.",
                properties = JSONObject()
                    .put("appear_text", stringProp("Wait until this text/button becomes visible (optional)"))
                    .put("disappear_text", stringProp("Wait until this loading/progress text disappears (optional)"))
                    .put("timeout_ms", intProp("Max wait in ms (500..15000, default 6000)")),
                required = emptyList(),
            ),
        )

        declarations.put(
            functionDecl(
                name = "read_clipboard",
                description = "Read the current text from the Android clipboard for cross-app multitasking.",
                properties = JSONObject(),
                required = emptyList(),
            ),
        )

        declarations.put(
            functionDecl(
                name = "set_clipboard",
                description = "Copy text into the Android clipboard so it can be pasted in another app.",
                properties = JSONObject()
                    .put("text", stringProp("Text to copy to clipboard")),
                required = listOf("text"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "scroll",
                description = "Scroll the current screen once, or start continuous scrolling when continuous=true.",
                properties = JSONObject()
                    .put("direction", stringProp("Scroll direction: up, down, left, or right"))
                    .put("continuous", JSONObject().put("type", "BOOLEAN").put("description", "Set true to keep scrolling continuously until stopped"))
                    .put("speed", stringProp("Speed when continuous=true: slow, medium, or fast"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = listOf("direction"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "start_auto_scroll",
                description = "Start smooth continuous auto-scrolling on the screen (e.g., slow reading, Reels/Shorts, feeds) until the user touches the screen or stop_auto_scroll is called.",
                properties = JSONObject()
                    .put("direction", stringProp("Scroll direction: down, up, left, or right"))
                    .put("speed", stringProp("Scroll speed: slow (default for reading), medium, or fast")),
                required = listOf("direction"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "stop_auto_scroll",
                description = "Stop ongoing continuous auto-scrolling immediately.",
                properties = JSONObject(),
                required = emptyList(),
            ),
        )

        declarations.put(
            functionDecl(
                name = "type_text",
                description = "Type text into an editable field (never used on password fields). Optionally pass element_index to focus a field first, and submit=true to press Search/Enter after typing.",
                properties = JSONObject()
                    .put("text", stringProp("Text to type"))
                    .put("submit", JSONObject().put("type", "BOOLEAN").put("description", "Set true to submit/search after typing"))
                    .put("element_index", intProp("Optional #index of the input element to tap/focus before typing"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = listOf("text"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "press_key",
                description = "Press a navigation, editing, or multitasking key: back, home, recents, notifications, enter, backspace, split_screen, switch_app.",
                properties = JSONObject()
                    .put("key", stringProp("Key name: back, home, recents, notifications, enter, backspace, split_screen, or switch_app"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = listOf("key"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "draw_annotation",
                description = "Draw a non-touchable visual highlight (circle, box, or label) on the screen overlay in 0..1000 coordinates.",
                properties = JSONObject()
                    .put("kind", stringProp("Annotation shape: circle, box, or label"))
                    .put("x", intProp("Center or start X in 0..1000"))
                    .put("y", intProp("Center or start Y in 0..1000"))
                    .put("radius_or_end_x", intProp("Circle radius (10..400) or box end X (0..1000)"))
                    .put("end_y", intProp("Box end Y in 0..1000 (optional for circle/label)"))
                    .put("label", stringProp("Optional short text label to display"))
                    .put("color", stringProp("Color name: blue, red, green, or white")),
                required = listOf("x", "y"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "clear_annotations",
                description = "Clear all temporary visual annotations on the overlay.",
                properties = JSONObject(),
                required = emptyList(),
            ),
        )

        declarations.put(
            functionDecl(
                name = "end_session",
                description = "End the live screen and voice session when the user asks to stop or hang up.",
                properties = JSONObject()
                    .put("reason", stringProp("Brief reason for ending the session")),
                required = emptyList(),
            ),
        )

        return declarations
    }

    fun buildAudioRealtimeInput(pcmBase64: String): JSONObject =
        JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "audio",
                JSONObject()
                    .put("mimeType", INPUT_AUDIO_MIME)
                    .put("data", pcmBase64),
            ),
        )

    fun buildImageRealtimeInput(jpegBase64: String): JSONObject =
        JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "video",
                JSONObject()
                    .put("mimeType", "image/jpeg")
                    .put("data", jpegBase64),
            ),
        )

    fun buildFrameContextMessage(
        generation: Long,
        screenWidth: Int,
        screenHeight: Int,
        focusedPackage: String?,
    ): JSONObject {
        val text = "[frame_meta generation=$generation screen=${screenWidth}x${screenHeight} app=${focusedPackage ?: "unknown"} grid=0..1000]"
        return JSONObject().put(
            "clientContent",
            JSONObject()
                .put(
                    "turns",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", text))),
                    ),
                )
                .put("turnComplete", false),
        )
    }

    fun buildSteeringContextMessage(note: String): JSONObject =
        JSONObject().put(
            "clientContent",
            JSONObject()
                .put(
                    "turns",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", note))),
                    ),
                )
                .put("turnComplete", false),
        )

    fun buildToolResponse(
        callId: String,
        name: String,
        success: Boolean,
        message: String,
        generation: Long,
        screenWidth: Int,
        screenHeight: Int,
        focusedApp: String?,
        uiElementsSummary: String? = null,
        userSteering: String? = null,
    ): JSONObject {
        val responseBody = JSONObject()
            .put("success", success)
            .put("message", message)
            .put("generation", generation)
            .put("screen_width", screenWidth)
            .put("screen_height", screenHeight)
            .put("focused_app", focusedApp ?: "unknown")
        if (!uiElementsSummary.isNullOrBlank()) {
            responseBody.put("ui_elements", uiElementsSummary)
        }
        if (!userSteering.isNullOrBlank()) {
            responseBody.put("user_steering", userSteering)
        }

        val functionResponse = JSONObject()
            .put("id", callId)
            .put("name", name)
            .put("response", responseBody)

        return JSONObject().put(
            "toolResponse",
            JSONObject().put(
                "functionResponses",
                JSONArray().put(functionResponse),
            ),
        )
    }

    fun parseServerMessage(rawJson: String): List<ServerEvent> {
        val root = runCatching { JSONObject(rawJson) }.getOrNull()
            ?: return listOf(ServerEvent.Error("Malformed JSON from server"))

        val events = mutableListOf<ServerEvent>()

        if (root.has("error")) {
            val errObj = root.optJSONObject("error")
            val msg = errObj?.optString("message").orEmpty().ifBlank { root.optString("error") }
            events.add(ServerEvent.Error(msg.ifBlank { "Gemini Live server error" }))
            return events
        }

        if (root.has("setupComplete")) {
            events.add(ServerEvent.SetupComplete)
        }

        root.optJSONObject("serverContent")?.let { content ->
            if (content.optBoolean("interrupted", false)) {
                events.add(ServerEvent.Interrupted)
            }

            content.optJSONObject("inputTranscription")?.optString("text")
                ?.takeIf { it.isNotEmpty() }
                ?.let { events.add(ServerEvent.InputTranscription(it)) }

            content.optJSONObject("outputTranscription")?.optString("text")
                ?.takeIf { it.isNotEmpty() }
                ?.let { events.add(ServerEvent.OutputTranscription(it)) }

            content.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val inlineData = part.optJSONObject("inlineData") ?: continue
                    val mime = inlineData.optString("mimeType")
                    val data = inlineData.optString("data")
                    if (mime.startsWith("audio/pcm", ignoreCase = true) && data.isNotEmpty()) {
                        events.add(ServerEvent.AudioChunk(data, mime))
                    }
                }
            }

            if (content.optBoolean("turnComplete", false)) {
                events.add(ServerEvent.TurnComplete)
            }
        }

        root.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { callsArray ->
            val parsed = mutableListOf<ToolCallRequest>()
            for (i in 0 until callsArray.length()) {
                val obj = callsArray.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                val name = obj.optString("name")
                val args = obj.optJSONObject("args") ?: JSONObject()
                if (id.isNotBlank() && name.isNotBlank()) {
                    parsed.add(ToolCallRequest(id = id, name = name, args = args))
                }
            }
            if (parsed.isNotEmpty()) {
                events.add(ServerEvent.ToolCalls(parsed))
            }
        }

        return events
    }

    fun parseAndValidateToolCall(call: ToolCallRequest): Result<ValidatedAction> {
        val args = call.args
        val generation = if (args.has("generation") && !args.isNull("generation")) {
            args.optLong("generation", -1L).takeIf { it >= 0L }
        } else {
            null
        }

        return when (call.name) {
            "get_screen_elements" -> Result.success(ValidatedAction.GetScreenElements)

            "read_screen_text" -> Result.success(ValidatedAction.ReadScreenText)

            "find_and_tap" -> {
                val text = args.optString("text").trim()
                if (text.isEmpty() || text.length > 160) {
                    return Result.failure(IllegalArgumentException("find_and_tap text must be 1..160 chars"))
                }
                val maxScrolls = args.optInt("max_scrolls", 2).coerceIn(0, 4)
                Result.success(ValidatedAction.FindAndTap(text, maxScrolls, generation))
            }

            "tap_element" -> {
                val index = args.optInt("index", -1)
                if (index <= 0) {
                    return Result.failure(IllegalArgumentException("Element index must be >= 1"))
                }
                val fast = args.optBoolean("fast", false)
                Result.success(ValidatedAction.TapElement(index, generation, fast))
            }

            "open_app" -> {
                val appName = args.optString("name").trim()
                if (appName.isEmpty() || appName.length > 120) {
                    return Result.failure(IllegalArgumentException("App name must be 1..120 chars"))
                }
                Result.success(ValidatedAction.OpenApp(appName))
            }

            "google_search" -> {
                val query = args.optString("query").trim()
                if (query.isEmpty() || query.length > 500) {
                    return Result.failure(IllegalArgumentException("Search query must be 1..500 chars"))
                }
                Result.success(ValidatedAction.GoogleSearch(query))
            }

            "tap" -> {
                val x = readCoord(args, "x") ?: return Result.failure(IllegalArgumentException("Missing or out-of-bounds x"))
                val y = readCoord(args, "y") ?: return Result.failure(IllegalArgumentException("Missing or out-of-bounds y"))
                val fast = args.optBoolean("fast", false)
                Result.success(ValidatedAction.Tap(x, y, generation, fast))
            }

            "long_press" -> {
                val x = readCoord(args, "x") ?: return Result.failure(IllegalArgumentException("Missing or out-of-bounds x"))
                val y = readCoord(args, "y") ?: return Result.failure(IllegalArgumentException("Missing or out-of-bounds y"))
                val duration = args.optLong("duration_ms", 650L).coerceIn(300L, 2500L)
                Result.success(ValidatedAction.LongPress(x, y, duration, generation))
            }

            "swipe" -> {
                val fromX = readCoord(args, "from_x") ?: return Result.failure(IllegalArgumentException("Invalid from_x"))
                val fromY = readCoord(args, "from_y") ?: return Result.failure(IllegalArgumentException("Invalid from_y"))
                val toX = readCoord(args, "to_x") ?: return Result.failure(IllegalArgumentException("Invalid to_x"))
                val toY = readCoord(args, "to_y") ?: return Result.failure(IllegalArgumentException("Invalid to_y"))
                val duration = args.optLong("duration_ms", 260L).coerceIn(40L, 2500L)
                val fast = args.optBoolean("fast", false)
                Result.success(ValidatedAction.Swipe(fromX, fromY, toX, toY, duration, generation, fast))
            }

            "draw_strokes" -> parseDrawStrokes(args, generation)

            "draw_shape" -> {
                val shape = args.optString("shape").trim()
                if (shape.isEmpty()) {
                    return Result.failure(IllegalArgumentException("Missing shape name"))
                }
                val normalized = com.example.mycompose.mouse.accessibility.ShapeGenerator.normalizeName(shape)
                if (normalized !in com.example.mycompose.mouse.accessibility.ShapeGenerator.SUPPORTED_SHAPES) {
                    return Result.failure(IllegalArgumentException("Unsupported shape: $shape"))
                }
                val cx = if (args.has("cx") && !args.isNull("cx")) {
                    readCoord(args, "cx") ?: return Result.failure(IllegalArgumentException("Invalid cx"))
                } else {
                    500
                }
                val cy = if (args.has("cy") && !args.isNull("cy")) {
                    readCoord(args, "cy") ?: return Result.failure(IllegalArgumentException("Invalid cy"))
                } else {
                    520
                }
                val size = args.optInt("size", 300).coerceIn(80, 450)
                Result.success(ValidatedAction.DrawShape(normalized, cx, cy, size, generation))
            }

            "copy_visible_drawing" -> {
                val srcLeft = optCoord(args, "src_left")
                val srcTop = optCoord(args, "src_top")
                val srcRight = optCoord(args, "src_right")
                val srcBottom = optCoord(args, "src_bottom")
                val dstLeft = optCoord(args, "dst_left") ?: 120
                val dstTop = optCoord(args, "dst_top") ?: 220
                val dstRight = (optCoord(args, "dst_right") ?: 880).coerceAtLeast(dstLeft + 40).coerceAtMost(NORMALIZED_MAX)
                val dstBottom = (optCoord(args, "dst_bottom") ?: 840).coerceAtLeast(dstTop + 40).coerceAtMost(NORMALIZED_MAX)
                val saveAsTitle = args.optString("save_as_title").trim().takeIf { it.isNotEmpty() }?.take(60)
                val drawNow = args.optBoolean("draw_now", true)
                Result.success(
                    ValidatedAction.CopyVisibleDrawing(
                        srcLeft = srcLeft,
                        srcTop = srcTop,
                        srcRight = srcRight,
                        srcBottom = srcBottom,
                        dstLeft = dstLeft,
                        dstTop = dstTop,
                        dstRight = dstRight,
                        dstBottom = dstBottom,
                        saveAsTitle = saveAsTitle,
                        drawNow = drawNow,
                        generation = generation,
                    ),
                )
            }

            "tic_tac_toe_move" -> {
                val markRaw = args.optString("ai_mark", "X").trim().uppercase()
                val aiMark = if (markRaw.startsWith("O")) 'O' else 'X'
                val board = args.optString("board").trim().takeIf { it.isNotEmpty() && !it.equals("auto", ignoreCase = true) }
                val modeRaw = args.optString("action_mode", "draw").trim().lowercase()
                val actionMode = if (modeRaw == "tap") "tap" else "draw"
                val gridLeft = optCoord(args, "grid_left")
                val gridTop = optCoord(args, "grid_top")
                val gridRight = optCoord(args, "grid_right")
                val gridBottom = optCoord(args, "grid_bottom")
                Result.success(
                    ValidatedAction.TicTacToeMove(
                        aiMark = aiMark,
                        board = board,
                        actionMode = actionMode,
                        gridLeft = gridLeft,
                        gridTop = gridTop,
                        gridRight = gridRight,
                        gridBottom = gridBottom,
                        generation = generation,
                    ),
                )
            }

            "start_teaching" -> {
                val title = args.optString("title").trim().takeIf { it.isNotEmpty() }?.take(60)
                val modeRaw = args.optString("mode", "ui").trim().lowercase()
                val mode = if (modeRaw == "draw") "draw" else "ui"
                Result.success(ValidatedAction.StartTeaching(title, mode))
            }

            "finish_teaching" -> {
                val title = args.optString("title").trim().takeIf { it.isNotEmpty() }?.take(60)
                Result.success(ValidatedAction.FinishTeaching(title))
            }

            "mimic_task" -> {
                val title = args.optString("title").trim().takeIf { it.isNotEmpty() }?.take(60)
                Result.success(
                    ValidatedAction.MimicTask(
                        title = title,
                        dstLeft = optCoord(args, "dst_left"),
                        dstTop = optCoord(args, "dst_top"),
                        dstRight = optCoord(args, "dst_right"),
                        dstBottom = optCoord(args, "dst_bottom"),
                        generation = generation,
                    ),
                )
            }

            "execute_autonomous_goal" -> {
                val goal = args.optString("goal").trim()
                if (goal.isEmpty() || goal.length > 600) {
                    return Result.failure(IllegalArgumentException("goal must be 1..600 chars"))
                }
                val maxSteps = args.optInt("max_steps", 12).coerceIn(4, 18)
                val saveAsTitle = args.optString("save_as_title").trim().takeIf { it.isNotEmpty() }?.take(60)
                Result.success(ValidatedAction.ExecuteAutonomousGoal(goal, maxSteps, saveAsTitle))
            }

            "batch_actions" -> parseBatchActions(args, generation)

            "wait_ms" -> {
                val duration = args.optLong("duration_ms", 600L).coerceIn(100L, 4000L)
                Result.success(ValidatedAction.WaitMs(duration))
            }

            "wait_for_ui" -> {
                val appear = args.optString("appear_text").trim().takeIf { it.isNotEmpty() }
                val disappear = args.optString("disappear_text").trim().takeIf { it.isNotEmpty() }
                if (appear == null && disappear == null) {
                    return Result.failure(IllegalArgumentException("wait_for_ui requires appear_text or disappear_text"))
                }
                val timeout = args.optLong("timeout_ms", 6000L).coerceIn(500L, 15000L)
                Result.success(ValidatedAction.WaitForUi(appear, disappear, timeout))
            }

            "read_clipboard" -> Result.success(ValidatedAction.ReadClipboard)

            "set_clipboard" -> {
                val text = args.optString("text")
                if (text.isEmpty() || text.length > 8192) {
                    return Result.failure(IllegalArgumentException("Clipboard text must be 1..8192 chars"))
                }
                Result.success(ValidatedAction.SetClipboard(text))
            }

            "scroll" -> {
                val dir = args.optString("direction").lowercase().trim()
                if (dir !in VALID_SCROLL_DIRECTIONS) {
                    return Result.failure(IllegalArgumentException("Invalid scroll direction: $dir"))
                }
                if (args.optBoolean("continuous", false)) {
                    val speed = args.optString("speed", "slow").lowercase().trim()
                        .takeIf { it in setOf("slow", "medium", "fast") } ?: "slow"
                    Result.success(ValidatedAction.StartAutoScroll(dir, speed))
                } else {
                    Result.success(ValidatedAction.Scroll(dir, 0.45, generation))
                }
            }

            "start_auto_scroll" -> {
                val dir = args.optString("direction", "down").lowercase().trim()
                if (dir !in VALID_SCROLL_DIRECTIONS) {
                    return Result.failure(IllegalArgumentException("Invalid auto-scroll direction: $dir"))
                }
                val speed = args.optString("speed", "slow").lowercase().trim()
                    .takeIf { it in setOf("slow", "medium", "fast") } ?: "slow"
                Result.success(ValidatedAction.StartAutoScroll(dir, speed))
            }

            "stop_auto_scroll" -> Result.success(ValidatedAction.StopAutoScroll)

            "type_text" -> {
                if (!args.has("text")) {
                    return Result.failure(IllegalArgumentException("Missing text"))
                }
                val text = args.optString("text")
                if (text.isEmpty() || text.length > 8192) {
                    return Result.failure(IllegalArgumentException("Text must be 1..8192 chars"))
                }
                val submit = args.optBoolean("submit", false)
                val elementIndex = if (args.has("element_index") && !args.isNull("element_index")) {
                    args.optInt("element_index", -1).takeIf { it > 0 }
                } else {
                    null
                }
                Result.success(ValidatedAction.TypeText(text, submit, elementIndex, generation))
            }

            "press_key" -> {
                val key = args.optString("key").lowercase().trim()
                if (key !in VALID_PRESS_KEYS) {
                    return Result.failure(IllegalArgumentException("Unsupported key: $key"))
                }
                Result.success(ValidatedAction.PressKey(key, generation))
            }

            "draw_annotation" -> {
                val x = readCoord(args, "x") ?: return Result.failure(IllegalArgumentException("Invalid annotation x"))
                val y = readCoord(args, "y") ?: return Result.failure(IllegalArgumentException("Invalid annotation y"))
                val kind = args.optString("kind", "circle").lowercase().trim()
                if (kind !in setOf("circle", "box", "label")) {
                    return Result.failure(IllegalArgumentException("Invalid annotation kind: $kind"))
                }
                val radiusOrEndX = args.optInt("radius_or_end_x", if (kind == "circle") 80 else (x + 120).coerceAtMost(NORMALIZED_MAX))
                val endY = args.optInt("end_y", (y + 80).coerceAtMost(NORMALIZED_MAX))
                if (kind == "box" && (radiusOrEndX !in 0..NORMALIZED_MAX || endY !in 0..NORMALIZED_MAX)) {
                    return Result.failure(IllegalArgumentException("Box coordinates out of bounds"))
                }
                val label = args.optString("label").take(120)
                val color = args.optString("color", "blue").lowercase().trim()
                Result.success(
                    ValidatedAction.DrawAnnotation(
                        kind = kind,
                        x = x,
                        y = y,
                        radiusOrEndX = radiusOrEndX.coerceIn(0, NORMALIZED_MAX),
                        endY = endY.coerceIn(0, NORMALIZED_MAX),
                        label = label,
                        color = color,
                    ),
                )
            }

            "clear_annotations" -> Result.success(ValidatedAction.ClearAnnotations)

            "end_session" -> {
                val reason = args.optString("reason", "Session ended by assistant").ifBlank {
                    "Session ended by assistant"
                }
                Result.success(ValidatedAction.EndSession(reason))
            }

            else -> Result.failure(IllegalArgumentException("Unknown tool: ${call.name}"))
        }
    }

    private fun parseDrawStrokes(args: JSONObject, generation: Long?): Result<ValidatedAction> {
        val rawStrokes = args.optJSONArray("strokes")
            ?: return Result.failure(IllegalArgumentException("Missing strokes array"))
        if (rawStrokes.length() == 0 || rawStrokes.length() > MAX_DRAW_STROKES) {
            return Result.failure(IllegalArgumentException("strokes count must be 1..$MAX_DRAW_STROKES"))
        }
        val parsedStrokes = mutableListOf<List<Pair<Int, Int>>>()
        for (sIdx in 0 until rawStrokes.length()) {
            val rawStroke = rawStrokes.optJSONArray(sIdx)
                ?: return Result.failure(IllegalArgumentException("Stroke #$sIdx must be an array of points"))
            if (rawStroke.length() == 0 || rawStroke.length() > MAX_POINTS_PER_STROKE) {
                return Result.failure(IllegalArgumentException("Stroke #$sIdx point count must be 1..$MAX_POINTS_PER_STROKE"))
            }
            val pts = mutableListOf<Pair<Int, Int>>()
            for (pIdx in 0 until rawStroke.length()) {
                val ptObj = rawStroke.optJSONObject(pIdx)
                val pt = if (ptObj != null) {
                    val x = readCoord(ptObj, "x")
                    val y = readCoord(ptObj, "y")
                    if (x != null && y != null) x to y else null
                } else {
                    val ptArr = rawStroke.optJSONArray(pIdx)
                    if (ptArr != null && ptArr.length() >= 2) {
                        val rx = ptArr.optDouble(0, Double.NaN)
                        val ry = ptArr.optDouble(1, Double.NaN)
                        if (rx.isFinite() && ry.isFinite()) {
                            val ix = rx.toInt()
                            val iy = ry.toInt()
                            if (ix in 0..NORMALIZED_MAX && iy in 0..NORMALIZED_MAX) ix to iy else null
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                } ?: return Result.failure(IllegalArgumentException("Invalid point at stroke #$sIdx[$pIdx]"))
                pts.add(pt)
            }
            parsedStrokes.add(pts)
        }
        val strokeDuration = if (args.has("stroke_duration_ms") && !args.isNull("stroke_duration_ms")) {
            args.optLong("stroke_duration_ms", 360L).coerceIn(140L, 2500L)
        } else {
            null
        }
        val pauseBetween = args.optLong("pause_between_ms", 65L).coerceIn(40L, 250L)
        val smooth = args.optBoolean("smooth", true)
        return Result.success(ValidatedAction.DrawStrokes(parsedStrokes, strokeDuration, pauseBetween, generation, smooth))
    }

    private fun parseBatchActions(args: JSONObject, generation: Long?): Result<ValidatedAction> {
        val rawSteps = args.optJSONArray("steps")
            ?: return Result.failure(IllegalArgumentException("Missing steps array"))
        if (rawSteps.length() == 0 || rawSteps.length() > MAX_BATCH_STEPS) {
            return Result.failure(IllegalArgumentException("steps count must be 1..$MAX_BATCH_STEPS"))
        }
        val parsed = mutableListOf<ValidatedAction.BatchStep>()
        for (i in 0 until rawSteps.length()) {
            val obj = rawSteps.optJSONObject(i)
                ?: return Result.failure(IllegalArgumentException("Batch step #$i must be an object"))
            val kind = obj.optString("action").lowercase().trim()
            val step = when (kind) {
                "tap" -> {
                    val x = readCoord(obj, "x") ?: return Result.failure(IllegalArgumentException("Batch tap #$i invalid x"))
                    val y = readCoord(obj, "y") ?: return Result.failure(IllegalArgumentException("Batch tap #$i invalid y"))
                    ValidatedAction.BatchStep.Tap(x, y)
                }
                "long_press" -> {
                    val x = readCoord(obj, "x") ?: return Result.failure(IllegalArgumentException("Batch long_press #$i invalid x"))
                    val y = readCoord(obj, "y") ?: return Result.failure(IllegalArgumentException("Batch long_press #$i invalid y"))
                    val dur = obj.optLong("duration_ms", 500L).coerceIn(250L, 2500L)
                    ValidatedAction.BatchStep.LongPress(x, y, dur)
                }
                "swipe" -> {
                    val fx = readCoord(obj, "from_x") ?: return Result.failure(IllegalArgumentException("Batch swipe #$i invalid from_x"))
                    val fy = readCoord(obj, "from_y") ?: return Result.failure(IllegalArgumentException("Batch swipe #$i invalid from_y"))
                    val tx = readCoord(obj, "to_x") ?: return Result.failure(IllegalArgumentException("Batch swipe #$i invalid to_x"))
                    val ty = readCoord(obj, "to_y") ?: return Result.failure(IllegalArgumentException("Batch swipe #$i invalid to_y"))
                    val dur = obj.optLong("duration_ms", 160L).coerceIn(40L, 2500L)
                    ValidatedAction.BatchStep.Swipe(fx, fy, tx, ty, dur)
                }
                "wait" -> {
                    val dur = obj.optLong("duration_ms", 200L).coerceIn(30L, 2500L)
                    ValidatedAction.BatchStep.Wait(dur)
                }
                else -> return Result.failure(IllegalArgumentException("Unsupported batch action #$i: $kind"))
            }
            parsed.add(step)
        }
        return Result.success(ValidatedAction.BatchActions(parsed, generation))
    }

    private fun optCoord(args: JSONObject, key: String): Int? =
        if (args.has(key) && !args.isNull(key)) readCoord(args, key) else null

    private fun readCoord(args: JSONObject, key: String): Int? {
        if (!args.has(key) || args.isNull(key)) return null
        val raw = args.optDouble(key, Double.NaN)
        if (!raw.isFinite()) return null
        val rounded = raw.toInt()
        return rounded.takeIf { it in 0..NORMALIZED_MAX }
    }

    private fun functionDecl(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String>,
    ): JSONObject {
        val params = JSONObject()
            .put("type", "OBJECT")
            .put("properties", properties)
        if (required.isNotEmpty()) {
            params.put("required", JSONArray(required))
        }
        return JSONObject()
            .put("name", name)
            .put("description", description)
            .put("parameters", params)
    }

    private fun intProp(description: String): JSONObject =
        JSONObject().put("type", "INTEGER").put("description", description)

    private fun stringProp(description: String): JSONObject =
        JSONObject().put("type", "STRING").put("description", description)

    private fun boolProp(description: String): JSONObject =
        JSONObject().put("type", "BOOLEAN").put("description", description)

    private fun strokesProp(): JSONObject {
        val pointSchema = JSONObject()
            .put("type", "OBJECT")
            .put(
                "properties",
                JSONObject()
                    .put("x", intProp("X in 0..1000"))
                    .put("y", intProp("Y in 0..1000")),
            )
            .put("required", JSONArray(listOf("x", "y")))
        val strokeSchema = JSONObject()
            .put("type", "ARRAY")
            .put("items", pointSchema)
            .put("description", "Ordered list of {x, y} points for one continuous pen stroke")
        return JSONObject()
            .put("type", "ARRAY")
            .put("items", strokeSchema)
            .put("description", "List of strokes to draw sequentially on the canvas")
    }

    private fun batchStepsProp(): JSONObject {
        val stepSchema = JSONObject()
            .put("type", "OBJECT")
            .put(
                "properties",
                JSONObject()
                    .put("action", stringProp("Step type: tap, swipe, long_press, or wait"))
                    .put("x", intProp("X in 0..1000 for tap/long_press"))
                    .put("y", intProp("Y in 0..1000 for tap/long_press"))
                    .put("from_x", intProp("Start X for swipe"))
                    .put("from_y", intProp("Start Y for swipe"))
                    .put("to_x", intProp("End X for swipe"))
                    .put("to_y", intProp("End Y for swipe"))
                    .put("duration_ms", intProp("Duration in ms for swipe/long_press/wait")),
            )
            .put("required", JSONArray(listOf("action")))
        return JSONObject()
            .put("type", "ARRAY")
            .put("items", stepSchema)
            .put("description", "Ordered sequence of touch steps")
    }

    private const val MAX_DRAW_STROKES = 40
    private const val MAX_POINTS_PER_STROKE = 120
    private const val MAX_BATCH_STEPS = 16
}
