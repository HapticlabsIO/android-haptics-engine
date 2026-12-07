package io.hapticlabs.engine

import android.os.VibrationEffect
import java.io.IOException

/**
 * A haptic file that a [HapticFormat] decodes.
 */
interface HapticSource {
    /** The content of the file */
    val bytes: ByteArray

    /**
     * Reads a file that the haptic file refers to.
     *
     * @param relativePath The path of the file, relative to the directory of the haptic file, in the
     * assets or the filesystem like the haptic file
     * @throws IOException if the file can't be read
     */
    @Throws(IOException::class)
    fun readSibling(relativePath: String): ByteArray
}

/**
 * A format of haptic files, which a [HapticPlayer] plays files of.
 *
 * A player keeps what it loaded by its format, so use one instance for all files of a format.
 */
interface HapticFormat {
    /** What the format is called in logs, such as ".ahap" */
    val name: String

    /**
     * Decodes a haptic file into what plays. Called off the main thread.
     *
     * @throws Exception if the file can't be decoded
     */
    fun decode(source: HapticSource): HapticContent
}

/**
 * Media whose audio plays along with haptics.
 */
class MediaClip @JvmOverloads constructor(
    /**
     * Where the media is: an http(s) URL, a file URI, an absolute path in the filesystem, or a path
     * relative to the directory of the haptic file. An http(s) URL or a file URI may set a volume in
     * its `hl_volume` query parameter, which [volume] multiplies
     */
    val link: String,
    /** When the media starts, in milliseconds since the start of the haptics */
    val startMillis: Long = 0,
    /** How long the media plays before it's cut off, in milliseconds. Null to play all of it */
    val durationMillis: Long? = null,
    /** The volume of the media's audio, from 0 for silence to 1 for the audio as it is */
    val volume: Float = 1f
) {
    init {
        require(startMillis >= 0) { "startMillis must not be negative: $startMillis" }
        require(durationMillis == null || durationMillis >= 0) { "durationMillis must not be negative: $durationMillis" }
        require(volume in 0f..1f) { "volume must be from 0 to 1: $volume" }
    }
}

/**
 * Haptics that repeat until their playback is aborted, after those of the [HapticContent] they
 * belong to.
 */
class HapticLoop @JvmOverloads constructor(
    /** When the first cycle starts, in milliseconds since the start of the content */
    val startMillis: Long,
    /** How long a cycle lasts, in milliseconds. More than 0. Haptics that last longer are cut off there */
    val cycleMillis: Long,
    /** The vibrations of a cycle, mixed together */
    val layers: List<Layer>,
    /** The pulses of a cycle */
    val pulses: List<HapticPulse> = emptyList(),
    /** The device effects of a cycle, at times since its start */
    val deviceEffects: List<DeviceEffect> = emptyList()
) {
    init {
        require(startMillis >= 0) { "startMillis must not be negative: $startMillis" }
        require(cycleMillis > 0) { "cycleMillis must be more than 0: $cycleMillis" }
    }
}

/**
 * What a haptic file plays.
 */
class HapticContent @JvmOverloads constructor(
    /** The vibrations, mixed together */
    val layers: List<Layer>,
    /** Pulses that play among the [layers] */
    val pulses: List<HapticPulse> = emptyList(),
    /** Device effects that play among the [layers] */
    val deviceEffects: List<DeviceEffect> = emptyList(),
    /** The media whose audio plays along, each from its start time */
    val media: List<MediaClip> = emptyList(),
    /** What repeats after the haptics until the playback is aborted. Null to play once */
    val loop: HapticLoop? = null,
    /**
     * All of the haptics, [loop] included, as one effect that the device plays as it defines it,
     * such as Android parses from a file. Levels 1, 2 and 4 play it instead of the rest of the
     * haptics while the playback is unscaled, from the start and the only one playing, unless
     * they're below the device's level. The rest of the haptics still sets how long the playback
     * lasts. Null to always play the rest
     */
    val nativeEffect: VibrationEffect? = null
)
