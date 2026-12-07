package io.hapticlabs.engine

import android.os.VibrationEffect
import kotlin.math.roundToLong

/**
 * A stretch of a layer's amplitude or frequency trajectory. A trajectory's segments play back to
 * back, each starting from the value the one before it ended on.
 */
data class Segment(
    /** Duration in milliseconds. Not negative */
    val durationMillis: Long,
    val startValue: Float,
    val endValue: Float,
    /**
     * Whether the value fades linearly to [endValue], rather than holding [startValue] and jumping
     * to [endValue] at the end
     */
    val fades: Boolean
) {
    init {
        require(durationMillis >= 0) { "durationMillis must not be negative: $durationMillis" }
    }
}

/**
 * A vibration: a sine following its amplitude and frequency trajectories, each a sequence of
 * segments played back to back from the start of the haptics. After its last segment, a trajectory
 * holds that segment's end value.
 */
data class Layer(
    /** Amplitude, from 0 to 1, where 1 is full scale */
    val amplitude: List<Segment>,
    /**
     * Frequency, from 0 for the lowest the device's actuator plays to 1 for the highest, like the
     * sharpness of Android's envelope effects
     */
    val frequency: List<Segment>
) {
    init {
        require(amplitude.all { it.startValue in 0f..1f && it.endValue in 0f..1f }) {
            "amplitudes must be from 0 to 1: $amplitude"
        }
        require(frequency.all { it.startValue in 0f..1f && it.endValue in 0f..1f }) {
            "frequencies must be from 0 to 1: $frequency"
        }
    }

    /** How long the trajectories last, in 48000ths of a second: as long as the longer of them */
    internal val duration: Long
        get() = periodsOf(maxOf(amplitude.sumOf { it.durationMillis }, frequency.sumOf { it.durationMillis }))
}

/**
 * One period of a sawtooth at a constant amplitude: rising from 0 to the amplitude in the first half,
 * jumping to minus the amplitude, and rising back to 0. Actuators play it as a short primitive,
 * chosen by its frequency: a low tick up to 0.22, a click up to 0.78, and a tick above.
 * Haptic support level 3 renders it into its OGGs as it is.
 *
 * Among the layers a primitive plays like a [DeviceEffect] on actuators: the layers are silent
 * for it, and a pulse or device effect that starts during it interrupts it. A pulse plays as one
 * only if [HapticPlayer.play] is asked for accurate pulses, and else as a short burst of vibration
 * among the layers, which stay as they are.
 */
data class HapticPulse(
    /** When it starts, in milliseconds since the start of the haptics it belongs to */
    val startMillis: Long,
    /**
     * How strong it is, from 0 to 1, where 1 is full scale. Of pulses and device effects starting
     * together, the strongest plays
     */
    val amplitude: Float,
    /**
     * From 0 to 1, like a [Layer]'s. It tells the primitive, and how long the pulse lasts: a
     * period of the frequency from 80 Hz for 0 to 230 Hz for 1, whatever the device's actuator plays
     */
    val frequency: Float
) {
    init {
        require(startMillis >= 0) { "startMillis must not be negative: $startMillis" }
        require(amplitude in 0f..1f) { "amplitude must be from 0 to 1: $amplitude" }
        require(frequency in 0f..1f) { "frequency must be from 0 to 1: $frequency" }
    }

    /** When it starts, in 48000ths of a second since the start of the haptics */
    internal val startTime: Long
        get() = periodsOf(startMillis)

    /** When its period ends, in 48000ths of a second since the start of the haptics */
    internal val endTime: Long
        get() = startTime + (PERIODS_PER_SECOND / FrequencyRange.DEFAULT.hertzOf(frequency.toDouble())).roundToLong()
}

/**
 * An effect that the device defines, such as a predefined effect or a primitive. It plays as the
 * device plays it, rather than as amplitudes and frequencies: `frequencyOffset` and `durationScale`
 * leave it as it is, and haptic support level 3, whose OGGs can't hold it, doesn't play it.
 *
 * Among the layers it plays like a [HapticPulse]: while it plays, nothing else does, and a pulse or
 * device effect that starts during it interrupts it.
 */
class DeviceEffect(
    /** When it starts, in milliseconds since the start of the haptics it belongs to */
    val startMillis: Long,
    /** How long the device plays it, as far as that's known, in milliseconds */
    val durationMillis: Long,
    /**
     * How strong it is, from 0 to 1. Of pulses and device effects starting together, the strongest
     * plays
     */
    val amplitude: Float = 1f,
    /**
     * Creates the effect, with its strength multiplied by `amplitudeScale` as far as it can be
     * scaled. Returns null if the device can't play it, or if it's scaled to nothing
     */
    val createEffect: (amplitudeScale: Float) -> VibrationEffect?
) {
    init {
        require(startMillis >= 0) { "startMillis must not be negative: $startMillis" }
        require(durationMillis >= 0) { "durationMillis must not be negative: $durationMillis" }
        require(amplitude in 0f..1f) { "amplitude must be from 0 to 1: $amplitude" }
    }
}

/**
 * Haptics as they play: layers mixed together, with pulses and device effects among them.
 */
internal class Haptics(
    val layers: List<Layer>,
    val pulses: List<HapticPulse> = emptyList(),
    val deviceEffects: List<DeviceEffect> = emptyList()
) {
    /** When the last pulse ends, in 48000ths of a second. 0 without pulses */
    val pulsesEndTime: Long = pulses.maxOfOrNull { it.endTime } ?: 0

    /**
     * How long the trajectories of the layers and the pulses last, in 48000ths of a second. Device
     * effects, which last as long as the device plays them, don't count
     */
    val duration: Long = maxOf(layers.maxOfOrNull { it.duration } ?: 0, pulsesEndTime)

    companion object {
        val NONE = Haptics(emptyList())
    }
}

// The engine places, mixes and synthesizes haptics in 48000ths of a second, the sample rate of its
// OGGs, so that pulses last their periods exactly
internal const val PERIODS_PER_SECOND = 48000.0
internal const val PERIODS_PER_MILLISECOND = 48.0

/**
 * @return [millis] in 48000ths of a second
 */
internal fun periodsOf(millis: Long): Long = millis * PERIODS_PER_MILLISECOND.roundToLong()
