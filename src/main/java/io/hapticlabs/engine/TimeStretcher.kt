package io.hapticlabs.engine

/**
 * Stretches interleaved 16-bit PCM in time, keeping its pitch, with Sonic, which Android's
 * MediaPlayer stretches audio with too.
 *
 * Pass the PCM through [stretch], then take the rest with [flush], then [close] it.
 */
internal class TimeStretcher(
    sampleRate: Int,
    private val channelCount: Int,
    /** What to multiply the duration of the PCM with, such as 2 to play it half as fast */
    durationScale: Float
) : AutoCloseable {
    private var pointerToStream = newStream(sampleRate, channelCount, 1 / durationScale)

    companion object {
        init {
            System.loadLibrary("hapticsengine")
        }
    }

    /**
     * @param pcm Whole frames of PCM, in native byte order
     * @return The stretched PCM that's ready so far
     */
    fun stretch(pcm: ByteArray): ByteArray {
        require(pcm.size % (channelCount * Short.SIZE_BYTES) == 0) { "Not whole frames: ${pcm.size} bytes" }
        return stretch(pointerToStream, pcm)
    }

    /**
     * @return The rest of the stretched PCM
     */
    fun flush(): ByteArray = flush(pointerToStream)

    override fun close() {
        if (pointerToStream != 0L) {
            deleteStream(pointerToStream)
            pointerToStream = 0L
        }
    }

    /**
     * @throws OutOfMemoryError if the stream can't be allocated
     */
    private external fun newStream(sampleRate: Int, channelCount: Int, speed: Float): Long

    private external fun deleteStream(pointer: Long)

    /**
     * @throws OutOfMemoryError if [pcm] can't be buffered
     */
    private external fun stretch(pointer: Long, pcm: ByteArray): ByteArray

    /**
     * @throws OutOfMemoryError if the rest can't be buffered
     */
    private external fun flush(pointer: Long): ByteArray
}
