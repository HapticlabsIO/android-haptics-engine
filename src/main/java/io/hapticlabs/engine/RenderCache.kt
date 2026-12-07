package io.hapticlabs.engine

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Files rendered from haptic files and their media, kept across app restarts.
 *
 * Name files after a hash of everything they're rendered from, so a cached file is never stale.
 *
 * @param rootDirectory Where to keep files. Nothing else may be kept in it
 * @param version The version of how files are rendered. Files of other versions are dropped
 */
internal class RenderCache(private val rootDirectory: File, version: Int) {
    private val directory = File(rootDirectory, "v$version")

    /**
     * Returns the file named [name], rendering it with [render] first unless it's cached.
     *
     * Blocks while rendering, so call it off the main thread.
     *
     * @param render Writes the file it's passed completely or throws. Only files it completes are
     * cached, even if the app is killed while rendering
     */
    fun getOrRender(name: String, render: (File) -> Unit): File {
        val file = File(directory, name)
        if (file.exists()) {
            return file
        }

        directory.mkdirs()
        val partialFile = File.createTempFile(name, PARTIAL_FILE_SUFFIX, directory)
        try {
            render(partialFile)
            // Another renderer may have finished the same file first
            if (!partialFile.renameTo(file) && !file.exists()) {
                throw IOException("Failed to move $partialFile to $file")
            }
        } finally {
            partialFile.delete()
        }
        return file
    }

    /**
     * Deletes files of other versions and files left partial by renderers that were killed.
     */
    fun dropStaleFiles() {
        rootDirectory.listFiles { file -> file != directory }?.forEach { it.deleteRecursively() }

        // Younger partial files may still be rendering
        val partialFileExpiry = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1)
        directory.listFiles { file ->
            file.name.endsWith(PARTIAL_FILE_SUFFIX) && file.lastModified() < partialFileExpiry
        }?.forEach { it.delete() }
    }

    /**
     * Deletes all cached files.
     */
    fun clear() {
        rootDirectory.deleteRecursively()
    }

    private companion object {
        const val PARTIAL_FILE_SUFFIX = ".partial"
    }
}
