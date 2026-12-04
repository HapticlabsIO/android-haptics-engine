package io.hapticlabs.engine

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * What a haptic file plays.
 */
data class HapticMetadata(
    /**
     * The media the file links to, each as an http(s) URL, an absolute path in the filesystem or a
     * path in the assets directory. Empty if it links none
     */
    val mediaPaths: List<String>,
    /**
     * How long the file plays: until both its haptics and its media end. [Duration.INFINITE] if its
     * haptics repeat, or end on an amplitude other than 0, which they hold forever
     */
    val duration: Duration,
    /** Whether any of the media has audio. False without media, or if it can't be read */
    val referencesAudio: Boolean,
    /** Whether any of the media has video. False without media, or if it can't be read */
    val referencesVideo: Boolean
) {
    /** The first of [mediaPaths], or null if the file links no media */
    val mediaPath: String? get() = mediaPaths.firstOrNull()
}

/**
 * @return How long [layers] vibrate: until their last amplitude point, or [Duration.INFINITE] if a
 * layer ends on an amplitude other than 0, which it holds forever
 */
internal fun vibrationDurationOf(layers: List<Layer>): Duration {
    if (layers.any { (it.amplitude.lastOrNull()?.endValue ?: 0) != 0 }) {
        return Duration.INFINITE
    }
    val lastAmplitudePoint = layers.maxOfOrNull { layer -> layer.amplitude.sumOf { it.duration } } ?: 0
    return (lastAmplitudePoint / PERIODS_PER_MILLISECOND).milliseconds
}
