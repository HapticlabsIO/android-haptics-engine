package io.hapticlabs.engine

/**
 * The silence of the layers that a pulse plays in, in 48000ths of a second.
 */
internal data class PulseSilence(
    /** How long before the pulse starts the layers fall silent */
    val lead: Long,
    /** How long after the pulse starts the layers stay silent */
    val tail: Long
)

/**
 * How an output plays the pulses of a mix among its layers. Device effects play as effects of
 * their own on all outputs, while the layers are silent.
 */
internal sealed interface PulsePlayback {
    /** As part of the effects that play the layers, on top of them, like transients of the vendor engine */
    data object Overlaid : PulsePlayback

    /**
     * As primitives if they are [Pulse.isAccurate], each in the silence of the layers that
     * [silenceOf] tells, which an actuator takes to stop, play a primitive and vibrate again. The
     * other pulses play as bursts among the layers: vibrations at their amplitude and frequency for
     * the period they last, which take no silence.
     *
     * @param inOneEffect Whether the primitives are part of the effects that play the layers,
     * which the OS plays one after the other, like presets of `VibrationEffect.Builder`. Else each
     * is an effect of its own, and starting an effect stops the one playing
     */
    class InSilence(val inOneEffect: Boolean, val silenceOf: (Primitive) -> PulseSilence) : PulsePlayback

    /**
     * @return Whether [pulse] plays as an effect of its own, which plays on when the mix changes,
     * see [playsOn]
     */
    fun playsApart(pulse: Pulse): Boolean = pulse.deviceEffect != null || (this is InSilence && !inOneEffect)
}

/**
 * The pulses of a mix as its output plays them.
 */
internal class PlacedPulses(
    /**
     * Those that play as effects, in order and not overlapping, each until the layers may play
     * again
     */
    val effects: List<Pulse>,
    /** Those that play as bursts among the layers, in order and not overlapping */
    val bursts: List<Pulse>,
    /** When the layers are silent for [effects] */
    val silences: List<TimeSpan>
)

/**
 * @param pulses The pulses and device effects of all playbacks, those of earlier playbacks first
 * @return [pulses] as [playback] has them play, resolved where they coincide, see [playedPulsesOf]
 */
internal fun placedPulsesOf(pulses: List<Pulse>, playback: PulsePlayback): PlacedPulses {
    val played = playedPulsesOf(pulses)
    return when (playback) {
        PulsePlayback.Overlaid -> PlacedPulses(played, emptyList(), played.filter { it.deviceEffect != null }.map { it.span })
        is PulsePlayback.InSilence -> {
            val (primitives, bursts) = played.partition { it.deviceEffect != null || it.isAccurate }
            pulsesInSilence(primitives, bursts, playback.silenceOf)
        }
    }
}

/**
 * @param pulses Those that play as effects, each in its silence, in order
 * @return [pulses] lasting until the layers may play again, those that are interrupted until the
 * next one starts, and [bursts] as they are
 */
private fun pulsesInSilence(pulses: List<Pulse>, bursts: List<Pulse>, silenceOf: (Primitive) -> PulseSilence): PlacedPulses {
    val effects = playedPulsesOf(pulses.map { it.copy(span = TimeSpan(it.span.start, silentSpanOf(it, silenceOf).end)) })
    return PlacedPulses(effects, bursts, effects.map { TimeSpan(silentSpanOf(it, silenceOf).start, it.span.end) })
}

/**
 * @return From when until when the layers are silent for [pulse], unless a pulse interrupts it. A
 * device effect lasts as long as it says
 */
private fun silentSpanOf(pulse: Pulse, silenceOf: (Primitive) -> PulseSilence): TimeSpan =
    if (pulse.deviceEffect != null) {
        pulse.span
    } else {
        val silence = silenceOf(pulse.primitive)
        TimeSpan(pulse.span.start - silence.lead, pulse.span.start + silence.tail)
    }

/**
 * @param bursts In order and not overlapping
 * @return The ramps of a layer that plays [bursts] until [end]: each at its amplitude and frequency
 * for its span, and silence in between. Null without bursts
 */
internal fun burstLayerOf(bursts: List<Pulse>, end: Long): LayerRamps? {
    val last = bursts.lastOrNull() ?: return null
    val amplitude = mutableListOf<Ramp>()
    val frequency = mutableListOf<Ramp>()
    var time = 0L
    for (burst in bursts) {
        val start = minOf(burst.span.start, end)
        val burstEnd = minOf(burst.span.end, end)
        if (start > time) {
            amplitude += Ramp(time, start, 0.0, 0.0)
        }
        if (burstEnd > start) {
            amplitude += Ramp(start, burstEnd, burst.amplitude, burst.amplitude)
        }
        // In the silence before a burst, the layer is at the frequency of that burst already
        if (burstEnd > time) {
            frequency += Ramp(time, burstEnd, burst.frequency, burst.frequency)
        }
        time = maxOf(time, burstEnd)
    }
    if (time < end) {
        amplitude += Ramp(time, end, 0.0, 0.0)
        frequency += Ramp(time, end, last.frequency, last.frequency)
    }
    return LayerRamps(amplitude, frequency)
}
