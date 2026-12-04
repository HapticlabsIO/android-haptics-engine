package io.hapticlabs.engine

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin

/**
 * Synthesizes haptics as a signal of 48000 samples a second, for the haptic channel of OGGs: each
 * layer a sine following its amplitude and frequency, each pulse a period of a sawtooth (see
 * [sawtoothAt]), all added up and clipped to full scale.
 *
 * @param haptics The haptics as they play, scaled and placed from 0 on
 * @param frequencyRange The frequencies the layers play at. Pulses last a period of
 * [FrequencyRange.DEFAULT], whatever it is
 */
internal class HapticSynth(haptics: PlacedHaptics, frequencyRange: FrequencyRange) {
    private val oscillators = haptics.rampsUntil(haptics.endTime).map { Oscillator(it, frequencyRange) }

    // Device effects, which only the device can play, are left out
    private val pulses = playedPulsesOf(haptics.pulses().filter { it.deviceEffect == null })
    private var pulseIndex = 0

    /** Of the sample [nextSample] returns, in 48000ths of a second */
    private var time = 0L

    /**
     * @return The next sample, from -1 to 1. After the haptics, 0
     */
    fun nextSample(): Float {
        var sample = oscillators.sumOf { it.sampleAt(time) }
        while (pulseIndex < pulses.size && pulses[pulseIndex].span.end <= time) {
            pulseIndex++
        }
        pulses.getOrNull(pulseIndex)?.takeIf { it.span.start <= time }?.let { pulse ->
            sample += pulse.amplitude * sawtoothAt(FrequencyRange.DEFAULT.hertzOf(pulse.frequency) * (time - pulse.span.start) / PERIODS_PER_SECOND)
        }
        time++
        return sample.coerceIn(-1.0, 1.0).toFloat()
    }

    /**
     * Plays a layer's ramps, for times that follow each other one by one.
     */
    private class Oscillator(ramps: LayerRamps, private val frequencyRange: FrequencyRange) {
        private val amplitudes = RampCursor(ramps.amplitude)
        private val frequencies = RampCursor(ramps.frequency)
        private val endTime = minOf(ramps.amplitude.lastOrNull()?.endTime ?: 0, ramps.frequency.lastOrNull()?.endTime ?: 0)

        /** In periods of the sine, from 0 to 1 */
        private var phase = 0.0

        fun sampleAt(time: Long): Double {
            if (time >= endTime) {
                return 0.0
            }
            val amplitude = amplitudes.rampAt(time).valueAt(time)
            val sample = amplitude * sin(2 * PI * phase)
            phase += frequencyRange.hertzOf(frequencies.rampAt(time).valueAt(time)) / PERIODS_PER_SECOND
            phase -= floor(phase)
            return sample
        }
    }
}

/**
 * @param phase In periods, from 0
 * @return A sawtooth from -1 to 1 that rises from 0 at phase 0 and jumps from 1 to -1 at phase 0.5,
 * so that each period starts and ends at 0
 */
internal fun sawtoothAt(phase: Double): Double = 2 * (phase - floor(phase + 0.5))
