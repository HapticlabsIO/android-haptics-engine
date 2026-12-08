package io.hapticlabs.engine.video

import io.hapticlabs.engine.PlaybackStart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopingPlaybackTest {
    private class Member : PlaysAlong {
        override var durationMillis: Long? = null
        val starts = mutableListOf<Long>()

        override fun playAlong(start: PlaybackStart) {
            starts.add(start.uptimeMillis)
        }

        override fun rewind() {}
    }

    private class Round(
        val seekMillis: Long,
        val startCallback: (PlaybackStart) -> Unit,
        val completionCallback: () -> Unit
    ) {
        var isAborted = false
    }

    private class Scheduled(val atUptimeMillis: Long, val action: () -> Unit) {
        var isCancelled = false
    }

    private val member = Member()
    private val rounds = mutableListOf<Round>()
    private val scheduled = mutableListOf<Scheduled>()
    private val starts = mutableListOf<Long>()
    private var nowMillis = 100_000L
    private var completions = 0

    /** Plays the rounds that [playRound] plays, by default those of [rounds] */
    private fun loop(
        playRound: (Long, (PlaybackStart) -> Unit, () -> Unit) -> () -> Unit = ::playRound
    ) = LoopingPlayback(
        member,
        nowMillis = { nowMillis },
        schedule = { atUptimeMillis, action ->
            val entry = Scheduled(atUptimeMillis, action)
            scheduled.add(entry)
            return@LoopingPlayback { entry.isCancelled = true }
        },
        playRound = playRound,
        startCallback = { starts.add(it.uptimeMillis) },
        completionCallback = { completions++ }
    )

    private fun playRound(
        seekMillis: Long,
        startCallback: (PlaybackStart) -> Unit,
        completionCallback: () -> Unit
    ): () -> Unit {
        val round = Round(seekMillis, startCallback, completionCallback)
        rounds.add(round)
        return {
            round.isAborted = true
            completionCallback()
        }
    }

    /** Starts the last round at [uptimeMillis], and completes it [durationMillis] later */
    private fun playLastRound(uptimeMillis: Long, durationMillis: Long, mediaSpeed: Double = 1.0) {
        val round = rounds.last()
        round.startCallback(PlaybackStart(uptimeMillis, mediaSpeed))
        nowMillis = uptimeMillis + round.seekMillis + durationMillis
        round.completionCallback()
    }

    /** Runs what's scheduled up to [uptimeMillis], unless it's cancelled */
    private fun advanceTo(uptimeMillis: Long) {
        nowMillis = uptimeMillis
        scheduled.filter { it.atUptimeMillis <= uptimeMillis && !it.isCancelled }.forEach {
            scheduled.remove(it)
            it.action()
        }
    }

    @Test
    fun playsTheFirstRoundFromTheSeekAndTheOthersFromTheStart() {
        loop().play(2000)
        playLastRound(98_000, 1000)
        playLastRound(101_000, 1000)

        assertEquals(listOf(2000L, 0L, 0L), rounds.map { it.seekMillis })
    }

    @Test
    fun playsTheMemberAlongWithEachRound() {
        loop().play(0)
        playLastRound(100_000, 1000)
        playLastRound(101_000, 1000)

        assertEquals(listOf(100_000L, 101_000L), member.starts)
        assertEquals(listOf(100_000L, 101_000L), starts)
    }

    @Test
    fun playsTheNextRoundAtOnce_ifTheMemberEndedBeforeThePlayback() {
        member.durationMillis = 500
        loop().play(0)

        playLastRound(100_000, 1000)

        assertEquals(2, rounds.size)
    }

    @Test
    fun playsTheNextRoundOnceTheMemberEnded_ifItEndsAfterThePlayback() {
        member.durationMillis = 1200
        loop().play(0)

        playLastRound(100_000, 1000)
        advanceTo(101_199)
        assertEquals(1, rounds.size)
        advanceTo(101_200)

        assertEquals(2, rounds.size)
        assertEquals(0L, rounds.last().seekMillis)
    }

    @Test
    fun measuresTheMemberFromWhereTheSoughtRoundWouldHaveStarted() {
        member.durationMillis = 1500
        loop().play(1000)

        // Started at 100 000 had it not been sought past, so the member ended at 101 500
        playLastRound(100_000, 1000)

        assertEquals(2, rounds.size)
    }

    @Test
    fun measuresTheMemberInTheTimeOfItsMedia() {
        member.durationMillis = 1500
        loop().play(0)

        // The media plays twice as fast, so the member ended at 100 750
        playLastRound(100_000, 1000, mediaSpeed = 2.0)

        assertEquals(2, rounds.size)
    }

    @Test
    fun waitsBetweenRoundsInWhichNothingPlays() {
        loop().play(0)

        playLastRound(100_000, 0)
        assertEquals(1, rounds.size)
        advanceTo(100_000 + LoopingPlayback.MIN_ROUND_MILLIS)

        assertEquals(2, rounds.size)
    }

    @Test
    fun playsTheNextRoundOnce_forARoundThatCompletesAtOnce() {
        var completesAtOnce = true
        val loop = loop { seekMillis, startCallback, completionCallback ->
            val abort = playRound(seekMillis, startCallback, completionCallback)
            if (completesAtOnce) {
                completesAtOnce = false
                startCallback(PlaybackStart(99_000, 1.0))
                completionCallback()
            }
            abort
        }

        loop.play(0)
        loop.abort()

        assertEquals(listOf(false, true), rounds.map { it.isAborted })
        assertEquals(1, completions)
    }

    @Test
    fun abortingAbortsTheRoundAndCompletesOnce() {
        val loop = loop()
        loop.play(0)
        rounds.last().startCallback(PlaybackStart(100_000, 1.0))

        loop.abort()
        loop.abort()

        assertTrue(rounds.single().isAborted)
        assertEquals(1, completions)
    }

    @Test
    fun abortingWhileWaitingForTheMemberPlaysNoMoreRounds() {
        member.durationMillis = 1200
        val loop = loop()
        loop.play(0)
        playLastRound(100_000, 1000)

        loop.abort()
        advanceTo(102_000)

        assertEquals(1, rounds.size)
        assertEquals(1, completions)
    }

    @Test
    fun leavesTheMemberAsItIs_onceAborted() {
        val loop = loop()
        loop.play(0)
        rounds.last().startCallback(PlaybackStart(100_000, 1.0))

        loop.abort()

        assertEquals(listOf(100_000L), member.starts)
    }
}
