package io.hapticlabs.engine

import io.hapticlabs.engine.HeFormat.VERSION_1
import io.hapticlabs.engine.HeFormat.VERSION_2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VendorEffectsTest {
    private fun assertEventsEqual(expected: List<HeEvent>, actual: List<HeEvent>) {
        assertEquals("Event count of $actual", expected.size, actual.size)
        for ((expectedEvent, actualEvent) in expected.zip(actual)) {
            assertEquals("Start of $actualEvent", expectedEvent.startMillis, actualEvent.startMillis)
            assertEquals("Frequency of $actualEvent", expectedEvent.frequency, actualEvent.frequency)
            assertEquals("Curve times of $actualEvent", expectedEvent.curve.map { it.millis }, actualEvent.curve.map { it.millis })
            assertEquals(
                "Frequency offsets of $actualEvent",
                expectedEvent.curve.map { it.frequencyOffset },
                actualEvent.curve.map { it.frequencyOffset }
            )
            for ((expectedPoint, actualPoint) in expectedEvent.curve.zip(actualEvent.curve)) {
                assertEquals("Intensity of $actualPoint", expectedPoint.intensity, actualPoint.intensity, 1e-9)
            }
        }
    }

    /** @return A curve at one frequency through [points] of milliseconds and intensities */
    private fun curveOf(vararg points: Pair<Long, Double>) = points.map { (millis, intensity) -> HeCurvePoint(millis, intensity, 0) }

    /** @return An effect at a frequency of 0.2 that ramps to [amplitudes] one after another, in 10 ms each */
    private fun effectRampingTo(amplitudes: List<Double>) =
        EnvelopeEffect(0, 0.2, amplitudes.map { ControlPoint(it, 0.2, 10) })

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
    fun rampsThroughThreeControlPointsInAnEventOfTheFirstVersion() {
        val effect = EnvelopeEffect(
            startOffset = 500,
            initialFrequency = 0.2,
            controlPoints = listOf(ControlPoint(1.0, 0.2, 10), ControlPoint(0.5, 0.2, 90), ControlPoint(0.0, 0.2, 20))
        )

        // Since the effect's start, rather than that of the haptics
        assertEventsEqual(
            listOf(HeEvent(0, 20, curveOf(0L to 0.0, 10L to 1.0, 100L to 0.5, 120L to 0.0))),
            heEventsOf(effect, VERSION_1)
        )
    }

    @Test
    fun startsAnEventWhereTheOneBeforeItEnded() {
        val effect = EnvelopeEffect(
            startOffset = 0,
            initialFrequency = 0.2,
            controlPoints = listOf(
                ControlPoint(0.2, 0.2, 10),
                ControlPoint(0.4, 0.2, 20),
                ControlPoint(0.6, 0.2, 30),
                ControlPoint(0.0, 0.2, 40)
            )
        )

        assertEventsEqual(
            listOf(
                HeEvent(0, 20, curveOf(0L to 0.0, 10L to 0.2, 30L to 0.4, 60L to 0.6)),
                // Its one ramp halved, and its first half again, as a curve has at least 4 points
                HeEvent(60, 20, curveOf(0L to 0.6, 10L to 0.45, 20L to 0.3, 40L to 0.0))
            ),
            heEventsOf(effect, VERSION_1)
        )
    }

    @Test
    fun rampsThroughFifteenControlPointsInAnEventOfTheSecondVersion() {
        val events = heEventsOf(effectRampingTo(List(20) { 0.5 }), VERSION_2)

        assertEquals(listOf(0L, 150L), events.map { it.startMillis })
        assertEquals(listOf(16, 6), events.map { it.curve.size })
        assertEquals(listOf(150L, 50L), events.map { it.durationMillis })
    }

    @Test
    fun startsAtTheAmplitudeTheEffectStartsAt() {
        val effect = EnvelopeEffect(
            startOffset = 0,
            initialFrequency = 0.2,
            controlPoints = listOf(ControlPoint(0.8, 0.2, 30)),
            startAmplitude = 0.4
        )

        assertEventsEqual(
            listOf(HeEvent(0, 20, curveOf(0L to 0.4, 7L to 0.5, 15L to 0.6, 30L to 0.8))),
            heEventsOf(effect, VERSION_1)
        )
    }

    @Test
    fun followsTheFrequencyFromWhereAnEventStarts() {
        val effect = EnvelopeEffect(
            startOffset = 0,
            initialFrequency = 0.56,
            controlPoints = listOf(ControlPoint(1.0, 0.8, 100), ControlPoint(1.0, 0.2, 100), ControlPoint(0.0, 0.0, 100))
        )

        assertEventsEqual(
            listOf(
                HeEvent(
                    0,
                    56,
                    listOf(HeCurvePoint(0, 0.0, 0), HeCurvePoint(100, 1.0, 24), HeCurvePoint(200, 1.0, -36), HeCurvePoint(300, 0.0, -56))
                )
            ),
            heEventsOf(effect, VERSION_1)
        )
    }

    @Test
    fun writesTheFirstVersionAsOnePattern() {
        val events = listOf(
            HeEvent(0, 20, curveOf(0L to 0.0, 10L to 1.0, 100L to 1.0 / 3, 120L to 0.0)),
            HeEvent(120, 56, listOf(HeCurvePoint(0, 0.0, 0), HeCurvePoint(10, 0.5, 4), HeCurvePoint(20, 0.5, -6), HeCurvePoint(30, 0.0, 0)))
        )

        assertEquals(
            """{"Metadata":{"Version":1,"Created":"","Description":"Hapticlabs"},"Pattern":[""" +
                """{"Event":{"Type":"continuous","RelativeTime":0,"Duration":120,"Parameters":{"Intensity":100,"Frequency":20,"Curve":[""" +
                """{"Time":0,"Intensity":0.0,"Frequency":0},{"Time":10,"Intensity":1.0,"Frequency":0},""" +
                """{"Time":100,"Intensity":0.333,"Frequency":0},{"Time":120,"Intensity":0.0,"Frequency":0}]}}},""" +
                """{"Event":{"Type":"continuous","RelativeTime":120,"Duration":30,"Parameters":{"Intensity":100,"Frequency":56,"Curve":[""" +
                """{"Time":0,"Intensity":0.0,"Frequency":0},{"Time":10,"Intensity":0.5,"Frequency":4},""" +
                """{"Time":20,"Intensity":0.5,"Frequency":-6},{"Time":30,"Intensity":0.0,"Frequency":0}]}}}]}""",
            heJsonOf(events, VERSION_1)
        )
    }

    @Test
    fun writesTheSecondVersionAsPatternsOfUpToSixteenEvents() {
        val events = List(17) { HeEvent(it * 100L, 20, curveOf(0L to 0.0, 10L to 1.0, 90L to 1.0, 100L to 0.0)) }
        val eventJson = { relativeTime: Int ->
            """{"Event":{"Type":"continuous","RelativeTime":$relativeTime,"Duration":100,"Index":0,""" +
                """"Parameters":{"Intensity":100,"Frequency":20,"Curve":[""" +
                """{"Time":0,"Intensity":0.0,"Frequency":0},{"Time":10,"Intensity":1.0,"Frequency":0},""" +
                """{"Time":90,"Intensity":1.0,"Frequency":0},{"Time":100,"Intensity":0.0,"Frequency":0}]}}}"""
        }

        // Each event since the start of its pattern
        assertEquals(
            """{"Metadata":{"Version":2,"Created":"","Description":"Hapticlabs"},"PatternList":[""" +
                """{"AbsoluteTime":0,"Pattern":[${List(16) { eventJson(it * 100) }.joinToString(",")}]},""" +
                """{"AbsoluteTime":1600,"Pattern":[${eventJson(0)}]}]}""",
            heJsonOf(events, VERSION_2)
        )
    }

    /**
     * Asserts that the effects of an envelope busier and longer than an effect of [format] holds
     * are what its engines play.
     */
    private fun assertKeepsWithinWhatEnginesPlay(format: HeFormat, maxEventCount: Int) {
        // A minute of an amplitude that alternates every 7 ms, and a frequency that rises
        val envelope = List(60_000 / 7) { index ->
            EnvelopePoint(index * 7.0, if (index % 2 == 0) 0.2 else 1.0, index * 7.0 / 60_000)
        }

        val effects = envelopeEffectsOf(envelope, format.envelopeLimits)

        assertTrue("Effect count: ${effects.size}", effects.size > 1)
        for (effect in effects) {
            val events = heEventsOf(effect, format)
            assertTrue("Event count: ${events.size}", events.size in 1..maxEventCount)
            assertTrue("Duration of $events", events.last().run { startMillis + durationMillis } <= 10_000)
            for ((event, next) in events.zipWithNext()) {
                assertEquals("Start of the event after $event", event.startMillis + event.durationMillis, next.startMillis)
            }
            for (event in events) {
                assertTrue("Curve of $event", event.curve.size in 4..format.maxCurvePointCount)
                assertEquals("Curve start of $event", 0L, event.curve.first().millis)
                assertTrue("Curve times of $event", event.curve.zipWithNext().all { (point, next) -> next.millis > point.millis })
                assertTrue("Duration of $event", event.durationMillis <= 5000)
                assertTrue("Frequencies of $event", event.curve.all { event.frequency + it.frequencyOffset in 0..100 })
            }
        }
        // Each effect but the first starts at the amplitude the one before it ended on
        for ((effect, next) in effects.zipWithNext()) {
            assertEquals(effect.controlPoints.last().amplitude, next.startAmplitude, 1e-9)
        }
    }

    @Test
    fun keepsEnvelopesWithinWhatEnginesOfTheFirstVersionPlay() {
        assertKeepsWithinWhatEnginesPlay(VERSION_1, maxEventCount = 16)
    }

    @Test
    fun keepsEnvelopesWithinWhatEnginesOfTheSecondVersionPlay() {
        assertKeepsWithinWhatEnginesPlay(VERSION_2, maxEventCount = 4 * 16)
    }

    @Test
    fun splitsRampsSoThatEventsLastNoLongerThanEnginesPlay() {
        // 20 s at one amplitude
        val envelope = listOf(EnvelopePoint(0.0, 0.5, 0.375), EnvelopePoint(20_000.0, 0.5, 0.375))

        for (format in HeFormat.entries) {
            val events = envelopeEffectsOf(envelope, format.envelopeLimits).flatMap { heEventsOf(it, format) }

            assertTrue("Durations of $format: ${events.map { it.durationMillis }}", events.all { it.durationMillis <= 4000 })
        }
    }
}
