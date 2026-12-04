package io.hapticlabs.engine

import io.hapticlabs.hapticlabsplayer.core.AUDIO_DURATION_SCALES
import kotlin.math.roundToInt

/**
 * What the haptics of a playback are scaled by. The media's audio is stretched along, see
 * [audioDuration], but otherwise plays as it is.
 */
internal data class HapticScales(
    /** Multiplies the amplitude of each layer, up to full scale */
    val amplitude: Double,
    val frequency: Double,
    /** Multiplies the durations, which stretches the haptics in time */
    val duration: Double
) {
    /**
     * What the duration of the media's audio is multiplied with, keeping its pitch: [duration], up
     * to the bounds of [AUDIO_DURATION_SCALES]. Beyond them, the audio and the haptics drift apart
     */
    val audioDuration: Double
        get() = duration.coerceIn(AUDIO_DURATION_SCALES.start.toDouble(), AUDIO_DURATION_SCALES.endInclusive.toDouble())

    companion object {
        val IDENTITY = HapticScales(1.0, 1.0, 1.0)
    }
}

/**
 * Scales the amplitudes of each layer, up to full scale. Durations and frequencies are scaled as
 * the haptics are placed in a mix, see [PlacedHaptics].
 */
internal fun Layer.withAmplitudesScaledBy(scale: Double): Layer = copy(
    amplitude = amplitude.map {
        it.copy(startValue = scaledAmplitudeOf(it.startValue, scale), endValue = scaledAmplitudeOf(it.endValue, scale))
    }
)

private fun scaledAmplitudeOf(amplitude: Int, scale: Double): Int =
    (amplitude * scale).roundToInt().coerceIn(0, FULL_SCALE_AMPLITUDE.toInt())
