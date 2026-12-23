package com.bluecom.media

/** Sums 16-bit PCM from several senders into one output frame with hard clipping. */
class PcmMixer(private val samples: Int) {
    private val accumulator = IntArray(samples)
    private var sources = 0

    fun clear() {
        accumulator.fill(0)
        sources = 0
    }

    fun add(pcm: ShortArray, count: Int = pcm.size) {
        for (i in 0 until minOf(count, samples)) accumulator[i] += pcm[i].toInt()
        sources++
    }

    val isEmpty: Boolean get() = sources == 0

    /** Writes the mix scaled by [gain] into [out]. */
    fun mixTo(out: ShortArray, gain: Float = 1f) {
        for (i in 0 until samples) {
            val v = (accumulator[i] * gain).toInt()
            out[i] = v.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }
}
