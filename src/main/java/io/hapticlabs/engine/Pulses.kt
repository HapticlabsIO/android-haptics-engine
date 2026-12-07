package io.hapticlabs.engine

/**
 * The short primitives that pulses play as.
 */
internal enum class Primitive(
    /** The name hapticlabsplayer plays the primitive by */
    val hapticlabsplayerName: String
) {
    LOW_TICK("lowTick"),
    CLICK("click"),
    TICK("tick")
}

/**
 * A [HapticPulse] as a playback plays it, placed in the mix and scaled, which actuators play as a
 * short [primitive]. A [deviceEffect] plays among the layers like one, as itself.
 */
internal data class Pulse(
    /**
     * From its start until the layers may play again: a period of its frequency as it's placed,
     * and as long as its output takes to play it once it's mixed, see [PulsePlayback]
     */
    val span: TimeSpan,
    /** From 0 to 1, where 1 is full scale */
    val amplitude: Double,
    /** From 0 to 1 */
    val frequency: Double,
    /** What plays in place of [primitive], if anything */
    val deviceEffect: ScaledDeviceEffect? = null,
    /**
     * Whether it plays as a primitive whatever silence of the layers that takes, rather than as a
     * burst among them, see [PulsePlayback.InSilence]
     */
    val isAccurate: Boolean = false
) {
    val primitive: Primitive get() = primitiveAt(frequency)
}

/**
 * A device effect as a playback plays it, with its strength multiplied by [amplitudeScale].
 */
internal data class ScaledDeviceEffect(val effect: DeviceEffect, val amplitudeScale: Double)

// The primitive a pulse plays as depends on its frequency: low ticks are lowest, then clicks, then
// ticks. Like Hapticlabs Studio's Android export, which tells them apart at 113.5 Hz and 197.5 Hz
private val LOW_TICK_MAX_FREQUENCY = FrequencyRange.DEFAULT.frequencyOf(113.5)
private val CLICK_MAX_FREQUENCY = FrequencyRange.DEFAULT.frequencyOf(197.5)

/**
 * Resolves pulses that coincide, as actuators play one primitive at a time: a pulse plays until a
 * pulse that starts during it interrupts it, whatever their amplitudes. Of pulses starting
 * together, the one with the higher amplitude plays, else the one with the higher frequency, else
 * the one that comes first in [pulses].
 *
 * Pulses that only touch don't coincide.
 *
 * @param pulses The pulses and device effects of all playbacks, those of earlier playbacks first
 * @return The pulses that play, in order and not overlapping, those that are interrupted ending
 * where the next one starts
 */
internal fun playedPulsesOf(pulses: List<Pulse>): List<Pulse> {
    val played = mutableListOf<Pulse>()
    // Stable, so pulses starting together keep their order
    for (pulse in pulses.sortedBy { it.span.start }) {
        val playing = played.lastOrNull()
        when {
            playing == null || playing.span.end <= pulse.span.start -> played += pulse

            pulse.span.start > playing.span.start -> {
                played[played.lastIndex] = playing.copy(span = TimeSpan(playing.span.start, pulse.span.start))
                played += pulse
            }

            pulse.beatsStartingTogetherWith(playing) -> played[played.lastIndex] = pulse
        }
    }
    return played
}

private fun Pulse.beatsStartingTogetherWith(other: Pulse): Boolean =
    if (amplitude != other.amplitude) amplitude > other.amplitude else frequency > other.frequency

/**
 * @return The spans from 0 until [duration] that are outside of all [silences], in order
 */
internal fun spansBetween(silences: List<TimeSpan>, duration: Long): List<TimeSpan> {
    val spans = mutableListOf<TimeSpan>()
    var start = 0L
    for (silence in silences.sortedBy { it.start }) {
        val end = minOf(silence.start, duration)
        if (end > start) {
            spans += TimeSpan(start, end)
        }
        start = maxOf(start, silence.end)
    }
    if (start < duration) {
        spans += TimeSpan(start, duration)
    }
    return spans
}

private fun primitiveAt(frequency: Double): Primitive = when {
    frequency <= LOW_TICK_MAX_FREQUENCY -> Primitive.LOW_TICK
    frequency <= CLICK_MAX_FREQUENCY -> Primitive.CLICK
    else -> Primitive.TICK
}
