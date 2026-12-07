package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixedHapticsTest {
    private val scales = HapticScales(amplitude = 2.0, frequencyOffset = 0.25, duration = 0.5)

    private fun hapticsOf(vararg layers: Layer) = Haptics(layers.toList())

    private fun placed(
        haptics: Haptics,
        startTime: Long = 0,
        scales: HapticScales = HapticScales.IDENTITY,
        accuratePulses: Boolean = false
    ) = PlacedHaptics(haptics, scales, startTime, accuratePulses)

    /** Plays accurate pulses as primitives, with the layers silent for the 320 / 48 ms of a period of 150 Hz */
    private val pulsesForAPeriod = PulsePlayback.InSilence(inOneEffect = false) { PulseSilence(lead = 0, tail = 320) }

    private fun mixed(vararg haptics: PlacedHaptics, playingPulses: List<Pulse> = emptyList()) =
        mixedHapticsOf(haptics.toList(), pulsesForAPeriod, playingPulses)

    /** Holds [amplitude] for 100 ms at [frequency], then is silent */
    private fun hold(amplitude: Float, frequency: Float) =
        Layer(listOf(Segment(100, amplitude, 0f, false)), listOf(Segment(100, frequency, frequency, false)))

    /** Fades in to [amplitude] over 100 ms at [frequency], then is silent */
    private fun fadeIn(amplitude: Float, frequency: Float) = Layer(
        listOf(Segment(100, 0f, amplitude, true), Segment(0, 0f, 0f, false)),
        listOf(Segment(100, frequency, frequency, false))
    )

    /** A pulse of [amplitude] from the start until 320 / 48 ms, a period of 150 Hz */
    private fun pulse(amplitude: Float) = Haptics(emptyList(), listOf(HapticPulse(0, amplitude, FREQUENCY_OF_150_HZ)))

    private fun assertEnvelopesEqual(expected: List<List<EnvelopePoint>>, actual: List<List<EnvelopePoint>>) {
        assertEquals("Envelope count of $actual", expected.size, actual.size)
        for ((expectedEnvelope, actualEnvelope) in expected.zip(actual)) {
            assertEquals("Point count of $actualEnvelope", expectedEnvelope.size, actualEnvelope.size)
            for ((expectedPoint, actualPoint) in expectedEnvelope.zip(actualEnvelope)) {
                assertEquals("Time of $actualPoint", expectedPoint.time, actualPoint.time, 1e-9)
                assertEquals("Amplitude of $actualPoint", expectedPoint.amplitude, actualPoint.amplitude, 1e-9)
                assertEquals("Frequency of $actualPoint", expectedPoint.frequency, actualPoint.frequency, 1e-9)
            }
        }
    }

    @Test
    fun placesTheRampsOfLayersScaledAndSilentOutsideOfTheHaptics() {
        val layer = Layer(listOf(Segment(100, 0.375f, 0f, false)), listOf(Segment(100, 0.25f, 0.5f, true)))

        val ramps = placed(hapticsOf(layer), startTime = 960, scales).rampsUntil(9600).single()

        // The 100 ms last 50 ms, from 20 ms on, at frequencies 0.25 higher
        assertEquals(
            listOf(Ramp(0, 960, 0.0, 0.0), Ramp(960, 3360, 0.75, 0.75), Ramp(3360, 9600, 0.0, 0.0)),
            ramps.amplitude
        )
        assertEquals(
            listOf(Ramp(0, 960, 0.5, 0.5), Ramp(960, 3360, 0.5, 0.75), Ramp(3360, 9600, 0.75, 0.75)),
            ramps.frequency
        )
    }

    @Test
    fun placesPulsesScaled() {
        // At half the duration, the pulse lasts half a period, but stays a pulse
        assertEquals(
            listOf(Pulse(TimeSpan(960, 1120), 1.0, FREQUENCY_OF_150_HZ + 0.25)),
            placed(pulse(0.5f), startTime = 960, scales).pulses()
        )
    }

    @Test
    fun playsNoPulsesScaledToNothing() {
        assertEquals(emptyList<Pulse>(), placed(pulse(1f), scales = HapticScales(0.0, 0.0, 1.0)).pulses())
    }

    @Test
    fun mixesHapticsAsIfTheirLayersWereLayersOfOne() {
        val first = hold(0.5f, 0.25f)
        val second = fadeIn(0.5f, 0.5f)
        // The second, delayed by 50 ms
        val delayedSecond = Layer(
            listOf(Segment(50, 0f, 0f, false)) + second.amplitude,
            listOf(Segment(50, 0.5f, 0.5f, false)) + second.frequency
        )

        val mixed = mixed(placed(hapticsOf(first)), placed(hapticsOf(second), startTime = 2400))

        // Amplitudes add up, the louder one's frequency plays, and the first ends at 100 ms
        val expected = listOf(
            listOf(
                EnvelopePoint(0.0, 0.5, 0.25),
                EnvelopePoint(50.0, 0.5, 0.25),
                EnvelopePoint(100.0, 0.75, 0.25),
                EnvelopePoint(100.0, 0.25, 0.5),
                EnvelopePoint(150.0, 0.5, 0.5)
            )
        )
        assertEnvelopesEqual(expected, mixed.envelopes)
        assertEnvelopesEqual(mixed(placed(hapticsOf(first, delayedSecond))).envelopes, mixed.envelopes)
    }

    @Test
    fun letsEarlierPlaybacksWinTiesLikeLowerLayers() {
        val mixed = mixed(placed(hapticsOf(hold(0.375f, 0.5f))), placed(hapticsOf(hold(0.375f, 0.25f))))

        assertEnvelopesEqual(
            listOf(listOf(EnvelopePoint(0.0, 0.75, 0.5), EnvelopePoint(100.0, 0.75, 0.5))),
            mixed.envelopes
        )
    }

    @Test
    fun scalesEachPlaybackOnItsOwn() {
        val mixed = mixed(placed(hapticsOf(hold(0.25f, 0.25f)), scales = scales), placed(hapticsOf(hold(0.125f, 0.25f))))

        // The first doubles its amplitude and raises its frequency by 0.25 for half the time
        assertEnvelopesEqual(
            listOf(
                listOf(
                    EnvelopePoint(0.0, 0.625, 0.5),
                    EnvelopePoint(50.0, 0.625, 0.5),
                    EnvelopePoint(50.0, 0.125, 0.25),
                    EnvelopePoint(100.0, 0.125, 0.25)
                )
            ),
            mixed.envelopes
        )
    }

    @Test
    fun mixesThePulsesOfAllPlaybacks() {
        val first = placed(Haptics(listOf(hold(0.5f, 0.25f)), listOf(HapticPulse(0, 1f, FREQUENCY_OF_150_HZ))), accuratePulses = true)
        val second = placed(pulse(0.25f), startTime = 100, accuratePulses = true)

        val mixed = mixed(first, second)

        // The later pulse interrupts the louder one. The vibration plays after them
        assertEquals(
            listOf(
                Pulse(TimeSpan(0, 100), 1.0, FREQUENCY_OF_150_HZ.toDouble(), isAccurate = true),
                Pulse(TimeSpan(100, 420), 0.25, FREQUENCY_OF_150_HZ.toDouble(), isAccurate = true)
            ),
            mixed.pulses
        )
        assertEquals(listOf(420.0 / 48, 100.0), mixed.envelopes.single().map { it.time }.distinct())
    }

    @Test
    fun mixesNothingWithoutHaptics() {
        val mixed = mixed()

        assertEquals(emptyList<List<EnvelopePoint>>(), mixed.envelopes)
        assertEquals(emptyList<Pulse>(), mixed.pulses)
    }

    private val playingPulse = Pulse(TimeSpan(480, 800), 0.5, FREQUENCY_OF_150_HZ.toDouble())

    @Test
    fun findsThePulsePlayingBetweenItsStartAndEnd() {
        assertEquals(playingPulse, pulsePlayingAt(600, listOf(playingPulse)))
        assertNull(pulsePlayingAt(480, listOf(playingPulse)))
        assertNull(pulsePlayingAt(800, listOf(playingPulse)))
    }

    @Test
    fun letsPulsesPlayOnThatTheNewMixPlaysToo() {
        assertTrue(playsOn(playingPulse, listOf(playingPulse)))
        // Interrupted by a pulse of the new mix
        assertTrue(playsOn(playingPulse, listOf(playingPulse.copy(span = TimeSpan(480, 600)))))
    }

    @Test
    fun stopsPulsesThatTheNewMixDoesntPlay() {
        assertFalse(playsOn(playingPulse, emptyList()))
        assertFalse(playsOn(playingPulse, listOf(playingPulse.copy(amplitude = 0.8))))
        assertFalse(playsOn(playingPulse, listOf(playingPulse.copy(span = TimeSpan(320, 800)))))
    }

    @Test
    fun playsPartsOneAfterAnotherOnTheSameLayers() {
        val vibration = hapticsOf(hold(0.5f, 0.25f))
        // Cycles of 150 ms, the second cut off after 50 ms
        val repeating = PlacedHaptics(
            listOf(HapticsPart(vibration, 0, 7200), HapticsPart(vibration, 7200, 9600)),
            HapticScales.IDENTITY
        )

        val ramps = repeating.rampsUntil(9600).single()

        // Silent between the parts, holding the frequency
        assertEquals(
            listOf(Ramp(0, 4800, 0.5, 0.5), Ramp(4800, 7200, 0.0, 0.0), Ramp(7200, 9600, 0.5, 0.5)),
            ramps.amplitude
        )
        assertEquals(
            listOf(Ramp(0, 4800, 0.25, 0.25), Ramp(4800, 7200, 0.25, 0.25), Ramp(7200, 9600, 0.25, 0.25)),
            ramps.frequency
        )
        assertEquals(9600L, repeating.endTime)
    }

    @Test
    fun cutsOffFadesWhereTheirPartEnds() {
        val fading = PlacedHaptics(listOf(HapticsPart(hapticsOf(fadeIn(0.5f, 0.5f)), 0, 2400)), HapticScales.IDENTITY)

        assertEquals(listOf(Ramp(0, 2400, 0.0, 0.25)), fading.rampsUntil(2400).single().amplitude)
    }

    @Test
    fun playsThePulsesThatStartBeforeTheirPartEnds() {
        // A pulse 100 ms in
        val latePulse = Haptics(emptyList(), listOf(HapticPulse(100, 1f, FREQUENCY_OF_150_HZ)))

        assertEquals(
            emptyList<Pulse>(),
            PlacedHaptics(listOf(HapticsPart(latePulse, 0, 4800)), HapticScales.IDENTITY).pulses()
        )
        // Plays to its end, beyond the part's
        assertEquals(
            listOf(Pulse(TimeSpan(4800, 5120), 1.0, FREQUENCY_OF_150_HZ.toDouble())),
            PlacedHaptics(listOf(HapticsPart(latePulse, 0, 4801)), HapticScales.IDENTITY).pulses()
        )
    }

    @Test
    fun playsDeviceEffectsLikePulsesAtTheirOwnDuration() {
        val deviceEffect = DeviceEffect(startMillis = 50, durationMillis = 30, amplitude = 0.5f) { null }
        val haptics = Haptics(listOf(hold(0.5f, 0.25f)), deviceEffects = listOf(deviceEffect))

        val mixed = mixed(placed(haptics, scales = HapticScales(0.5, 0.0, 2.0)))

        // Starts where the doubled durations put it, and lasts its 30 ms
        assertEquals(
            listOf(Pulse(TimeSpan(4800, 6240), 0.25, 0.0, ScaledDeviceEffect(deviceEffect, 0.5))),
            mixed.pulses
        )
        // The vibration plays around it
        assertEquals(listOf(0.0 to 100.0, 130.0 to 200.0), mixed.envelopes.map { it.first().time to it.last().time })
    }

    @Test
    fun playsDeviceEffectsBeyondTheLayers() {
        val deviceEffect = DeviceEffect(startMillis = 150, durationMillis = 30) { null }

        val placedHaptics = placed(Haptics(listOf(hold(0.5f, 0.25f)), deviceEffects = listOf(deviceEffect)))

        assertEquals(8640L, placedHaptics.endTime)
    }

    @Test
    fun playsDeviceEffectsWithoutLayers() {
        val deviceEffect = DeviceEffect(startMillis = 20, durationMillis = 30) { null }

        val mixed = mixed(placed(Haptics(emptyList(), deviceEffects = listOf(deviceEffect))))

        assertEquals(listOf(Pulse(TimeSpan(960, 2400), 1.0, 0.0, ScaledDeviceEffect(deviceEffect, 1.0))), mixed.pulses)
        // Nothing plays before it
        assertEquals(listOf(emptyList<EnvelopePoint>()), mixed.envelopes)
    }

    @Test
    fun playsNoDeviceEffectsScaledToNothing() {
        val haptics = Haptics(emptyList(), deviceEffects = listOf(DeviceEffect(startMillis = 50, durationMillis = 30) { null }))

        assertEquals(emptyList<Pulse>(), placed(haptics, scales = HapticScales(0.0, 0.0, 1.0)).pulses())
    }

    @Test
    fun letsADeviceEffectPlayOnOnlyIfTheNewMixPlaysTheSame() {
        val deviceEffect = DeviceEffect(startMillis = 0, durationMillis = 30) { null }
        val playing = Pulse(TimeSpan(0, 1440), 1.0, 0.0, ScaledDeviceEffect(deviceEffect, 1.0))

        assertTrue(playsOn(playing, listOf(playing.copy(span = TimeSpan(0, 480)))))
        assertFalse(playsOn(playing, listOf(playing.copy(deviceEffect = null))))
        assertFalse(playsOn(playing, listOf(playing.copy(deviceEffect = ScaledDeviceEffect(deviceEffect, 0.5)))))
    }

    @Test
    fun mixesAroundPulsesPlayingAlready() {
        // Started before the mix, 10 ms of it left
        val playing = Pulse(TimeSpan(-100, 480), 1.0, FREQUENCY_OF_150_HZ.toDouble())

        val mixed = mixed(placed(hapticsOf(hold(0.5f, 0.25f))), playingPulses = listOf(playing))

        assertEquals(emptyList<Pulse>(), mixed.pulses)
        assertEquals(listOf(10.0, 100.0), mixed.envelopes.single().map { it.time }.distinct())
    }
}
