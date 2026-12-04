package io.hapticlabs.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MediaSourceTest {
    private val assetFile = FileLocation.Asset("haptics/effect.ahap")
    private val fileSystemFile = FileLocation.FileSystem(File("/data/haptics/effect.ahap"))

    @Test
    fun locatesHabsByAbsolutePathsInTheFilesystem() {
        assertEquals(fileSystemFile, fileLocationOf("/data/haptics/effect.ahap"))
    }

    @Test
    fun locatesHabsByRelativePathsInTheAssets() {
        assertEquals(assetFile, fileLocationOf("./haptics/effect.ahap"))
    }

    @Test
    fun streamsHttpUrls() {
        val url = "HTTPS://example.com/media.mp4"

        assertEquals(MediaSource.Url(url), mediaSourceOf(url, assetFile))
    }

    @Test
    fun readsFileUrisFromTheFilesystem() {
        assertEquals(
            FileLocation.FileSystem(File("/sdcard/my media.mp4")),
            mediaSourceOf("file:///sdcard/my%20media.mp4", assetFile)
        )
    }

    @Test
    fun readsAbsolutePathsFromTheFilesystem() {
        assertEquals(
            FileLocation.FileSystem(File("/sdcard/media.mp4")),
            mediaSourceOf("/sdcard/media.mp4", assetFile)
        )
    }

    @Test
    fun resolvesRelativePathsAgainstTheDirectoryOfHabsInTheAssets() {
        assertEquals(FileLocation.Asset("haptics/media.mp4"), mediaSourceOf("media.mp4", assetFile))
        assertEquals(FileLocation.Asset("media/clip.mp4"), mediaSourceOf("../media/clip.mp4", assetFile))
        assertEquals(FileLocation.Asset("media.mp4"), mediaSourceOf("media.mp4", FileLocation.Asset("effect.ahap")))
    }

    @Test
    fun resolvesRelativePathsAgainstTheDirectoryOfHabsInTheFilesystem() {
        assertEquals(FileLocation.FileSystem(File("/data/haptics/media.mp4")), mediaSourceOf("media.mp4", fileSystemFile))
        assertEquals(
            FileLocation.FileSystem(File("/data/media/clip.mp4")),
            mediaSourceOf("../media/clip.mp4", fileSystemFile)
        )
    }

    @Test
    fun readsTheVolumeOfHttpUrlsAndFileUrisFromTheirQuery() {
        assertEquals(
            LinkedMedia(MediaSource.Url("https://example.com/media.mp4?a=1"), 0.5f),
            linkedMediaOf("https://example.com/media.mp4?a=1&hl_volume=0.5", assetFile)
        )
        assertEquals(
            LinkedMedia(FileLocation.FileSystem(File("/sdcard/my media.mp4")), 0.25f),
            linkedMediaOf("file:///sdcard/my%20media.mp4?hl_volume=0.25", assetFile)
        )
    }

    @Test
    fun playsMediaWithoutVolumeAtFullVolume() {
        assertEquals(
            LinkedMedia(MediaSource.Url("https://example.com/media.mp4"), FULL_VOLUME),
            linkedMediaOf("https://example.com/media.mp4", assetFile)
        )
    }

    @Test
    fun readsNoVolumeFromPaths() {
        assertEquals(
            LinkedMedia(FileLocation.FileSystem(File("/sdcard/media.mp4?hl_volume=0.5")), FULL_VOLUME),
            linkedMediaOf("/sdcard/media.mp4?hl_volume=0.5", assetFile)
        )
        assertEquals(
            LinkedMedia(FileLocation.Asset("haptics/media.mp4?hl_volume=0.5"), FULL_VOLUME),
            linkedMediaOf("media.mp4?hl_volume=0.5", assetFile)
        )
    }

    @Test
    fun ignoresLinksWithVolumesThatAreNeitherUrlsNorPaths() {
        assertNull(linkedMediaOf("content://media/external/video/1?hl_volume=0.5", assetFile))
    }

    @Test
    fun ignoresLinksThatAreNeitherUrlsNorPaths() {
        assertNull(mediaSourceOf("content://media/external/video/1", assetFile))
        assertNull(mediaSourceOf("", assetFile))
    }
}
