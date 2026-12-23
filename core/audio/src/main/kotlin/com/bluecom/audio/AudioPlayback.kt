package com.bluecom.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.bluecom.media.AudioPacket
import com.bluecom.media.AudioProfile
import com.bluecom.media.JitterBuffer
import com.bluecom.media.PcmMixer
import java.util.concurrent.ConcurrentHashMap

data class SourceStats(
    val sourceId: Long,
    val jitter: JitterBuffer.Stats,
    /** Arrival time minus capture time, both on this phone's clock; null when the sender's clock offset is unknown. */
    val networkDelayMs: Long?,
    val lastHeardMs: Long,
)

/**
 * Jitter buffers per sender → Opus decode (48 kHz) → mix → AudioTrack, paced by the blocking
 * AudioTrack write on a dedicated audio-priority thread.
 */
internal class AudioPlayback(
    private val onError: (String) -> Unit,
) {
    private class Source(val id: Long) {
        val lock = Any()
        val buffer = JitterBuffer()
        val decoder = OpusDecoder(OUTPUT_RATE)
        @Volatile var lastHeardMs = 0L
        @Volatile var networkDelayMs: Long? = null
    }

    private val sources = ConcurrentHashMap<Long, Source>()
    @Volatile private var running = false
    private var thread: Thread? = null
    private var track: AudioTrack? = null

    @Volatile var gain = 1f
    @Volatile var muted = false
    @Volatile var outputLatencyMs = 0
        private set

    fun start(): Result<Unit> {
        if (running) return Result.success(Unit)
        val minBuffer = AudioTrack.getMinBufferSize(OUTPUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return Result.failure(IllegalStateException("Audio output unavailable"))
        val audioTrack = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(OUTPUT_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(maxOf(minBuffer, FRAME_SAMPLES * 2 * 2))
                .build()
        } catch (e: Exception) {
            return Result.failure(e)
        }
        outputLatencyMs = audioTrack.bufferSizeInFrames * 1000 / OUTPUT_RATE
        track = audioTrack
        running = true
        thread = Thread({ loop(audioTrack) }, "bluecom-playout").also { it.start() }
        return Result.success(Unit)
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
        track = null
        sources.values.forEach { synchronized(it.lock) { it.decoder.close() } }
        sources.clear()
    }

    fun submit(sourceId: Long, packet: AudioPacket, arrivalMs: Long, captureLocalMs: Long?) {
        if (!running) return
        val source = sources.getOrPut(sourceId) { Source(sourceId) }
        synchronized(source.lock) {
            if (packet.startOfSpurt && !source.buffer.isPlaying) source.buffer.reset()
            packet.frames.forEachIndexed { i, opus ->
                source.buffer.push(packet.firstFrameIndex + i.toUInt(), opus, arrivalMs)
            }
        }
        source.lastHeardMs = arrivalMs
        source.networkDelayMs = captureLocalMs?.let { arrivalMs - it }
    }

    fun stats(): List<SourceStats> = sources.values.map {
        SourceStats(it.id, synchronized(it.lock) { it.buffer.stats }, it.networkDelayMs, it.lastHeardMs)
    }

    /** Ids of senders whose audio is currently being played. */
    fun activeSources(): Set<Long> = sources.values.filter { synchronized(it.lock) { it.buffer.isPlaying } }.map { it.id }.toSet()

    private fun loop(audioTrack: AudioTrack) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val pcm = ShortArray(FRAME_SAMPLES)
        val out = ShortArray(FRAME_SAMPLES)
        val mixer = PcmMixer(FRAME_SAMPLES)
        try {
            audioTrack.play()
            while (running) {
                val now = SystemClock.elapsedRealtime()
                mixer.clear()
                for (source in sources.values) {
                    synchronized(source.lock) {
                        val samples = when (val o = source.buffer.pop(now)) {
                            is JitterBuffer.Output.Play -> source.decoder.decode(o.opus, pcm)
                            is JitterBuffer.Output.Conceal ->
                                if (o.fecSource != null) source.decoder.decode(o.fecSource, pcm, fromFec = true)
                                else source.decoder.decode(null, pcm)
                            JitterBuffer.Output.Idle -> 0
                        }
                        if (samples > 0) mixer.add(pcm, samples)
                    }
                    if (now - source.lastHeardMs > SOURCE_TIMEOUT_MS) {
                        sources.remove(source.id)?.let { synchronized(it.lock) { it.decoder.close() } }
                    }
                }
                if (mixer.isEmpty || muted) out.fill(0) else mixer.mixTo(out, gain)
                val written = audioTrack.write(out, 0, out.size)
                if (written < 0) {
                    onError("Audio output failed ($written)")
                    break
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "playout failed", e)
            onError(e.message ?: "playout failed")
        } finally {
            runCatching { audioTrack.stop() }
            audioTrack.release()
            running = false
        }
    }

    companion object {
        const val OUTPUT_RATE = 48_000
        const val FRAME_SAMPLES = OUTPUT_RATE * AudioProfile.FRAME_MS / 1000
        private const val SOURCE_TIMEOUT_MS = 30_000L
        private const val TAG = "AudioPlayback"
    }
}
