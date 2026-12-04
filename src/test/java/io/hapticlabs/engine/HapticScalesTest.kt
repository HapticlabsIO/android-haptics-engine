package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class HapticScalesTest {
    private val scales = HapticScales(amplitude = 2.0, frequency = 1.5, duration = 3.0)

    @Test
    fun scalesTheAmplitudesOfLayersUpToFullScale() {
        val frequency = listOf(Segment(4800, 15000, 15000, false))
        val layer = Layer(listOf(Segment(4800, 20000, 40000, true), Segment(0, 40000, 0, false)), frequency)

        assertEquals(
            Layer(listOf(Segment(4800, 40000, 65535, true), Segment(0, 65535, 0, false)), frequency),
            layer.withAmplitudesScaledBy(scales.amplitude)
        )
    }

    @Test
    fun stretchesTheAudioLikeTheHaptics() {
        assertEquals(1.5, HapticScales(1.0, 1.0, 1.5).audioDuration, 0.0)
    }

    @Test
    fun stretchesTheAudioAtMostTwofold() {
        assertEquals(2.0, scales.audioDuration, 0.0)
    }

    @Test
    fun compressesTheAudioAtMostTwofold() {
        assertEquals(0.5, HapticScales(1.0, 1.0, 0.1).audioDuration, 0.0)
    }
}
