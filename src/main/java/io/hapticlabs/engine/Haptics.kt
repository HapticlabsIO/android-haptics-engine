package io.hapticlabs.engine

import android.os.VibrationEffect
import kotlin.math.roundToLong

/**
 * A stretch of a layer's amplitude or frequency trajectory. A trajectory's segments play back to
 * back, each starting from the value the one before it ended on.
 */
data class Segment(
    /** Duration in 48000ths of a second */
    val duration: Long,
    val startValue: Int,
    val endValue: Int,
    /**
     * Whether the value fades linearly to [endValue], rather than holding [startValue] and jumping
     * to [endValue] at the end
     */
    val fades: Boolean
)

/**
 * A vibration: a sine following its amplitude and frequency trajectories, each a sequence of
 * segments played back to back from the start of the haptics. After its last segment, a trajectory
 * holds that segment's end value.
 */
data class Layer(
    /** Amplitude, where 65535 is full scale */
    val amplitude: List<Segment>,
    /** Frequency in centihertz */
    val frequency: List<Segment>
) {
    /** How long the trajectories last, in 48000ths of a second: as long as the longer of them */
    internal val duration: Long
        get() = maxOf(amplitude.sumOf { it.duration }, frequency.sumOf { it.duration })
}

/**
 * One period of a sawtooth at a constant amplitude: rising from 0 to the amplitude in the first half,
 * jumping to minus the amplitude, and rising back to 0. Actuators play it as a short primitive,
 * chosen by its frequency: a low tick up to 113.5 Hz, a click up to 197.5 Hz, and a tick above.
 * Haptic support level 3 renders it into its OGGs as it is.
 *
 * Among the layers it plays like a [DeviceEffect] on actuators: while it plays, nothing else does,
 * and a pulse or device effect that starts during it interrupts it.
 */
data class HapticPulse(
    /** When it starts, in 48000ths of a second since the start of the haptics it belongs to */
    val startTime: Long,
    /**
     * How strong it is, from 0 to 1, where 1 is full scale. Of pulses and device effects starting
     * together, the strongest plays
     */
    val amplitude: Float,
    /** More than 0 */
    val frequencyHz: Float
) {
    init {
        require(startTime >= 0) { "startTime must not be negative: $startTime" }
        require(amplitude in 0f..1f) { "amplitude must be from 0 to 1: $amplitude" }
        require(frequencyHz > 0) { "frequencyHz must be more than 0: $frequencyHz" }
    }

    /** When its period ends, in 48000ths of a second since the start of the haptics */
    internal val endTime: Long
        get() = startTime + (PERIODS_PER_SECOND / frequencyHz).roundToLong()
}

/**
 * An effect that the device defines, such as a predefined effect or a primitive. It plays as the
 * device plays it, rather than as amplitudes and frequencies: `frequencyScale` and `durationScale`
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

/** Times of haptics are in 48000ths of a second */
internal const val PERIODS_PER_SECOND = 48000.0
