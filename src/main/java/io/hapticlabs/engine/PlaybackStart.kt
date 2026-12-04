package io.hapticlabs.engine

import android.os.SystemClock
import kotlin.math.roundToLong

/**
 * When a playback started, so that what plays along with it, such as the video of its media, can
 * follow it. See [HapticPlayer.play].
 */
class PlaybackStart(
    /**
     * The [SystemClock.uptimeMillis] at which the start of the playback played, or would have, had
     * it not been sought past
     */
    val uptimeMillis: Long,
    /**
     * How fast the media plays, greater than 0: 1 unless `durationScale` stretched its audio
     */
    val mediaSpeed: Double
) {
    /**
     * @return Where in the media the playback is at [atUptimeMillis], a [SystemClock.uptimeMillis],
     * in milliseconds
     */
    @JvmOverloads
    fun mediaPositionMillis(atUptimeMillis: Long = SystemClock.uptimeMillis()): Long =
        ((atUptimeMillis - uptimeMillis) * mediaSpeed).roundToLong()
}
