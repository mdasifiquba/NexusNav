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

/**
 * Plays 24 kHz 16-bit mono PCM audio chunks streamed from Gemini Live using
 * USAGE_VOICE_COMMUNICATION so hardware AcousticEchoCanceler subtracts speaker output.
 * Supports immediate queue flushing on barge-in.
 */
class AudioPlayer(
    private val onPlaybackStateChanged: (playing: Boolean) -> Unit = {},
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
                    onPlaybackStateChanged(false)
                }
                continue
            }
            if (chunk.isEmpty()) continue
            if (!isPlaying) {
                isPlaying = true
                onPlaybackStateChanged(true)
            }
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

    companion object {
        private const val TAG = "MouseAudioPlayer"
    }
}
