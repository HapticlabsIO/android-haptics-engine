package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class EnvelopeEffectsTest {
    private val limits = EnvelopeEffectLimits(
        maxControlPointCount = 16,
        minControlPointDuration = 5,
        maxControlPointDuration = 1000,
        maxDuration = 5000
    )

    private fun envelopeOf(vararg points: Triple<Double, Double, Double>) =
        points.map { (time, amplitude, frequency) -> EnvelopePoint(time, amplitude, frequency) }

    private fun assertEffectsEqual(expected: List<EnvelopeEffect>, actual: List<EnvelopeEffect>) {
        assertEquals("Effect count of $actual", expected.size, actual.size)
        for ((expectedEffect, actualEffect) in expected.zip(actual)) {
            assertEquals(expectedEffect.startOffset, actualEffect.startOffset)
            assertEquals(expectedEffect.initialFrequency, actualEffect.initialFrequency, 1e-9)
            assertEquals("Start amplitude of $actualEffect", expectedEffect.startAmplitude, actualEffect.startAmplitude, 1e-9)
            assertEquals("Control point count of $actualEffect", expectedEffect.controlPoints.size, actualEffect.controlPoints.size)
            for ((expectedPoint, actualPoint) in expectedEffect.controlPoints.zip(actualEffect.controlPoints)) {
                assertEquals("Amplitude of $actualPoint", expectedPoint.amplitude, actualPoint.amplitude, 1e-9)
                assertEquals("Frequency of $actualPoint", expectedPoint.frequency, actualPoint.frequency, 1e-9)
                assertEquals("Duration of $actualPoint", expectedPoint.duration, actualPoint.duration)
            }
        }
    }

    @Test
    fun rampsUpSoundFromTheStartOverTheShortestDuration() {
        assertEffectsEqual(
            listOf(EnvelopeEffect(0, 0.375, listOf(ControlPoint(0.5, 0.375, 5), ControlPoint(0.5, 0.375, 95)))),
            envelopeEffectsOf(envelopeOf(Triple(0.0, 0.5, 0.375), Triple(100.0, 0.5, 0.375)), limits)
        )
    }

    @Test
    fun turnsEachStretchOfSoundIntoItsOwnEffect() {
        val envelope = envelopeOf(
            Triple(0.0, 0.0, 0.375),
            Triple(10.0, 0.5, 0.375),
            Triple(20.0, 0.0, 0.375),
            Triple(100.0, 0.0, 0.375),
            Triple(110.0, 1.0, 0.5),
            Triple(120.0, 0.0, 0.5)
        )

        assertEffectsEqual(
            listOf(
                EnvelopeEffect(0, 0.375, listOf(ControlPoint(0.5, 0.375, 10), ControlPoint(0.0, 0.375, 10))),
                EnvelopeEffect(100, 0.375, listOf(ControlPoint(1.0, 0.5, 10), ControlPoint(0.0, 0.5, 10)))
            ),
            envelopeEffectsOf(envelope, limits)
        )
    }

    @Test
    fun leavesOutPointsCloserThanTheShortestDuration() {
        val envelope = envelopeOf(
            Triple(0.0, 0.0, 0.375),
            Triple(10.0, 1.0, 0.375),
            Triple(12.0, 0.8, 0.375),
            Triple(20.0, 0.2, 0.375),
            Triple(30.0, 0.0, 0.375)
        )

        assertEffectsEqual(
            listOf(
                EnvelopeEffect(
                    0,
                    0.375,
                    listOf(ControlPoint(1.0, 0.375, 10), ControlPoint(0.2, 0.375, 10), ControlPoint(0.0, 0.375, 10))
                )
            ),
            envelopeEffectsOf(envelope, limits)
        )
    }

    @Test
    fun turnsJumpsIntoRampsOfTheShortestDuration() {
        val envelope = envelopeOf(
            Triple(0.0, 0.0, 0.375),
            Triple(50.0, 0.0, 0.375),
            Triple(50.0, 1.0, 0.375),
            Triple(100.0, 1.0, 0.375),
            Triple(100.0, 0.0, 0.375)
        )

        assertEffectsEqual(
            listOf(
                EnvelopeEffect(
                    50,
                    0.375,
                    listOf(ControlPoint(1.0, 0.375, 5), ControlPoint(1.0, 0.375, 45), ControlPoint(0.0, 0.375, 5))
                )
            ),
            envelopeEffectsOf(envelope, limits)
        )
    }

    @Test
    fun splitsRampsLongerThanAControlPointMayLast() {
        val envelope = envelopeOf(Triple(0.0, 0.0, 0.25), Triple(2500.0, 1.0, 0.5), Triple(2500.0, 0.0, 0.5))

        assertEffectsEqual(
            listOf(
                EnvelopeEffect(
                    0,
                    0.25,
                    listOf(
                        ControlPoint(1 / 3.0, 0.25 + 0.25 / 3.0, 833),
                        ControlPoint(2 / 3.0, 0.25 + 0.5 / 3.0, 834),
                        ControlPoint(1.0, 0.5, 833),
                        ControlPoint(0.0, 0.5, 5)
                    )
                )
            ),
            envelopeEffectsOf(envelope, limits)
        )
    }

    private val fourRamps = envelopeOf(
        Triple(0.0, 0.0, 0.375),
        Triple(10.0, 0.2, 0.375),
        Triple(20.0, 0.4, 0.375),
        Triple(30.0, 0.6, 0.375),
        Triple(40.0, 0.0, 0.375)
    )

    @Test
    fun startsANewEffectAfterTheMostControlPoints() {
        assertEffectsEqual(
            listOf(
                EnvelopeEffect(0, 0.375, listOf(ControlPoint(0.2, 0.375, 10), ControlPoint(0.4, 0.375, 10))),
                // Where the first one ended, for what plays without starting silent
                EnvelopeEffect(20, 0.375, listOf(ControlPoint(0.6, 0.375, 10), ControlPoint(0.0, 0.375, 10)), startAmplitude = 0.4)
            ),
            envelopeEffectsOf(fourRamps, limits.copy(maxControlPointCount = 2))
        )
    }

    @Test
    fun startsANewEffectAfterTheLongestDuration() {
        assertEffectsEqual(
            listOf(
                EnvelopeEffect(0, 0.375, listOf(ControlPoint(0.2, 0.375, 10), ControlPoint(0.4, 0.375, 10))),
                EnvelopeEffect(20, 0.375, listOf(ControlPoint(0.6, 0.375, 10), ControlPoint(0.0, 0.375, 10)), startAmplitude = 0.4)
            ),
            envelopeEffectsOf(fourRamps, limits.copy(maxDuration = 25))
        )
    }

    @Test
    fun keepsFrequenciesFrom0To1() {
        val envelope = envelopeOf(Triple(0.0, 0.0, -0.5), Triple(10.0, 1.0, 1.5), Triple(20.0, 0.0, 1.5))

        assertEffectsEqual(
            listOf(EnvelopeEffect(0, 0.0, listOf(ControlPoint(1.0, 1.0, 10), ControlPoint(0.0, 1.0, 10)))),
            envelopeEffectsOf(envelope, limits)
        )
    }

    private val endingOnAnAmplitude =
        EnvelopeEffect(20, 0.375, listOf(ControlPoint(0.6, 0.375, 10), ControlPoint(0.4, 0.5, 10)), startAmplitude = 0.2)

    @Test
    fun rampsDownEffectsThatDontEndSilentWithinTheirTime() {
        // From where the last ramp is 5 ms before its end
        assertEffectsEqual(
            listOf(
                endingOnAnAmplitude.copy(
                    controlPoints = listOf(ControlPoint(0.6, 0.375, 10), ControlPoint(0.5, 0.4375, 5), ControlPoint(0.0, 0.5, 5))
                )
            ),
            listOf(endingOnAnAmplitude.endingSilent(rampDuration = 5))
        )
    }

    @Test
    fun rampsDownALastRampAsAWholeThatIsTooShortToKeepAPart() {
        assertEffectsEqual(
            listOf(endingOnAnAmplitude.copy(controlPoints = listOf(ControlPoint(0.6, 0.375, 10), ControlPoint(0.0, 0.5, 10)))),
            listOf(endingOnAnAmplitude.endingSilent(rampDuration = 6))
        )
    }

    @Test
    fun splitsAnEffectWithinARamp() {
        val (before, after) = endingOnAnAmplitude.splitAt(24)

        // 4 ms along the ramp from 0.2 to 0.6
        assertEffectsEqual(
            listOf(
                endingOnAnAmplitude.copy(controlPoints = listOf(ControlPoint(0.36, 0.375, 4))),
                EnvelopeEffect(24, 0.375, listOf(ControlPoint(0.6, 0.375, 6), ControlPoint(0.4, 0.5, 10)), startAmplitude = 0.36)
            ),
            listOf(before, after)
        )
        assertEquals(endingOnAnAmplitude.duration, before.duration + after.duration)
    }

    @Test
    fun splitsAnEffectOnAControlPoint() {
        val (before, after) = endingOnAnAmplitude.splitAt(30)

        assertEffectsEqual(
            listOf(
                endingOnAnAmplitude.copy(controlPoints = listOf(ControlPoint(0.6, 0.375, 10))),
                EnvelopeEffect(30, 0.375, listOf(ControlPoint(0.4, 0.5, 10)), startAmplitude = 0.6)
            ),
            listOf(before, after)
        )
    }

    @Test
    fun leavesEffectsThatEndSilentAsTheyAre() {
        val effect = EnvelopeEffect(0, 0.375, listOf(ControlPoint(0.6, 0.375, 10), ControlPoint(0.0, 0.375, 10)))

        assertEffectsEqual(listOf(effect), listOf(effect.endingSilent(rampDuration = 5)))
    }

    @Test
    fun makesNoEffectsWithoutControlPointSupport() {
        assertEffectsEqual(emptyList(), envelopeEffectsOf(fourRamps, limits.copy(maxControlPointCount = 0)))
    }
}
