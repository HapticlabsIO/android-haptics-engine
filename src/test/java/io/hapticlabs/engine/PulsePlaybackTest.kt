package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PulsePlaybackTest {
    private val pulseFrequency = FREQUENCY_OF_150_HZ.toDouble()

    /** The layers fall silent 20 ms before a pulse starts, until 50 ms after */
    private val silence = PulseSilence(lead = periodsOf(20), tail = periodsOf(50))
    private val inOneEffect = PulsePlayback.InSilence(inOneEffect = true) { silence }
    private val apart = PulsePlayback.InSilence(inOneEffect = false) { silence }

    /** Holds [amplitude] at a frequency of 0.25 until [millis] */
    private fun vibration(millis: Long, amplitude: Float = 0.5f) =
        Layer(listOf(Segment(millis, amplitude, 0f, false)), listOf(Segment(millis, 0.25f, 0.25f, false)))

    /** A pulse that lasts 320 / 48 ms, a period of 150 Hz */
    private fun pulseAt(millis: Long, amplitude: Float = 1f) = HapticPulse(millis, amplitude, FREQUENCY_OF_150_HZ)

    private fun mixed(haptics: Haptics, playback: PulsePlayback, accuratePulses: Boolean = false) =
        mixedHapticsOf(listOf(PlacedHaptics(haptics, HapticScales.IDENTITY, 0, accuratePulses)), playback)

    /** @return When each envelope starts and ends, in milliseconds */
    private fun spansOf(mixed: MixedHaptics) = mixed.envelopes.map { it.first().time to it.last().time }

    private val pulseInVibration = Haptics(listOf(vibration(200)), listOf(pulseAt(100)))

    @Test
    fun playsOverlaidPulsesOnTopOfTheLayers() {
        val mixed = mixed(pulseInVibration, PulsePlayback.Overlaid)

        assertEquals(listOf(Pulse(TimeSpan(4800, 5120), 1.0, pulseFrequency)), mixed.pulses)
        assertEquals(listOf(0.0 to 200.0), spansOf(mixed))
        // The pulse is part of the effect that plays the layers
        assertEquals(emptyList<Pulse>(), mixed.apartPulses)
    }

    @Test
    fun silencesTheLayersForOverlaidDeviceEffects() {
        val deviceEffect = DeviceEffect(startMillis = 50, durationMillis = 30) { null }
        val haptics = Haptics(listOf(vibration(200)), listOf(pulseAt(100)), listOf(deviceEffect))

        val mixed = mixed(haptics, PulsePlayback.Overlaid)

        assertEquals(listOf(0.0 to 50.0, 80.0 to 200.0), spansOf(mixed))
        assertEquals(listOf(Pulse(TimeSpan(2400, 3840), 1.0, 0.0, ScaledDeviceEffect(deviceEffect, 1.0))), mixed.apartPulses)
    }

    @Test
    fun silencesTheLayersAroundAccuratePulsesInOneEffect() {
        val mixed = mixed(pulseInVibration, inOneEffect, accuratePulses = true)

        // The pulse lasts until the layers play again
        assertEquals(listOf(Pulse(TimeSpan(4800, 7200), 1.0, pulseFrequency, isAccurate = true)), mixed.pulses)
        assertEquals(listOf(0.0 to 80.0, 150.0 to 200.0), spansOf(mixed))
        // The pulse is part of the effect that plays the layers
        assertEquals(emptyList<Pulse>(), mixed.apartPulses)
    }

    @Test
    fun playsPulsesAsBurstsInOneEffectToo() {
        val mixed = mixed(pulseInVibration, inOneEffect)

        assertEquals(emptyList<Pulse>(), mixed.pulses)
        assertEquals(mixed(pulseInVibration, apart).envelopes, mixed.envelopes)
    }

    @Test
    fun silencesTheLayersAroundAccuratePulsesThatPlayApart() {
        val mixed = mixed(pulseInVibration, apart, accuratePulses = true)

        assertEquals(listOf(Pulse(TimeSpan(4800, 7200), 1.0, pulseFrequency, isAccurate = true)), mixed.pulses)
        assertEquals(listOf(0.0 to 80.0, 150.0 to 200.0), spansOf(mixed))
        assertEquals(mixed.pulses, mixed.apartPulses)
    }

    @Test
    fun playsPulsesAmongVibrationAsBursts() {
        val mixed = mixed(pulseInVibration, apart)

        assertEquals(emptyList<Pulse>(), mixed.pulses)
        // For its period, the pulse adds to the vibration, up to full scale, at its own frequency as the louder one
        assertEquals(
            listOf(
                EnvelopePoint(0.0, 0.5, 0.25),
                EnvelopePoint(100.0, 0.5, 0.25),
                EnvelopePoint(100.0, 1.0, pulseFrequency),
                EnvelopePoint(5120 / 48.0, 1.0, pulseFrequency),
                EnvelopePoint(5120 / 48.0, 0.5, 0.25),
                EnvelopePoint(200.0, 0.5, 0.25)
            ),
            mixed.envelopes.single()
        )
    }

    @Test
    fun keepsTheFrequencyOfVibrationThatIsLouderThanABurst() {
        val mixed = mixed(Haptics(listOf(vibration(200)), listOf(pulseAt(100, amplitude = 0.25f))), apart)

        assertEquals(listOf(0.5, 0.5, 0.75, 0.75, 0.5, 0.5), mixed.envelopes.single().map { it.amplitude })
        assertEquals(setOf(0.25), mixed.envelopes.single().map { it.frequency }.toSet())
    }

    @Test
    fun playsPulsesAsBurstsWhereNothingElsePlaysToo() {
        val mixed = mixed(Haptics(listOf(vibration(100)), listOf(pulseAt(200), pulseAt(400, amplitude = 0.5f))), apart)

        assertEquals(emptyList<Pulse>(), mixed.pulses)
        val firstEnd = (200 * 48 + 320) / 48.0
        val secondEnd = (400 * 48 + 320) / 48.0
        assertEquals(
            listOf(
                0.0 to 0.5, 100.0 to 0.5, 100.0 to 0.0,
                200.0 to 0.0, 200.0 to 1.0, firstEnd to 1.0, firstEnd to 0.0,
                400.0 to 0.0, 400.0 to 0.5, secondEnd to 0.5
            ),
            mixed.envelopes.single().map { it.time to it.amplitude }
        )
    }

    @Test
    fun playsPulsesWithoutLayersAsBursts() {
        val mixed = mixed(Haptics(emptyList(), listOf(pulseAt(0), pulseAt(49))), apart)

        assertEquals(emptyList<Pulse>(), mixed.pulses)
        val firstEnd = 320 / 48.0
        val secondEnd = (49 * 48 + 320) / 48.0
        assertEquals(
            listOf(0.0 to 1.0, firstEnd to 1.0, firstEnd to 0.0, 49.0 to 0.0, 49.0 to 1.0, secondEnd to 1.0),
            mixed.envelopes.single().map { it.time to it.amplitude }
        )
        assertEquals(setOf(pulseFrequency), mixed.envelopes.single().map { it.frequency }.toSet())
    }

    @Test
    fun playsAccuratePulsesApartWhereNothingElsePlaysToo() {
        val mixed = mixed(Haptics(listOf(vibration(100)), listOf(pulseAt(200))), apart, accuratePulses = true)

        assertEquals(listOf(Pulse(TimeSpan(9600, 12000), 1.0, pulseFrequency, isAccurate = true)), mixed.pulses)
        // The layers, silent from 100 ms on, until the silence for the pulse starts
        assertEquals(listOf(0.0 to 180.0), spansOf(mixed))
    }

    @Test
    fun silencesTheLayersForDeviceEffectsAmongBursts() {
        val deviceEffect = DeviceEffect(startMillis = 140, durationMillis = 30) { null }

        val mixed = mixed(Haptics(listOf(vibration(200)), listOf(pulseAt(100)), listOf(deviceEffect)), apart)

        assertEquals(listOf(Pulse(TimeSpan(6720, 8160), 1.0, 0.0, ScaledDeviceEffect(deviceEffect, 1.0))), mixed.pulses)
        assertEquals(listOf(0.0 to 140.0, 170.0 to 200.0), spansOf(mixed))
    }

    @Test
    fun endsAnAccuratePulseWhereTheNextOneStarts() {
        val mixed = mixed(Haptics(listOf(vibration(200)), listOf(pulseAt(100), pulseAt(130))), apart, accuratePulses = true)

        assertEquals(
            listOf(
                Pulse(TimeSpan(4800, 6240), 1.0, pulseFrequency, isAccurate = true),
                Pulse(TimeSpan(6240, 8640), 1.0, pulseFrequency, isAccurate = true)
            ),
            mixed.pulses
        )
        // Silent from 20 ms before the first until 50 ms after the second
        assertEquals(listOf(0.0 to 80.0, 180.0 to 200.0), spansOf(mixed))
    }

    @Test
    fun playsBurstsAsALayerThatIsSilentInBetween() {
        val bursts = listOf(Pulse(TimeSpan(100, 200), 0.5, 0.25), Pulse(TimeSpan(300, 500), 1.0, 0.75))

        val layer = checkNotNull(burstLayerOf(bursts, end = 400))

        // The second ends with the mix
        assertEquals(
            listOf(Ramp(0, 100, 0.0, 0.0), Ramp(100, 200, 0.5, 0.5), Ramp(200, 300, 0.0, 0.0), Ramp(300, 400, 1.0, 1.0)),
            layer.amplitude
        )
        assertEquals(listOf(Ramp(0, 200, 0.25, 0.25), Ramp(200, 400, 0.75, 0.75)), layer.frequency)
    }

    @Test
    fun holdsTheFrequencyOfTheLastBurstUntilTheEnd() {
        val layer = checkNotNull(burstLayerOf(listOf(Pulse(TimeSpan(0, 100), 0.5, 0.25)), end = 400))

        assertEquals(listOf(Ramp(0, 100, 0.5, 0.5), Ramp(100, 400, 0.0, 0.0)), layer.amplitude)
        assertEquals(listOf(Ramp(0, 100, 0.25, 0.25), Ramp(100, 400, 0.25, 0.25)), layer.frequency)
    }

    @Test
    fun playsNoLayerWithoutBursts() {
        assertNull(burstLayerOf(emptyList(), end = 400))
    }

    @Test
    fun findsTheSpansOutsideOfSilences() {
        // The first starts before the start, the second and third overlap, and the last ends after the end
        val silences = listOf(TimeSpan(-10, 20), TimeSpan(50, 80), TimeSpan(70, 90), TimeSpan(120, 160))

        assertEquals(listOf(TimeSpan(20, 50), TimeSpan(90, 120)), spansBetween(silences, duration = 150))
    }
}
