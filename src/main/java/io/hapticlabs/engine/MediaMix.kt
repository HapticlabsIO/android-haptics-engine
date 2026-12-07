package io.hapticlabs.engine

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Mixes are stereo, which media with other channel counts is turned into */
private const val MIX_CHANNEL_COUNT = 2
private const val MIX_FRAME_SIZE = MIX_CHANNEL_COUNT * Short.SIZE_BYTES
private const val MILLISECONDS_PER_SECOND = 1000

/** How much silence is written at once, in bytes */
private const val SILENCE_CHUNK_SIZE = 1 shl 16

/**
 * Mixes the audio of media clips into one stereo WAV file, each from when it starts: where clips
 * play together, their samples add up, up to full scale.
 *
 * The mix has the sample rate of its first clip, so that clips sharing a rate, as those of one
 * export do, play as they are. Clips at other rates are resampled by linear interpolation.
 *
 * The file holds the mix so far, which clips are added to chunk by chunk, so that long media isn't
 * held in memory.
 */
internal class MediaMix(file: File) : AutoCloseable {
    private val output = RandomAccessFile(file, "rw")

    /** Null until the first clip sets it */
    private var sampleRate: Int? = null

    /** How many frames the mix lasts so far */
    private var frameCount = 0L

    init {
        output.setLength(0)
        // Filled in on close, once the sample rate and the data size are known
        output.write(ByteArray(WAV_HEADER_SIZE))
    }

    /**
     * Starts mixing in a clip.
     *
     * @param clipSampleRate The sample rate of the clip's PCM in Hz
     * @param channelCount The number of interleaved channels of the clip's PCM
     * @param startMillis When the clip starts, in milliseconds since the start of the mix
     * @param durationMillis How long the clip plays before it's cut off, in milliseconds. Null to
     * play all of it
     * @return What mixes in the clip's PCM, chunk by chunk: whole frames of interleaved
     * little-endian 16-bit samples
     */
    fun clipMixer(clipSampleRate: Int, channelCount: Int, startMillis: Long, durationMillis: Long?): (ByteArray) -> Unit {
        val mixSampleRate = sampleRate ?: clipSampleRate.also { sampleRate = it }
        val resampler =
            if (clipSampleRate == mixSampleRate) null else LinearResampler(clipSampleRate, mixSampleRate, MIX_CHANNEL_COUNT)
        val startFrame = startMillis * mixSampleRate / MILLISECONDS_PER_SECOND
        val maxFrameCount = durationMillis?.let { it * mixSampleRate / MILLISECONDS_PER_SECOND } ?: Long.MAX_VALUE
        var mixedFrameCount = 0L
        return { pcm ->
            val stereo = stereoOf(pcmSamplesOf(pcm), channelCount)
            val samples = resampler?.resample(stereo) ?: stereo
            val keptFrameCount = minOf((samples.size / MIX_CHANNEL_COUNT).toLong(), maxFrameCount - mixedFrameCount).toInt()
            if (keptFrameCount > 0) {
                add(startFrame + mixedFrameCount, samples.copyOf(keptFrameCount * MIX_CHANNEL_COUNT))
                mixedFrameCount += keptFrameCount
            }
        }
    }

    override fun close() {
        output.use {
            it.seek(0)
            it.write(wavHeaderOf(sampleRate ?: DEFAULT_SAMPLE_RATE, MIX_CHANNEL_COUNT, frameCount * MIX_FRAME_SIZE))
        }
    }

    /**
     * Adds [samples] to what the mix holds from [startFrame] on.
     *
     * @param samples Whole stereo frames
     */
    private fun add(startFrame: Long, samples: ShortArray) {
        padWithSilenceUntil(startFrame)
        val position = WAV_HEADER_SIZE + startFrame * MIX_FRAME_SIZE
        // Past its end, the mix is silent
        val heldSampleCount = minOf(samples.size.toLong(), (frameCount - startFrame) * MIX_CHANNEL_COUNT).toInt()
        val heldBytes = ByteArray(heldSampleCount * Short.SIZE_BYTES)
        output.seek(position)
        output.readFully(heldBytes)
        val held = ByteBuffer.wrap(heldBytes).order(ByteOrder.LITTLE_ENDIAN)
        val mixed = ByteBuffer.allocate(samples.size * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        for (index in samples.indices) {
            val heldSample = if (index < heldSampleCount) held.short.toInt() else 0
            mixed.putShort((heldSample + samples[index]).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
        output.seek(position)
        output.write(mixed.array())
        frameCount = maxOf(frameCount, startFrame + samples.size / MIX_CHANNEL_COUNT)
    }

    /**
     * Extends the mix with silence until [frame], if it ends before.
     */
    private fun padWithSilenceUntil(frame: Long) {
        var silenceSize = (frame - frameCount) * MIX_FRAME_SIZE
        if (silenceSize <= 0) {
            return
        }
        output.seek(WAV_HEADER_SIZE + frameCount * MIX_FRAME_SIZE)
        val silence = ByteArray(SILENCE_CHUNK_SIZE)
        while (silenceSize > 0) {
            val chunkSize = minOf(silenceSize, silence.size.toLong()).toInt()
            output.write(silence, 0, chunkSize)
            silenceSize -= chunkSize
        }
        frameCount = frame
    }

    private companion object {
        /** The sample rate of a mix without clips, which holds no audio */
        const val DEFAULT_SAMPLE_RATE = 48000
    }
}

/**
 * Resamples interleaved 16-bit PCM by linear interpolation between its frames, chunk by chunk.
 */
internal class LinearResampler(private val sourceRate: Int, private val targetRate: Int, private val channelCount: Int) {
    /** The last frame of the chunks so far, which output frames before the next chunk's first fade from */
    private var lastFrame = ShortArray(channelCount)

    /** How many frames the chunks so far held */
    private var sourceFrameCount = 0L

    /** How many frames were returned so far */
    private var outputFrameCount = 0L

    /**
     * @param pcm Whole frames, following those of the calls before
     * @return The frames that play until the last frame of [pcm], following those returned before
     */
    fun resample(pcm: ShortArray): ShortArray {
        val chunkStart = sourceFrameCount
        val chunkEnd = chunkStart + pcm.size / channelCount
        val sampleAt = { frame: Long, channel: Int ->
            if (frame < chunkStart) lastFrame[channel] else pcm[((frame - chunkStart) * channelCount + channel).toInt()]
        }
        // No more frames than play until a frame past the chunk
        val output = ShortArray((((chunkEnd - chunkStart + 1) * targetRate / sourceRate + 1) * channelCount).toInt())
        var outputSize = 0
        while (true) {
            // Where the output frame plays among the source frames: at or after frameBefore
            val position = outputFrameCount * sourceRate
            val frameBefore = position / targetRate
            val fraction = (position % targetRate).toDouble() / targetRate
            val lastNeededFrame = if (fraction == 0.0) frameBefore else frameBefore + 1
            if (lastNeededFrame >= chunkEnd) {
                break
            }
            for (channel in 0 until channelCount) {
                val before = sampleAt(frameBefore, channel)
                val sample = if (fraction == 0.0) before.toDouble() else before + (sampleAt(frameBefore + 1, channel) - before) * fraction
                output[outputSize++] = Math.round(sample).toShort()
            }
            outputFrameCount++
        }
        if (pcm.isNotEmpty()) {
            lastFrame = pcm.copyOfRange(pcm.size - channelCount, pcm.size)
        }
        sourceFrameCount = chunkEnd
        return output.copyOf(outputSize)
    }
}

/**
 * @param pcm Interleaved little-endian 16-bit PCM
 */
internal fun pcmSamplesOf(pcm: ByteArray): ShortArray {
    val samples = ShortArray(pcm.size / Short.SIZE_BYTES)
    ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
    return samples
}

/**
 * @param samples Whole frames of [channelCount] interleaved channels
 * @return The frames in stereo: mono on both channels, and of more channels the first two, as
 * [WavWriter] keeps them
 */
internal fun stereoOf(samples: ShortArray, channelCount: Int): ShortArray {
    if (channelCount == MIX_CHANNEL_COUNT) {
        return samples
    }
    val frameCount = samples.size / channelCount
    return ShortArray(frameCount * MIX_CHANNEL_COUNT) { index ->
        val channel = minOf(index % MIX_CHANNEL_COUNT, channelCount - 1)
        samples[index / MIX_CHANNEL_COUNT * channelCount + channel]
    }
}
