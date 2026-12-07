package io.hapticlabs.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MediaVolumeTest {
    private fun pcmOf(vararg samples: Int): ByteArray {
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buffer.putShort(it.toShort()) }
        return buffer.array()
    }

    @Test
    fun readsTheVolumeAndRemovesItFromTheLink() {
        assertEquals(
            LinkWithVolume("https://example.com/media.mp4", 0.5f),
            splitVolume("https://example.com/media.mp4?hl_volume=0.5")
        )
    }

    @Test
    fun keepsOtherParametersAndTheFragmentInOrder() {
        assertEquals(
            LinkWithVolume("https://example.com/media.mp4?a=1&b=2#t=3", 0.25f),
            splitVolume("https://example.com/media.mp4?a=1&hl_volume=0.25&b=2#t=3")
        )
        assertEquals(
            LinkWithVolume("https://example.com/media.mp4#t=3", 0f),
            splitVolume("https://example.com/media.mp4?hl_volume=0#t=3")
        )
    }

    @Test
    fun readsTheFirstOfSeveralVolumesAndRemovesAll() {
        assertEquals(
            LinkWithVolume("https://example.com/media.mp4", 0.2f),
            splitVolume("https://example.com/media.mp4?hl_volume=0.2&hl_volume=0.8")
        )
    }

    @Test
    fun leavesLinksWithoutVolumeAsTheyAre() {
        val links = listOf(
            "https://example.com/media.mp4",
            "https://example.com/media.mp4?a=1",
            "https://example.com/media.mp4?a=1#hl_volume=0.5",
            "https://example.com/media.mp4?not_hl_volume=0.5",
            "https://example.com/media.mp4?hl_volume_2=0.5",
            "https://example.com/hl_volume=0.5.mp4"
        )

        links.forEach { assertEquals(LinkWithVolume(it, FULL_VOLUME), splitVolume(it)) }
    }

    @Test
    fun clampsVolumesToTheRangeFromSilenceToFullVolume() {
        assertEquals(FULL_VOLUME, splitVolume("https://example.com/a.mp4?hl_volume=7").volume)
        assertEquals(0f, splitVolume("https://example.com/a.mp4?hl_volume=-1").volume)
    }

    @Test
    fun playsAtFullVolumeForVolumesThatAreNotNumbers() {
        listOf("", "loud", "NaN", "Infinity", "-Infinity").forEach {
            assertEquals(
                LinkWithVolume("https://example.com/a.mp4", FULL_VOLUME),
                splitVolume("https://example.com/a.mp4?hl_volume=$it")
            )
        }
        assertEquals(
            LinkWithVolume("https://example.com/a.mp4", FULL_VOLUME),
            splitVolume("https://example.com/a.mp4?hl_volume")
        )
    }

    @Test
    fun scalesEachSampleOfPcm() {
        // 16383.5 rounds up
        assertArrayEquals(pcmOf(500, -250, 0, 16384), pcmOf(1000, -500, 0, 32767).scaledPcm(0.5f))
    }

    @Test
    fun silencesPcmAtVolume0() {
        assertArrayEquals(pcmOf(0, 0, 0), pcmOf(1000, -32768, 32767).scaledPcm(0f))
    }

    @Test
    fun passesPcmAtFullVolumeOn() {
        val pcm = pcmOf(1000, -500)

        assertSame(pcm, pcm.scaledPcm(FULL_VOLUME))
    }
}
