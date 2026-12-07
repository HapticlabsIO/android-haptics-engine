package io.hapticlabs.engine

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Steps of constant amplitude, as `VibrationEffect.createWaveform` takes them.
 */
internal class AmplitudeWaveform(
    /** When the first step starts, in milliseconds since the start of the haptics */
    val startOffset: Long,
    /** How long each step lasts, in milliseconds */
    val timings: LongArray,
    /** The amplitude of each step, from 0 (off) to 255 */
    val amplitudes: IntArray
)

private const val MAX_AMPLITUDE = 255

/**
 * Approximates the envelope's amplitude with steps, for actuators that only control amplitude.
 *
 * Like hapticlabsplayer's fades, a fade steps by one amplitude unit at a time, but no step is
 * shorter than a millisecond.
 *
 * @param isOnOff Whether the actuator can only turn on and off, so any amplitude becomes 255
 * @return The steps, without silence before the first or after the last, or null if the envelope
 * is silent throughout
 */
internal fun amplitudeWaveformOf(envelope: List<EnvelopePoint>, isOnOff: Boolean): AmplitudeWaveform? {
    val stepEndTimes = mutableListOf<Double>()
    val stepAmplitudes = mutableListOf<Int>()
    for ((start, end) in envelope.zipWithNext()) {
        val duration = end.time - start.time
        if (duration <= 0) {
            continue
        }
        val startAmplitude = start.amplitude * MAX_AMPLITUDE
        val endAmplitude = end.amplitude * MAX_AMPLITUDE
        val stepCount = max(
            1,
            min(floor(duration).toInt(), abs(endAmplitude.roundToInt() - startAmplitude.roundToInt()))
        )
        for (step in 0 until stepCount) {
            stepEndTimes += start.time + (step + 1) * duration / stepCount
            // Multiply before dividing, so that midpoints between amplitudes stay exact
            val amplitude = (startAmplitude + (endAmplitude - startAmplitude) * (step + 0.5) / stepCount).roundToInt()
            stepAmplitudes += if (isOnOff && amplitude > 0) MAX_AMPLITUDE else amplitude
        }
    }

    val timings = mutableListOf<Long>()
    val amplitudes = mutableListOf<Int>()
    var startOffset = envelope.firstOrNull()?.time?.roundToLong() ?: 0
    var previousEndTime = startOffset
    for ((stepEndTime, amplitude) in stepEndTimes.zip(stepAmplitudes)) {
        // Round the end times rather than the durations, so rounding errors don't add up
        val endTime = stepEndTime.roundToLong()
        val timing = endTime - previousEndTime
        if (timing == 0L) {
            continue
        }
        if (amplitudes.lastOrNull() == amplitude) {
            timings[timings.lastIndex] += timing
        } else {
            timings += timing
            amplitudes += amplitude
        }
        previousEndTime = endTime
    }

    // The actuator is off before the start and stops at the end anyway
    if (amplitudes.firstOrNull() == 0) {
        startOffset += timings.removeAt(0)
        amplitudes.removeAt(0)
    }
    if (amplitudes.lastOrNull() == 0) {
        timings.removeAt(timings.lastIndex)
        amplitudes.removeAt(amplitudes.lastIndex)
    }
    return if (amplitudes.isEmpty()) {
        null
    } else {
        AmplitudeWaveform(startOffset, timings.toLongArray(), amplitudes.toIntArray())
    }
}
