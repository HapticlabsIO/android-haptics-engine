package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class EnvelopeEffectsTest {
    private val limits = EnvelopeEffectLimits(
        maxControlPointCount = 16,
        minControlPointDuration = 5,
        maxControlPointDuration = 1000,
        maxDuration = 5000,
        minFrequencyHz = 50.0,
        maxFrequencyHz = 300.0
    )

    private fun envelopeOf(vararg points: Triple<Double, Double, Double>) =
        points.map { (time, amplitude, frequencyHz) -> EnvelopePoint(time, amplitude, frequencyHz) }

    private fun assertEffectsEqual(expected: List<EnvelopeEffect>, actual: List<EnvelopeEffect>) {
        assertEquals("Effect count of $actual", expected.size, actual.size)
        for ((expectedEffect, actualEffect) in expected.zip(actual)) {
            assertEquals(expectedEffect.startOffset, actualEffect.startOffset)
            assertEquals(expectedEffect.initialFrequencyHz, actualEffect.initialFrequencyHz, 1e-9)
            assertEquals("Control point count of $actualEffect", expectedEffect.controlPoints.size, actualEffect.controlPoints.size)
            for ((expectedPoint, actualPoint) in expectedEffect.controlPoints.zip(actualEffect.controlPoints)) {
                assertEquals("Amplitude of $actualPoint", expectedPoint.amplitude, actualPoint.amplitude, 1e-9)
                assertEquals("Frequency of $actualPoint", expectedPoint.frequencyHz, actualPoint.frequencyHz, 1e-9)
                assertEquals("Duration of $actualPoint", expectedPoint.duration, actualPoint.duration)
            }
        }
    }

    @Test
    fun rampsUpSoundFromTheStartOverTheShortestDuration() {
        assertEffectsEqual(
            listOf(EnvelopeEffect(0, 150.0, listOf(ControlPoint(0.5, 150.0, 5), ControlPoint(0.5, 150.0, 95)))),
            envelopeEffectsOf(envelopeOf(Triple(0.0, 0.5, 150.0), Triple(100.0, 0.5, 150.0)), limits)
        )
    }

    @Test
    fun turnsEachStretchOfSoundIntoItsOwnEffect() {
        val envelope = envelopeOf(
            Triple(0.0, 0.0, 150.0),
            Triple(10.0, 0.5, 150.0),
            Triple(20.0, 0.0, 150.0),
            Triple(100.0, 0.0, 150.0),
            Triple(110.0, 1.0, 200.0),
            Triple(120.0, 0.0, 200.0)
        )

        assertEffectsEqual(
            listOf(
                EnvelopeEffect(0, 150.0, listOf(ControlPoint(0.5, 150.0, 10), ControlPoint(0.0, 150.0, 10))),
                EnvelopeEffect(100, 150.0, listOf(ControlPoint(1.0, 200.0, 10), ControlPoint(0.0, 200.0, 10)))
            ),
            envelopeEffectsOf(envelope, limits)
        )
    }

    @Test
    fun leavesOutPointsCloserThanTheShortestDuration() {
        val envelope = envelopeOf(
            Triple(0.0, 0.0, 150.0),
            Triple(10.0, 1.0, 150.0),
            Triple(12.0, 0.8, 150.0),
            Triple(20.0, 0.2, 150.0),
            Triple(30.0, 0.0, 150.0)
        )

        assertEffectsEqual(
            listOf(
                EnvelopeEffect(
                    0,
                    150.0,
                    listOf(ControlPoint(1.0, 150.0, 10), ControlPoint(0.2, 150.0, 10), ControlPoint(0.0, 150.0, 10))
                )
            ),
            envelopeEffectsOf(envelope, limits)
        )
    }

    @Test
    fun turnsJumpsIntoRampsOfTheShortestDuration() {
        val envelope = envelopeOf(
            Triple(0.0, 0.0, 150.0),
            Triple(50.0, 0.0, 150.0),
            Triple(50.0, 1.0, 150.0),
            Triple(100.0, 1.0, 150.0),
            Triple(100.0, 0.0, 150.0)
        )

        assertEffectsEqual(
            listOf(
                EnvelopeEffect(
                    50,
                    150.0,
                    listOf(ControlPoint(1.0, 150.0, 5), ControlPoint(1.0, 150.0, 45), ControlPoint(0.0, 150.0, 5))
                )
            ),
            envelopeEffectsOf(envelope, limits)
        )
    }

    @Test
    fun splitsRampsLongerThanAControlPointMayLast() {
        val envelope = envelopeOf(Triple(0.0, 0.0, 100.0), Triple(2500.0, 1.0, 200.0), Triple(2500.0, 0.0, 200.0))

        assertEffectsEqual(
            listOf(
                EnvelopeEffect(
                    0,
                    100.0,
                    listOf(
                        ControlPoint(1 / 3.0, 100 + 100 / 3.0, 833),
                        ControlPoint(2 / 3.0, 100 + 200 / 3.0, 834),
                        ControlPoint(1.0, 200.0, 833),
                        ControlPoint(0.0, 200.0, 5)
                    )
                )
            ),
            envelopeEffectsOf(envelope, limits)
        )
    }

    private val fourRamps = envelopeOf(
        Triple(0.0, 0.0, 150.0),
        Triple(10.0, 0.2, 150.0),
        Triple(20.0, 0.4, 150.0),
        Triple(30.0, 0.6, 150.0),
        Triple(40.0, 0.0, 150.0)
    )

    @Test
    fun startsANewEffectAfterTheMostControlPoints() {
        assertEffectsEqual(
            listOf(
                EnvelopeEffect(0, 150.0, listOf(ControlPoint(0.2, 150.0, 10), ControlPoint(0.4, 150.0, 10))),
                EnvelopeEffect(20, 150.0, listOf(ControlPoint(0.6, 150.0, 10), ControlPoint(0.0, 150.0, 10)))
            ),
            envelopeEffectsOf(fourRamps, limits.copy(maxControlPointCount = 2))
        )
    }

    @Test
    fun startsANewEffectAfterTheLongestDuration() {
        assertEffectsEqual(
            listOf(
                EnvelopeEffect(0, 150.0, listOf(ControlPoint(0.2, 150.0, 10), ControlPoint(0.4, 150.0, 10))),
                EnvelopeEffect(20, 150.0, listOf(ControlPoint(0.6, 150.0, 10), ControlPoint(0.0, 150.0, 10)))
            ),
            envelopeEffectsOf(fourRamps, limits.copy(maxDuration = 25))
        )
    }

    @Test
    fun clampsFrequenciesToTheActuatorsRange() {
        val envelope = envelopeOf(Triple(0.0, 0.0, 10.0), Triple(10.0, 1.0, 1000.0), Triple(20.0, 0.0, 1000.0))

        assertEffectsEqual(
            listOf(EnvelopeEffect(0, 50.0, listOf(ControlPoint(1.0, 300.0, 10), ControlPoint(0.0, 300.0, 10)))),
            envelopeEffectsOf(envelope, limits)
        )
    }

    @Test
    fun makesNoEffectsWithoutControlPointSupport() {
        assertEffectsEqual(emptyList(), envelopeEffectsOf(fourRamps, limits.copy(maxControlPointCount = 0)))
    }
}
