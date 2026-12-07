package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds

class HapticContentTest {
    /** Vibrates for 100 ms */
    private val vibration =
        Layer(listOf(Segment(100, 0.5f, 0f, false)), listOf(Segment(100, 0.375f, 0.375f, false)))

    private fun deviceEffect(startMillis: Long, durationMillis: Long) = DeviceEffect(startMillis, durationMillis) { null }

    @Test
    fun rejectsLoopsWithoutACycleDuration() {
        assertThrows(IllegalArgumentException::class.java) { HapticLoop(0, 0, listOf(vibration)) }
        assertThrows(IllegalArgumentException::class.java) { HapticLoop(-1, 100, listOf(vibration)) }
    }

    @Test
    fun rejectsMediaClipsOutsideOfTheirRanges() {
        assertThrows(IllegalArgumentException::class.java) { MediaClip("media.mp4", startMillis = -1) }
        assertThrows(IllegalArgumentException::class.java) { MediaClip("media.mp4", durationMillis = -1) }
        assertThrows(IllegalArgumentException::class.java) { MediaClip("media.mp4", volume = 1.1f) }
    }

    @Test
    fun rejectsDeviceEffectsOutsideOfTheirRanges() {
        assertThrows(IllegalArgumentException::class.java) { deviceEffect(-1, 10) }
        assertThrows(IllegalArgumentException::class.java) { deviceEffect(0, -1) }
        assertThrows(IllegalArgumentException::class.java) { DeviceEffect(0, 10, amplitude = 1.1f) { null } }
    }

    @Test
    fun rejectsSegmentsOfNegativeDurations() {
        assertThrows(IllegalArgumentException::class.java) { Segment(-1, 0f, 0f, false) }
    }

    @Test
    fun rejectsLayersWithAmplitudesOutsideOfFullScale() {
        val frequency = listOf(Segment(100, 0.375f, 0.375f, false))

        assertThrows(IllegalArgumentException::class.java) { Layer(listOf(Segment(100, 1.1f, 0f, false)), frequency) }
        assertThrows(IllegalArgumentException::class.java) { Layer(listOf(Segment(100, 0f, -0.1f, true)), frequency) }
    }

    @Test
    fun rejectsLayersWithFrequenciesOutsideOf0To1() {
        val amplitude = listOf(Segment(100, 0.5f, 0f, false))

        assertThrows(IllegalArgumentException::class.java) { Layer(amplitude, listOf(Segment(100, 1.1f, 0f, false))) }
        assertThrows(IllegalArgumentException::class.java) { Layer(amplitude, listOf(Segment(100, 0f, -0.1f, true))) }
        // Hertz, which they were in before
        assertThrows(IllegalArgumentException::class.java) { Layer(amplitude, listOf(Segment(100, 150f, 150f, false))) }
    }

    @Test
    fun rejectsPulsesOutsideOfTheirRanges() {
        assertThrows(IllegalArgumentException::class.java) { HapticPulse(-1, 1f, 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { HapticPulse(0, 1.1f, 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { HapticPulse(0, 1f, -0.1f) }
        assertThrows(IllegalArgumentException::class.java) { HapticPulse(0, 1f, 1.1f) }
    }

    @Test
    fun pulsesLastOnePeriod() {
        assertEquals(4800 + 320L, HapticPulse(100, 1f, FREQUENCY_OF_150_HZ).endTime)
    }

    @Test
    fun pulsesLastAPeriodOfTheFrequenciesActuatorsTypicallyPlay() {
        // 80 Hz to 230 Hz
        assertEquals(600L, HapticPulse(0, 1f, 0f).endTime)
        assertEquals(209L, HapticPulse(0, 1f, 1f).endTime)
    }

    @Test
    fun vibratesUntilTheLastDeviceEffectEnds() {
        val haptics = Haptics(listOf(vibration), deviceEffects = listOf(deviceEffect(150, 30)))

        assertEquals(180.milliseconds, vibrationDurationOf(haptics))
    }

    @Test
    fun vibratesUntilTheLastPulseEnds() {
        // At 200 ms, lasting 1/150 s
        val haptics = Haptics(listOf(vibration), listOf(HapticPulse(200, 1f, FREQUENCY_OF_150_HZ)))

        assertEquals(9920 / 48.0, vibrationDurationOf(haptics).inWholeMicroseconds / 1000.0, 1e-3)
    }

    @Test
    fun scalingMovesDeviceEffectsWithoutStretchingThem() {
        val haptics = Haptics(listOf(vibration), deviceEffects = listOf(deviceEffect(150, 30)))

        assertEquals(330L, hapticsDurationMsOf(haptics, HapticScales(1.0, 0.0, 2.0)))
        assertEquals(45L, hapticsDurationMsOf(haptics, HapticScales(1.0, 0.0, 0.1)))
    }
}
