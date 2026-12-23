package com.bluecom.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bluecom.media.AudioProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** Runs the real native libopus and RNNoise on a device or emulator. */
@RunWith(AndroidJUnit4::class)
class OpusCodecTest {

    private val frame = OpusEncoder.SAMPLES_PER_FRAME

    private fun tone(index: Int, hz: Double = 440.0, amplitude: Double = 8000.0) = ShortArray(frame) { i ->
        val t = (index * frame + i).toDouble() / OpusEncoder.INPUT_RATE
        (sin(2 * PI * hz * t) * amplitude).toInt().toShort()
    }

    private fun rms(pcm: ShortArray) = sqrt(pcm.sumOf { it.toDouble() * it } / pcm.size)

    @Test
    fun encodesWithinBitrateBudgetAndDecodesAudibleSignal() {
        for (profile in AudioProfile.entries) {
            OpusEncoder(profile).use { encoder ->
                OpusDecoder(48_000).use { decoder ->
                    val pcm = ShortArray(decoder.samplesPerFrame)
                    var bytes = 0
                    var lastRms = 0.0
                    repeat(50) { index ->
                        val opus = encoder.encode(tone(index))
                        bytes += opus.size
                        assertEquals(decoder.samplesPerFrame, decoder.decode(opus, pcm))
                        lastRms = rms(pcm)
                    }
                    val kbps = bytes * 8 / 1000.0 // 50 frames = 1 s
                    assertTrue("$profile used $kbps kbit/s", kbps < profile.bitrate / 1000.0 * 1.5)
                    assertTrue("$profile decoded silence", lastRms > 1000)
                }
            }
        }
    }

    @Test
    fun concealmentAndFecProduceFullFrames() {
        OpusEncoder(AudioProfile.BALANCED).use { encoder ->
            OpusDecoder(48_000).use { decoder ->
                val pcm = ShortArray(decoder.samplesPerFrame)
                val frames = (0 until 5).map { encoder.encode(tone(it)) }
                decoder.decode(frames[0], pcm)
                assertEquals(decoder.samplesPerFrame, decoder.decode(null, pcm))
                assertEquals(decoder.samplesPerFrame, decoder.decode(frames[2], pcm, fromFec = true))
                assertEquals(decoder.samplesPerFrame, decoder.decode(frames[2], pcm))
            }
        }
        assertTrue(OpusEncoder.libraryVersion.startsWith("libopus 1.5"))
    }

    @Test
    fun rnnoiseStronglyAttenuatesStationaryNoise() {
        val random = Random(42)
        RnNoise().use { denoiser ->
            var inputEnergy = 0.0
            var outputEnergy = 0.0
            // 2 s of white noise; skip the first 0.5 s while the model adapts.
            repeat(100) { index ->
                val pcm = ShortArray(frame) { (random.nextGaussian() * 3000).toInt().toShort() }
                val before = rms(pcm)
                denoiser.process(pcm)
                if (index >= 25) {
                    inputEnergy += before
                    outputEnergy += rms(pcm)
                }
            }
            val reductionDb = 20 * kotlin.math.log10(inputEnergy / outputEnergy)
            android.util.Log.i("BlueComTest", "RNNoise white-noise reduction: %.1f dB".format(reductionDb))
            assertTrue("noise only reduced by $reductionDb dB", reductionDb > 10)
        }
    }

    @Test
    fun rnnoiseFrameSizeMatchesTwentyMillisecondFrames() {
        RnNoise().use { denoiser ->
            val pcm = tone(0)
            val vad = denoiser.process(pcm)
            assertTrue(vad in 0f..1f)
        }
    }
}
