package io.hapticlabs.engine.video

import io.hapticlabs.engine.PlaybackStart

/**
 * Something that plays along with playbacks of haptic files, such as a [HapticVideoView].
 */
interface PlaysAlong {
    /**
     * How long it plays, in milliseconds of its media, such as the length of a video, once that's
     * known. Null while it isn't, and by default
     */
    val durationMillis: Long?
        get() = null

    /**
     * Plays from where the playback that started at [start] is, and on along with it, in place of
     * what it played along with before.
     */
    fun playAlong(start: PlaybackStart)

    /**
     * Stops playing along and goes back to the start.
     */
    fun rewind()
}

/**
 * Plays its members along with the latest playback passed to [playAlong], such as the views that
 * show the video of the playbacks that show one. A member added while that playback plays joins it
 * from where it is.
 *
 * Call it from the main thread.
 */
class PlayAlongGroup {
    /** A playback that the members play along with */
    private class Playing(val start: PlaybackStart)

    private val members = LinkedHashSet<PlaysAlong>()
    private var playing: Playing? = null

    /**
     * Adds [member], which the group keeps until [remove].
     */
    fun add(member: PlaysAlong) {
        if (members.add(member)) {
            playing?.let { member.playAlong(it.start) }
        }
    }

    fun remove(member: PlaysAlong) {
        members.remove(member)
    }

    /**
     * Plays the members along with the playback that started at [start], such as from
     * `HapticPlayer.play`'s `startCallback`.
     *
     * @return What rewinds the members once that playback ended, unless a later one started
     * meanwhile
     */
    fun playAlong(start: PlaybackStart): () -> Unit {
        val playing = Playing(start)
        this.playing = playing
        members.forEach { it.playAlong(start) }
        return {
            if (this.playing === playing) {
                this.playing = null
                members.forEach { it.rewind() }
            }
        }
    }
}
