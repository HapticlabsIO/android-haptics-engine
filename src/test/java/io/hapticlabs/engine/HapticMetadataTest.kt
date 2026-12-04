package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class HapticMetadataTest {
    private val silentTrajectory = listOf(Segment(0, 0, 0, false))

    private fun layerOf(amplitude: List<Segment>, frequency: List<Segment> = silentTrajectory) =
        Layer(amplitude, frequency)

    private fun layersWith(vararg layers: Pair<Int, Layer>): List<Layer> =
        List(LAYER_COUNT) { index -> layers.toMap()[index] ?: layerOf(silentTrajectory) }

    @Test
    fun vibratesUntilTheLastAmplitudePointOfAnyLayer() {
        val layers = layersWith(
            // Fades in and out over 200 ms
            0 to layerOf(listOf(Segment(4800, 0, 65535, true), Segment(4800, 65535, 0, true))),
            // Holds 4096 for 400 ms, then jumps to 0
            1 to layerOf(listOf(Segment(19200, 4096, 0, false)))
        )

        assertEquals(400.milliseconds, vibrationDurationOf(layers))
    }

    @Test
    fun vibratesForeverIfALayerEndsOnAnAmplitude() {
        val layers = layersWith(
            0 to layerOf(listOf(Segment(4800, 0, 65535, true), Segment(4800, 65535, 0, true))),
            // Holds 0 for 100 ms, then jumps to 4096
            1 to layerOf(listOf(Segment(4800, 0, 4096, false)))
        )

        assertEquals(Duration.INFINITE, vibrationDurationOf(layers))
    }

    @Test
    fun ignoresLongerFrequencyTrajectories() {
        val layers = layersWith(
            0 to layerOf(listOf(Segment(4800, 65535, 0, false)), listOf(Segment(48000, 10000, 20000, true)))
        )

        assertEquals(100.milliseconds, vibrationDurationOf(layers))
    }

    @Test
    fun silentLayersDontVibrate() {
        assertEquals(Duration.ZERO, vibrationDurationOf(layersWith()))
    }

    private companion object {
        /** How many layers the tests mix, most of them silent */
        const val LAYER_COUNT = 5
    }
}
