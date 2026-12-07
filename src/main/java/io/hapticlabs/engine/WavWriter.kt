package io.hapticlabs.engine

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Writes interleaved 16-bit PCM to a WAV file.
 *
 * Keeps only the first two channels, as audio players play mono or stereo.
 *
 * @param pcmChannelCount The number of channels of the PCM passed to [write]
 */
internal class WavWriter(
    file: File,
    private val sampleRate: Int,
    private val pcmChannelCount: Int
) : AutoCloseable {
    private val channelCount = minOf(pcmChannelCount, MAX_CHANNEL_COUNT)
    private val output = RandomAccessFile(file, "rw")
    private var dataSize = 0L

    init {
        output.setLength(0)
        // Filled in on close, once the data size is known
        output.write(ByteArray(WAV_HEADER_SIZE))
    }

    /**
     * Appends whole frames of interleaved 16-bit PCM.
     */
    fun write(pcm: ByteArray) {
        val data = if (pcmChannelCount == channelCount) pcm else firstChannelsOf(pcm)
        output.write(data)
        dataSize += data.size
    }

    override fun close() {
        output.use {
            it.seek(0)
            it.write(wavHeaderOf(sampleRate, channelCount, dataSize))
        }
    }

    private fun firstChannelsOf(pcm: ByteArray): ByteArray {
        val frameCount = pcm.size / (pcmChannelCount * BYTES_PER_SAMPLE)
        val keptFrameSize = channelCount * BYTES_PER_SAMPLE
        val kept = ByteArray(frameCount * keptFrameSize)
        for (frame in 0 until frameCount) {
            System.arraycopy(pcm, frame * pcmChannelCount * BYTES_PER_SAMPLE, kept, frame * keptFrameSize, keptFrameSize)
        }
        return kept
    }

    private companion object {
        const val MAX_CHANNEL_COUNT = 2
    }
}

internal const val WAV_HEADER_SIZE = 44
private const val PCM_FORMAT_CHUNK_SIZE = 16
private const val PCM_FORMAT = 1
private const val BYTES_PER_SAMPLE = 2

/**
 * @param dataSize How many bytes of PCM follow the header
 * @return The header of a WAV file of interleaved 16-bit PCM
 */
internal fun wavHeaderOf(sampleRate: Int, channelCount: Int, dataSize: Long): ByteArray {
    val blockAlign = channelCount * BYTES_PER_SAMPLE
    return ByteBuffer.allocate(WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray(Charsets.US_ASCII))
        .putInt((WAV_HEADER_SIZE - 8 + dataSize).toInt())
        .put("WAVE".toByteArray(Charsets.US_ASCII))
        .put("fmt ".toByteArray(Charsets.US_ASCII))
        .putInt(PCM_FORMAT_CHUNK_SIZE)
        .putShort(PCM_FORMAT.toShort())
        .putShort(channelCount.toShort())
        .putInt(sampleRate)
        .putInt(sampleRate * blockAlign)
        .putShort(blockAlign.toShort())
        .putShort((BYTES_PER_SAMPLE * 8).toShort())
        .put("data".toByteArray(Charsets.US_ASCII))
        .putInt(dataSize.toInt())
        .array()
}
