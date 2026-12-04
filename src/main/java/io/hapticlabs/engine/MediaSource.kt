package io.hapticlabs.engine

import android.net.Uri
import java.io.File

/**
 * Media that a haptic file links to.
 */
internal sealed interface MediaSource {
    /** Media streamed from an http(s) URL. */
    data class Url(val url: String) : MediaSource
}

/**
 * A haptic file or media file, in the app's assets or the filesystem.
 */
internal sealed interface FileLocation : MediaSource {
    /** @param path Relative to the assets directory */
    data class Asset(val path: String) : FileLocation

    data class FileSystem(val file: File) : FileLocation
}

/**
 * @param path An absolute path in the filesystem, or a path in the assets directory
 */
internal fun fileLocationOf(path: String): FileLocation =
    if (File(path).isAbsolute) {
        FileLocation.FileSystem(File(path))
    } else {
        FileLocation.Asset(File(path).normalize().path)
    }

/**
 * @param link An http(s) URL, a file URI, an absolute path in the filesystem, or a path relative
 * to the directory of [fileLocation]
 * @return The media [link] points to, or null if it's none of the above
 */
internal fun mediaSourceOf(link: String, fileLocation: FileLocation): MediaSource? {
    val uri = Uri.parse(link)
    return when (uri.scheme?.lowercase()) {
        "http", "https" -> MediaSource.Url(link)
        "file" -> uri.path?.let { FileLocation.FileSystem(File(it)) }
        null -> when {
            link.isEmpty() -> null
            File(link).isAbsolute -> FileLocation.FileSystem(File(link))
            else -> fileLocation.sibling(link)
        }

        else -> null
    }
}

/**
 * @return Whether [link] is one that [mediaSourceOf] finds media for
 */
internal fun isSupportedLink(link: String): Boolean = mediaSourceOf(link, FileLocation.Asset("")) != null

/**
 * Media that a haptic file links to, with the volume its audio plays at.
 */
internal data class LinkedMedia(val source: MediaSource, val volume: Float)

/**
 * Like [mediaSourceOf], and reads the volume from the [VOLUME_PARAMETER] of http(s) URLs and file
 * URIs. Paths play at [FULL_VOLUME], as they may contain a "?".
 */
internal fun linkedMediaOf(link: String, fileLocation: FileLocation): LinkedMedia? {
    return when (Uri.parse(link).scheme?.lowercase()) {
        "http", "https", "file" -> {
            val (linkWithoutVolume, volume) = splitVolume(link)
            mediaSourceOf(linkWithoutVolume, fileLocation)?.let { LinkedMedia(it, volume) }
        }

        else -> mediaSourceOf(link, fileLocation)?.let { LinkedMedia(it, FULL_VOLUME) }
    }
}

/**
 * @return Where [media] is, as an http(s) URL, an absolute path in the filesystem or a path in the
 * assets directory, like the paths of haptic files
 */
internal fun pathOf(media: MediaSource): String = when (media) {
    is MediaSource.Url -> media.url
    is FileLocation.Asset -> media.path
    is FileLocation.FileSystem -> media.file.absolutePath
}

/**
 * @return The file at [relativePath] from the directory of this one
 */
internal fun FileLocation.sibling(relativePath: String): FileLocation = when (this) {
    is FileLocation.Asset -> FileLocation.Asset(File(File(path).parentFile, relativePath).normalize().path)
    is FileLocation.FileSystem -> FileLocation.FileSystem(File(file.parentFile, relativePath).normalize())
}
