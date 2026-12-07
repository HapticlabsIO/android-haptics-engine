package io.hapticlabs.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MediaMixTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun pcmOf(vararg samples: Int): ByteArray {
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buffer.putShort(it.toShort()) }
        return buffer.array()
    }

    /**
     * @param mixClips Mixes clips into the mix it's passed
     * @return The WAV file of the mix
     */
    private fun mixOf(mixClips: (MediaMix) -> Unit): ByteBuffer {
        val file = File(temporaryFolder.root, "mix.wav")
        MediaMix(file).use(mixClips)
        return ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun ByteBuffer.samples(): List<Int> = pcmSamplesOf(array().copyOfRange(WAV_HEADER_SIZE, capacity())).map { it.toInt() }

    @Test
    fun aClipFromTheStartPlaysAsItIs() {
        val wav = mixOf { it.clipMixer(1000, 2, startMillis = 0, durationMillis = null)(pcmOf(1, 2, 3, 4)) }

        assertEquals(listOf(1, 2, 3, 4), wav.samples())
        // A stereo WAV at the clip's sample rate
        assertEquals(2, wav.getShort(22).toInt())
        assertEquals(1000, wav.getInt(24))
        assertEquals(8, wav.getInt(40))
    }

    @Test
    fun clipsAddUpWhereTheyPlayTogether() {
        val wav = mixOf { mix ->
            val first = mix.clipMixer(1000, 2, startMillis = 0, durationMillis = null)
            // In chunks, as media is decoded
            first(pcmOf(10, 20, 30, 40))
            first(pcmOf(50, 60))
            // Starts a frame in, and ends after the first clip
            mix.clipMixer(1000, 2, startMillis = 1, durationMillis = null)(pcmOf(1, 2, 3, 4, 5, 6))
        }

        assertEquals(listOf(10, 20, 31, 42, 53, 64, 5, 6), wav.samples())
    }

    @Test
    fun aClipStartingAfterTheMixEndsFollowsSilence() {
        val wav = mixOf { mix ->
            mix.clipMixer(1000, 2, startMillis = 0, durationMillis = null)(pcmOf(1, 2))
            mix.clipMixer(1000, 2, startMillis = 3, durationMillis = null)(pcmOf(7, 8))
        }

        assertEquals(listOf(1, 2, 0, 0, 0, 0, 7, 8), wav.samples())
    }

    @Test
    fun aClipIsCutOffAfterItsDuration() {
        val wav = mixOf { mix ->
            val clip = mix.clipMixer(1000, 2, startMillis = 1, durationMillis = 2)
            clip(pcmOf(1, 2))
            clip(pcmOf(3, 4, 5, 6))
            clip(pcmOf(7, 8))
        }

        assertEquals(listOf(0, 0, 1, 2, 3, 4), wav.samples())
    }

    @Test
    fun samplesAddUpToFullScaleAtMost() {
        val wav = mixOf { mix ->
            mix.clipMixer(1000, 2, startMillis = 0, durationMillis = null)(pcmOf(30000, -30000))
            mix.clipMixer(1000, 2, startMillis = 0, durationMillis = null)(pcmOf(30000, -30000))
        }

        assertEquals(listOf(32767, -32768), wav.samples())
    }

    @Test
    fun monoPlaysOnBothChannelsAndOfMoreChannelsTheFirstTwo() {
        val wav = mixOf { mix ->
            mix.clipMixer(1000, 1, startMillis = 0, durationMillis = null)(pcmOf(1, 2))
            mix.clipMixer(1000, 3, startMillis = 2, durationMillis = null)(pcmOf(10, 20, 30, 40, 50, 60))
        }

        assertEquals(listOf(1, 1, 2, 2, 10, 20, 40, 50), wav.samples())
    }

    @Test
    fun clipsAtAnotherSampleRateAreResampledToTheFirstClips() {
        val wav = mixOf { mix ->
            mix.clipMixer(2000, 1, startMillis = 0, durationMillis = null)(pcmOf(0, 0, 0, 0, 0, 0))
            // Half the rate, so that each of its frames lasts two of the mix's
            mix.clipMixer(1000, 1, startMillis = 0, durationMillis = null)(pcmOf(0, 100, 200))
        }

        assertEquals(2000, wav.getInt(24))
        assertEquals(listOf(0, 0, 50, 50, 100, 100, 150, 150, 200, 200, 0, 0), wav.samples())
    }

    @Test
    fun aMixWithoutClipsHoldsNoAudio() {
        val wav = mixOf {}

        assertEquals(WAV_HEADER_SIZE, wav.capacity())
        assertEquals(0, wav.getInt(40))
    }

    @Test
    fun resamplesTheSameWhateverTheChunks() {
        val pcm = ShortArray(40) { (it * it % 97 * 100).toShort() }
        val whole = LinearResampler(44100, 48000, 2).resample(pcm)

        val chunked = LinearResampler(44100, 48000, 2).let { resampler ->
            listOf(pcm.copyOfRange(0, 2), ShortArray(0), pcm.copyOfRange(2, 14), pcm.copyOfRange(14, 40)).flatMap {
                resampler.resample(it).asList()
            }
        }

        assertEquals(whole.asList(), chunked)
        // 20 frames at 44.1 kHz last until the 21st of 48 kHz, which starts with the 20th
        assertEquals(21 * 2, whole.size)
    }

    @Test
    fun resamplingToALowerRateSkipsFrames() {
        assertArrayEquals(
            shortArrayOf(0, 20, 40),
            LinearResampler(2000, 1000, 1).resample(shortArrayOf(0, 10, 20, 30, 40, 50))
        )
    }
}
