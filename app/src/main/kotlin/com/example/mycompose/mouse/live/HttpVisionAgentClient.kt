package com.example.mycompose.mouse.live

import com.example.mycompose.mouse.auth.ApiKeyStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * BUADive-style multi-provider HTTP/2 BYOK vision + tool planner supporting
 * OpenAI-compatible endpoints (OpenAI, OpenRouter, Groq, custom) and Anthropic Claude.
 */
object HttpVisionAgentClient {

    sealed class Decision {
        data class Single(val thought: String, val call: GeminiLiveProtocol.ToolCallRequest) : Decision()
        data class Batch(val thought: String, val calls: List<GeminiLiveProtocol.ToolCallRequest>) : Decision()
        data class Done(val summary: String) : Decision()
    }

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    fun testConnection(
        provider: ApiKeyStore.Provider,
        apiKey: String,
        modelId: String,
        baseUrl: String,
    ): Result<String> = runCatching {
        val trimmedKey = apiKey.trim()
        require(trimmedKey.isNotEmpty()) { "API key is required" }

        when (provider) {
            ApiKeyStore.Provider.GEMINI_LIVE -> {
                val model = GeminiLiveProtocol.normalizeModelName(modelId.ifBlank { provider.defaultModel })
                val url = "https://generativelanguage.googleapis.com/v1beta/$model?key=$trimmedKey"
                val req = Request.Builder().url(url).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty().take(240)
                        error("HTTP ${resp.code}: $body")
                    }
                    "Gemini key & model verified"
                }
            }

            ApiKeyStore.Provider.OPENAI_COMPATIBLE -> {
                val root = baseUrl.trim().ifEmpty { provider.defaultBaseUrl }.trimEnd('/')
                val req = Request.Builder()
                    .url("$root/models")
                    .addHeader("Authorization", "Bearer $trimmedKey")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty().take(240)
                        error("HTTP ${resp.code}: $body")
                    }
                    "Connected to $root"
                }
            }

            ApiKeyStore.Provider.ANTHROPIC -> {
                val root = baseUrl.trim().ifEmpty { provider.defaultBaseUrl }.trimEnd('/')
                val payload = JSONObject()
                    .put("model", modelId.trim().ifEmpty { provider.defaultModel })
                    .put("max_tokens", 8)
                    .put(
                        "messages",
                        JSONArray().put(
                            JSONObject()
                                .put("role", "user")
                                .put("content", "hi"),
                        ),
                    )
                val req = Request.Builder()
                    .url("$root/messages")
                    .addHeader("x-api-key", trimmedKey)
                    .addHeader("anthropic-version", "2023-06-01")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty().take(240)
                        error("HTTP ${resp.code}: $body")
                    }
                    "Anthropic API verified"
                }
            }
        }
    }

    fun planNext(
        provider: ApiKeyStore.Provider,
        apiKey: String,
        modelId: String,
        baseUrl: String,
        systemInstruction: String,
        goal: String,
        screenJpegBase64: String?,
        uiElementsSummary: String,
        recentHistory: List<String>,
        userSteering: String?,
        turnIndex: Int,
    ): Result<Decision> = runCatching {
        val promptText = buildUserTurnPrompt(
            goal = goal,
            uiElementsSummary = uiElementsSummary,
            recentHistory = recentHistory,
            userSteering = userSteering,
        )
        val rawReply = when (provider) {
            ApiKeyStore.Provider.OPENAI_COMPATIBLE -> callOpenAiCompatible(
                apiKey = apiKey,
                modelId = modelId.ifBlank { provider.defaultModel },
                baseUrl = baseUrl.ifBlank { provider.defaultBaseUrl },
                systemInstruction = systemInstruction,
                userPrompt = promptText,
                screenJpegBase64 = screenJpegBase64,
            )
            ApiKeyStore.Provider.ANTHROPIC -> callAnthropic(
                apiKey = apiKey,
                modelId = modelId.ifBlank { provider.defaultModel },
                baseUrl = baseUrl.ifBlank { provider.defaultBaseUrl },
                systemInstruction = systemInstruction,
                userPrompt = promptText,
                screenJpegBase64 = screenJpegBase64,
            )
            ApiKeyStore.Provider.GEMINI_LIVE -> callGeminiRest(
                apiKey = apiKey,
                modelId = resolveGeminiPlannerModel(modelId),
                systemInstruction = systemInstruction,
                userPrompt = promptText,
                screenJpegBase64 = screenJpegBase64,
            )
        }
        parseDecisionJson(rawReply, turnIndex)
    }

    fun resolveGeminiPlannerModel(configuredModel: String): String {
        val trimmed = configuredModel.trim()
        return if (trimmed.isEmpty() ||
            trimmed.contains("native-audio", ignoreCase = true) ||
            trimmed.contains("live", ignoreCase = true)
        ) {
            "gemini-2.5-flash"
        } else {
            trimmed.removePrefix("models/")
        }
    }

    fun buildPlannerSystemPrompt(baseInstruction: String): String =
        buildString {
            append(baseInstruction)
            append("\n\nSTRICT JSON PLANNER OUTPUT FORMAT:\n")
            append("Reply with ONLY ONE raw JSON object (no markdown outside JSON):\n")
            append("- Single action: {\"thought\":\"short status\",\"tool\":\"<name>\",\"args\":{...}}\n")
            append("- Multi-step sweep: {\"thought\":\"short status\",\"steps\":[{\"tool\":\"...\",\"args\":{...}}, ...]}\n")
            append("- Finished: {\"done\":\"short factual confirmation in user's language\"}\n")
            append("Available tools: open_app{name}, google_search{query}, tap{x,y,fast}, tap_element{index,fast}, find_and_tap{text,max_scrolls}, ")
            append("long_press{x,y,duration_ms}, swipe{from_x,from_y,to_x,to_y,duration_ms,fast}, scroll{direction,continuous,speed}, ")
            append("start_auto_scroll{direction,speed}, stop_auto_scroll{}, type_text{text,submit,element_index}, press_key{key}, ")
            append("draw_shape{shape,cx,cy,size}, draw_strokes{strokes,smooth,stroke_duration_ms,pause_between_ms}, ")
            append("copy_visible_drawing{src_left,src_top,src_right,src_bottom,dst_left,dst_top,dst_right,dst_bottom,save_as_title,draw_now}, ")
            append("tic_tac_toe_move{ai_mark,board,action_mode,grid_left,grid_top,grid_right,grid_bottom}, ")
            append("start_teaching{title,mode}, finish_teaching{title}, mimic_task{title,dst_left,dst_top,dst_right,dst_bottom}, ")
            append("batch_actions{steps}, wait_ms{duration_ms}, wait_for_ui{appear_text,disappear_text,timeout_ms}, ")
            append("read_clipboard{}, set_clipboard{text}, get_screen_elements{}, read_screen_text{}, end_session{reason}.\n")
            append("AUTONOMOUS RULES: Prefer tap_element(#index) or find_and_tap(text) over raw tap(x,y) on standard UI. ")
            append("If a step reports ok/same-screen or STUCK RECOVERY, change strategy (scroll, back, or try another button). ")
            append("Never invent or assume completion—verify the visible screen/ui_elements before returning {\"done\":\"...\"}.")
        }

    private fun buildUserTurnPrompt(
        goal: String,
        uiElementsSummary: String,
        recentHistory: List<String>,
        userSteering: String?,
    ): String = buildString {
        append("USER GOAL: ").append(goal).append('\n')
        if (!userSteering.isNullOrBlank()) {
            append("MID-TASK USER STEERING: ").append(userSteering).append('\n')
        }
        if (recentHistory.isNotEmpty()) {
            append("RECENT STEPS:\n")
            for (item in recentHistory.takeLast(8)) {
                append("- ").append(item).append('\n')
            }
        }
        append("CURRENT UI ELEMENTS:\n").append(uiElementsSummary.ifBlank { "No UI elements." })
    }

    private fun callOpenAiCompatible(
        apiKey: String,
        modelId: String,
        baseUrl: String,
        systemInstruction: String,
        userPrompt: String,
        screenJpegBase64: String?,
    ): String {
        val root = baseUrl.trim().trimEnd('/')
        val contentParts = JSONArray().put(
            JSONObject().put("type", "text").put("text", userPrompt),
        )
        if (!screenJpegBase64.isNullOrBlank()) {
            contentParts.put(
                JSONObject()
                    .put("type", "image_url")
                    .put(
                        "image_url",
                        JSONObject().put("url", "data:image/jpeg;base64,$screenJpegBase64"),
                    ),
            )
        }
        val body = JSONObject()
            .put("model", modelId)
            .put("temperature", 0.2)
            .put("max_tokens", 1200)
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemInstruction))
                    .put(JSONObject().put("role", "user").put("content", contentParts)),
            )

        val req = Request.Builder()
            .url("$root/chat/completions")
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .post(body.toString().toRequestBody(jsonMedia))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("OpenAI API HTTP ${resp.code}: ${raw.take(240)}")
            }
            val json = JSONObject(raw)
            val msg = json.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            return msg.optString("content")
        }
    }

    private fun callAnthropic(
        apiKey: String,
        modelId: String,
        baseUrl: String,
        systemInstruction: String,
        userPrompt: String,
        screenJpegBase64: String?,
    ): String {
        val root = baseUrl.trim().trimEnd('/')
        val contentParts = JSONArray()
        if (!screenJpegBase64.isNullOrBlank()) {
            contentParts.put(
                JSONObject()
                    .put("type", "image")
                    .put(
                        "source",
                        JSONObject()
                            .put("type", "base64")
                            .put("media_type", "image/jpeg")
                            .put("data", screenJpegBase64),
                    ),
            )
        }
        contentParts.put(JSONObject().put("type", "text").put("text", userPrompt))

        val body = JSONObject()
            .put("model", modelId)
            .put("max_tokens", 1200)
            .put("system", systemInstruction)
            .put(
                "messages",
                JSONArray().put(JSONObject().put("role", "user").put("content", contentParts)),
            )

        val req = Request.Builder()
            .url("$root/messages")
            .addHeader("x-api-key", apiKey.trim())
            .addHeader("anthropic-version", "2023-06-01")
            .post(body.toString().toRequestBody(jsonMedia))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Anthropic API HTTP ${resp.code}: ${raw.take(240)}")
            }
            val json = JSONObject(raw)
            val parts = json.getJSONArray("content")
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                if (part.optString("type") == "text") {
                    sb.append(part.optString("text"))
                }
            }
            return sb.toString()
        }
    }

    private fun callGeminiRest(
        apiKey: String,
        modelId: String,
        systemInstruction: String,
        userPrompt: String,
        screenJpegBase64: String?,
    ): String {
        val parts = JSONArray().put(JSONObject().put("text", userPrompt))
        if (!screenJpegBase64.isNullOrBlank()) {
            parts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", screenJpegBase64),
                ),
            )
        }
        val body = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction))),
            )
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", parts),
                ),
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.2)
                    .put("maxOutputTokens", 1200)
                    .put("responseMimeType", "application/json"),
            )

        val url = "https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent?key=${apiKey.trim()}"
        val req = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody(jsonMedia))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Gemini REST HTTP ${resp.code}: ${raw.take(240)}")
            }
            val json = JSONObject(raw)
            val candidates = json.optJSONArray("candidates") ?: return ""
            val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return ""
            val outParts = content.optJSONArray("parts") ?: return ""
            val sb = StringBuilder()
            for (i in 0 until outParts.length()) {
                val p = outParts.optJSONObject(i) ?: continue
                if (p.has("text")) sb.append(p.optString("text"))
            }
            return sb.toString()
        }
    }

    /** Balanced-brace JSON extractor matching BUADive's provider decision parser. */
    fun parseDecisionJson(rawReply: String, turnIndex: Int): Decision {
        val jsonStr = extractFirstBalancedJsonObject(rawReply)
            ?: return Decision.Done(rawReply.trim().ifBlank { "Done" })
        val obj = JSONObject(jsonStr)
        if (obj.has("done")) {
            return Decision.Done(obj.optString("done").ifBlank { "Done" })
        }
        val thought = obj.optString("thought").trim()
        val stepsArr = obj.optJSONArray("steps")
        if (stepsArr != null && stepsArr.length() > 0) {
            val calls = mutableListOf<GeminiLiveProtocol.ToolCallRequest>()
            for (i in 0 until stepsArr.length()) {
                val s = stepsArr.optJSONObject(i) ?: continue
                val name = s.optString("tool").trim()
                val args = s.optJSONObject("args") ?: JSONObject()
                if (name.isNotBlank()) {
                    calls.add(
                        GeminiLiveProtocol.ToolCallRequest(
                            id = "http_${turnIndex}_$i",
                            name = name,
                            args = args,
                        ),
                    )
                }
            }
            if (calls.isNotEmpty()) {
                return Decision.Batch(thought, calls)
            }
        }
        val tool = obj.optString("tool").trim()
        if (tool.isNotBlank()) {
            val args = obj.optJSONObject("args") ?: JSONObject()
            return Decision.Single(
                thought = thought,
                call = GeminiLiveProtocol.ToolCallRequest(
                    id = "http_${turnIndex}_0",
                    name = tool,
                    args = args,
                ),
            )
        }
        return Decision.Done(thought.ifBlank { "Done" })
    }

    fun extractFirstBalancedJsonObject(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val ch = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\' && inString) {
                escaped = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (ch == '{') depth++
                else if (ch == '}') {
                    depth--
                    if (depth == 0) {
                        return text.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }
}
