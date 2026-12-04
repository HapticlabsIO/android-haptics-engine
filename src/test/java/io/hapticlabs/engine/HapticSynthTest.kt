package io.hapticlabs.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class HapticSynthTest {
    /** Holds [amplitude] for 100 ms at [frequency] centihertz, then is silent */
    private fun hold(amplitude: Int, frequency: Int) =
        Layer(listOf(Segment(4800, amplitude, 0, false)), listOf(Segment(4800, frequency, frequency, false)))

    private fun samplesOf(haptics: Haptics, count: Int, scales: HapticScales = HapticScales.IDENTITY): FloatArray {
        val synth = HapticSynth(PlacedHaptics(haptics, scales, 0))
        return FloatArray(count) { synth.nextSample() }
    }

    private fun sine(amplitude: Double, frequencyHz: Double, count: Int, from: Int = 0) =
        FloatArray(count) { (amplitude * sin(2 * PI * frequencyHz * (it - from) / 48000)).toFloat() }

    /** Rises from 0 to [amplitude] in the first half of each period, jumps to -[amplitude] and rises back to 0 */
    private fun sawtooth(amplitude: Double, frequencyHz: Double, count: Int) =
        FloatArray(count) {
            val phase = frequencyHz * it / 48000 % 1
            (amplitude * if (phase < 0.5) 2 * phase else 2 * phase - 2).toFloat()
        }

    @Test
    fun playsALayerAsASineFollowingItsAmplitudeAndFrequency() {
        val samples = samplesOf(Haptics(listOf(hold(32768, 100000))), 4800)

        assertArrayEquals(sine(32768 / 65535.0, 1000.0, 4800), samples, 1e-4f)
    }

    @Test
    fun isSilentAfterTheHaptics() {
        val samples = samplesOf(Haptics(listOf(hold(65535, 15000))), 4810)

        assertArrayEquals(FloatArray(10), samples.copyOfRange(4800, 4810), 0f)
    }

    @Test
    fun keepsThePhaseWhereTheFrequencyChanges() {
        // A period at 1000 Hz, then 500 Hz
        val layer = Layer(
            listOf(Segment(144, 65535, 65535, false)),
            listOf(Segment(48, 100000, 50000, false), Segment(96, 50000, 50000, false))
        )

        val samples = samplesOf(Haptics(listOf(layer)), 144)

        assertArrayEquals(sine(1.0, 1000.0, 48), samples.copyOfRange(0, 48), 1e-4f)
        assertArrayEquals(sine(1.0, 500.0, 96), samples.copyOfRange(48, 144), 1e-4f)
    }

    @Test
    fun playsAPulseAsAPeriodOfASawtooth() {
        val samples = samplesOf(Haptics(emptyList(), listOf(HapticPulse(100, 0.5f, 150f))), 500)

        assertArrayEquals(FloatArray(100), samples.copyOfRange(0, 100), 0f)
        assertArrayEquals(sawtooth(0.5, 150.0, 320), samples.copyOfRange(100, 420), 1e-5f)
        assertArrayEquals(FloatArray(80), samples.copyOfRange(420, 500), 0f)
    }

    @Test
    fun cutsAPulseShortWhereTheNextStarts() {
        val pulses = listOf(HapticPulse(0, 1f, 150f), HapticPulse(100, 1f, 150f))

        val samples = samplesOf(Haptics(emptyList(), pulses), 420)

        assertArrayEquals(sawtooth(1.0, 150.0, 100), samples.copyOfRange(0, 100), 1e-5f)
        assertArrayEquals(sawtooth(1.0, 150.0, 320), samples.copyOfRange(100, 420), 1e-5f)
    }

    @Test
    fun jumpsFromFullScaleToMinusFullScaleHalfwayThroughAPulse() {
        // 320 samples a period
        val samples = samplesOf(Haptics(emptyList(), listOf(HapticPulse(0, 1f, 150f))), 321)

        val atIndices = listOf(0, 80, 159, 160, 240, 319, 320).map { samples[it].toDouble() }
        val expected = listOf(0.0, 0.5, 159 / 160.0, -1.0, -0.5, -1 / 160.0, 0.0)
        expected.zip(atIndices).forEach { (expectedSample, sample) -> assertEquals(expectedSample, sample, 1e-6) }
    }

    @Test
    fun addsUpLayersAndPulsesUpToFullScale() {
        val haptics = Haptics(listOf(hold(65535, 1200), hold(65535, 1200)), listOf(HapticPulse(0, 1f, 150f)))

        val samples = samplesOf(haptics, 320)

        val expected = sine(2.0, 12.0, 320).zip(sawtooth(1.0, 150.0, 320)) { layers, pulse -> (layers + pulse).coerceIn(-1f, 1f) }
        assertArrayEquals(expected.toFloatArray(), samples, 1e-4f)
    }

    @Test
    fun leavesOutDeviceEffects() {
        val haptics = Haptics(emptyList(), deviceEffects = listOf(DeviceEffect(0, 10) { null }))

        assertArrayEquals(FloatArray(480), samplesOf(haptics, 480), 0f)
    }

    @Test
    fun playsTheHapticsScaled() {
        val haptics = Haptics(listOf(hold(65535, 100000)), listOf(HapticPulse(4800, 0.25f, 150f)))

        val samples = samplesOf(haptics, 2560, HapticScales(amplitude = 0.5, frequency = 0.5, duration = 0.5))

        // Half as loud, at half the frequency, for half the time
        assertArrayEquals(sine(0.5, 500.0, 2400), samples.copyOfRange(0, 2400), 1e-4f)
        assertEquals(0.125 * 2 * 75 * 40 / 48000, samples[2440].toDouble(), 1e-5)
    }
}
