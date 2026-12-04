package io.hapticlabs.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Debug
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class HapticOggTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    /** Holds half of full scale for a second, at 155 Hz */
    private val haptics = Haptics(listOf(Layer(listOf(Segment(1000, 0.5f, 0f, false)), listOf(Segment(1000, 0.5f, 0.5f, false)))))

    private fun synth() = HapticSynth(PlacedHaptics(haptics, HapticScales.IDENTITY, 0), FrequencyRange.DEFAULT)

    private val comments = listOf("ANDROID_HAPTIC=1")

    @Test
    fun writesHapticsOnlyOggs() {
        val oggFile = temporaryFolder.newFile("haptics.ogg")

        writeHapticOgg(oggFile, synth(), 48000, null)

        assertValidOgg(oggFile)
        assertOggDuration(oggFile, 1000)
        // Silent stereo audio and the haptics
        assertOggChannelCount(oggFile, 3)
    }

    @Test
    fun writesTheHapticsInTheLastChannel() {
        val oggFile = temporaryFolder.newFile("haptics.ogg")

        writeHapticOgg(oggFile, synth(), 48000, null)

        val peaks = DecodedAudioTrack.open(oggFile.absolutePath).use { track ->
            assertNotNull("No decodable audio track", track)
            peakSamplesOf(checkNotNull(track))
        }
        assertEquals(3, peaks.size)
        assertTrue("Peaks $peaks", peaks[0] < 500 && peaks[1] < 500)
        assertTrue("Peaks $peaks", abs(peaks[2] - 16384) < 2000)
    }

    @Test
    fun writesOggsWithMediaAudio() {
        val mediaFile = temporaryFolder.newFile("media.mp4").apply { writeBytes(testAsset("test.mp4")) }
        val oggFile = temporaryFolder.newFile("haptics-with-media.ogg")

        DecodedAudioTrack.open(mediaFile.absolutePath).use { audioTrack ->
            assertNotNull("No decodable audio track", audioTrack)
            writeHapticOgg(oggFile, synth(), 48000, audioTrack)
        }

        assertValidOgg(oggFile)
        assertOggDuration(oggFile, 4000)
        // Media (2 channels) + Haptics (1 channel) = 3 channels
        assertOggChannelCount(oggFile, 3)
    }

    @Test
    fun writesOggsWithStretchedMediaAudio() {
        val oggFile = temporaryFolder.newFile("haptics-with-stretched-audio.ogg")
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets

        testAssets.openFd("test.mp4").use { DecodedAudioTrack.open(it) }.use { audioTrack ->
            assertNotNull("No decodable audio track", audioTrack)
            writeHapticOgg(oggFile, synth(), 48000, audioTrack, audioDurationScale = 2f)
        }

        assertValidOgg(oggFile)
        // test.mp4's 4 s of audio, played half as fast
        assertOggDuration(oggFile, 8000)
        assertOggChannelCount(oggFile, 3)
    }

    @Test
    fun writesOggsWithAssetAudio() {
        val oggFile = temporaryFolder.newFile("haptics-with-asset-audio.ogg")
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets

        // Read in place, without copying the asset to a file
        testAssets.openFd("test.mp4").use { DecodedAudioTrack.open(it) }.use { audioTrack ->
            assertNotNull("No decodable audio track", audioTrack)
            writeHapticOgg(oggFile, synth(), 48000, audioTrack)
        }

        assertValidOgg(oggFile)
        assertOggDuration(oggFile, 4000)
        assertOggChannelCount(oggFile, 3)
    }

    @Test
    fun ignoresWritesOfNoFrames() {
        val oggFile = temporaryFolder.newFile("haptics-with-empty-writes.ogg")

        OggVorbisWriter(oggFile, 3, 48000, 0.4f, comments).use { writer ->
            writer.write(FloatArray(0))
            // 2 s of silence
            repeat(2 * 48000 / 1024) { writer.write(FloatArray(3 * 1024)) }
        }

        assertOggDuration(oggFile, 2000)
    }

    @Test
    fun releasesTheMemoryOfWhatItsPassed() {
        // A minute of 48 kHz frames of 3 channels, in chunks of 1024 frames
        val chunk = FloatArray(3 * 1024)
        val chunkCount = 48000 * 60 / 1024
        fun writeOgg() {
            OggVorbisWriter(temporaryFolder.newFile(), 3, 48000, 0.4f, comments).use { writer ->
                repeat(chunkCount) { writer.write(chunk) }
            }
        }
        // Loads the native library and warms up the allocator
        writeOgg()
        val nativeHeapSize = Debug.getNativeHeapAllocatedSize()

        writeOgg()

        val nativeHeapGrowth = Debug.getNativeHeapAllocatedSize() - nativeHeapSize
        // Retaining the written frames would grow it by more than 34 MB
        assertTrue("Native heap grew by $nativeHeapGrowth bytes", nativeHeapGrowth < 1_000_000)
    }

    @Test
    fun throwsIOExceptionsForOggsThatCantBeOpened() {
        val directory = temporaryFolder.newFolder()

        val exception = assertThrows(IOException::class.java) { writeHapticOgg(directory, synth(), 48000, null) }

        assertTrue(exception.message, exception.message.orEmpty().startsWith("Failed to open"))
    }

    @Test
    fun throwsIOExceptionsForOggsThatCantBeWritten() {
        val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
        // Opened while the pipe has a reader, which it then loses, so writing fails
        val writer = writeEnd.use { OggVorbisWriter(File("/proc/self/fd/${it.fd}"), 3, 48000, 0.4f, comments) }
        readEnd.close()

        val exception = assertThrows(IOException::class.java) {
            writer.use { repeat(100) { _ -> it.write(FloatArray(3 * 1024)) } }
        }

        assertEquals("Failed to write the OGG", exception.message)
    }

    /**
     * @return The largest absolute sample of each channel of [track], decoded to its end
     */
    private fun peakSamplesOf(track: DecodedAudioTrack): List<Int> {
        val peaks = IntArray(track.channelCount)
        track.decodeInto { pcm ->
            val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            var index = 0
            while (samples.hasRemaining()) {
                val channel = index % peaks.size
                peaks[channel] = maxOf(peaks[channel], abs(samples.get().toInt()))
                index++
            }
        }
        return peaks.toList()
    }

    private fun assertValidOgg(file: File) {
        assertTrue("OGG file should not be empty", file.length() > 0)

        file.inputStream().use { input ->
            val header = ByteArray(4)
            val read = input.read(header)
            assertEquals("Could not read OGG header", 4, read)
            assertEquals("File should start with 'OggS' magic bytes", "OggS", String(header))
        }
    }

    private fun assertOggChannelCount(file: File, expectedChannels: Int) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            assertTrue("OGG should have at least one track", extractor.trackCount > 0)
            val channels = extractor.getTrackFormat(0).getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            assertEquals("OGG channel count mismatch", expectedChannels, channels)
        } finally {
            extractor.release()
        }
    }

    private fun assertOggDuration(file: File, expectedDurationMs: Long, toleranceMs: Long = 200L) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val durationMs =
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
            assertTrue(
                "OGG duration mismatch: expected around ${expectedDurationMs}ms, got ${durationMs}ms",
                abs(durationMs - expectedDurationMs) <= toleranceMs
            )
        } finally {
            retriever.release()
        }
    }
}
