package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class HapticScalesTest {
    private val scales = HapticScales(amplitude = 2.0, frequencyOffset = 0.25, duration = 3.0)

    @Test
    fun scalesTheAmplitudesOfLayersUpToFullScale() {
        val frequency = listOf(Segment(100, 0.375f, 0.375f, false))
        val layer = Layer(listOf(Segment(100, 0.3f, 0.6f, true), Segment(0, 0.6f, 0f, false)), frequency)

        assertEquals(
            Layer(listOf(Segment(100, 0.6f, 1f, true), Segment(0, 1f, 0f, false)), frequency),
            layer.withAmplitudesScaledBy(scales.amplitude)
        )
    }

    @Test
    fun offsetsTheFrequenciesOfLayersWithin0To1() {
        val amplitude = listOf(Segment(100, 0.5f, 0f, false))
        val layer = Layer(amplitude, listOf(Segment(100, 0.25f, 0.875f, true), Segment(0, 0.875f, 0f, false)))

        assertEquals(
            Layer(amplitude, listOf(Segment(100, 0.5f, 1f, true), Segment(0, 1f, 0.25f, false))),
            layer.withFrequenciesOffsetBy(scales.frequencyOffset)
        )
        assertEquals(
            Layer(amplitude, listOf(Segment(100, 0f, 0.375f, true), Segment(0, 0.375f, 0f, false))),
            layer.withFrequenciesOffsetBy(-0.5)
        )
    }

    @Test
    fun stretchesTheAudioLikeTheHaptics() {
        assertEquals(1.5, HapticScales(1.0, 0.0, 1.5).audioDuration, 0.0)
    }

    @Test
    fun stretchesTheAudioAtMostTwofold() {
        assertEquals(2.0, scales.audioDuration, 0.0)
    }

    @Test
    fun compressesTheAudioAtMostTwofold() {
        assertEquals(0.5, HapticScales(1.0, 0.0, 0.1).audioDuration, 0.0)
    }
}
