package io.hapticlabs.engine

import kotlin.math.roundToLong

/**
 * A stretch of a playback's haptics: [haptics] play from [startTime] until [endTime], where the
 * next part takes over, both in 48000ths of a second since the start of the mix.
 */
internal class HapticsPart(val haptics: Haptics, val startTime: Long, val endTime: Long = Long.MAX_VALUE)

/**
 * The haptics of a playback, placed in time among those of the playbacks they mix with. Haptics
 * that repeat are a part per cycle, played one after another on the same layers.
 */
internal class PlacedHaptics(
    /** In order and not overlapping, starting at 0 or later */
    private val parts: List<HapticsPart>,
    val scales: HapticScales,
    /** Whether the pulses are [Pulse.isAccurate] */
    private val accuratePulses: Boolean = false
) {
    /**
     * @param startTime When the haptics start, in 48000ths of a second since the start of the mix,
     * 0 or later
     */
    constructor(haptics: Haptics, scales: HapticScales, startTime: Long, accuratePulses: Boolean = false) :
            this(listOf(HapticsPart(haptics, startTime)), scales, accuratePulses)

    private val placedParts = parts.map { PlacedPart(it) }

    /** When the haptics end, in 48000ths of a second since the start of the mix */
    val endTime: Long = placedParts.maxOfOrNull { it.endTime } ?: 0

    /**
     * @return The pulses, then the device effects, which play like pulses
     */
    fun pulses(): List<Pulse> = placedParts.flatMap { it.pulses }

    /**
     * @param mixEnd When the mix ends, [endTime] or later
     * @return The ramps of the layers, from the start until [mixEnd] of the mix. Outside of the
     * haptics, they're silent and hold their frequency
     */
    fun rampsUntil(mixEnd: Long): List<LayerRamps> = List(placedParts.maxOfOrNull { it.layers.size } ?: 0) { layer ->
        LayerRamps(
            trackUntil(mixEnd, holdsValue = false) { it.amplitudeRampsOf(layer) },
            trackUntil(mixEnd, holdsValue = true) { it.frequencyRampsOf(layer) }
        )
    }

    /**
     * @param rampsOf The ramps a part plays, in order and within the part
     * @param holdsValue Whether the value stays where no part plays, rather than falling to 0. Before
     * the first ramp, it's what that one starts with
     * @return The ramps of all parts, back to back from the start until [mixEnd] of the mix
     */
    private fun trackUntil(mixEnd: Long, holdsValue: Boolean, rampsOf: (PlacedPart) -> List<Ramp>): List<Ramp> {
        val ramps = placedParts.flatMap(rampsOf)
        val track = mutableListOf<Ramp>()
        var time = 0L
        var heldValue = if (holdsValue) ramps.firstOrNull()?.startValue ?: 0.0 else 0.0
        for (ramp in ramps + Ramp(mixEnd, mixEnd, heldValue, heldValue)) {
            if (ramp.startTime > time) {
                track += Ramp(time, ramp.startTime, heldValue, heldValue)
            }
            if (ramp.endTime > ramp.startTime) {
                track += ramp
                if (holdsValue) {
                    heldValue = ramp.endValue
                }
            }
            time = maxOf(time, ramp.endTime)
        }
        return track
    }

    /**
     * A part with its haptics scaled and at their times in the mix.
     */
    private inner class PlacedPart(private val part: HapticsPart) {
        val layers = part.haptics.layers.map {
            it.withAmplitudesScaledBy(scales.amplitude).withFrequenciesOffsetBy(scales.frequencyOffset)
        }

        private val hapticPulses = part.haptics.pulses.mapNotNull { pulse ->
            val amplitude = (pulse.amplitude * scales.amplitude).coerceAtMost(1.0)
            if (amplitude > 0) {
                Pulse(
                    TimeSpan(placed(pulse.startTime), placed(pulse.endTime)),
                    amplitude,
                    (pulse.frequency + scales.frequencyOffset).coerceIn(0.0, 1.0),
                    isAccurate = accuratePulses
                )
            } else {
                null
            }
        }

        // Device effects start where the scaled durations put them, and last as long as they do
        private val deviceEffectPulses = part.haptics.deviceEffects
            .filter { it.amplitude * scales.amplitude > 0 }
            .map { effect ->
                val start = placed(periodsOf(effect.startMillis))
                Pulse(
                    TimeSpan(start, start + periodsOf(effect.durationMillis)),
                    (effect.amplitude * scales.amplitude).coerceAtMost(1.0),
                    0.0,
                    ScaledDeviceEffect(effect, scales.amplitude)
                )
            }

        val pulses: List<Pulse> = (hapticPulses + deviceEffectPulses).filter { it.span.start < part.endTime }

        val endTime: Long = minOf(
            part.endTime,
            maxOf(placed(part.haptics.duration), deviceEffectPulses.maxOfOrNull { it.span.end } ?: 0)
        )

        fun amplitudeRampsOf(layer: Int): List<Ramp> =
            trajectoryRamps(layer) { it.amplitude }.map { placed(it) }.mapNotNull { it.until(part.endTime) }

        fun frequencyRampsOf(layer: Int): List<Ramp> =
            trajectoryRamps(layer) { it.frequency }.map { placed(it) }.mapNotNull { it.until(part.endTime) }

        private fun trajectoryRamps(layer: Int, trajectoryOf: (Layer) -> List<Segment>): List<Ramp> =
            layers.getOrNull(layer)?.let { rampsOf(trajectoryOf(it), part.haptics.duration) }.orEmpty()

        /**
         * @param time In 48000ths of a second since the start of the part's haptics
         */
        private fun placed(time: Long): Long = part.startTime + (time * scales.duration).roundToLong()

        private fun placed(ramp: Ramp) = Ramp(placed(ramp.startTime), placed(ramp.endTime), ramp.startValue, ramp.endValue)
    }
}

/**
 * @return The part of the ramp before [time], or null if it starts then or later
 */
private fun Ramp.until(time: Long): Ramp? = when {
    startTime >= time -> null
    endTime <= time -> this
    else -> Ramp(startTime, time, startValue, valueAt(time))
}

/**
 * Haptics mixed for actuators that play one amplitude and frequency at a time.
 */
internal class MixedHaptics(
    /**
     * What plays outside of the silences for [pulses], with times in milliseconds since the start
     * of the mix: the layers, and the pulses that play as bursts among them
     */
    val envelopes: List<List<EnvelopePoint>>,
    /**
     * The pulses that play as effects, in order and not overlapping, each until the layers may
     * play again
     */
    val pulses: List<Pulse>,
    /** Those of [pulses] that play as effects of their own, see [PulsePlayback.playsApart] */
    val apartPulses: List<Pulse>
)

/**
 * Mixes haptics as if their layers were layers of one: amplitudes add up and the loudest layer's
 * frequency plays, see [mixedEnvelopesOf], and pulses and device effects play as [placedPulsesOf]
 * resolves and places them.
 *
 * @param haptics Those of earlier playbacks first, whose layers count as lower ones
 * @param pulsePlayback How the output plays pulses
 * @param playingPulses Pulses that play already as effects of their own, started before the mix,
 * at the times of the mix
 */
internal fun mixedHapticsOf(
    haptics: List<PlacedHaptics>,
    pulsePlayback: PulsePlayback,
    playingPulses: List<Pulse> = emptyList()
): MixedHaptics {
    val end = haptics.maxOfOrNull { it.endTime } ?: 0
    val layers = haptics.flatMap { it.rampsUntil(end) }
    val pulses = placedPulsesOf(haptics.flatMap { it.pulses() }, pulsePlayback)
    val envelopes = mixedEnvelopesOf(
        // Above the layers, so that theirs is the frequency where nothing plays
        layers + listOfNotNull(burstLayerOf(pulses.bursts, end)),
        spansBetween(playingPulses.map { it.span } + pulses.silences, end)
    )
    return MixedHaptics(envelopes, pulses.effects, pulses.effects.filter { pulsePlayback.playsApart(it) })
}

/**
 * @return The pulse of [pulses] that plays at [time], after its start and before its end
 */
internal fun pulsePlayingAt(time: Long, pulses: List<Pulse>): Pulse? =
    pulses.find { it.span.start < time && time < it.span.end }

/**
 * A pulse plays until a pulse that starts during it interrupts it. So a pulse playing when the mix
 * changes plays on, if the new mix plays it too, maybe ending it earlier.
 *
 * @param pulses Those of the new mix, at the times of [pulse]
 * @return Whether [pulse] plays on
 */
internal fun playsOn(pulse: Pulse, pulses: List<Pulse>): Boolean = pulses.any {
    it.span.start == pulse.span.start && it.amplitude == pulse.amplitude && it.frequency == pulse.frequency &&
            it.deviceEffect == pulse.deviceEffect
}
