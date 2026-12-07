package io.hapticlabs.engine

/**
 * A stretch of the haptics of a playback, from [startUptime] until [endUptime], in milliseconds
 * of uptime. Until they end, if that's null.
 */
internal class UptimePart(val haptics: Haptics, val startUptime: Long, val endUptime: Long?)

/**
 * When the haptics of a playback play: once, or followed by the cycles of those that repeat.
 */
internal class HapticsPlayback(
    val loaded: LoadedHaptics,
    val scales: HapticScales,
    /** When the start of the haptics plays, in milliseconds of uptime */
    val startUptime: Long,
    /** Whether its pulses are [Pulse.isAccurate] */
    val accuratePulses: Boolean = false
) {
    private val cycles = loaded.loop?.let { Cycles(it, scales, startUptime) }

    val repeats: Boolean get() = cycles != null

    /** When the haptics end, in milliseconds of uptime. Never, if they repeat */
    val hapticsEndUptime: Long =
        if (cycles != null) Long.MAX_VALUE else startUptime + hapticsDurationMsOf(loaded.haptics, scales)

    /**
     * @param until Until when haptics that repeat play. Null if none do
     * @return The parts of the haptics that play between [from] and [until], in order: the haptics
     * themselves, and each cycle of those that repeat
     */
    fun partsPlaying(from: Long, until: Long?): List<UptimePart> {
        if (cycles == null) {
            return if (hapticsEndUptime > from) listOf(UptimePart(loaded.haptics, startUptime, null)) else emptyList()
        }
        val end = until ?: return emptyList()
        val parts = mutableListOf<UptimePart>()
        if (cycles.startOf(0) > from) {
            parts += UptimePart(loaded.haptics, startUptime, minOf(cycles.startOf(0), end))
        }
        var cycle = cycles.at(from)
        while (cycles.startOf(cycle) < end) {
            parts += UptimePart(cycles.haptics, cycles.startOf(cycle), minOf(cycles.startOf(cycle + 1), end))
            cycle++
        }
        return parts
    }

    /**
     * @return When the first cycle that starts at [uptime] or later does. Only if the haptics
     * repeat
     */
    fun cycleStartFrom(uptime: Long): Long {
        val repeating = checkNotNull(cycles)
        val cycle = repeating.at(uptime)
        return if (repeating.startOf(cycle) >= uptime) repeating.startOf(cycle) else repeating.startOf(cycle + 1)
    }

    /**
     * When the cycles of haptics that repeat play, in milliseconds of uptime.
     */
    private class Cycles(loop: LoadedLoop, scales: HapticScales, startUptime: Long) {
        val haptics = loop.haptics
        private val firstStart = startUptime + loop.startMsScaledBy(scales)
        private val duration = loop.cycleMsScaledBy(scales)

        /**
         * @return When [cycle], counted from 0, starts
         */
        fun startOf(cycle: Long): Long = firstStart + cycle * duration

        /**
         * @return The cycle playing at [uptime], or the first one before any play
         */
        fun at(uptime: Long): Long = maxOf(0, Math.floorDiv(uptime - firstStart, duration))
    }
}
