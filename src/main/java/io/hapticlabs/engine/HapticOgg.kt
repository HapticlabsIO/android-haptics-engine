package io.hapticlabs.engine

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The sample rate of haptic OGGs, that of the haptics */
private const val OGG_SAMPLE_RATE = 48000

/** Left and right audio, then the haptics, as Android expects haptic channels after the audio */
private const val OGG_CHANNEL_COUNT = 3

private const val OGG_QUALITY = 0.4f

/** ANDROID_HAPTIC tells Android how many of the last channels are haptics */
private val OGG_COMMENTS = listOf("ENCODER=hapticlabs.io", "ANDROID_HAPTIC=1")

private const val FULL_SCALE_PCM = 32768f
private const val FRAMES_PER_WRITE = 1024

/**
 * Writes an OGG for haptic support level 3, which Android plays with haptics: Vorbis with stereo
 * audio and, after it, a channel of haptics.
 *
 * Blocks until the OGG is complete, so call it off the main thread.
 *
 * @param haptics What plays in the haptic channel
 * @param hapticsSampleCount How many samples of [haptics] play. The OGG lasts that long at least
 * @param audioTrack The audio to include, or null for haptics only. It's decoded to its end, but
 * left open
 * @param volume From 0 to [FULL_VOLUME], what the audio is scaled by
 * @param audioDurationScale What the duration of the audio is multiplied with, keeping its pitch,
 * such as 2 to play it half as fast
 * @throws java.io.IOException if the audio can't be read, or the OGG can't be written
 */
internal fun writeHapticOgg(
    oggFile: File,
    haptics: HapticSynth,
    hapticsSampleCount: Long,
    audioTrack: DecodedAudioTrack?,
    volume: Float = FULL_VOLUME,
    audioDurationScale: Float = 1f
) {
    OggVorbisWriter(oggFile, OGG_CHANNEL_COUNT, OGG_SAMPLE_RATE, OGG_QUALITY, OGG_COMMENTS).use { writer ->
        // Without audio, the haptics play next to silence
        val frames = HapticOggFrames(
            haptics,
            hapticsSampleCount,
            audioTrack?.sampleRate ?: OGG_SAMPLE_RATE,
            audioTrack?.channelCount ?: 1,
            writer::write
        )
        when {
            audioTrack == null -> {}
            audioDurationScale == 1f -> audioTrack.decodeInto { frames.pushAudio(it.scaledPcm(volume)) }
            else -> TimeStretcher(audioTrack.sampleRate, audioTrack.channelCount, audioDurationScale).use {
                audioTrack.decodeInto { pcm -> frames.pushAudio(it.stretch(pcm.scaledPcm(volume))) }
                frames.pushAudio(it.flush())
            }
        }
        frames.finish()
    }
}

/**
 * Assembles the frames of a haptic OGG: the audio pushed to it, resampled to 48 kHz stereo, next to
 * the first [hapticsSampleCount] samples of [haptics], after which the haptics are silent. Once the
 * audio is pushed, [finish] adds the haptics that last longer than it.
 *
 * Each frame of the audio plays until the next one is due.
 *
 * @param audioChannelCount Of which the first two play, a single one on both sides
 * @param write Takes frames of left and right audio and haptics, interleaved, from -1 to 1
 */
internal class HapticOggFrames(
    private val haptics: HapticSynth,
    private val hapticsSampleCount: Long,
    private val audioSampleRate: Int,
    private val audioChannelCount: Int,
    private val write: (FloatArray) -> Unit
) {
    private val buffer = FloatArray(FRAMES_PER_WRITE * OGG_CHANNEL_COUNT)
    private var bufferedFrameCount = 0
    private var frameCount = 0L

    /**
     * How far the audio pushed is ahead of the frames, in 1 / ([audioSampleRate] * 48000) s: audio
     * frames * 48000 - frames * [audioSampleRate]. Kept as this difference, which stays within the
     * sample rates, as the products grow large
     */
    private var audioLead = 0L

    /**
     * @param pcm Whole frames of interleaved little-endian 16-bit PCM
     */
    fun pushAudio(pcm: ByteArray) {
        val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        while (samples.remaining() >= audioChannelCount) {
            val frameStart = samples.position()
            val left = samples.get(frameStart) / FULL_SCALE_PCM
            val right = if (audioChannelCount > 1) samples.get(frameStart + 1) / FULL_SCALE_PCM else left
            samples.position(frameStart + audioChannelCount)
            audioLead += OGG_SAMPLE_RATE
            while (audioLead > 0) {
                append(left, right)
                audioLead -= audioSampleRate
            }
        }
        flush()
    }

    /**
     * Adds the haptics that last longer than the audio, and writes the frames that are left.
     */
    fun finish() {
        while (frameCount < hapticsSampleCount) {
            append(0f, 0f)
        }
        flush()
    }

    private fun append(left: Float, right: Float) {
        val offset = bufferedFrameCount * OGG_CHANNEL_COUNT
        buffer[offset] = left
        buffer[offset + 1] = right
        buffer[offset + 2] = if (frameCount < hapticsSampleCount) haptics.nextSample() else 0f
        frameCount++
        bufferedFrameCount++
        if (bufferedFrameCount == FRAMES_PER_WRITE) {
            flush()
        }
    }

    private fun flush() {
        if (bufferedFrameCount > 0) {
            write(buffer.copyOf(bufferedFrameCount * OGG_CHANNEL_COUNT))
            bufferedFrameCount = 0
        }
    }
}
