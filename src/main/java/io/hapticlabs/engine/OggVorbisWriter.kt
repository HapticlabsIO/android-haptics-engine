package io.hapticlabs.engine

import java.io.File
import java.io.IOException

/**
 * Encodes frames of floating-point samples into an OGG Vorbis file, with libvorbis.
 *
 * Constructing it, [write] and [close] throw [IOException] if the file can't be written.
 *
 * @param comments Vorbis comments, each as `TAG=value`
 */
internal class OggVorbisWriter(
    file: File,
    private val channelCount: Int,
    sampleRate: Int,
    quality: Float,
    comments: List<String>
) : AutoCloseable {
    private var pointer = open(file.absolutePath, channelCount, sampleRate, quality, comments.toTypedArray())

    /**
     * @param frames Whole frames, their samples interleaved, from -1 to 1
     */
    fun write(frames: FloatArray) {
        require(frames.size % channelCount == 0) { "Not whole frames: ${frames.size} samples" }
        check(pointer != 0L) { "Already closed" }
        // An empty write would end the Vorbis stream
        if (frames.isNotEmpty()) {
            write(pointer, frames)
        }
    }

    /**
     * Ends the stream and closes the file.
     */
    override fun close() {
        if (pointer != 0L) {
            val closing = pointer
            pointer = 0L
            close(closing)
        }
    }

    @Throws(IOException::class)
    private external fun open(path: String, channelCount: Int, sampleRate: Int, quality: Float, comments: Array<String>): Long

    @Throws(IOException::class)
    private external fun write(pointer: Long, frames: FloatArray)

    /**
     * Frees the writer even if it throws.
     */
    @Throws(IOException::class)
    private external fun close(pointer: Long)

    private companion object {
        init {
            System.loadLibrary("hapticsengine")
        }
    }
}
