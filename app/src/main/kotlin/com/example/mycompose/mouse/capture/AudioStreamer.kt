package com.example.mycompose.mouse.capture

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Captures 16 kHz 16-bit mono PCM audio using VOICE_RECOGNITION for clear pickup,
 * with AGC/NS/AEC enabled when available, and emits low-latency 30 ms base64 chunks.
 */
class AudioStreamer(
    private val onAudioChunk: (pcmBase64: String) -> Unit,
    private val onVoiceActivity: (speaking: Boolean) -> Unit,
    private val onVoiceLevel: (level: Float) -> Unit = {},
    private val onError: (String) -> Unit,
) : AutoCloseable {

    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var recorder: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var agc: AutomaticGainControl? = null
    private var ns: NoiseSuppressor? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (running.getAndSet(true)) return

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(CHUNK_BYTES * 4)

        val audioRecord = createRecorder(minBuf)
        if (audioRecord == null) {
            running.set(false)
            onError("Could not initialize microphone recorder")
            return
        }

        val sessionId = audioRecord.audioSessionId
        if (AcousticEchoCanceler.isAvailable()) {
            runCatching {
                AcousticEchoCanceler.create(sessionId)?.apply {
                    enabled = true
                    aec = this
                }
            }
        }
        if (AutomaticGainControl.isAvailable()) {
            runCatching {
                AutomaticGainControl.create(sessionId)?.apply {
                    enabled = true
                    agc = this
                }
            }
        }
        if (NoiseSuppressor.isAvailable()) {
            runCatching {
                NoiseSuppressor.create(sessionId)?.apply {
                    enabled = true
                    ns = this
                }
            }
        }

        recorder = audioRecord
        audioRecord.startRecording()

        workerThread = Thread({
            val buffer = ByteArray(CHUNK_BYTES)
            var lastSpeaking = false
            while (running.get()) {
                val read = audioRecord.read(buffer, 0, buffer.size)
                if (read > 0) {
                    val encoded = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
                    onAudioChunk(encoded)
                    val rms = computeRms(buffer, read)
                    val normalizedLevel = ((rms - 120.0) / 1800.0).toFloat().coerceIn(0f, 1f)
                    onVoiceLevel(normalizedLevel)
                    val speaking = rms > VOICE_RMS_THRESHOLD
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
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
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
        runCatching { ns?.release() }
        ns = null
        runCatching { agc?.release() }
        agc = null
        runCatching { aec?.release() }
        aec = null
        runCatching { recorder?.release() }
        recorder = null
    }

    companion object {
        private const val TAG = "MouseAudioStreamer"
        const val SAMPLE_RATE = 16_000
        // 20 ms per chunk at 16 kHz 16-bit mono = 640 bytes for real-time VoIP responsiveness
        private const val CHUNK_BYTES = 640
        private const val VOICE_RMS_THRESHOLD = 240.0
    }
}
