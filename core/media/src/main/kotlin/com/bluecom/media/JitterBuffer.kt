package com.bluecom.media

import java.util.TreeMap
import kotlin.math.abs

/**
 * Adaptive jitter buffer for one sender, working in 20 ms frames.
 *
 * Call [push] for every received frame and [pop] once per frame period from the playout clock.
 * Frames that arrive after their playout slot are dropped; there is no retransmission.
 * On reliable in-order transports a loss shows up as a stall followed by a burst, so the buffer
 * discards backlog beyond the target delay to get back to real time instead of playing stale audio.
 */
class JitterBuffer(
    private val minDelayMs: Int = 40,
    private val maxDelayMs: Int = 200,
    private val frameMs: Int = AudioProfile.FRAME_MS,
    private val maxFrames: Int = 50,
    private val concealFrames: Int = 3,
) {
    sealed interface Output {
        data class Play(val opus: ByteArray) : Output

        /** Slot is missing. [fecSource] is the next frame if present; Opus can rebuild from its FEC data. */
        data class Conceal(val fecSource: ByteArray?) : Output

        data object Idle : Output
    }

    data class Stats(
        val received: Long = 0,
        val played: Long = 0,
        val concealed: Long = 0,
        val late: Long = 0,
        val duplicates: Long = 0,
        val discarded: Long = 0,
        val targetDelayMs: Int = 0,
        val bufferedMs: Int = 0,
    ) {
        val lossRatio: Double get() = if (played + concealed == 0L) 0.0 else concealed.toDouble() / (played + concealed)
    }

    private val frames = TreeMap<Long, Frame>()
    private var lastExtended: Long? = null
    private var nextIndex: Long? = null
    private var emptyPops = 0

    private var jitterMs = 0.0
    private var lastTransit: Long? = null

    var stats = Stats(targetDelayMs = minDelayMs)
        private set

    val isPlaying: Boolean get() = nextIndex != null

    private class Frame(val opus: ByteArray, val arrivalMs: Long)

    fun push(frameIndex: UInt, opus: ByteArray, arrivalMs: Long) {
        val index = extend(frameIndex)
        stats = stats.copy(received = stats.received + 1)
        updateJitter(index, arrivalMs)

        val playhead = nextIndex
        if (playhead != null && index < playhead) {
            stats = stats.copy(late = stats.late + 1)
            return
        }
        if (frames.containsKey(index)) {
            stats = stats.copy(duplicates = stats.duplicates + 1)
            return
        }
        frames[index] = Frame(opus, arrivalMs)
        while (frames.size > maxFrames) {
            val dropped = frames.pollFirstEntry().key
            stats = stats.copy(discarded = stats.discarded + 1)
            if (playhead != null && dropped >= playhead) nextIndex = dropped + 1
        }
    }

    fun pop(nowMs: Long): Output {
        val output = popInternal(nowMs)
        stats = stats.copy(bufferedMs = bufferedMs())
        return output
    }

    fun reset() {
        frames.clear()
        nextIndex = null
        emptyPops = 0
        lastTransit = null
    }

    private fun popInternal(nowMs: Long): Output {
        var playhead = nextIndex
        if (playhead == null) {
            val first = frames.firstEntry() ?: return Output.Idle
            val spanMs = ((frames.lastKey() - first.key + 1) * frameMs).toInt()
            val waitedMs = nowMs - first.value.arrivalMs
            if (spanMs < targetDelay() && waitedMs < targetDelay()) return Output.Idle
            playhead = first.key
            nextIndex = playhead
            emptyPops = 0
        }

        trimBacklog(playhead)
        playhead = nextIndex!!

        val frame = frames.remove(playhead)
        if (frame != null) {
            nextIndex = playhead + 1
            emptyPops = 0
            stats = stats.copy(played = stats.played + 1)
            return Output.Play(frame.opus)
        }

        if (frames.isEmpty()) {
            emptyPops++
            if (emptyPops > concealFrames) {
                // Talk spurt over (or link stalled too long): stop and re-buffer on the next frame.
                nextIndex = null
                emptyPops = 0
                return Output.Idle
            }
        }
        nextIndex = playhead + 1
        stats = stats.copy(concealed = stats.concealed + 1)
        return Output.Conceal(frames[playhead + 1]?.opus)
    }

    private fun trimBacklog(playhead: Long) {
        val limit = targetDelay() + CATCH_UP_SLACK_MS
        var head = playhead
        while (frames.isNotEmpty() && (frames.lastKey() - head + 1) * frameMs > limit) {
            val oldest = frames.firstKey()
            if (oldest <= head) {
                frames.remove(oldest)
                stats = stats.copy(discarded = stats.discarded + 1)
                head = maxOf(head, oldest + 1)
            } else {
                head = oldest
            }
        }
        nextIndex = head
    }

    private fun bufferedMs(): Int {
        val head = nextIndex ?: frames.firstEntry()?.key ?: return 0
        if (frames.isEmpty()) return 0
        return ((frames.lastKey() - head + 1).coerceAtLeast(0) * frameMs).toInt()
    }

    private fun targetDelay(): Int {
        val target = (2 * frameMs + 3 * jitterMs).toInt().coerceIn(minDelayMs, maxDelayMs)
        if (target != stats.targetDelayMs) stats = stats.copy(targetDelayMs = target)
        return target
    }

    /** RFC 3550 style interarrival jitter, relative to the sender's frame clock. */
    private fun updateJitter(index: Long, arrivalMs: Long) {
        val transit = arrivalMs - index * frameMs
        val previous = lastTransit
        lastTransit = transit
        if (previous != null) jitterMs += (abs(transit - previous) - jitterMs) / 16.0
    }

    /** Maps the 32-bit wrapping frame index onto a monotonic 64-bit line. */
    private fun extend(index: UInt): Long {
        val last = lastExtended
        val extended = if (last == null) {
            index.toLong()
        } else {
            val base = last and 0xFFFF_FFFFL.inv()
            val candidates = longArrayOf(base - WRAP + index.toLong(), base + index.toLong(), base + WRAP + index.toLong())
            candidates.minBy { abs(it - last) }
        }
        if (last == null || extended > last) lastExtended = extended
        return extended
    }

    private companion object {
        const val WRAP = 0x1_0000_0000L
        const val CATCH_UP_SLACK_MS = 80
    }
}
