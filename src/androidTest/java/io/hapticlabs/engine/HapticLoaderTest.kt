package io.hapticlabs.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.hapticlabs.hapticlabsplayer.core.HapticDevice
import io.hapticlabs.hapticlabsplayer.core.getVibrator
import io.hapticlabs.hapticlabsplayer.core.LoadedAudio
import io.hapticlabs.hapticlabsplayer.core.UncompressedOGGFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import io.hapticlabs.engine.TestHaptics.CLICK_BETWEEN_VIBRATIONS
import io.hapticlabs.engine.TestHaptics.ENDS_ON_AN_AMPLITUDE
import io.hapticlabs.engine.TestHaptics.SINE_FADE
import io.hapticlabs.engine.TestHaptics.VIBRATION_SHORTER_THAN_ITS_FREQUENCY
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class HapticLoaderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var cacheDirectory: File
    private lateinit var loader: HapticLoader
    private lateinit var effectComposer: EffectComposer
    private lateinit var mediaServer: TestHttpServer

    // test.mp4 has 4 s of stereo AAC, shorter than the 8192 ms of SINE_FADE, and longer than the
    // 208 ms of CLICK_BETWEEN_VIBRATIONS
    private val hapticsDuration = 8192L

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cacheRoot = temporaryFolder.newFolder("cache")
        cacheDirectory = File(cacheRoot, "v${HapticLoader.RENDER_VERSION}")
        val device = HapticDevice(context)
        // With each vibration and primitive an effect of its own, as before Android 17
        effectComposer = EffectComposer(device, getVibrator(context), composesTimelines = false)
        loader = HapticLoader(context, device, RenderCache(cacheRoot, HapticLoader.RENDER_VERSION), effectComposer)
        mediaServer = TestHttpServer(testAsset("test.mp4"))
    }

    @After
    fun tearDown() {
        mediaServer.close()
    }

    /**
     * @return The path of a new [TestFormat] file playing [haptics], linking [link] if it isn't null
     */
    private fun hapticFile(vararg haptics: TestHaptics, link: String? = null): String =
        temporaryFolder.newFile().apply { writeBytes(testFileOf(*haptics, link = link)) }.absolutePath

    /** What plays a haptic file, with the effects of its haptics playing alone */
    private class Playable(
        val effects: List<TimedEffect>,
        val audio: LoadedAudio?,
        val oggs: List<UncompressedOGGFile>,
        /** In milliseconds */
        val duration: Long
    )

    /**
     * @return What plays the [TestFormat] file at [path] scaled by [scales], from [startPosition] on
     */
    private fun load(
        path: String,
        hapticSupportLevel: Int,
        scales: HapticScales = HapticScales.IDENTITY,
        startPosition: Long = 0,
        accuratePulses: Boolean = false
    ): Playable {
        val loaded = loader.load(path, TestFormat, hapticSupportLevel, scales)
        val haptics = mixedHapticsOf(
            listOf(PlacedHaptics(loaded.haptics, scales, 0, accuratePulses)),
            effectComposer.pulsePlaybackOf(hapticSupportLevel)
        )
        val effects = effectComposer.effectsOf(haptics, hapticSupportLevel, startPosition)
        return Playable(effects, loaded.audio, loaded.oggs, checkNotNull(loaded.durationMsScaledBy(scales)))
    }

    private fun unreachableUrl() = TestHttpServer(ByteArray(0)).use { it.url }

    private fun mediaFile() = temporaryFolder.newFile("media.mp4").apply { writeBytes(testAsset("test.mp4")) }

    /**
     * Streaming from unreachable URLs retries for about 30 s, which stalls loading other files.
     */
    private fun <T> assertFailsFast(block: () -> T): T {
        val startTime = SystemClock.elapsedRealtime()
        val result = block()
        val duration = SystemClock.elapsedRealtime() - startTime
        assertTrue("Took $duration ms", duration < 10_000)
        return result
    }

    private fun cachedFiles(extension: String) =
        cacheDirectory.listFiles { file -> file.extension == extension }?.toList() ?: emptyList()

    private fun channelCountOf(ogg: File): Int {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(ogg.absolutePath)
            return extractor.getTrackFormat(0).getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } finally {
            extractor.release()
        }
    }

    /**
     * @return The largest absolute sample of a WAV file with 16-bit PCM
     */
    private fun peakSampleOf(wavFile: File): Int {
        val wav = ByteBuffer.wrap(wavFile.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        wav.position(WAV_HEADER_SIZE)
        var peak = 0
        while (wav.remaining() >= Short.SIZE_BYTES) {
            peak = maxOf(peak, abs(wav.short.toInt()))
        }
        return peak
    }

    private fun assertLastsAsLongAsTheHaptics(loaded: Playable) {
        assertTrue("Duration ${loaded.duration}", loaded.duration in hapticsDuration..hapticsDuration + 100)
    }

    /**
     * Asserts that [metadata] describes haptics shorter than their media, test.mp4
     */
    private fun assertDescribesTestMp4(metadata: HapticMetadata) {
        assertTrue("Duration ${metadata.duration}", metadata.duration in 4.seconds..4.1.seconds)
        assertTrue(metadata.referencesAudio)
        assertTrue(metadata.referencesVideo)
    }

    @Test
    fun rendersOggsOfHapticsOnly() {
        val loaded = load(hapticFile(SINE_FADE), hapticSupportLevel = 3)

        val ogg = File(loaded.oggs.single().uncompressedPath)
        assertEquals(listOf(ogg), cachedFiles("ogg"))
        // Silent stereo audio and the haptics
        assertEquals(3, channelCountOf(ogg))
        assertLastsAsLongAsTheHaptics(loaded)
        assertEquals(emptyList<Any>(), loaded.effects)
    }

    @Test
    fun rendersOggsWithStreamedMediaOnce() {
        val path = hapticFile(SINE_FADE, link = mediaServer.url)

        val loaded = load(path, hapticSupportLevel = 3)
        val requestCountAfterRendering = mediaServer.requestCount.get()
        val reloaded = load(path, hapticSupportLevel = 3)

        val ogg = File(loaded.oggs.single().uncompressedPath)
        assertTrue(requestCountAfterRendering > 0)
        assertEquals(3, channelCountOf(ogg))
        assertLastsAsLongAsTheHaptics(loaded)
        assertEquals(loaded.oggs, reloaded.oggs)
        assertEquals(requestCountAfterRendering, mediaServer.requestCount.get())
        assertEquals(emptyList<File>(), cachedFiles("wav"))
    }

    @Test
    fun failsOggsWhoseMediaIsUnreachable() {
        val path = hapticFile(SINE_FADE, link = unreachableUrl())

        assertFailsFast { assertThrows(Exception::class.java) { load(path, hapticSupportLevel = 3) } }
        assertEquals(emptyList<File>(), cachedFiles("ogg"))
    }

    @Test
    fun extractsStreamedMediaAudioOnceForAmplitudeActuators() {
        val path = hapticFile(SINE_FADE, link = mediaServer.url)

        val loaded = load(path, hapticSupportLevel = 2)
        val requestCountAfterExtracting = mediaServer.requestCount.get()
        val reloaded = load(path, hapticSupportLevel = 2)

        assertTrue(requestCountAfterExtracting > 0)
        assertEquals(1, loaded.effects.size)
        assertNotNull(loaded.audio)
        assertEquals(1, cachedFiles("wav").size)
        assertLastsAsLongAsTheHaptics(loaded)
        assertNotNull(reloaded.audio)
        assertEquals(requestCountAfterExtracting, mediaServer.requestCount.get())
        assertEquals(emptyList<File>(), cachedFiles("ogg"))
    }

    @Test
    fun playsHapticsWithoutMediaThatIsUnreachable() {
        val path = hapticFile(SINE_FADE, link = unreachableUrl())

        val loaded = assertFailsFast { load(path, hapticSupportLevel = 2) }

        assertEquals(1, loaded.effects.size)
        assertNull(loaded.audio)
        assertEquals(emptyList<File>(), cachedFiles("wav"))
    }

    @Test
    fun rendersOggsWithMediaInTheFilesystem() {
        val path = hapticFile(SINE_FADE, link = mediaFile().absolutePath)

        val loaded = load(path, hapticSupportLevel = 3)

        assertEquals(3, channelCountOf(File(loaded.oggs.single().uncompressedPath)))
        assertLastsAsLongAsTheHaptics(loaded)
    }

    @Test
    fun rendersOggsWithMediaInTheAssets() {
        val loaded = load("linking-test-mp4.test", hapticSupportLevel = 3)

        assertEquals(3, channelCountOf(File(loaded.oggs.single().uncompressedPath)))
        assertLastsAsLongAsTheHaptics(loaded)
    }

    @Test
    fun rendersOggsOfIdenticalFilesLinkingDifferentMediaSeparately() {
        val bytes = testFileOf(SINE_FADE, link = "media.mp4")
        val directoryWithMedia = temporaryFolder.newFolder("with-media")
        val directoryWithoutMedia = temporaryFolder.newFolder("without-media")
        File(directoryWithMedia, "media.mp4").writeBytes(testAsset("test.mp4"))
        val fileWithMedia = File(directoryWithMedia, "effect.test").apply { writeBytes(bytes) }
        val fileWithoutMedia = File(directoryWithoutMedia, "effect.test").apply { writeBytes(bytes) }

        load(fileWithMedia.absolutePath, hapticSupportLevel = 3)

        // Sharing the OGG, it would play media that isn't next to it
        assertThrows(Exception::class.java) { load(fileWithoutMedia.absolutePath, hapticSupportLevel = 3) }
    }

    @Test
    fun rendersOggsOfIdenticalFilesLinkingMediaAtDifferentVolumesSeparately() {
        val mediaUri = Uri.fromFile(mediaFile()).toString()

        load(hapticFile(SINE_FADE, link = mediaUri), hapticSupportLevel = 3)
        val quietLoaded = load(
            hapticFile(SINE_FADE, link = "$mediaUri?hl_volume=0.5"),
            hapticSupportLevel = 3
        )

        assertEquals(2, cachedFiles("ogg").size)
        assertEquals(3, channelCountOf(File(quietLoaded.oggs.single().uncompressedPath)))
    }

    @Test
    fun failsOggsWhoseMediaFileIsMissing() {
        val missingPath = File(temporaryFolder.root, "missing.mp4").absolutePath
        val path = hapticFile(SINE_FADE, link = missingPath)

        assertThrows(Exception::class.java) { load(path, hapticSupportLevel = 3) }
        assertEquals(emptyList<File>(), cachedFiles("ogg"))
    }

    @Test
    fun extractsAudioOfMediaInTheFilesystem() {
        val path = hapticFile(SINE_FADE, link = mediaFile().absolutePath)

        val loaded = load(path, hapticSupportLevel = 2)

        assertNotNull(loaded.audio)
        assertEquals(1, cachedFiles("wav").size)
        assertLastsAsLongAsTheHaptics(loaded)
    }

    /**
     * @return A format of files that play [media] and no haptics
     */
    private fun mediaFormat(vararg media: MediaClip) = object : HapticFormat {
        override val name = "media"

        override fun decode(source: HapticSource) = HapticContent(emptyList(), media = media.toList())
    }

    /**
     * @return test.mp4, which lasts 4 s, playing from the start, again a second in, and from 6 s on
     * for half a second, so that the last of them ends 6.5 s in
     */
    private fun overlappingAndCutOffMedia(): HapticFormat {
        val media = mediaFile().absolutePath
        return mediaFormat(MediaClip(media), MediaClip(media, startMillis = 1000), MediaClip(media, startMillis = 6000, durationMillis = 500))
    }

    @Test
    fun mixesMediaThatStartsLaterOrIsCutOffIntoOneWav() {
        val loaded = loader.load(hapticFile(), overlappingAndCutOffMedia(), 2, HapticScales.IDENTITY)

        assertNotNull(loaded.audio)
        // The mix alone, without the audio of each of the media extracted
        assertEquals(1, cachedFiles("wav").size)
        assertTrue(peakSampleOf(cachedFiles("wav").single()) > 0)
        val duration = checkNotNull(loaded.durationMsScaledBy(HapticScales.IDENTITY))
        assertTrue("Duration $duration", duration in 6450L..6600L)
    }

    @Test
    fun rendersOggsWithMixedMedia() {
        val loaded = loader.load(hapticFile(), overlappingAndCutOffMedia(), 3, HapticScales.IDENTITY)

        assertNull(loaded.audio)
        assertEquals(1, loaded.oggs.size)
        assertEquals(1, cachedFiles("ogg").size)
        val duration = checkNotNull(loaded.durationMsScaledBy(HapticScales.IDENTITY))
        assertTrue("Duration $duration", duration in 6450L..6700L)
    }

    @Test
    fun extractsAudioOfMediaAtFileUris() {
        val path = hapticFile(SINE_FADE, link = Uri.fromFile(mediaFile()).toString())

        val loaded = load(path, hapticSupportLevel = 2)

        assertNotNull(loaded.audio)
    }

    @Test
    fun extractsAudioAtTheVolumeOfLinks() {
        val mediaUri = Uri.fromFile(mediaFile()).toString()
        val fullVolumePath = hapticFile(SINE_FADE, link = mediaUri)
        val halfVolumePath = hapticFile(SINE_FADE, link = "$mediaUri?hl_volume=0.5")

        load(fullVolumePath, hapticSupportLevel = 2)
        val fullVolumePeak = peakSampleOf(cachedFiles("wav").single())
        val halfVolumeLoaded = load(halfVolumePath, hapticSupportLevel = 2)

        val extractedAudio = cachedFiles("wav")
        assertNotNull(halfVolumeLoaded.audio)
        assertEquals(2, extractedAudio.size)
        assertTrue(fullVolumePeak > 0)
        assertEquals(fullVolumePeak / 2.0, extractedAudio.minOf(::peakSampleOf).toDouble(), 1.0)
    }

    @Test
    fun streamsMediaWithoutTheVolumeOfItsUrl() {
        val path = hapticFile(SINE_FADE, link = "${mediaServer.url}?token=abc&hl_volume=0.5")

        val loaded = load(path, hapticSupportLevel = 2)

        assertNotNull(loaded.audio)
        assertTrue(mediaServer.requestLines.isNotEmpty())
        mediaServer.requestLines.forEach {
            assertTrue(it, "?token=abc " in it && "hl_volume" !in it)
        }
    }

    @Test
    fun extractsAudioOfMediaNextToFilesInTheFilesystem() {
        mediaFile()
        val path = hapticFile(SINE_FADE, link = "media.mp4")

        val loaded = load(path, hapticSupportLevel = 2)

        assertNotNull(loaded.audio)
    }

    @Test
    fun extractsAudioOfMediaNextToFilesInTheAssets() {
        val loaded = load("linking-test-mp4.test", hapticSupportLevel = 2)

        assertNotNull(loaded.audio)
        assertEquals(1, cachedFiles("wav").size)
        assertLastsAsLongAsTheHaptics(loaded)
    }

    @Test
    fun readsAssetsInPlace() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Where hapticlabsplayer copies assets to
        val copiedAssets = File(context.cacheDir, "hapticlabsplayer_uncompressed").apply { deleteRecursively() }

        load("linking-test-mp4.test", hapticSupportLevel = 2)

        assertFalse(copiedAssets.exists())
    }

    @Test
    fun ignoresLinksThatAreNeitherHttpUrlsNorPaths() {
        val path = hapticFile(SINE_FADE, link = "content://media/test.mp4")

        // Level 3 fails for media it can't read, so it only renders the haptics if it ignores the link
        val loaded = load(path, hapticSupportLevel = 3)

        assertEquals(1, loaded.oggs.size)
    }

    /** @return How long after an accurate click starts the vibration stays silent for it on level 2, in milliseconds */
    private fun silenceAfterClick(): Long {
        val silence = (effectComposer.pulsePlaybackOf(hapticSupportLevel = 2) as PulsePlayback.InSilence).silenceOf(Primitive.CLICK)
        return (silence.tail / PERIODS_PER_MILLISECOND).toLong()
    }

    @Test
    fun playsPulsesAmongVibrationAsBurstsOfIt() {
        val loaded = load(hapticFile(CLICK_BETWEEN_VIBRATIONS), hapticSupportLevel = 2)

        // One waveform with the vibration and the click
        assertEquals(listOf(0L), loaded.effects.map { it.startOffset })
    }

    @Test
    fun playsAccuratePulsesAsPrimitivesInASilenceOfTheVibration() {
        val tail = silenceAfterClick()

        val loaded = load(hapticFile(CLICK_BETWEEN_VIBRATIONS), hapticSupportLevel = 2, accuratePulses = true)

        // The vibration until the silence, the click, and the vibration after the silence
        assertEquals(listOf(0L, 100L, 100 + tail), loaded.effects.map { it.startOffset }.sorted())
    }

    @Test
    fun playsVibrationAndPulsesInOneEffectWhereTheOsPlaysThemOneAfterTheOther() {
        assumeTrue(
            "Android ${Build.VERSION.RELEASE} has no VibrationEffect.Builder",
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.CINNAMON_BUN_2
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val composer = EffectComposer(HapticDevice(context), getVibrator(context), composesTimelines = true)
        val haptics = PlacedHaptics(CLICK_BETWEEN_VIBRATIONS.content.run { Haptics(layers, pulses) }, HapticScales.IDENTITY, 0, accuratePulses = true)

        val effects = composer.effectsOf(mixedHapticsOf(listOf(haptics), composer.pulsePlaybackOf(2)), hapticSupportLevel = 2, startPosition = 0)

        assertEquals(listOf(0L), effects.map { it.startOffset })
    }

    @Test
    fun loadsTheEffectsOfTheHapticsPlayingAloneFromTheStart() {
        val path = hapticFile(CLICK_BETWEEN_VIBRATIONS)

        val loaded = loader.load(path, TestFormat, hapticSupportLevel = 2, HapticScales.IDENTITY)

        assertEquals(listOf(0L), loaded.effects.map { it.startOffset })
    }

    @Test
    fun turnsHapticsOnAndOffForOnOffActuators() {
        val loaded = load(hapticFile(SINE_FADE), hapticSupportLevel = 1)

        assertEquals(1, loaded.effects.size)
        assertEquals(emptyList<File>(), cachedFiles("ogg"))
    }

    @Test
    fun lastsUntilTheVibrationEndsForAmplitudeActuators() {
        val path = hapticFile(VIBRATION_SHORTER_THAN_ITS_FREQUENCY)

        val loaded = load(path, hapticSupportLevel = 2)

        assertEquals(100L, loaded.duration)
        assertEquals(loader.metadataOf(path, TestFormat).duration, loaded.duration.milliseconds)
    }

    @Test
    fun rendersOggsUntilTheVibrationEnds() {
        val path = hapticFile(VIBRATION_SHORTER_THAN_ITS_FREQUENCY)

        val loaded = load(path, hapticSupportLevel = 3)

        assertEquals(100L, loaded.duration)
        assertEquals(loader.metadataOf(path, TestFormat).duration, loaded.duration.milliseconds)
    }

    @Test
    fun playsHapticsEndingOnAnAmplitudeUntilTheirTrajectoriesEnd() {
        // One layer ends on an amplitude, while the other's trajectories last 8192 ms
        val loaded = load(hapticFile(ENDS_ON_AN_AMPLITUDE, SINE_FADE), hapticSupportLevel = 2)

        assertEquals(hapticsDuration, loaded.duration)
    }

    @Test
    fun playsEffectsFromTheStartPosition() {
        val tail = silenceAfterClick()

        val loaded = load(hapticFile(CLICK_BETWEEN_VIBRATIONS), hapticSupportLevel = 2, startPosition = 10, accuratePulses = true)

        // The rest of the vibration until the click's silence, the click, and the vibration after it
        assertEquals(listOf(10L, 100L, 100 + tail), loaded.effects.map { it.startOffset }.sorted())
    }

    @Test
    fun leavesOutPulsesStartingBeforeTheStartPosition() {
        val tail = silenceAfterClick()

        val loaded = load(hapticFile(CLICK_BETWEEN_VIBRATIONS), hapticSupportLevel = 2, startPosition = 101, accuratePulses = true)

        assertEquals(listOf(100 + tail), loaded.effects.map { it.startOffset })
    }

    @Test
    fun scalesTheTimingOfEffectsWithPulsesStayingPulses() {
        val tail = silenceAfterClick()
        val scales = HapticScales(amplitude = 1.0, frequencyOffset = 0.0, duration = 2.0)

        val loaded = load(hapticFile(CLICK_BETWEEN_VIBRATIONS), hapticSupportLevel = 2, scales, accuratePulses = true)

        // The click plays as a primitive in a silence as long as at any speed
        assertEquals(listOf(0L, 200L, 200 + tail), loaded.effects.map { it.startOffset }.sorted())
    }

    @Test
    fun lastsAsLongAsTheScaledHaptics() {
        val scales = HapticScales(amplitude = 1.0, frequencyOffset = 0.0, duration = 2.0)

        val loaded = load(hapticFile(VIBRATION_SHORTER_THAN_ITS_FREQUENCY), hapticSupportLevel = 2, scales)

        assertEquals(200L, loaded.duration)
    }

    @Test
    fun lastsAsLongAsTheStretchedAudio() {
        val path = hapticFile(VIBRATION_SHORTER_THAN_ITS_FREQUENCY, link = mediaFile().absolutePath)
        val scales = HapticScales(amplitude = 1.0, frequencyOffset = 0.0, duration = 2.0)

        val loaded = load(path, hapticSupportLevel = 2, scales)

        // test.mp4's 4 s of audio, played half as fast
        assertTrue("Duration ${loaded.duration}", loaded.duration in 8000L..8200L)
    }

    @Test
    fun stretchesTheAudioAtMostTwofold() {
        val path = hapticFile(VIBRATION_SHORTER_THAN_ITS_FREQUENCY, link = mediaFile().absolutePath)
        val scales = HapticScales(amplitude = 1.0, frequencyOffset = 0.0, duration = 4.0)

        val loaded = load(path, hapticSupportLevel = 2, scales)

        assertTrue("Duration ${loaded.duration}", loaded.duration in 8000L..8200L)
    }

    @Test
    fun rendersOggsWithStretchedAudio() {
        val path = hapticFile(VIBRATION_SHORTER_THAN_ITS_FREQUENCY, link = mediaFile().absolutePath)
        val scales = HapticScales(amplitude = 1.0, frequencyOffset = 0.0, duration = 0.5)

        val loaded = load(path, hapticSupportLevel = 3, scales)

        // test.mp4's 4 s of audio, played twice as fast
        assertTrue("Duration ${loaded.duration}", loaded.duration in 2000L..2100L)
    }

    @Test
    fun rendersOggsOfScaledHapticsSeparately() {
        val path = hapticFile(SINE_FADE)
        val scales = HapticScales(amplitude = 1.0, frequencyOffset = 0.0, duration = 0.5)

        load(path, hapticSupportLevel = 3)
        val scaled = load(path, hapticSupportLevel = 3, scales)

        assertEquals(2, cachedFiles("ogg").size)
        assertTrue("Duration ${scaled.duration}", scaled.duration in hapticsDuration / 2..hapticsDuration / 2 + 100)
    }

    @Test
    fun rendersOggsOfPulses() {
        val loaded = load(hapticFile(CLICK_BETWEEN_VIBRATIONS), hapticSupportLevel = 3)

        assertEquals(3, channelCountOf(File(loaded.oggs.single().uncompressedPath)))
        assertEquals(208L, loaded.duration)
    }

    @Test
    fun readsMetadataOfHapticsOnly() {
        val metadata = loader.metadataOf(hapticFile(SINE_FADE), TestFormat)

        assertEquals(
            HapticMetadata(emptyList(), hapticsDuration.milliseconds, referencesAudio = false, referencesVideo = false),
            metadata
        )
    }

    @Test
    fun readsMetadataOfHapticsEndingOnAnAmplitude() {
        val metadata = loader.metadataOf(hapticFile(ENDS_ON_AN_AMPLITUDE, SINE_FADE), TestFormat)

        assertEquals(Duration.INFINITE, metadata.duration)
    }

    @Test
    fun readsMetadataOfMediaInTheFilesystem() {
        val mediaPath = mediaFile().absolutePath

        val metadata = loader.metadataOf(hapticFile(CLICK_BETWEEN_VIBRATIONS, link = mediaPath), TestFormat)

        assertEquals(mediaPath, metadata.mediaPath)
        assertDescribesTestMp4(metadata)
    }

    @Test
    fun readsMetadataOfMediaNextToFilesInTheFilesystem() {
        val mediaPath = mediaFile().absolutePath

        val metadata = loader.metadataOf(hapticFile(CLICK_BETWEEN_VIBRATIONS, link = "media.mp4"), TestFormat)

        assertEquals(mediaPath, metadata.mediaPath)
        assertDescribesTestMp4(metadata)
    }

    @Test
    fun readsMetadataOfMediaAtFileUris() {
        val mediaFile = mediaFile()

        val metadata = loader.metadataOf(hapticFile(CLICK_BETWEEN_VIBRATIONS, link = Uri.fromFile(mediaFile).toString()), TestFormat)

        assertEquals(mediaFile.absolutePath, metadata.mediaPath)
        assertDescribesTestMp4(metadata)
    }

    @Test
    fun readsMetadataOfStreamedMedia() {
        val metadata = loader.metadataOf(hapticFile(CLICK_BETWEEN_VIBRATIONS, link = mediaServer.url), TestFormat)

        assertEquals(mediaServer.url, metadata.mediaPath)
        assertDescribesTestMp4(metadata)
    }

    @Test
    fun readsMetadataOfStreamedMediaWithoutTheVolumeOfItsUrl() {
        val metadata = loader.metadataOf(hapticFile(CLICK_BETWEEN_VIBRATIONS, link = "${mediaServer.url}?hl_volume=0.5"), TestFormat)

        assertEquals(mediaServer.url, metadata.mediaPath)
        assertDescribesTestMp4(metadata)
    }

    @Test
    fun readsMetadataOfMediaNextToFilesInTheAssets() {
        val metadata = loader.metadataOf("click-linking-test-mp4.test", TestFormat)

        assertEquals("test.mp4", metadata.mediaPath)
        assertDescribesTestMp4(metadata)
    }

    @Test
    fun readsMetadataOfAudioOnlyMedia() {
        // 1 s of mono silence at 48 kHz
        val audioFile = temporaryFolder.newFile("audio.wav")
        WavWriter(audioFile, 48000, 1).use { it.write(ByteArray(96000)) }

        val metadata = loader.metadataOf(hapticFile(CLICK_BETWEEN_VIBRATIONS, link = audioFile.absolutePath), TestFormat)

        assertEquals(
            HapticMetadata(listOf(audioFile.absolutePath), 1.seconds, referencesAudio = true, referencesVideo = false),
            metadata
        )
    }

    @Test
    fun readsMetadataOfFragmentedMedia() {
        // 2 s of video and audio that, like screen recordings and many exports, doesn't state its
        // duration up front, which MediaMetadataRetriever then reports as 0
        val mediaFile = temporaryFolder.newFile("fragmented.mp4").apply { writeBytes(testAsset("fragmented-test.mp4")) }

        val metadata = loader.metadataOf(hapticFile(CLICK_BETWEEN_VIBRATIONS, link = mediaFile.absolutePath), TestFormat)

        assertTrue("Duration ${metadata.duration}", metadata.duration in 2.seconds..2.2.seconds)
        assertTrue(metadata.referencesAudio)
        assertTrue(metadata.referencesVideo)
    }

    @Test
    fun readsMetadataOfUnreachableMediaFromTheHaptics() {
        val url = unreachableUrl()
        val path = hapticFile(SINE_FADE, link = url)

        val metadata = assertFailsFast { loader.metadataOf(path, TestFormat) }

        assertEquals(
            HapticMetadata(listOf(url), hapticsDuration.milliseconds, referencesAudio = false, referencesVideo = false),
            metadata
        )
    }
}
