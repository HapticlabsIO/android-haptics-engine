package io.hapticlabs.engine.video

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.hapticlabs.engine.HapticContent
import io.hapticlabs.engine.HapticFormat
import io.hapticlabs.engine.HapticPlayer
import io.hapticlabs.engine.HapticSource
import io.hapticlabs.engine.Layer
import io.hapticlabs.engine.Segment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * How [playLooping] repeats a playback along with a [HapticVideoView] that plays the engine's
 * `test.mp4`, which lasts 4 s.
 */
@RunWith(AndroidJUnit4::class)
class LoopingPlaybackTest {
    /** Decodes any file into a vibration of [HAPTICS_MILLIS] */
    private object ShortHaptics : HapticFormat {
        override val name = "short haptics"

        override fun decode(source: HapticSource) = HapticContent(
            listOf(
                Layer(
                    listOf(Segment(HAPTICS_MILLIS, 0.2f, 0.2f, fades = false)),
                    listOf(Segment(HAPTICS_MILLIS, 0.5f, 0.5f, fades = false))
                )
            )
        )
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var scenario: ActivityScenario<VideoTestActivity>
    private lateinit var view: HapticVideoView
    private lateinit var player: HapticPlayer

    @Before
    fun showVideo() {
        instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
        instrumentation.uiAutomation.executeShellCommand("wm dismiss-keyguard").close()
        scenario = ActivityScenario.launch(VideoTestActivity::class.java)
        val loaded = CountDownLatch(1)
        scenario.onActivity { activity ->
            player = HapticPlayer(activity, ShortHaptics)
            view = HapticVideoView(activity)
            view.loadListener = object : HapticVideoView.LoadListener {
                override fun onLoaded() = loaded.countDown()

                override fun onError(error: Exception) = throw AssertionError("The video failed to load", error)
            }
            view.source = "asset:///test.mp4"
            activity.setContentView(view)
        }
        assertTrue("The video didn't load", loaded.await(10, TimeUnit.SECONDS))
        // So that rounds start without loading the file first
        val preloaded = CountDownLatch(1)
        scenario.onActivity { player.preload(HAPTICS_PATH) { preloaded.countDown() } }
        assertTrue("The haptics didn't load", preloaded.await(10, TimeUnit.SECONDS))
    }

    @After
    fun closeActivity() {
        scenario.close()
    }

    @Test
    fun startsEachRoundOnceTheVideoEnded_whenItLastsLongerThanTheHaptics() {
        val starts = mutableListOf<Long>()
        val thirdRound = CountDownLatch(3)
        val completed = CountDownLatch(1)
        lateinit var abort: () -> Unit
        scenario.onActivity {
            abort = player.playLooping(HAPTICS_PATH, along = view, startCallback = {
                starts.add(it.uptimeMillis)
                thirdRound.countDown()
            }) { completed.countDown() }
        }

        assertTrue("The loop didn't start a third round", thirdRound.await(15, TimeUnit.SECONDS))
        scenario.onActivity { abort() }

        assertTrue("Aborting didn't complete the loop", completed.await(1, TimeUnit.SECONDS))
        starts.zipWithNext { earlier, later ->
            val roundMillis = later - earlier
            // The video's end, and the time the next playback takes to start
            assertTrue("A round lasted $roundMillis ms", roundMillis in VIDEO_MILLIS..VIDEO_MILLIS + 500)
        }
    }

    @Test
    fun playsNoMoreRounds_onceAborted() {
        var rounds = 0
        val started = CountDownLatch(1)
        lateinit var abort: () -> Unit
        scenario.onActivity {
            abort = player.playLooping(HAPTICS_PATH, along = view, startCallback = {
                rounds++
                started.countDown()
            }) {}
        }
        assertTrue("The loop didn't start", started.await(5, TimeUnit.SECONDS))

        scenario.onActivity { abort() }
        Thread.sleep(VIDEO_MILLIS + 1000)

        scenario.onActivity { assertEquals(1, rounds) }
    }

    private companion object {
        /** Any file in the assets, which [ShortHaptics] doesn't read */
        const val HAPTICS_PATH = "test.mp4"
        const val HAPTICS_MILLIS = 500L
        const val VIDEO_MILLIS = 4000L
    }
}
