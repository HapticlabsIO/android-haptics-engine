package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HapticsPlaybackTest {
    /** Vibrates for 100 ms */
    private val vibration = Haptics(
        listOf(Layer(listOf(Segment(100, 0.5f, 0f, false)), listOf(Segment(100, 0.375f, 0.375f, false))))
    )

    /** Vibrates for 50 ms */
    private val cycle = Haptics(
        listOf(Layer(listOf(Segment(50, 0.5f, 0f, false)), listOf(Segment(50, 0.375f, 0.375f, false))))
    )

    /** Loaded for amplitude steps, with [loop] repeating after [vibration] */
    private fun loaded(loop: LoadedLoop? = null) = LoadedHaptics(vibration, loop, 2, emptyList(), null, null, emptyList(), null, 0)

    /** Starts at an uptime of 1000 ms, its cycles of 150 ms 100 ms later */
    private fun repeatingPlayback(scales: HapticScales = HapticScales.IDENTITY, cycleMillis: Long = 150) =
        HapticsPlayback(loaded(LoadedLoop(cycle, 100, cycleMillis)), scales, 1000)

    /** What tells parts apart: their haptics, and when they start and end */
    private fun described(parts: List<UptimePart>) = parts.map { Triple(it.haptics, it.startUptime, it.endUptime) }

    @Test
    fun playsHapticsThatDontRepeatAsOnePartUntilTheyEnd() {
        val playback = HapticsPlayback(loaded(), HapticScales(1.0, 0.0, 2.0), 1000)

        assertFalse(playback.repeats)
        assertEquals(1200L, playback.hapticsEndUptime)
        assertEquals(listOf(Triple(vibration, 1000L, null)), described(playback.partsPlaying(1199, null)))
        assertEquals(emptyList<UptimePart>(), playback.partsPlaying(1200, null))
    }

    @Test
    fun playsACycleAfterAnotherOnceTheHapticsBeforeThemPlayed() {
        val playback = repeatingPlayback()

        assertTrue(playback.repeats)
        assertEquals(Long.MAX_VALUE, playback.hapticsEndUptime)
        assertEquals(
            listOf(
                Triple(vibration, 1000L, 1100L),
                Triple(cycle, 1100L, 1250L),
                Triple(cycle, 1250L, 1400L),
                Triple(cycle, 1400L, 1550L)
            ),
            described(playback.partsPlaying(1000, 1550))
        )
    }

    @Test
    fun playsFromTheCyclePlayingUntilTheEndOfTheStretch() {
        // The last cycle is cut off
        assertEquals(
            listOf(Triple(cycle, 1250L, 1400L), Triple(cycle, 1400L, 1500L)),
            described(repeatingPlayback().partsPlaying(1300, 1500))
        )
    }

    @Test
    fun cutsOffTheHapticsBeforeTheCyclesAtTheEndOfTheStretch() {
        assertEquals(listOf(Triple(vibration, 1000L, 1050L)), described(repeatingPlayback().partsPlaying(1000, 1050)))
    }

    @Test
    fun stretchesWhenCyclesStartAndHowLongTheyLast() {
        val playback = repeatingPlayback(HapticScales(1.0, 0.0, 2.0))

        assertEquals(
            listOf(Triple(vibration, 1000L, 1200L), Triple(cycle, 1200L, 1500L), Triple(cycle, 1500L, 1800L)),
            described(playback.partsPlaying(1000, 1800))
        )
    }

    @Test
    fun keepsCyclesBackToBackAtWholeMilliseconds() {
        // 33 ms at half the duration
        val playback = repeatingPlayback(HapticScales(1.0, 0.0, 0.5), cycleMillis = 33)

        assertEquals(
            listOf(1050L to 1067L, 1067L to 1084L, 1084L to 1101L),
            playback.partsPlaying(1050, 1101).map { it.startUptime to it.endUptime }
        )
    }

    @Test
    fun findsTheFirstCycleStartingAtATimeOrLater() {
        val playback = repeatingPlayback()

        assertEquals(1100L, playback.cycleStartFrom(0))
        assertEquals(1250L, playback.cycleStartFrom(1250))
        assertEquals(1400L, playback.cycleStartFrom(1251))
    }

    @Test
    fun hapticsThatRepeatHaveNoDuration() {
        assertNull(loaded(LoadedLoop(cycle, 100, 150)).durationMsScaledBy(HapticScales.IDENTITY))
        assertEquals(100L, loaded().durationMsScaledBy(HapticScales.IDENTITY))
    }
}
