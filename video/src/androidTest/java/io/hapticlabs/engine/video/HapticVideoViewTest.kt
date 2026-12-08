package io.hapticlabs.engine.video

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.hapticlabs.engine.PlaybackStart
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * How [HapticVideoView] pauses, and copes with a player that fails once the video is loaded, as one
 * did when a Pixel's decoder failed during a seek: its renderer here fails as often as
 * [failingRenders] says.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class HapticVideoViewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** How many of the video renderer's next renders fail */
    private val failingRenders = AtomicInteger()

    /** How often the player failed */
    private val errors = AtomicInteger()

    private lateinit var scenario: ActivityScenario<VideoTestActivity>
    private lateinit var view: HapticVideoView
    private lateinit var player: ExoPlayer

    @Before
    fun showVideo() {
        instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
        instrumentation.uiAutomation.executeShellCommand("wm dismiss-keyguard").close()
        scenario = ActivityScenario.launch(VideoTestActivity::class.java)
        val loaded = CountDownLatch(1)
        scenario.onActivity { activity ->
            view = HapticVideoView(activity)
            view.playerFactory = { context ->
                ExoPlayer.Builder(context, FailingRenderersFactory(context)).build().also {
                    player = it
                    it.addListener(object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) {
                            errors.incrementAndGet()
                        }
                    })
                }
            }
            view.loadListener = object : HapticVideoView.LoadListener {
                override fun onLoaded() = loaded.countDown()

                override fun onError(error: Exception) = throw AssertionError("The video failed to load", error)
            }
            view.source = "asset:///test.mp4"
            activity.setContentView(view)
        }
        assertTrue("The video didn't load", loaded.await(10, TimeUnit.SECONDS))
    }

    @After
    fun close() {
        scenario.close()
    }

    @Test
    fun knowsHowLongTheVideoLasts_onceLoaded() {
        onMain { assertEquals(4000L, view.durationMillis) }

        onMain { view.source = null }

        onMain { assertNull(view.durationMillis) }
    }

    @Test
    fun playsOnAlong_whenThePlayerFailsWhilePlaying() {
        playAlongFromNow()
        awaitOnMain("the video to play") { player.isPlaying }

        failingRenders.set(1)
        awaitOnMain("the player to fail") { errors.get() == 1 }

        awaitOnMain("the video to play again") { player.isPlaying }
    }

    @Test
    fun playsAlongWithTheNextPlayback_afterThePlayerKeptFailing() {
        keepFailingWhilePlaying()

        failingRenders.set(0)
        playAlongFromNow()

        awaitOnMain("the video to play again") { player.isPlaying }
    }

    @Test
    fun showsTheStartOnRewind_afterThePlayerKeptFailing() {
        keepFailingWhilePlaying()

        failingRenders.set(0)
        onMain { view.rewind() }

        awaitOnMain("the video to show its start") { player.playbackState == Player.STATE_READY }
        onMain {
            assertNull(player.playerError)
            assertEquals(0L, player.currentPosition)
        }
    }

    @Test
    fun staysWhereItIs_onPause() {
        playAlongFromNow()
        awaitOnMain("the video to play on") { player.isPlaying && player.currentPosition > 300 }

        val pausedAt = onMain {
            view.pause()
            player.currentPosition
        }
        SystemClock.sleep(500)

        onMain {
            assertFalse(player.isPlaying)
            // The player's thread stops a few milliseconds after the position read at the pause
            assertEquals(pausedAt.toDouble(), player.currentPosition.toDouble(), 50.0)
        }
    }

    @Test
    fun playsOnFromWhereItPaused_alongWithAPlaybackThatResumesThere() {
        playAlongFromNow()
        awaitOnMain("the video to play on") { player.isPlaying && player.currentPosition > 300 }
        val pausedAt = onMain {
            view.pause()
            player.currentPosition
        }

        onMain { view.playAlong(PlaybackStart(SystemClock.uptimeMillis() - pausedAt, 1.0)) }

        awaitOnMain("the video to play on") { player.isPlaying }
        onMain { assertTrue(player.currentPosition >= pausedAt) }
    }

    /**
     * Plays the video along and then makes it fail for good: the view prepares the player again once,
     * which fails as well, and then waits for the next playback.
     */
    private fun keepFailingWhilePlaying() {
        playAlongFromNow()
        awaitOnMain("the video to play") { player.isPlaying }

        failingRenders.set(Int.MAX_VALUE)
        awaitOnMain("the player to fail twice") { errors.get() == 2 }
        SystemClock.sleep(1000)

        assertEquals("Failures after the second", 2, errors.get())
    }

    private fun playAlongFromNow() = onMain { view.playAlong(PlaybackStart(SystemClock.uptimeMillis(), 1.0)) }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun awaitOnMain(what: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        while (!onMain(condition)) {
            if (SystemClock.uptimeMillis() > deadline) throw AssertionError("Timed out waiting for $what")
            SystemClock.sleep(20)
        }
    }

    /** Makes the default renderers, with a video renderer that fails as often as [failingRenders] says */
    private inner class FailingRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
        override fun buildVideoRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            eventHandler: Handler,
            eventListener: VideoRendererEventListener,
            allowedVideoJoiningTimeMs: Long,
            out: ArrayList<Renderer>
        ) {
            val builder = MediaCodecVideoRenderer.Builder(context)
                .setMediaCodecSelector(mediaCodecSelector)
                .setEnableDecoderFallback(enableDecoderFallback)
                .setEventHandler(eventHandler)
                .setEventListener(eventListener)
                .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
            out.add(object : MediaCodecVideoRenderer(builder) {
                override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                    if (failingRenders.get() > 0) {
                        failingRenders.decrementAndGet()
                        throw IllegalStateException("A failing decoder")
                    }
                    super.render(positionUs, elapsedRealtimeUs)
                }
            })
        }
    }
}
