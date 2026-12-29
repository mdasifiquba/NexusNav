package com.example.mycompose.mouse.capture

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Continuous streaming voice listener using Android SpeechRecognizer with partial transcripts
 * for BYOK HTTP providers (OpenAI-compatible & Anthropic), mirroring BUADive's partial-speech steering.
 */
class SpeechCommandStreamer(
    private val context: Context,
    private val languageHint: String,
    private val onPartialTranscript: (String) -> Unit,
    private val onFinalTranscript: (String) -> Unit,
    private val onVoiceActivity: (Boolean) -> Unit,
    private val onVoiceLevel: (Float) -> Unit,
    private val onError: (String) -> Unit,
) : AutoCloseable {

    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private var recognizer: SpeechRecognizer? = null
    private var paused = false

    fun start() {
        main.post {
            if (closed.get()) return@post
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                onError("On-device/Google Speech Recognition service unavailable for this provider.")
                return@post
            }
            recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(createListener())
            }
            beginListening()
        }
    }

    fun setPaused(shouldPause: Boolean) {
        main.post {
            paused = shouldPause
            if (shouldPause) {
                runCatching { recognizer?.cancel() }
                onVoiceActivity(false)
                onVoiceLevel(0f)
            } else if (!closed.get()) {
                beginListening()
            }
        }
    }

    private fun beginListening() {
        if (closed.get() || paused) return
        val rec = recognizer ?: return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            val langTag = when {
                languageHint.equals("Hindi", ignoreCase = true) -> "hi-IN"
                languageHint.equals("Hinglish", ignoreCase = true) -> "en-IN"
                languageHint.equals("English", ignoreCase = true) -> "en-US"
                else -> null
            }
            if (langTag != null) {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
            }
        }
        runCatching { rec.startListening(intent) }
    }

    private fun scheduleRestart(delayMs: Long = 160L) {
        if (closed.get() || paused) return
        main.postDelayed({ beginListening() }, delayMs)
    }

    private fun createListener() = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}

        override fun onBeginningOfSpeech() {
            onVoiceActivity(true)
        }

        override fun onRmsChanged(rmsdB: Float) {
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            onVoiceLevel(normalized)
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            onVoiceActivity(false)
            onVoiceLevel(0f)
        }

        override fun onError(error: Int) {
            onVoiceActivity(false)
            onVoiceLevel(0f)
            if (closed.get()) return
            val delay = when (error) {
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 450L
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 140L
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    onError("Microphone permission denied")
                    return
                }
                else -> 600L
            }
            scheduleRestart(delay)
        }

        override fun onResults(results: Bundle?) {
            onVoiceActivity(false)
            onVoiceLevel(0f)
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            if (text.isNotEmpty()) {
                onFinalTranscript(text)
            }
            scheduleRestart(140L)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            if (text.isNotEmpty()) {
                onPartialTranscript(text)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    override fun close() {
        if (closed.getAndSet(true)) return
        main.post {
            main.removeCallbacksAndMessages(null)
            runCatching { recognizer?.destroy() }
            recognizer = null
        }
    }
}
