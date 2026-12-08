package io.hapticlabs.engine.video

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.hapticlabs.engine.HapticPlayer
import io.hapticlabs.engine.PlaybackStart
import kotlin.math.roundToLong

/**
 * Plays a haptic file on repeat, with [along] playing along, such as a [HapticVideoView] that
 * shows the video of the file's media. Each round plays the file like [HapticPlayer.play], and
 * lasts until both its playback and [along] ended, as far as [along] knows its
 * [PlaysAlong.durationMillis] by then. The next round then plays both from the start. Preload the
 * file, or each round loads it before it starts. Call it from the main thread.
 *
 * @param along What plays along with each round. Aborting leaves it as it is, so stop it in
 * [completionCallback], such as with [HapticVideoView.pause]
 * @param seekMillis Where the first round starts, as [HapticPlayer.play] takes it. The others start
 * from the start
 * @param startCallback Called when each round starts
 * @param completionCallback Called once the loop is aborted
 * @return A callback that when called aborts the loop
 * @throws IllegalArgumentException for the parameters that [HapticPlayer.play] rejects
 * @see HapticPlayer.play for the other parameters
 */
@JvmOverloads
fun HapticPlayer.playLooping(
    path: String,
    along: PlaysAlong,
    hapticSupportLevel: Int? = null,
    seekMillis: Long = 0,
    amplitudeScale: Double = 1.0,
    frequencyOffset: Double = 0.0,
    durationScale: Double = 1.0,
    accuratePulses: Boolean = false,
    audioVolume: Double = 1.0,
    startCallback: (PlaybackStart) -> Unit = {},
    completionCallback: () -> Unit
): () -> Unit {
    val mainHandler = Handler(Looper.getMainLooper())
    val loop = LoopingPlayback(
        along,
        nowMillis = SystemClock::uptimeMillis,
        schedule = { atUptimeMillis, action ->
            val token = Any()
            mainHandler.postAtTime({ action() }, token, atUptimeMillis)
            return@LoopingPlayback { mainHandler.removeCallbacksAndMessages(token) }
        },
        playRound = { seek, onStart, onComplete ->
            play(
                path,
                hapticSupportLevel,
                seek,
                amplitudeScale,
                frequencyOffset,
                durationScale,
                accuratePulses,
                audioVolume,
                onStart,
                onComplete
            )
        },
        startCallback = startCallback,
        completionCallback = completionCallback
    )
    loop.play(seekMillis)
    return loop::abort
}

/**
 * Plays rounds of a playback on repeat with [member] playing along, see [playLooping].
 *
 * @param nowMillis The [SystemClock.uptimeMillis] now
 * @param schedule Runs an action at an uptime, unless the callback it returns cancels it
 * @param playRound Plays a round from a seek, like [HapticPlayer.play], and returns what aborts it
 */
internal class LoopingPlayback(
    private val member: PlaysAlong,
    private val nowMillis: () -> Long,
    private val schedule: (atUptimeMillis: Long, action: () -> Unit) -> () -> Unit,
    private val playRound: (
        seekMillis: Long,
        startCallback: (PlaybackStart) -> Unit,
        completionCallback: () -> Unit
    ) -> () -> Unit,
    private val startCallback: (PlaybackStart) -> Unit,
    completionCallback: () -> Unit
) {
    /** Null once aborted */
    private var completionCallback: (() -> Unit)? = completionCallback

    /** Aborts the playback of the round while it plays */
    private var abortRound: (() -> Unit)? = null

    /** Cancels waiting for the member to end once the playback of the round did */
    private var cancelRoundEnd: (() -> Unit)? = null

    /** Plays a round from [seekMillis] */
    fun play(seekMillis: Long) {
        var start: PlaybackStart? = null
        var isRoundComplete = false
        val abort = playRound(seekMillis, { playbackStart ->
            start = playbackStart
            member.playAlong(playbackStart)
            startCallback(playbackStart)
        }) {
            isRoundComplete = true
            abortRound = null
            // Unless the loop was aborted, which aborts the round
            if (completionCallback != null) {
                playNextRound(start)
            }
        }
        // Unless the round completed at once
        if (!isRoundComplete) {
            abortRound = abort
        }
    }

    /** Stops playing and completes, unless it did already */
    fun abort() {
        val completion = completionCallback ?: return
        completionCallback = null
        cancelRoundEnd?.invoke()
        cancelRoundEnd = null
        abortRound?.invoke()
        abortRound = null
        completion()
    }

    /**
     * Plays the next round from the start once the member ended too.
     *
     * @param start When the round's playback started, null if it didn't
     */
    private fun playNextRound(start: PlaybackStart?) {
        var endMillis = (start?.uptimeMillis ?: nowMillis()) + MIN_ROUND_MILLIS
        val memberDurationMillis = member.durationMillis
        if (start != null && memberDurationMillis != null) {
            endMillis = maxOf(endMillis, start.uptimeMillis + (memberDurationMillis / start.mediaSpeed).roundToLong())
        }
        if (endMillis <= nowMillis()) {
            play(0)
            return
        }
        cancelRoundEnd = schedule(endMillis) {
            cancelRoundEnd = null
            play(0)
        }
    }

    internal companion object {
        /**
         * How long a round lasts at least, so that rounds in which nothing plays, such as of a file
         * that can't be read along with a member of unknown duration, don't keep the main thread
         * busy
         */
        const val MIN_ROUND_MILLIS = 100L
    }
}
