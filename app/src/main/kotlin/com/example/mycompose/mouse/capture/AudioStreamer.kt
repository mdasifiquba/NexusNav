package com.example.mycompose.mouse.capture

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Captures 16 kHz 16-bit mono PCM audio using wideband VOICE_RECOGNITION first (crisp ASR gain
 * at normal speaking distance without narrowband VoIP muffling), paired with hardware AEC when
 * available and continuous unmodified PCM streaming so Gemini's server VAD hears every syllable.
 */
class AudioStreamer(
    private val onAudioChunk: (pcmBase64: String) -> Unit,
    private val onVoiceActivity: (speaking: Boolean) -> Unit,
    private val onVoiceLevel: (level: Float) -> Unit = {},
    private val onSpeechStreamEnd: () -> Unit = {},
    private val onError: (String) -> Unit,
) : AutoCloseable {

    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var recorder: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (running.getAndSet(true)) return

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(CHUNK_BYTES * 3)

        val audioRecord = createRecorder(minBuf)
        if (audioRecord == null) {
            running.set(false)
            onError("Could not initialize microphone recorder")
            return
        }

        if (AcousticEchoCanceler.isAvailable()) {
            runCatching {
                AcousticEchoCanceler.create(audioRecord.audioSessionId)?.apply {
                    enabled = true
                    aec = this
                }
            }
        }

        recorder = audioRecord
        audioRecord.startRecording()

        workerThread = Thread({
            val buffer = ByteArray(CHUNK_BYTES)
            val preRoll = ArrayDeque<String>(PRE_ROLL_CHUNKS + 1)
            var lastSpeaking = false
            var streamingSpeech = false
            var lastSpeechAtMs = 0L
            var lastLevelUiAt = 0L
            var noiseFloor = INITIAL_NOISE_FLOOR_RMS

            while (running.get()) {
                val read = audioRecord.read(buffer, 0, buffer.size)
                if (read > 0) {
                    val now = SystemClock.elapsedRealtime()
                    val encoded = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
                    val rms = computeRms(buffer, read)
                    val threshold = (noiseFloor * NOISE_MULTIPLIER).coerceIn(MIN_SPEECH_RMS, MAX_ADAPTIVE_THRESHOLD_RMS)
                    val voiced = rms > threshold
                    if (!streamingSpeech && rms < threshold) {
                        noiseFloor = (noiseFloor * 0.95 + rms * 0.05).coerceIn(25.0, 180.0)
                    }

                    if (voiced) {
                        lastSpeechAtMs = now
                    }
                    val speaking = voiced || (lastSpeaking && now - lastSpeechAtMs < UI_HOLD_MS)

                    if (voiced) {
                        if (!streamingSpeech) {
                            streamingSpeech = true
                            // Flush recent pre-roll chunks so initial syllables are never clipped.
                            while (preRoll.isNotEmpty()) {
                                onAudioChunk(preRoll.removeFirst())
                            }
                        }
                        onAudioChunk(encoded)
                    } else if (streamingSpeech) {
                        if (now - lastSpeechAtMs < SPEECH_END_HANGOVER_MS) {
                            onAudioChunk(encoded)
                        } else {
                            streamingSpeech = false
                            onSpeechStreamEnd()
                        }
                    } else {
                        if (preRoll.size >= PRE_ROLL_CHUNKS) {
                            preRoll.removeFirst()
                        }
                        preRoll.addLast(encoded)
                    }

                    if (now - lastLevelUiAt >= UI_LEVEL_INTERVAL_MS) {
                        lastLevelUiAt = now
                        val normalizedLevel = ((rms - 100.0) / 1600.0).toFloat().coerceIn(0f, 1f)
                        onVoiceLevel(normalizedLevel)
                    }
                    if (speaking != lastSpeaking) {
                        lastSpeaking = speaking
                        onVoiceActivity(speaking)
                    }
                } else if (read < 0) {
                    Log.w(TAG, "AudioRecord read error: $read")
                    break
                }
            }
        }, "Mouse-AudioIn").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    @SuppressLint("MissingPermission")
    private fun createRecorder(bufferSize: Int): AudioRecord? {
        for (source in listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC,
        )) {
            val candidate = runCatching {
                AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(bufferSize)
                    .build()
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            candidate?.release()
        }
        return null
    }

    private fun computeRms(pcm: ByteArray, length: Int): Double {
        var sum = 0.0
        var samples = 0
        var i = 0
        while (i + 1 < length) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = (hi shl 8) or lo
            sum += sample * sample
            samples++
            i += 2
        }
        return if (samples == 0) 0.0 else sqrt(sum / samples)
    }

    override fun close() {
        if (!running.getAndSet(false)) return
        runCatching { recorder?.stop() }
        runCatching { workerThread?.join(300) }
        workerThread = null
        runCatching { aec?.release() }
        aec = null
        runCatching { recorder?.release() }
        recorder = null
    }

    companion object {
        private const val TAG = "MouseAudioStreamer"
        const val SAMPLE_RATE = 16_000
        // 20 ms per chunk at 16 kHz 16-bit mono = 640 bytes
        private const val CHUNK_BYTES = 640
        private const val PRE_ROLL_CHUNKS = 7
        private const val SPEECH_END_HANGOVER_MS = 420L
        private const val UI_HOLD_MS = 140L
        private const val UI_LEVEL_INTERVAL_MS = 65L
        private const val INITIAL_NOISE_FLOOR_RMS = 65.0
        private const val NOISE_MULTIPLIER = 2.2
        private const val MIN_SPEECH_RMS = 115.0
        private const val MAX_ADAPTIVE_THRESHOLD_RMS = 380.0
    }
}
