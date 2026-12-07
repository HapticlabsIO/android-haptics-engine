package io.hapticlabs.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AmplitudeWaveformTest {
    private fun waveformOf(vararg points: Pair<Double, Double>, isOnOff: Boolean = false): AmplitudeWaveform? =
        amplitudeWaveformOf(points.map { (time, amplitude) -> EnvelopePoint(time, amplitude, 100.0) }, isOnOff)

    private fun assertWaveformEquals(
        timings: LongArray,
        amplitudes: IntArray,
        waveform: AmplitudeWaveform?,
        startOffset: Long = 0
    ) {
        assertEquals(startOffset, waveform?.startOffset)
        assertArrayEquals(timings, waveform?.timings)
        assertArrayEquals(amplitudes, waveform?.amplitudes)
    }

    @Test
    fun holdsConstantAmplitudes() {
        assertWaveformEquals(longArrayOf(100), intArrayOf(255), waveformOf(0.0 to 1.0, 100.0 to 1.0))
    }

    @Test
    fun fadesInMillisecondSteps() {
        assertWaveformEquals(
            LongArray(10) { 1 },
            intArrayOf(13, 38, 64, 89, 115, 140, 166, 191, 217, 242),
            waveformOf(0.0 to 0.0, 10.0 to 1.0)
        )
    }

    @Test
    fun fadesInAmplitudeUnitStepsWithoutDrifting() {
        val waveform = waveformOf(0.0 to 0.0, 1000.0 to 1.0)

        assertArrayEquals(IntArray(255) { it + 1 }, waveform?.amplitudes)
        assertEquals(1000L, waveform?.timings?.sum())
    }

    @Test
    fun turnsAnyAmplitudeOnForOnOffActuators() {
        assertWaveformEquals(
            longArrayOf(1000),
            intArrayOf(255),
            waveformOf(0.0 to 0.0, 1000.0 to 1.0, isOnOff = true)
        )
    }

    @Test
    fun jumpsAndLeavesOutSilenceAtTheStartAndEnd() {
        assertWaveformEquals(
            longArrayOf(30),
            intArrayOf(128),
            waveformOf(0.0 to 0.0, 20.0 to 0.0, 20.0 to 0.5, 50.0 to 0.5, 50.0 to 0.0, 100.0 to 0.0),
            startOffset = 20
        )
    }

    @Test
    fun keepsSilenceBetweenSteps() {
        assertWaveformEquals(
            longArrayOf(10, 20, 10),
            intArrayOf(255, 0, 255),
            waveformOf(0.0 to 1.0, 10.0 to 1.0, 10.0 to 0.0, 30.0 to 0.0, 30.0 to 1.0, 40.0 to 1.0)
        )
    }

    @Test
    fun startsWhereTheEnvelopeStarts() {
        assertWaveformEquals(
            longArrayOf(20),
            intArrayOf(255),
            waveformOf(106.6 to 1.0, 126.6 to 1.0),
            startOffset = 107
        )
    }

    @Test
    fun isNullWhenSilent() {
        assertNull(waveformOf(0.0 to 0.0, 100.0 to 0.0))
    }
}
