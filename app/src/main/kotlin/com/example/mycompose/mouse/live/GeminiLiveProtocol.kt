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
    )

    val VALID_SCROLL_DIRECTIONS = setOf("up", "down", "left", "right")

    data class SetupOptions(
        val modelId: String,
        val customSystemPrompt: String = "",
        val languageHint: String = "",
        val voiceName: String = "Aoede",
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
        data class Tap(val x: Int, val y: Int, val generation: Long?) : ValidatedAction()
        data class LongPress(val x: Int, val y: Int, val durationMs: Long, val generation: Long?) : ValidatedAction()
        data class Swipe(
            val fromX: Int,
            val fromY: Int,
            val toX: Int,
            val toY: Int,
            val durationMs: Long,
            val generation: Long?,
        ) : ValidatedAction()

        data class Scroll(val direction: String, val distanceRatio: Double, val generation: Long?) : ValidatedAction()
        data class TypeText(val text: String, val generation: Long?) : ValidatedAction()
        data class PressKey(val key: String, val generation: Long?) : ValidatedAction()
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

    fun buildDefaultSystemInstruction(customPrompt: String = "", languageHint: String = ""): String {
        val base = buildString {
            append(
                "You are Mouse, a helpful Android voice & screen assistant. " +
                    "You receive live screenshots of the user's Android screen and hear the user's microphone audio. " +
                    "All touch coordinates use a normalized 0..1000 grid where (0,0) is top-left and (1000,1000) is bottom-right. " +
                    "Call device tools (tap, long_press, swipe, scroll, type_text, press_key, draw_annotation, clear_annotations, end_session) " +
                    "immediately when the user asks for an action—do not stall or ask redundant confirmations before acting. " +
                    "The user always retains physical control: if the user touches the screen or switches apps, stop acting on old screen frames and wait for the latest frame. " +
                    "Keep spoken replies ultra-concise and fast.",
            )
            if (languageHint.isNotBlank() && !languageHint.startsWith("Auto", ignoreCase = true)) {
                append(" Preferred response language: ").append(languageHint.trim()).append('.')
            }
            if (customPrompt.isNotBlank()) {
                append("\nAdditional user instructions: ").append(customPrompt.trim())
            }
        }
        return base
    }

    fun buildSetupMessage(options: SetupOptions): JSONObject {
        val systemText = buildDefaultSystemInstruction(options.customSystemPrompt, options.languageHint)

        val generationConfig = JSONObject().apply {
            put("responseModalities", JSONArray().put("AUDIO"))
            if (options.modelId.contains("2.5", ignoreCase = true)) {
                put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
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

        val realtimeInputConfig = JSONObject().put(
            "automaticActivityDetection",
            JSONObject()
                .put("disabled", false)
                .put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                .put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                .put("prefixPaddingMs", 60)
                .put("silenceDurationMs", 250),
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
                name = "tap",
                description = "Tap at normalized screen coordinates (0..1000). Use generation from latest frame metadata when available.",
                properties = JSONObject()
                    .put("x", intProp("Horizontal coordinate in 0..1000"))
                    .put("y", intProp("Vertical coordinate in 0..1000"))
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
                    .put("duration_ms", intProp("Swipe duration in milliseconds (100..1500)"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = listOf("from_x", "from_y", "to_x", "to_y"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "scroll",
                description = "Scroll the current screen in a direction: up, down, left, or right.",
                properties = JSONObject()
                    .put("direction", stringProp("Scroll direction: up, down, left, or right"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = listOf("direction"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "type_text",
                description = "Type text into the currently focused editable input field (never used on password fields).",
                properties = JSONObject()
                    .put("text", stringProp("Text to type into the focused field"))
                    .put("generation", intProp("Optional frame generation counter")),
                required = listOf("text"),
            ),
        )

        declarations.put(
            functionDecl(
                name = "press_key",
                description = "Press a navigation or editing key: back, home, recents, notifications, enter, backspace.",
                properties = JSONObject()
                    .put("key", stringProp("Key name: back, home, recents, notifications, enter, or backspace"))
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

    fun buildToolResponse(
        callId: String,
        name: String,
        success: Boolean,
        message: String,
        generation: Long,
        screenWidth: Int,
        screenHeight: Int,
        focusedApp: String?,
    ): JSONObject {
        val responseBody = JSONObject()
            .put("success", success)
            .put("message", message)
            .put("generation", generation)
            .put("screen_width", screenWidth)
            .put("screen_height", screenHeight)
            .put("focused_app", focusedApp ?: "unknown")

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
            "tap" -> {
                val x = readCoord(args, "x") ?: return Result.failure(IllegalArgumentException("Missing or out-of-bounds x"))
                val y = readCoord(args, "y") ?: return Result.failure(IllegalArgumentException("Missing or out-of-bounds y"))
                Result.success(ValidatedAction.Tap(x, y, generation))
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
                val duration = args.optLong("duration_ms", 260L).coerceIn(100L, 1500L)
                Result.success(ValidatedAction.Swipe(fromX, fromY, toX, toY, duration, generation))
            }

            "scroll" -> {
                val dir = args.optString("direction").lowercase().trim()
                if (dir !in VALID_SCROLL_DIRECTIONS) {
                    return Result.failure(IllegalArgumentException("Invalid scroll direction: $dir"))
                }
                Result.success(ValidatedAction.Scroll(dir, 0.45, generation))
            }

            "type_text" -> {
                if (!args.has("text")) {
                    return Result.failure(IllegalArgumentException("Missing text"))
                }
                val text = args.optString("text")
                if (text.isEmpty() || text.length > 8192) {
                    return Result.failure(IllegalArgumentException("Text must be 1..8192 chars"))
                }
                Result.success(ValidatedAction.TypeText(text, generation))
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
}
