package com.example.mycompose.mouse.capture

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import android.util.Log
import com.example.mycompose.mouse.live.GeminiLiveProtocol
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Plays 24 kHz 16-bit mono PCM audio chunks streamed from Gemini Live using
 * USAGE_VOICE_COMMUNICATION so hardware AcousticEchoCanceler subtracts speaker output.
 * Emits normalized speech amplitude levels for realistic cursor lip-sync.
 */
class AudioPlayer(
    private val onPlaybackStateChanged: (playing: Boolean) -> Unit = {},
    private val onSpeechLevel: (level: Float) -> Unit = {},
    private val onSpeechShape: (level: Float, shape: Float) -> Unit = { _, _ -> },
) : AutoCloseable {

    private val queue = LinkedBlockingQueue<ByteArray>()
    private val running = AtomicBoolean(true)

    private val minBuf = AudioTrack.getMinBufferSize(
        GeminiLiveProtocol.OUTPUT_AUDIO_SAMPLE_RATE,
        AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
    ).coerceAtLeast(4096)

    private val track: AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setSampleRate(GeminiLiveProtocol.OUTPUT_AUDIO_SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
        )
        .setBufferSizeInBytes(minBuf)
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        .build()

    private val playbackLock = Any()

    private val worker = Thread({
        runCatching { track.play() }
        var isPlaying = false
        while (running.get()) {
            val chunk = runCatching { queue.poll(180, TimeUnit.MILLISECONDS) }.getOrNull()
            if (!running.get()) break
            if (chunk == null) {
                if (isPlaying) {
                    isPlaying = false
                    onSpeechLevel(0f)
                    onSpeechShape(0f, 0.5f)
                    onPlaybackStateChanged(false)
                }
                continue
            }
            if (chunk.isEmpty()) continue
            if (!isPlaying) {
                isPlaying = true
                onPlaybackStateChanged(true)
            }
            val (level, shape) = computeChunkEnvelope(chunk)
            onSpeechLevel(level)
            onSpeechShape(level, shape)
            synchronized(playbackLock) {
                if (!running.get()) return@synchronized
                var offset = 0
                while (offset < chunk.size && running.get()) {
                    val written = track.write(chunk, offset, chunk.size - offset, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    offset += written
                }
            }
        }
    }, "Mouse-AudioOut").apply { start() }

    fun enqueue(pcmBase64: String) {
        if (!running.get()) return
        val bytes = runCatching { Base64.decode(pcmBase64, Base64.DEFAULT) }.getOrNull() ?: return
        if (bytes.isNotEmpty()) {
            queue.offer(bytes)
        }
    }

    fun flushOnInterrupt() {
        queue.clear()
        onSpeechLevel(0f)
        onSpeechShape(0f, 0.5f)
        onPlaybackStateChanged(false)
        synchronized(playbackLock) {
            runCatching {
                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    track.pause()
                    track.flush()
                    track.play()
                }
            }.onFailure {
                Log.w(TAG, "AudioTrack flush failed: ${it.javaClass.simpleName}")
            }
        }
    }

    override fun close() {
        if (!running.getAndSet(false)) return
        queue.clear()
        queue.offer(ByteArray(0))
        worker.interrupt()
        runCatching { worker.join(300) }
        synchronized(playbackLock) {
            runCatching {
                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
                track.release()
            }
        }
    }

    private fun computeChunkEnvelope(pcm: ByteArray): Pair<Float, Float> {
        var sum = 0.0
        var samples = 0
        var zeroCrossings = 0
        var prevSample = 0
        var i = 0
        while (i + 1 < pcm.size) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = (hi shl 8) or lo
            sum += sample * sample
            if (samples > 0 && ((prevSample < 0 && sample >= 0) || (prevSample >= 0 && sample < 0))) {
                zeroCrossings++
            }
            prevSample = sample
            samples++
            i += 4 // stride 2 samples (effective 12 kHz rate)
        }
        if (samples == 0) return 0f to 0.5f
        val rms = sqrt(sum / samples)
        val level = ((rms - 120.0) / 3600.0).toFloat().coerceIn(0f, 1f)
        // Normalized zero-crossing rate maps rounded "O" vowels (~0.0) to wide "E/I" & fricatives (~1.0)
        val zcr = zeroCrossings.toFloat() / samples.coerceAtLeast(1)
        val shape = ((zcr - 0.07f) / 0.26f).coerceIn(0f, 1f)
        return level to shape
    }

    companion object {
        private const val TAG = "MouseAudioPlayer"
    }
}
