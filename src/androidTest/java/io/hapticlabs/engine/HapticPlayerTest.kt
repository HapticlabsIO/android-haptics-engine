package io.hapticlabs.engine

import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.hapticlabs.engine.vendorprobe.showProbeActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import io.hapticlabs.engine.TestHaptics.SINE_FADE
import io.hapticlabs.engine.TestHaptics.VIBRATION_SHORTER_THAN_ITS_FREQUENCY
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@RunWith(AndroidJUnit4::class)
class HapticPlayerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var player: HapticPlayer

    // Lasts 8192 ms
    private lateinit var sineFadePath: String

    @Before
    fun setUp() {
        // A device that is asleep takes over a second longer to start media, which the timing of
        // these tests leaves no room for
        instrumentation.showProbeActivity()
        instrumentation.runOnMainSync { player = HapticPlayer(instrumentation.targetContext, TestFormat) }
        sineFadePath = temporaryFolder.newFile().apply { writeBytes(testFileOf(SINE_FADE)) }.absolutePath
    }

    // What the players of the app share outlives each test
    @After
    fun tearDown() {
        instrumentation.runOnMainSync { player.unloadAll() }
    }

    private fun play(completion: CountDownLatch, path: String = sineFadePath, hapticSupportLevel: Int? = null): () -> Unit {
        lateinit var abortPlayback: () -> Unit
        instrumentation.runOnMainSync {
            abortPlayback = player.play(path, hapticSupportLevel) { completion.countDown() }
        }
        return abortPlayback
    }

    /**
     * Waits until [player] is done with what it loads and clears in the background. It does that
     * one after another, so waits for playing a missing file to complete, which loads last
     */
    private fun awaitLoadingThread() {
        val completion = CountDownLatch(1)

        play(completion, File(temporaryFolder.root, "missing.test").absolutePath)

        assertTrue(completion.await(20, TimeUnit.SECONDS))
    }

    private fun renderedFiles(extension: String): List<File> {
        val cacheDirectory =
            File(instrumentation.targetContext.cacheDir, "hapticlabsHapticsEngineCache/v${HapticLoader.RENDER_VERSION}")
        return cacheDirectory.listFiles { file -> file.extension == extension }?.toList() ?: emptyList()
    }

    /**
     * @return The OGGs rendered to play the file to its end with [hapticSupportLevel], starting from
     * an empty cache
     */
    private fun oggsRenderedToPlay(hapticSupportLevel: Int?): List<File> {
        val completion = CountDownLatch(1)
        // Clears on the loading thread, so before loading for playback
        instrumentation.runOnMainSync { player.clearCache() }

        play(completion, hapticSupportLevel = hapticSupportLevel)

        assertTrue(completion.await(20, TimeUnit.SECONDS))
        return renderedFiles("ogg")
    }

    private fun preloadThenClearCache(hapticSupportLevel: Int, path: String = sineFadePath) {
        instrumentation.runOnMainSync { player.preload(path, hapticSupportLevel) }
        awaitLoadingThread()

        instrumentation.runOnMainSync { player.clearCache() }
        awaitLoadingThread()
    }

    /**
     * @return The files ending in [extension] in the cache after preloading [path] with
     * [hapticSupportLevel], which renders them unless [path] is preloaded for it already
     */
    private fun filesAfterPreloading(extension: String, hapticSupportLevel: Int, path: String = sineFadePath): List<File> {
        instrumentation.runOnMainSync { player.preload(path, hapticSupportLevel) }
        awaitLoadingThread()
        return renderedFiles(extension)
    }

    /**
     * @return What [player] calls back with for the file at [path], checking that it calls
     * back on the main thread
     */
    private fun metadataOf(path: String): HapticMetadata? {
        val callback = CountDownLatch(1)
        var metadata: HapticMetadata? = null
        var isOnMainThread = false
        instrumentation.runOnMainSync {
            player.getMetadata(path) {
                metadata = it
                isOnMainThread = Looper.myLooper() == Looper.getMainLooper()
                callback.countDown()
            }
        }
        assertTrue(callback.await(5, TimeUnit.SECONDS))
        assertTrue(isOnMainThread)
        return metadata
    }

    @Test
    fun completesAfterPlaying() {
        val completion = CountDownLatch(1)

        play(completion)

        assertTrue(completion.await(15, TimeUnit.SECONDS))
    }

    @Test
    fun completesWhenAborted() {
        val completion = CountDownLatch(1)
        val abortPlayback = play(completion)
        // Loading takes milliseconds without media
        Thread.sleep(1000)

        instrumentation.runOnMainSync { abortPlayback() }

        assertTrue(completion.await(1, TimeUnit.SECONDS))
    }

    @Test
    fun completesWhenAbortedWhileLoading() {
        val completion = CountDownLatch(1)

        // The loaded file reaches the main thread after this block, so it's still loading then
        instrumentation.runOnMainSync {
            val abortPlayback = player.play(sineFadePath) { completion.countDown() }
            abortPlayback()
        }

        assertTrue(completion.await(1, TimeUnit.SECONDS))
    }

    @Test
    fun playsPreloadedFiles() {
        val completion = CountDownLatch(1)
        instrumentation.runOnMainSync { player.preload(sineFadePath) }

        play(completion)

        assertTrue(completion.await(15, TimeUnit.SECONDS))
    }

    @Test
    fun playsFilesUnloadedWhilePreloading() {
        val completion = CountDownLatch(1)
        instrumentation.runOnMainSync {
            player.preload(sineFadePath)
            player.unload(sineFadePath)
        }

        play(completion)

        assertTrue(completion.await(15, TimeUnit.SECONDS))
    }

    @Test
    fun callsBackOncePreloaded() {
        val loaded = CountDownLatch(1)

        instrumentation.runOnMainSync { player.preload(sineFadePath) { loaded.countDown() } }

        assertTrue(loaded.await(15, TimeUnit.SECONDS))
    }

    @Test
    fun callsBackRightAwayForPreloadedFiles() {
        val firstLoaded = CountDownLatch(1)
        instrumentation.runOnMainSync { player.preload(sineFadePath) { firstLoaded.countDown() } }
        assertTrue(firstLoaded.await(15, TimeUnit.SECONDS))

        var isLoaded = false
        instrumentation.runOnMainSync { player.preload(sineFadePath) { isLoaded = true } }

        assertTrue(isLoaded)
    }

    @Test
    fun callsBackEveryPreloadOfAHabStillPreloading() {
        val loaded = CountDownLatch(2)

        instrumentation.runOnMainSync {
            player.preload(sineFadePath) { loaded.countDown() }
            player.preload(sineFadePath) { loaded.countDown() }
        }

        assertTrue(loaded.await(15, TimeUnit.SECONDS))
    }

    @Test
    fun callsBackForFilesUnloadedWhilePreloading() {
        val loaded = CountDownLatch(1)

        instrumentation.runOnMainSync {
            player.preload(sineFadePath) { loaded.countDown() }
            player.unload(sineFadePath)
        }

        assertTrue(loaded.await(15, TimeUnit.SECONDS))
    }

    @Test
    fun keepsTheLatestPreloadOfAHabUnloadedWhilePreloading() {
        val loaded = CountDownLatch(2)
        instrumentation.runOnMainSync {
            player.preload(sineFadePath) { loaded.countDown() }
            player.unload(sineFadePath)
            player.preload(sineFadePath) { loaded.countDown() }
        }
        assertTrue(loaded.await(15, TimeUnit.SECONDS))

        var isLoaded = false
        instrumentation.runOnMainSync { player.preload(sineFadePath) { isLoaded = true } }

        assertTrue(isLoaded)
    }

    @Test
    fun preloadsFilesPerHapticSupportLevel() {
        instrumentation.runOnMainSync {
            player.clearCache()
            player.preload(sineFadePath, hapticSupportLevel = 2)
        }
        awaitLoadingThread()

        assertEquals(1, filesAfterPreloading("ogg", hapticSupportLevel = 3).size)
    }

    @Test
    fun playsPreloadedFilesAfterClearingTheCache() {
        // The 8 s OGG is too long for hapticlabsplayer to keep in memory, so it plays from disk
        preloadThenClearCache(hapticSupportLevel = 3)
        val completion = CountDownLatch(1)

        play(completion, hapticSupportLevel = 3)

        assertTrue(completion.await(20, TimeUnit.SECONDS))
    }

    @Test
    fun preloadsFilesAgainAfterClearingTheCache() {
        preloadThenClearCache(hapticSupportLevel = 3)

        assertEquals(1, filesAfterPreloading("ogg", hapticSupportLevel = 3).size)
    }

    @Test
    fun preloadsFilesAgainAfterClearingTheCacheWhilePreloading() {
        instrumentation.runOnMainSync {
            player.preload(sineFadePath, hapticSupportLevel = 3)
            player.clearCache()
        }
        awaitLoadingThread()

        assertEquals(1, filesAfterPreloading("ogg", hapticSupportLevel = 3).size)
    }

    @Test
    fun preloadsFilesWithMediaAgainAfterClearingTheCache() {
        val mediaFile = temporaryFolder.newFile("media.mp4").apply { writeBytes(testAsset("test.mp4")) }
        val withMediaPath = temporaryFolder.newFile("media.test").apply {
            writeBytes(testFileOf(SINE_FADE, link = mediaFile.absolutePath))
        }.absolutePath

        preloadThenClearCache(hapticSupportLevel = 2, path = withMediaPath)

        assertEquals(1, filesAfterPreloading("wav", hapticSupportLevel = 2, withMediaPath).size)
    }

    @Test
    fun playsWithTheDevicesHapticSupportLevelByDefault() {
        val isDeviceOnTheOggLevel = player.hapticsCapabilities.hapticSupportLevel == 3

        assertEquals(if (isDeviceOnTheOggLevel) 1 else 0, oggsRenderedToPlay(hapticSupportLevel = null).size)
    }

    @Test
    fun playsOggsOnTheOggLevel() {
        assertEquals(1, oggsRenderedToPlay(hapticSupportLevel = 3).size)
    }

    @Test
    fun playsNoOggsOnOtherLevels() {
        assertEquals(emptyList<File>(), oggsRenderedToPlay(hapticSupportLevel = 2))
    }

    @Test
    fun getsMetadata() {
        assertEquals(
            HapticMetadata(emptyList(), 8192.milliseconds, referencesAudio = false, referencesVideo = false),
            metadataOf(sineFadePath)
        )
    }

    @Test
    fun getsNoMetadataOfMissingFiles() {
        assertNull(metadataOf(File(temporaryFolder.root, "missing.test").absolutePath))
    }

    @Test
    fun rejectsUnknownHapticSupportLevels() {
        // They're rejected before anything runs, so on any thread
        for (hapticSupportLevel in listOf(-1, 5)) {
            assertThrows(IllegalArgumentException::class.java) { player.preload(sineFadePath, hapticSupportLevel) }
            assertThrows(IllegalArgumentException::class.java) { player.play(sineFadePath, hapticSupportLevel) {} }
            assertThrows(IllegalArgumentException::class.java) { player.unload(sineFadePath, hapticSupportLevel) }
        }
    }

    @Test
    fun rejectsPlayParametersOutsideOfTheirRanges() {
        val invalidPlays = listOf<() -> Unit>(
            { player.play(sineFadePath, seekMillis = -1) {} },
            { player.play(sineFadePath, amplitudeScale = -0.1) {} },
            { player.play(sineFadePath, amplitudeScale = Double.POSITIVE_INFINITY) {} },
            { player.play(sineFadePath, frequencyOffset = 1.1) {} },
            { player.play(sineFadePath, frequencyOffset = -1.1) {} },
            { player.play(sineFadePath, frequencyOffset = Double.NaN) {} },
            { player.play(sineFadePath, durationScale = 0.0) {} },
            { player.play(sineFadePath, durationScale = Double.NaN) {} },
            { player.play(sineFadePath, audioVolume = 1.1) {} },
            { player.play(sineFadePath, audioVolume = -0.1) {} }
        )
        // They're rejected before anything runs, so on any thread
        for (invalidPlay in invalidPlays) {
            assertThrows(IllegalArgumentException::class.java) { invalidPlay() }
        }
    }

    @Test
    fun completesTheRestOfThePlaybackAfterSeeking() {
        val completion = CountDownLatch(1)

        // 192 ms of the 8192 ms are left
        instrumentation.runOnMainSync {
            player.play(sineFadePath, hapticSupportLevel = 2, seekMillis = 8000) { completion.countDown() }
        }

        assertTrue(completion.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun reportsWhenTheSoughtPlaybackStarted() {
        val started = CountDownLatch(1)
        var start: PlaybackStart? = null
        val beforePlaying = SystemClock.uptimeMillis()

        instrumentation.runOnMainSync {
            player.play(sineFadePath, hapticSupportLevel = 2, seekMillis = 1000, durationScale = 4.0, startCallback = {
                start = it
                started.countDown()
            }) {}
        }

        assertTrue(started.await(5, TimeUnit.SECONDS))
        val reported = start!!
        assertTrue(reported.uptimeMillis in beforePlaying - 1000..SystemClock.uptimeMillis() - 1000)
        // Stretched at most twofold
        assertEquals(0.5, reported.mediaSpeed, 0.0)
    }

    @Test
    fun doesNotReportTheStartOfPlaybacksAbortedWhileLoading() {
        val completion = CountDownLatch(1)
        var hasStarted = false

        instrumentation.runOnMainSync {
            player.play(sineFadePath, hapticSupportLevel = 2, startCallback = { hasStarted = true }) {
                completion.countDown()
            }()
        }
        awaitLoadingThread()

        assertTrue(completion.await(1, TimeUnit.SECONDS))
        instrumentation.runOnMainSync { assertFalse(hasStarted) }
    }

    @Test
    fun completesAfterTheScaledDuration() {
        val completion = CountDownLatch(1)

        instrumentation.runOnMainSync {
            player.play(sineFadePath, hapticSupportLevel = 2, durationScale = 0.1) { completion.countDown() }
        }

        assertTrue(completion.await(3, TimeUnit.SECONDS))
    }

    @Test
    fun completesOnceTheStretchedMediaEnds() {
        val mediaFile = temporaryFolder.newFile("media.mp4").apply { writeBytes(testAsset("test.mp4")) }
        val withMediaPath = temporaryFolder.newFile("media.test").apply {
            writeBytes(testFileOf(VIBRATION_SHORTER_THAN_ITS_FREQUENCY, link = mediaFile.absolutePath))
        }.absolutePath
        val completion = CountDownLatch(1)

        instrumentation.runOnMainSync {
            player.play(withMediaPath, hapticSupportLevel = 2, durationScale = 0.5) { completion.countDown() }
        }

        // test.mp4's 4 s of audio, played twice as fast once it's loaded
        assertFalse(completion.await(1500, TimeUnit.MILLISECONDS))
        assertTrue(completion.await(2000, TimeUnit.MILLISECONDS))
    }

    /**
     * @return Callbacks that abort the playbacks, each of a file whose haptics last about 820 ms,
     * started together on [hapticSupportLevel]
     */
    private fun playTogether(completions: List<CountDownLatch>, hapticSupportLevel: Int): List<() -> Unit> {
        lateinit var abortPlaybacks: List<() -> Unit>
        instrumentation.runOnMainSync {
            abortPlaybacks = completions.map { completion ->
                player.play(sineFadePath, hapticSupportLevel, durationScale = 0.1) { completion.countDown() }
            }
        }
        return abortPlaybacks
    }

    @Test
    fun completesPlaybacksPlayingTogether() {
        for (hapticSupportLevel in listOf(2, 3, 4)) {
            val completions = List(3) { CountDownLatch(1) }

            playTogether(completions, hapticSupportLevel)

            for (completion in completions) {
                assertTrue("Level $hapticSupportLevel", completion.await(20, TimeUnit.SECONDS))
            }
        }
    }

    @Test
    fun playsOnWhenAPlaybackPlayingAlongIsAborted() {
        for (hapticSupportLevel in listOf(2, 3)) {
            val aborted = CountDownLatch(1)
            val playingOn = CountDownLatch(1)
            val abortPlaybacks = playTogether(listOf(aborted, playingOn), hapticSupportLevel)
            // Loading takes milliseconds without media, and an OGG renders once
            Thread.sleep(300)

            instrumentation.runOnMainSync { abortPlaybacks.first()() }

            assertTrue("Level $hapticSupportLevel", aborted.await(1, TimeUnit.SECONDS))
            assertEquals("Level $hapticSupportLevel", 1L, playingOn.count)
            assertTrue("Level $hapticSupportLevel", playingOn.await(20, TimeUnit.SECONDS))
        }
    }

    @Test
    fun rendersOggsOfPreloadedFilesAgainForScaledHaptics() {
        preloadThenClearCache(hapticSupportLevel = 3)
        val completion = CountDownLatch(1)
        instrumentation.runOnMainSync { player.preload(sineFadePath, 3) }

        instrumentation.runOnMainSync {
            player.play(sineFadePath, hapticSupportLevel = 3, amplitudeScale = 0.5, durationScale = 0.1) {
                completion.countDown()
            }
        }

        assertTrue(completion.await(20, TimeUnit.SECONDS))
        assertEquals(2, renderedFiles("ogg").size)
    }

    /** Vibrates at half of full scale for 100 ms */
    private val vibration = Layer(listOf(Segment(100, 0.5f, 0f, false)), listOf(Segment(100, 0.5f, 0.5f, false)))

    /**
     * A format whose files all play [content], whatever they hold.
     */
    private class FixedFormat(private val content: HapticContent) : HapticFormat {
        override val name = "fixed"

        override fun decode(source: HapticSource) = content
    }

    private fun playerOf(content: HapticContent): HapticPlayer {
        lateinit var fixedPlayer: HapticPlayer
        instrumentation.runOnMainSync {
            fixedPlayer = HapticPlayer(instrumentation.targetContext, FixedFormat(content))
        }
        return fixedPlayer
    }

    private fun assertRepeatsUntilAborted(content: HapticContent) {
        val repeating = playerOf(content)
        for (hapticSupportLevel in listOf(2, 3, 4)) {
            val completion = CountDownLatch(1)
            lateinit var abortPlayback: () -> Unit
            instrumentation.runOnMainSync {
                abortPlayback = repeating.play("repeating", hapticSupportLevel) { completion.countDown() }
            }

            // Many cycles on
            assertFalse("Level $hapticSupportLevel", completion.await(2, TimeUnit.SECONDS))
            instrumentation.runOnMainSync { abortPlayback() }

            assertTrue("Level $hapticSupportLevel", completion.await(1, TimeUnit.SECONDS))
        }
    }

    @Test
    fun playsHapticsThatRepeatUntilAborted() {
        assertRepeatsUntilAborted(HapticContent(listOf(vibration), loop = HapticLoop(100, 150, listOf(vibration))))
    }

    @Test
    fun playsNativeEffectsThatRepeatUntilAborted() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        // 100 ms of vibration, then repeating 100 ms of vibration and 50 ms of silence
        val nativeEffect = VibrationEffect.createWaveform(longArrayOf(0, 100, 0, 100, 50), 2)

        assertRepeatsUntilAborted(
            HapticContent(listOf(vibration), loop = HapticLoop(100, 150, listOf(vibration)), nativeEffect = nativeEffect)
        )
    }

    @Test
    fun getsThatHapticsThatRepeatNeverEnd() {
        val repeating = playerOf(HapticContent(emptyList(), loop = HapticLoop(0, 150, listOf(vibration))))
        val callback = CountDownLatch(1)
        var metadata: HapticMetadata? = null

        instrumentation.runOnMainSync {
            repeating.getMetadata("repeating") {
                metadata = it
                callback.countDown()
            }
        }

        assertTrue(callback.await(5, TimeUnit.SECONDS))
        assertEquals(Duration.INFINITE, metadata?.duration)
    }

    /**
     * @param nativeEffect The native effect of the content with the device effect
     * @return The amplitude scales that a device effect was created with, by loading it and playing
     * it to its end on [hapticSupportLevel]
     */
    private fun amplitudeScalesOfDeviceEffectPlayedOn(
        hapticSupportLevel: Int,
        amplitudeScale: Double,
        nativeEffect: VibrationEffect? = null
    ): List<Float> {
        val amplitudeScales = CopyOnWriteArrayList<Float>()
        val deviceEffect = DeviceEffect(startMillis = 20, durationMillis = 30) { scale ->
            amplitudeScales += scale
            null
        }
        val completion = CountDownLatch(1)
        val deviceEffectPlayer =
            playerOf(HapticContent(emptyList(), deviceEffects = listOf(deviceEffect), nativeEffect = nativeEffect))

        instrumentation.runOnMainSync {
            deviceEffectPlayer.play("deviceEffect", hapticSupportLevel, amplitudeScale = amplitudeScale) {
                completion.countDown()
            }
        }

        assertTrue(completion.await(20, TimeUnit.SECONDS))
        return amplitudeScales
    }

    @Test
    fun playsDeviceEffectsOnTheLevelsWithVibrationEffects() {
        for (hapticSupportLevel in listOf(1, 2, 4)) {
            // Loading creates it unscaled
            assertEquals(
                "Level $hapticSupportLevel",
                0.5f,
                amplitudeScalesOfDeviceEffectPlayedOn(hapticSupportLevel, amplitudeScale = 0.5).last()
            )
        }
    }

    @Test
    fun playsNoDeviceEffectsOnTheOggLevel() {
        assertEquals(emptyList<Float>(), amplitudeScalesOfDeviceEffectPlayedOn(hapticSupportLevel = 3, amplitudeScale = 1.0))
    }

    /**
     * @return The levels with vibration effects that are the device's level or above, if
     * [fromTheDevicesOn], otherwise those below it
     */
    private fun effectLevels(fromTheDevicesOn: Boolean): List<Int> =
        listOf(1, 2, 4).filter { (it >= player.hapticsCapabilities.hapticSupportLevel) == fromTheDevicesOn }

    @Test
    fun playsTheNativeEffectInsteadOfTheRestOfTheHapticsWhileUnscaled() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        val nativeEffect = VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE)

        for (hapticSupportLevel in effectLevels(fromTheDevicesOn = true)) {
            // Neither loading nor playing it creates the device effect
            assertEquals(
                "Level $hapticSupportLevel",
                emptyList<Float>(),
                amplitudeScalesOfDeviceEffectPlayedOn(hapticSupportLevel, amplitudeScale = 1.0, nativeEffect)
            )
            assertEquals(
                "Level $hapticSupportLevel",
                listOf(0.5f),
                amplitudeScalesOfDeviceEffectPlayedOn(hapticSupportLevel, amplitudeScale = 0.5, nativeEffect)
            )
        }
    }

    @Test
    fun playsTheRestOfTheHapticsOnLevelsBelowTheDevicesOwn() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        val nativeEffect = VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE)

        for (hapticSupportLevel in effectLevels(fromTheDevicesOn = false)) {
            // Loading creates it unscaled, as without a native effect
            assertEquals(
                "Level $hapticSupportLevel",
                listOf(1f),
                amplitudeScalesOfDeviceEffectPlayedOn(hapticSupportLevel, amplitudeScale = 1.0, nativeEffect)
            )
        }
    }

    @Test
    fun unloadsOnlyTheFilesOfItsFormat() {
        val otherPlayer = playerOf(HapticContent(listOf(vibration)))
        preloadThenClearCache(hapticSupportLevel = 3)
        assertEquals(1, filesAfterPreloading("ogg", hapticSupportLevel = 3).size)

        instrumentation.runOnMainSync { otherPlayer.unloadAll() }
        renderedFiles("ogg").forEach { it.delete() }

        // Still preloaded, so not rendered again
        assertEquals(emptyList<File>(), filesAfterPreloading("ogg", hapticSupportLevel = 3))
    }
}
