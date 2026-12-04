package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class RenderCacheTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun rendersOnceThenReusesTheFile() {
        val cache = RenderCache(temporaryFolder.root, 1)
        var renderCount = 0
        val render = { file: File ->
            renderCount++
            file.writeText("rendered")
        }

        val first = cache.getOrRender("a.ogg", render)
        val second = RenderCache(temporaryFolder.root, 1).getOrRender("a.ogg", render)

        assertEquals(1, renderCount)
        assertEquals(first, second)
        assertEquals("rendered", second.readText())
    }

    @Test
    fun keepsNothingOfFailedRenders() {
        val cache = RenderCache(temporaryFolder.root, 1)

        val failure = runCatching {
            cache.getOrRender("a.ogg") { file ->
                file.writeText("partial")
                throw IOException("Stream broke off")
            }
        }

        assertTrue(failure.exceptionOrNull() is IOException)
        assertEquals(emptyList<String>(), File(temporaryFolder.root, "v1").list()?.toList())
        assertEquals("retried", cache.getOrRender("a.ogg") { it.writeText("retried") }.readText())
    }

    @Test
    fun dropsOtherVersionsAndPartialFilesOfKilledRenderers() {
        val oldVersionFile = temporaryFolder.newFolder("v0").resolve("a.ogg").apply { writeText("old") }
        val currentDirectory = temporaryFolder.newFolder("v1")
        val cachedFile = currentDirectory.resolve("a.ogg").apply { writeText("cached") }
        val abandonedPartialFile = currentDirectory.resolve("b.ogg123.partial").apply {
            writeText("abandoned")
            setLastModified(System.currentTimeMillis() - 2 * 60 * 60 * 1000)
        }
        val renderingPartialFile = currentDirectory.resolve("c.ogg456.partial").apply { writeText("rendering") }

        RenderCache(temporaryFolder.root, 1).dropStaleFiles()

        assertFalse(oldVersionFile.exists())
        assertTrue(cachedFile.exists())
        assertFalse(abandonedPartialFile.exists())
        assertTrue(renderingPartialFile.exists())
    }

    @Test
    fun clearDeletesAllFiles() {
        val cache = RenderCache(temporaryFolder.root, 1)
        val file = cache.getOrRender("a.ogg") { it.writeText("rendered") }

        cache.clear()

        assertFalse(file.exists())
    }
}
