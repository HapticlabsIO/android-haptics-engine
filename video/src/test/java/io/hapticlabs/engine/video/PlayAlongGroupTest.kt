package io.hapticlabs.engine.video

import io.hapticlabs.engine.PlaybackStart
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayAlongGroupTest {
    private class Member : PlaysAlong {
        val calls = mutableListOf<String>()

        override fun playAlong(start: PlaybackStart) {
            calls.add("playAlong ${start.uptimeMillis}")
        }

        override fun rewind() {
            calls.add("rewind")
        }
    }

    private val group = PlayAlongGroup()
    private val member = Member()

    @Test
    fun playsMembersAlongWithPlaybacks() {
        group.add(member)

        group.playAlong(PlaybackStart(1, 1.0))

        assertEquals(listOf("playAlong 1"), member.calls)
    }

    @Test
    fun rewindsMembersOnceThePlaybackEnded() {
        group.add(member)
        val end = group.playAlong(PlaybackStart(1, 1.0))

        end()

        assertEquals(listOf("playAlong 1", "rewind"), member.calls)
    }

    @Test
    fun keepsPlayingAlongWithALaterPlaybackWhenAnEarlierOneEnds() {
        group.add(member)
        val endEarlier = group.playAlong(PlaybackStart(1, 1.0))
        group.playAlong(PlaybackStart(2, 1.0))

        endEarlier()

        assertEquals(listOf("playAlong 1", "playAlong 2"), member.calls)
    }

    @Test
    fun joinsMembersAddedWhileAPlaybackPlays() {
        group.playAlong(PlaybackStart(1, 1.0))

        group.add(member)

        assertEquals(listOf("playAlong 1"), member.calls)
    }

    @Test
    fun leavesMembersAddedAfterThePlaybackEndedAtTheStart() {
        group.playAlong(PlaybackStart(1, 1.0))()

        group.add(member)

        assertEquals(emptyList<String>(), member.calls)
    }

    @Test
    fun addsMembersOnce() {
        group.add(member)
        group.add(member)

        group.playAlong(PlaybackStart(1, 1.0))

        assertEquals(listOf("playAlong 1"), member.calls)
    }

    @Test
    fun leavesRemovedMembersAlone() {
        group.add(member)
        group.remove(member)

        group.playAlong(PlaybackStart(1, 1.0))

        assertEquals(emptyList<String>(), member.calls)
    }
}
