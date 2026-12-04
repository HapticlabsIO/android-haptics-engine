package io.hapticlabs.engine

import android.os.Build
import io.hapticlabs.hapticlabsplayer.core.HapticCapabilities

/**
 * The frequencies in hertz that an actuator plays frequencies from 0 to 1 at: 0 at [minHz], 1 at
 * [maxHz], and those in between along the line between them.
 */
internal data class FrequencyRange(val minHz: Double, val maxHz: Double) {
    /** @return The frequency in hertz that [frequency], from 0 to 1, plays at */
    fun hertzOf(frequency: Double): Double = minHz + frequency.coerceIn(0.0, 1.0) * (maxHz - minHz)

    /** @return The frequency from 0 to 1 that plays closest to [hertz] */
    fun frequencyOf(hertz: Double): Double = ((hertz - minHz) / (maxHz - minHz)).coerceIn(0.0, 1.0)

    companion object {
        /**
         * What actuators that don't tell their range are taken to play, as hab-to-android-xml maps
         * frequencies. Pulses last a period of it on all devices, so that they last the same
         */
        val DEFAULT = FrequencyRange(80.0, 230.0)
    }
}

/**
 * @return The range the device's actuator plays as [capabilities] tell it, or
 * [FrequencyRange.DEFAULT] if they don't
 */
internal fun frequencyRangeOf(capabilities: HapticCapabilities): FrequencyRange {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) {
        return FrequencyRange.DEFAULT
    }
    val profile = capabilities.frequencyResponse ?: return FrequencyRange.DEFAULT
    val range = FrequencyRange(profile.minFrequencyHz.toDouble(), profile.maxFrequencyHz.toDouble())
    return range.takeIf { it.minHz > 0 && it.minHz < it.maxHz } ?: FrequencyRange.DEFAULT
}
