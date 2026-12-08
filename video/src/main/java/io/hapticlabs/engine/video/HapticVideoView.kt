package io.hapticlabs.engine.video

import android.content.Context
import android.net.Uri
import android.util.AttributeSet
import android.util.Log
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import io.hapticlabs.engine.PlaybackStart
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Shows a video, muted and letterboxed to fit, still at its start until [playAlong] plays it along
 * with a playback of a haptic file, from where that playback is. A [PlayAlongGroup] plays it along with
 * the playbacks that show video, and [playLooping] with a file on repeat.
 *
 * It holds a player while it's attached to a window. A player that fails once the video is loaded,
 * such as when the device's decoder does, is prepared again. Call it from the main thread.
 */
class HapticVideoView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs), PlaysAlong {
    /**
     * Learns how loading the video of [source] went, once for each load.
     */
    interface LoadListener {
        /** The video is loaded and shows its first frame */
        fun onLoaded()

        /** The video failed to load, a Media3 `PlaybackException` */
        fun onError(error: Exception)
    }

    private enum class LoadState { LOADING, LOADED, FAILED }

    private val surfaceView = SurfaceView(context)
    private var player: ExoPlayer? = null
    private var loadState = LoadState.LOADING
    private var playingAlong: PlaybackStart? = null

    /**
     * Whether the player failed since it was last ready, so that it isn't prepared again right away,
     * but on the next [playAlong] or [rewind]
     */
    private var failedSinceReady = false

    /** The video's width divided by its height, 0 while unknown */
    private var videoAspectRatio = 0f

    /**
     * The video: an http(s) URL, a file URI or an absolute path in the filesystem. Null shows
     * nothing
     */
    var source: String? = null
        set(value) {
            if (value != field) {
                field = value
                load()
            }
        }

    var loadListener: LoadListener? = null

    /**
     * How long the video at [source] lasts, in milliseconds, once it's loaded. Null before, while
     * the view is detached from its window, and for live streams
     */
    override val durationMillis: Long?
        get() = player
            ?.takeIf { loadState == LoadState.LOADED && !it.isCurrentMediaItemLive }
            ?.duration
            ?.takeIf { it != C.TIME_UNSET }

    /** Makes the view's players, which tests make fail */
    internal var playerFactory: (Context) -> ExoPlayer = { ExoPlayer.Builder(it).build() }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState != Player.STATE_READY) return
            failedSinceReady = false
            if (loadState == LoadState.LOADING) {
                loadState = LoadState.LOADED
                loadListener?.onLoaded()
                follow()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (loadState == LoadState.LOADING) {
                loadState = LoadState.FAILED
                loadListener?.onError(error)
                return
            }
            Log.e(TAG, "Failed to play the video $source", error)
            // A failed player plays nothing until it's prepared again, which replaces its decoder.
            // Only once in a row right away, so that a video that keeps failing doesn't loop
            if (!failedSinceReady) {
                failedSinceReady = true
                player?.prepareAfterError()
                follow()
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            videoAspectRatio = if (videoSize.height == 0) {
                0f
            } else {
                videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            }
            layoutVideo()
        }
    }

    init {
        addView(surfaceView)
    }

    /**
     * Plays the video from where the playback that started at [start] is, at its media's speed,
     * once it's loaded.
     */
    override fun playAlong(start: PlaybackStart) {
        playingAlong = start
        follow()
    }

    override fun rewind() {
        playingAlong = null
        player?.run {
            prepareAfterError()
            pause()
            seekTo(0)
        }
    }

    /**
     * Stops playing along and stays where it is, until [playAlong] plays it along again, such as
     * with a playback that resumes from there. Detaching the view from its window sends it back to
     * the start.
     */
    fun pause() {
        playingAlong = null
        player?.run {
            prepareAfterError()
            pause()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        player = playerFactory(context).apply {
            // The haptics play along with the audio, so the video's would only take up an audio
            // output, and set the clock the video plays by
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .build()
            setVideoSurfaceView(surfaceView)
            addListener(playerListener)
        }
        load()
    }

    override fun onDetachedFromWindow() {
        player?.release()
        player = null
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        layoutVideo()
    }

    /**
     * Fits the video into the view. Done here rather than by requesting a layout once the video's
     * size is known, which React Native, for one, ignores in views it lays out.
     */
    private fun layoutVideo() {
        var videoWidth = width
        var videoHeight = height
        if (videoAspectRatio > 0 && height > 0) {
            if (videoAspectRatio > width.toFloat() / height) {
                videoHeight = (width / videoAspectRatio).roundToInt()
            } else {
                videoWidth = (height * videoAspectRatio).roundToInt()
            }
        }
        surfaceView.measure(
            MeasureSpec.makeMeasureSpec(videoWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(videoHeight, MeasureSpec.EXACTLY)
        )
        val videoLeft = (width - videoWidth) / 2
        val videoTop = (height - videoHeight) / 2
        surfaceView.layout(videoLeft, videoTop, videoLeft + videoWidth, videoTop + videoHeight)
    }

    private fun load() {
        loadState = LoadState.LOADING
        val player = player ?: return
        val source = source
        if (source == null) {
            player.clearMediaItems()
            return
        }
        // A path may contain characters that a URI would read as its query or fragment
        val uri = if (source.startsWith("/")) Uri.fromFile(File(source)) else Uri.parse(source)
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
    }

    /**
     * Plays the video in time with the playback it plays along with, once loaded.
     */
    private fun follow() {
        val start = playingAlong ?: return
        val player = player?.takeIf { loadState == LoadState.LOADED } ?: return
        player.prepareAfterError()
        val position = start.mediaPositionMillis().coerceAtLeast(0)
        // A seek stalls the video for longer than it would trail behind otherwise
        if (abs(player.currentPosition - position) > MAX_UNSOUGHT_OFFSET_MILLIS) {
            player.seekTo(position)
        }
        player.setPlaybackSpeed(start.mediaSpeed.toFloat())
        player.play()
    }

    /** Prepares the player again if it failed once the video was loaded */
    private fun ExoPlayer.prepareAfterError() {
        if (loadState == LoadState.LOADED && playerError != null) {
            prepare()
        }
    }

    private companion object {
        const val TAG = "HapticVideoView"

        /** How far off the video may start without seeking */
        const val MAX_UNSOUGHT_OFFSET_MILLIS = 100L
    }
}
