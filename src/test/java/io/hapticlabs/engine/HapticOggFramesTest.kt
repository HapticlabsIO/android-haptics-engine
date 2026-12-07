package io.hapticlabs.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class HapticOggFramesTest {
    /** Holds full scale for 100 ms at 1000 Hz */
    private val haptics = Haptics(
        listOf(Layer(listOf(Segment(100, 1f, 0f, false)), listOf(Segment(100, 1f, 1f, false))))
    )

    private fun synth() = HapticSynth(PlacedHaptics(haptics, HapticScales.IDENTITY, 0), FrequencyRange(0.0, 1000.0))

    private fun hapticSamples(count: Int): FloatArray {
        val synth = synth()
        return FloatArray(count) { synth.nextSample() }
    }

    /** Assembles frames, returning them interleaved */
    private fun framesOf(
        hapticsSampleCount: Long,
        audioSampleRate: Int = 48000,
        audioChannelCount: Int = 2,
        push: HapticOggFrames.() -> Unit = {}
    ): FloatArray {
        val written = mutableListOf<Float>()
        val frames = HapticOggFrames(synth(), hapticsSampleCount, audioSampleRate, audioChannelCount) { written += it.toList() }
        frames.push()
        frames.finish()
        return written.toFloatArray()
    }

    private fun pcmOf(vararg samples: Short): ByteArray {
        val buffer = ByteBuffer.allocate(samples.size * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buffer.putShort(it) }
        return buffer.array()
    }

    private fun channel(frames: FloatArray, channel: Int) = frames.filterIndexed { index, _ -> index % 3 == channel }.toFloatArray()

    @Test
    fun putsTheHapticsInTheLastChannel() {
        val frames = framesOf(4800)

        assertEquals(4800 * 3, frames.size)
        assertArrayEquals(hapticSamples(4800), channel(frames, 2), 0f)
        assertArrayEquals(FloatArray(4800), channel(frames, 0), 0f)
        assertArrayEquals(FloatArray(4800), channel(frames, 1), 0f)
    }

    @Test
    fun silencesTheHapticsAfterTheirSamples() {
        // 200 frames of audio, the haptics only for 100 of them
        val frames = framesOf(100) { pushAudio(pcmOf(*ShortArray(400) { 16384 })) }

        assertEquals(200 * 3, frames.size)
        assertArrayEquals(hapticSamples(100) + FloatArray(100), channel(frames, 2), 0f)
        assertArrayEquals(FloatArray(200) { 0.5f }, channel(frames, 0), 0f)
    }

    @Test
    fun resamplesTheAudioTo48kHz() {
        val frames = framesOf(0, audioSampleRate = 24000) { pushAudio(pcmOf(1, 2, 3, 4, 5, 6)) }

        assertArrayEquals(
            floatArrayOf(1f, 1f, 3f, 3f, 5f, 5f).map { it / 32768 }.toFloatArray(),
            channel(frames, 0),
            0f
        )
        assertArrayEquals(
            floatArrayOf(2f, 2f, 4f, 4f, 6f, 6f).map { it / 32768 }.toFloatArray(),
            channel(frames, 1),
            0f
        )
    }

    @Test
    fun playsMonoAudioOnBothSides() {
        val frames = framesOf(0, audioChannelCount = 1) { pushAudio(pcmOf(100, 200)) }

        assertArrayEquals(floatArrayOf(100 / 32768f, 100 / 32768f, 0f, 200 / 32768f, 200 / 32768f, 0f), frames, 0f)
    }

    @Test
    fun playsTheFirstTwoOfMoreChannels() {
        val frames = framesOf(0, audioChannelCount = 4) { pushAudio(pcmOf(1, 2, 3, 4)) }

        assertArrayEquals(floatArrayOf(1 / 32768f, 2 / 32768f, 0f), frames, 0f)
    }

    @Test
    fun followsTheAudioWithTheRestOfTheHaptics() {
        val frames = framesOf(4800) { pushAudio(pcmOf(*ShortArray(200) { 16384 })) }

        assertEquals(4800 * 3, frames.size)
        assertArrayEquals(hapticSamples(4800), channel(frames, 2), 0f)
        assertArrayEquals(FloatArray(100) { 0.5f } + FloatArray(4700), channel(frames, 0), 0f)
    }
}
