package io.hapticlabs.engine

import io.hapticlabs.engine.HeFormat.VERSION_1
import io.hapticlabs.engine.HeFormat.VERSION_2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VendorEffectsTest {
    private fun assertContinuousEqual(expected: HeContinuous, actual: HeContinuous) {
        assertEquals("Start of $actual", expected.startMillis, actual.startMillis)
        assertEquals("Frequency of $actual", expected.frequency, actual.frequency)
        assertEquals("Curve times of $actual", expected.curve.map { it.millis }, actual.curve.map { it.millis })
        assertEquals("Frequency offsets of $actual", expected.curve.map { it.frequencyOffset }, actual.curve.map { it.frequencyOffset })
        for ((expectedPoint, actualPoint) in expected.curve.zip(actual.curve)) {
            assertEquals("Intensity of $actualPoint", expectedPoint.intensity, actualPoint.intensity, 1e-9)
        }
    }

    /** @return A curve at one frequency through [points] of milliseconds and intensities */
    private fun curveOf(vararg points: Pair<Long, Double>) = points.map { (millis, intensity) -> HeCurvePoint(millis, intensity, 0) }

    /** @return An effect that holds an amplitude of 0.5 at a frequency of 0.2 from [startMillis] for [durationMillis] */
    private fun vibration(startMillis: Long, durationMillis: Long) =
        EnvelopeEffect(startMillis, 0.2, listOf(ControlPoint(0.5, 0.2, durationMillis)), startAmplitude = 0.5)

    private fun transientAt(millis: Long) = HeTransient(millis, intensity = 100, frequency = 50)

    @Test
    fun mapsFrequenciesOntoTheRangeOfTheFormat() {
        assertEquals(listOf(0, 20, 50, 57, 100), listOf(0.0, 0.2, 0.5, 0.566, 1.0).map { heFrequencyOf(it) })
    }

    @Test
    fun mapsFrequenciesBeyond0To1ToTheEndsOfTheRange() {
        assertEquals(0, heFrequencyOf(-0.5))
        assertEquals(100, heFrequencyOf(1.5))
    }

    @Test
    fun writesTheLatestVersionAnEnginePlays() {
        assertEquals(listOf(VERSION_1, VERSION_1, VERSION_2, VERSION_2), listOf(0, 1, 2, 3).map { HeFormat.playedBy(it) })
    }

    @Test
    fun rampsThroughTheControlPointsOfAnEffectInAnEvent() {
        val effect = EnvelopeEffect(
            startOffset = 500,
            initialFrequency = 0.2,
            controlPoints = listOf(ControlPoint(1.0, 0.2, 10), ControlPoint(0.5, 0.2, 90), ControlPoint(0.0, 0.2, 20))
        )

        // The curve since the event's start
        assertContinuousEqual(
            HeContinuous(500, 20, curveOf(0L to 0.0, 10L to 1.0, 100L to 0.5, 120L to 0.0)),
            heContinuousOf(effect)
        )
    }

    @Test
    fun splitsRampsUntilACurveHasFourPoints() {
        val effect = EnvelopeEffect(60, 0.2, listOf(ControlPoint(0.0, 0.2, 40)), startAmplitude = 0.6)

        // Its one ramp halved, and its first half again
        assertContinuousEqual(
            HeContinuous(60, 20, curveOf(0L to 0.6, 10L to 0.45, 20L to 0.3, 40L to 0.0)),
            heContinuousOf(effect)
        )
    }

    @Test
    fun followsTheFrequencyFromWhereAnEventStarts() {
        val effect = EnvelopeEffect(
            startOffset = 0,
            initialFrequency = 0.56,
            controlPoints = listOf(ControlPoint(1.0, 0.8, 100), ControlPoint(1.0, 0.2, 100), ControlPoint(0.0, 0.0, 100))
        )

        assertContinuousEqual(
            HeContinuous(
                0,
                56,
                listOf(HeCurvePoint(0, 0.0, 0), HeCurvePoint(100, 1.0, 24), HeCurvePoint(200, 1.0, -36), HeCurvePoint(300, 0.0, -56))
            ),
            heContinuousOf(effect)
        )
    }

    @Test
    fun playsPulsesAsTransientsOfTheirAmplitudeAndFrequency() {
        assertEquals(HeTransient(120, intensity = 50, frequency = 30), heTransientOf(120, 0.5, 0.3))
        assertEquals(HeTransient(0, intensity = 100, frequency = 0), heTransientOf(0, 1.5, -0.5))
    }

    @Test
    fun playsVibrationsAndTheTransientsOnTopOfThemInOneEffect() {
        val effects = heEffectsOf(listOf(vibration(100, 200)), listOf(transientAt(150), transientAt(400)), VERSION_1)

        assertEquals(
            listOf(heContinuousOf(vibration(100, 200)), transientAt(150), transientAt(400)),
            effects.single().patterns.single()
        )
        assertEquals(100L, effects.single().startMillis)
    }

    @Test
    fun startsAnotherEffectOfTheFirstVersionAfterSixteenEvents() {
        val effects = heEffectsOf(emptyList(), List(17) { transientAt(it * 100L) }, VERSION_1)

        assertEquals(listOf(16, 1), effects.map { it.patterns.single().size })
        assertEquals(listOf(0L, 1600L), effects.map { it.startMillis })
    }

    @Test
    fun holdsFourPatternsInAnEffectOfTheSecondVersion() {
        val effects = heEffectsOf(emptyList(), List(70) { transientAt(it * 10L) }, VERSION_2)

        assertEquals(listOf(listOf(16, 16, 16, 16), listOf(6)), effects.map { effect -> effect.patterns.map { it.size } })
        assertEquals(listOf(0L, 640L), effects.map { it.startMillis })
    }

    @Test
    fun splitsWhatVibratesWhereTheNextPatternStarts() {
        // A vibration of 2 s with a transient every 100 ms, the sixteenth of which doesn't fit its pattern
        val effects = heEffectsOf(listOf(vibration(0, 2000)), List(16) { transientAt((it + 1) * 100L) }, VERSION_1)

        val (first, second) = effects.map { it.patterns.single() }
        assertEquals(listOf(heContinuousOf(vibration(0, 1600))) + List(15) { transientAt((it + 1) * 100L) }, first)
        // The vibration goes on in the effect that takes over
        assertEquals(listOf(heContinuousOf(vibration(1600, 400)), transientAt(1600)), second)
    }

    @Test
    fun startsAnotherEffectWhereOneWouldLastLongerThanEnginesPlay() {
        for (format in HeFormat.entries) {
            val effects = heEffectsOf(listOf(vibration(8000, 2001)), listOf(transientAt(0)), format)

            assertEquals("Starts of $format", listOf(0L, 8000L), effects.map { it.startMillis })
        }
    }

    private val events = listOf(
        HeContinuous(500, 20, curveOf(0L to 0.0, 10L to 1.0, 100L to 1.0 / 3, 120L to 0.0)),
        HeTransient(550, intensity = 80, frequency = 30),
        HeContinuous(620, 56, listOf(HeCurvePoint(0, 0.0, 0), HeCurvePoint(10, 0.5, 4), HeCurvePoint(20, 0.5, -6), HeCurvePoint(30, 0.0, 0)))
    )

    @Test
    fun writesTheFirstVersionAsOnePatternSinceTheStartOfTheEffect() {
        assertEquals(
            """{"Metadata":{"Version":1,"Created":"","Description":"Hapticlabs"},"Pattern":[""" +
                """{"Event":{"Type":"continuous","RelativeTime":0,"Duration":120,"Parameters":{"Intensity":100,"Frequency":20,"Curve":[""" +
                """{"Time":0,"Intensity":0.0,"Frequency":0},{"Time":10,"Intensity":1.0,"Frequency":0},""" +
                """{"Time":100,"Intensity":0.333,"Frequency":0},{"Time":120,"Intensity":0.0,"Frequency":0}]}}},""" +
                """{"Event":{"Type":"transient","RelativeTime":50,"Parameters":{"Intensity":80,"Frequency":30}}},""" +
                """{"Event":{"Type":"continuous","RelativeTime":120,"Duration":30,"Parameters":{"Intensity":100,"Frequency":56,"Curve":[""" +
                """{"Time":0,"Intensity":0.0,"Frequency":0},{"Time":10,"Intensity":0.5,"Frequency":4},""" +
                """{"Time":20,"Intensity":0.5,"Frequency":-6},{"Time":30,"Intensity":0.0,"Frequency":0}]}}}]}""",
            heJsonOf(HeEffect(listOf(events)), VERSION_1)
        )
    }

    @Test
    fun writesTheSecondVersionAsPatternsSinceTheStartOfTheEffect() {
        val effect = HeEffect(listOf(events.take(2), events.drop(2)))

        // Each event since the start of its pattern, on the first actuator
        assertEquals(
            """{"Metadata":{"Version":2,"Created":"","Description":"Hapticlabs"},"PatternList":[""" +
                """{"AbsoluteTime":0,"Pattern":[""" +
                """{"Event":{"Type":"continuous","RelativeTime":0,"Duration":120,"Index":0,"Parameters":{"Intensity":100,"Frequency":20,"Curve":[""" +
                """{"Time":0,"Intensity":0.0,"Frequency":0},{"Time":10,"Intensity":1.0,"Frequency":0},""" +
                """{"Time":100,"Intensity":0.333,"Frequency":0},{"Time":120,"Intensity":0.0,"Frequency":0}]}}},""" +
                """{"Event":{"Type":"transient","RelativeTime":50,"Index":0,"Parameters":{"Intensity":80,"Frequency":30}}}]},""" +
                """{"AbsoluteTime":120,"Pattern":[""" +
                """{"Event":{"Type":"continuous","RelativeTime":0,"Duration":30,"Index":0,"Parameters":{"Intensity":100,"Frequency":56,"Curve":[""" +
                """{"Time":0,"Intensity":0.0,"Frequency":0},{"Time":10,"Intensity":0.5,"Frequency":4},""" +
                """{"Time":20,"Intensity":0.5,"Frequency":-6},{"Time":30,"Intensity":0.0,"Frequency":0}]}}}]}]}""",
            heJsonOf(effect, VERSION_2)
        )
    }

    /**
     * Asserts that the effects of an envelope and pulses busier and longer than an effect of
     * [format] holds are what its engines play.
     */
    private fun assertKeepsWithinWhatEnginesPlay(format: HeFormat) {
        // A minute of an amplitude that alternates every 7 ms, and a frequency that rises
        val envelope = List(60_000 / 7) { index ->
            EnvelopePoint(index * 7.0, if (index % 2 == 0) 0.2 else 1.0, index * 7.0 / 60_000)
        }
        val envelopeEffects = envelopeEffectsOf(envelope, format.eventLimits)
        val transients = List(60_000 / 130) { transientAt(it * 130L) }

        val effects = heEffectsOf(envelopeEffects, transients, format)

        assertTrue("Effect count: ${effects.size}", effects.size > 1)
        assertEquals("Transients", transients, effects.flatMap { it.patterns.flatten() }.filterIsInstance<HeTransient>())
        for (effect in effects) {
            assertTrue("Pattern count: ${effect.patterns.size}", effect.patterns.size in 1..format.maxPatternCount)
            assertTrue("Duration of $effect", effect.patterns.flatten().maxOf { it.endMillis } - effect.startMillis <= 10_000)
            for (pattern in effect.patterns) {
                assertTrue("Event count: ${pattern.size}", pattern.size in 1..16)
                assertEquals("Order of $pattern", pattern.sortedBy { it.startMillis }, pattern)
            }
            for (event in effect.patterns.flatten().filterIsInstance<HeContinuous>()) {
                assertTrue("Curve of $event", event.curve.size in 4..format.maxCurvePointCount)
                assertEquals("Curve start of $event", 0L, event.curve.first().millis)
                assertTrue("Curve times of $event", event.curve.zipWithNext().all { (point, next) -> next.millis > point.millis })
                assertTrue("Duration of $event", event.durationMillis <= 5000)
                assertTrue("Frequencies of $event", event.curve.all { event.frequency + it.frequencyOffset in 0..100 })
            }
        }
        // The vibration goes on from pattern to pattern, as none vibrates beyond where the next starts.
        // Only parts too short for a curve are left out
        val continuous = effects.flatMap { it.patterns.flatten() }.filterIsInstance<HeContinuous>()
        assertEquals(envelopeEffects.first().startOffset, continuous.first().startMillis)
        for ((event, next) in continuous.zipWithNext()) {
            assertTrue("Start of the event after $event: ${next.startMillis}", next.startMillis - event.endMillis in 0..2)
        }
        for ((pattern, next) in effects.flatMap { it.patterns }.zipWithNext()) {
            assertTrue("End of $pattern", pattern.maxOf { it.endMillis } <= next.first().startMillis)
        }
    }

    @Test
    fun keepsWithinWhatEnginesOfTheFirstVersionPlay() {
        assertKeepsWithinWhatEnginesPlay(VERSION_1)
    }

    @Test
    fun keepsWithinWhatEnginesOfTheSecondVersionPlay() {
        assertKeepsWithinWhatEnginesPlay(VERSION_2)
    }

    @Test
    fun splitsRampsSoThatEventsLastNoLongerThanEnginesPlay() {
        // 20 s at one amplitude
        val envelope = listOf(EnvelopePoint(0.0, 0.5, 0.375), EnvelopePoint(20_000.0, 0.5, 0.375))

        for (format in HeFormat.entries) {
            val events = envelopeEffectsOf(envelope, format.eventLimits).map { heContinuousOf(it) }

            assertTrue("Durations of $format: ${events.map { it.durationMillis }}", events.all { it.durationMillis <= 4000 })
        }
    }
}
