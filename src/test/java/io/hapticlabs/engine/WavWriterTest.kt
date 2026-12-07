package io.hapticlabs.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavWriterTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun pcmOf(vararg samples: Int): ByteArray {
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buffer.putShort(it.toShort()) }
        return buffer.array()
    }

    private fun write(pcmChannelCount: Int, vararg chunks: ByteArray): ByteBuffer {
        val file = File(temporaryFolder.root, "audio.wav")
        WavWriter(file, 44100, pcmChannelCount).use { writer -> chunks.forEach { writer.write(it) } }
        return ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun ByteBuffer.ascii(offset: Int) = String(array(), offset, 4, Charsets.US_ASCII)

    private fun ByteBuffer.data(): ByteArray = array().copyOfRange(44, capacity())

    @Test
    fun writesAPcmWavHeader() {
        val wav = write(2, pcmOf(1, 2), pcmOf(3, 4))

        assertEquals("RIFF", wav.ascii(0))
        assertEquals(36 + 8, wav.getInt(4))
        assertEquals("WAVE", wav.ascii(8))
        assertEquals("fmt ", wav.ascii(12))
        assertEquals(16, wav.getInt(16))
        assertEquals(1, wav.getShort(20).toInt())
        assertEquals(2, wav.getShort(22).toInt())
        assertEquals(44100, wav.getInt(24))
        assertEquals(44100 * 4, wav.getInt(28))
        assertEquals(4, wav.getShort(32).toInt())
        assertEquals(16, wav.getShort(34).toInt())
        assertEquals("data", wav.ascii(36))
        assertEquals(8, wav.getInt(40))
        assertArrayEquals(pcmOf(1, 2, 3, 4), wav.data())
    }

    @Test
    fun keepsTheFirstTwoChannels() {
        val wav = write(3, pcmOf(1, 2, 3, 4, 5, 6))

        assertEquals(2, wav.getShort(22).toInt())
        assertEquals(8, wav.getInt(40))
        assertArrayEquals(pcmOf(1, 2, 4, 5), wav.data())
    }

    @Test
    fun keepsMonoAsIs() {
        val wav = write(1, pcmOf(7, 8))

        assertEquals(1, wav.getShort(22).toInt())
        assertEquals(44100 * 2, wav.getInt(28))
        assertArrayEquals(pcmOf(7, 8), wav.data())
    }
}
