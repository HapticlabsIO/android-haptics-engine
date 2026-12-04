package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackStartTest {
    @Test
    fun isAtTheTimeSinceItsStartInTheMedia() {
        assertEquals(250L, PlaybackStart(uptimeMillis = 1000, mediaSpeed = 1.0).mediaPositionMillis(1250))
    }

    @Test
    fun movesThroughTheMediaAsFastAsTheMediaPlays() {
        assertEquals(500L, PlaybackStart(uptimeMillis = 1000, mediaSpeed = 2.0).mediaPositionMillis(1250))
    }

    @Test
    fun isBeforeTheMediaBeforeItsStart() {
        assertEquals(-100L, PlaybackStart(uptimeMillis = 1000, mediaSpeed = 1.0).mediaPositionMillis(900))
    }
}
