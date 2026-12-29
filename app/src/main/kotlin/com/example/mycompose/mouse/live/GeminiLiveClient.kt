package com.example.mycompose.mouse.live

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * OkHttp WebSocket client for Gemini Multimodal Live API (BidiGenerateContent).
 * Never logs the endpoint URL or API key.
 */
class GeminiLiveClient(
    private val apiKey: String,
    private val setupOptions: GeminiLiveProtocol.SetupOptions,
    private val listener: Listener,
) : AutoCloseable {

    interface Listener {
        fun onSetupComplete()
        fun onAudioChunk(pcmBase64: String, mimeType: String)
        fun onInputTranscription(text: String)
        fun onOutputTranscription(text: String)
        fun onInterrupted()
        fun onTurnComplete()
        fun onToolCalls(calls: List<GeminiLiveProtocol.ToolCallRequest>)
        fun onError(message: String)
        fun onClosed(reason: String)
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val closed = AtomicBoolean(false)
    private val ready = AtomicBoolean(false)

    @Volatile
    private var webSocket: WebSocket? = null

    fun connect() {
        if (closed.get()) return
        val request = Request.Builder()
            .url(GeminiLiveProtocol.buildEndpointUrl(apiKey))
            .build()

        webSocket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (closed.get()) {
                        webSocket.close(1000, "Closed")
                        return
                    }
                    val setupJson = GeminiLiveProtocol.buildSetupMessage(setupOptions).toString()
                    webSocket.send(setupJson)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleServerPayload(text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    handleServerPayload(bytes.string(StandardCharsets.UTF_8))
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    ready.set(false)
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    ready.set(false)
                    if (!closed.getAndSet(true)) {
                        listener.onClosed(reason.ifBlank { "Connection closed ($code)" })
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    ready.set(false)
                    if (!closed.getAndSet(true)) {
                        val codePart = response?.code?.let { " (HTTP $it)" }.orEmpty()
                        val msg = (t.message ?: t.javaClass.simpleName) + codePart
                        Log.w(TAG, "Gemini Live WebSocket failure: ${t.javaClass.simpleName}$codePart")
                        listener.onError(msg)
                    }
                }
            },
        )
    }

    private fun handleServerPayload(payload: String) {
        if (closed.get()) return
        for (event in GeminiLiveProtocol.parseServerMessage(payload)) {
            when (event) {
                is GeminiLiveProtocol.ServerEvent.SetupComplete -> {
                    ready.set(true)
                    listener.onSetupComplete()
                }
                is GeminiLiveProtocol.ServerEvent.AudioChunk ->
                    listener.onAudioChunk(event.pcmBase64, event.mimeType)
                is GeminiLiveProtocol.ServerEvent.InputTranscription ->
                    listener.onInputTranscription(event.text)
                is GeminiLiveProtocol.ServerEvent.OutputTranscription ->
                    listener.onOutputTranscription(event.text)
                is GeminiLiveProtocol.ServerEvent.Interrupted ->
                    listener.onInterrupted()
                is GeminiLiveProtocol.ServerEvent.TurnComplete ->
                    listener.onTurnComplete()
                is GeminiLiveProtocol.ServerEvent.ToolCalls ->
                    listener.onToolCalls(event.calls)
                is GeminiLiveProtocol.ServerEvent.Error ->
                    listener.onError(event.message)
            }
        }
    }

    fun isReady(): Boolean = ready.get() && !closed.get()

    fun canSendVideoFrame(): Boolean {
        val ws = webSocket ?: return false
        return isReady() && ws.queueSize() <= MAX_VIDEO_BACKLOG_BYTES
    }

    fun sendAudioChunk(pcmBase64: String): Boolean {
        if (!isReady()) return false
        val payload = """{"realtimeInput":{"audio":{"mimeType":"${GeminiLiveProtocol.INPUT_AUDIO_MIME}","data":"$pcmBase64"}}}"""
        return webSocket?.send(payload) == true
    }

    fun sendAudioStreamEnd(): Boolean {
        if (!isReady()) return false
        val payload = """{"realtimeInput":{"audioStreamEnd":true}}"""
        return webSocket?.send(payload) == true
    }

    fun sendScreenFrame(jpegBase64: String): Boolean {
        if (!canSendVideoFrame()) return false
        val payload = """{"realtimeInput":{"video":{"mimeType":"image/jpeg","data":"$jpegBase64"}}}"""
        return webSocket?.send(payload) == true
    }

    fun sendFrameContext(
        generation: Long,
        screenWidth: Int,
        screenHeight: Int,
        focusedPackage: String?,
    ): Boolean {
        if (!isReady()) return false
        val payload = GeminiLiveProtocol.buildFrameContextMessage(
            generation = generation,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            focusedPackage = focusedPackage,
        ).toString()
        return webSocket?.send(payload) == true
    }

    fun sendSteeringContext(note: String): Boolean {
        if (!isReady() || note.isBlank()) return false
        val payload = GeminiLiveProtocol.buildSteeringContextMessage(note).toString()
        return webSocket?.send(payload) == true
    }

    fun sendToolResponse(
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
    ): Boolean {
        if (closed.get()) return false
        val payload = GeminiLiveProtocol.buildToolResponse(
            callId = callId,
            name = name,
            success = success,
            message = message,
            generation = generation,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            focusedApp = focusedApp,
            uiElementsSummary = uiElementsSummary,
            userSteering = userSteering,
        ).toString()
        return webSocket?.send(payload) == true
    }

    override fun close() {
        if (closed.getAndSet(true)) return
        ready.set(false)
        runCatching { webSocket?.close(1000, "Session stopped") }
        webSocket = null
        client.dispatcher.executorService.shutdown()
    }

    companion object {
        private const val TAG = "MouseLiveClient"
        private const val MAX_VIDEO_BACKLOG_BYTES = 20_000L
    }
}
