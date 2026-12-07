package io.hapticlabs.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class TimeStretcherTest {

    /**
     * @return A second of a 440 Hz sine, as 16-bit PCM at [SAMPLE_RATE] with [channelCount]
     * channels
     */
    private fun sinePcm(channelCount: Int): ByteArray {
        val buffer = ByteBuffer.allocate(SAMPLE_RATE * channelCount * Short.SIZE_BYTES).order(ByteOrder.nativeOrder())
        repeat(SAMPLE_RATE) { frame ->
            val sample = (sin(2 * PI * SINE_FREQUENCY * frame / SAMPLE_RATE) * Short.MAX_VALUE / 2).toInt().toShort()
            repeat(channelCount) { buffer.putShort(sample) }
        }
        return buffer.array()
    }

    private fun stretched(pcm: ByteArray, channelCount: Int, durationScale: Float): ByteArray =
        TimeStretcher(SAMPLE_RATE, channelCount, durationScale).use { stretcher ->
            val stretchedPcm = ByteArrayOutputStream()
            // In chunks, like decoded audio
            val chunkSize = 1024 * channelCount * Short.SIZE_BYTES
            for (start in pcm.indices step chunkSize) {
                stretchedPcm.write(stretcher.stretch(pcm.copyOfRange(start, minOf(start + chunkSize, pcm.size))))
            }
            stretchedPcm.write(stretcher.flush())
            stretchedPcm.toByteArray()
        }

    /**
     * @return How often the first channel of [pcm] crosses 0 upwards
     */
    private fun upwardZeroCrossingsOf(pcm: ByteArray, channelCount: Int): Int {
        val samples = ByteBuffer.wrap(pcm).order(ByteOrder.nativeOrder()).asShortBuffer()
        var crossingCount = 0
        for (frame in 1 until samples.limit() / channelCount) {
            if (samples.get((frame - 1) * channelCount) < 0 && samples.get(frame * channelCount) >= 0) {
                crossingCount++
            }
        }
        return crossingCount
    }

    /** @return How long [pcm] with [channelCount] channels lasts, in seconds */
    private fun secondsOf(pcm: ByteArray, channelCount: Int): Double =
        pcm.size.toDouble() / (SAMPLE_RATE * channelCount * Short.SIZE_BYTES)

    @Test
    fun stretchesByTheDurationScale() {
        val pcm = sinePcm(channelCount = 2)

        // Sonic leaves out a few milliseconds at the end
        assertEquals(2.0, secondsOf(stretched(pcm, 2, 2f), 2), 0.025)
        assertEquals(0.5, secondsOf(stretched(pcm, 2, 0.5f), 2), 0.025)
    }

    @Test
    fun keepsThePitch() {
        val stretchedPcm = stretched(sinePcm(channelCount = 1), 1, 2f)

        // A period per crossing. Stretching that changed the pitch would halve the frequency
        val frequency = upwardZeroCrossingsOf(stretchedPcm, 1) / secondsOf(stretchedPcm, 1)
        assertEquals(SINE_FREQUENCY, frequency, 10.0)
    }

    @Test
    fun rejectsPartialFrames() {
        TimeStretcher(SAMPLE_RATE, 2, 2f).use {
            assertThrows(IllegalArgumentException::class.java) { it.stretch(ByteArray(3)) }
        }
    }

    private companion object {
        const val SAMPLE_RATE = 48000
        const val SINE_FREQUENCY = 440.0
    }
}
