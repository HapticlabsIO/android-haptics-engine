package io.hapticlabs.engine

import android.content.Context
import io.hapticlabs.hapticlabsplayer.core.HapticCapabilities

/**
 * Plays haptic files of a format on Android, with the media they link.
 *
 * The haptics mix the layers of a file, and those of files playing together, whichever player of
 * the app plays them. Media, such as a video's audio, plays along with the haptics, from where
 * [play] seeks to, see [MediaClip]. [play] scales the haptics, and stretches the media's audio
 * along with them.
 *
 * Playback is chosen by the haptic support level, the device's unless passed to [preload] and
 * [play]:
 * - 1 and 2: amplitude steps following the haptics' amplitude, plus the media's audio
 * - 3: an OGG with the haptics and the media's audio, rendered once and kept on disk
 * - 4: envelope effects following the haptics' amplitude and frequency, plus the media's audio.
 *   Where the vibrator plays none, or Android is older than 17, the haptics engine some Android
 *   builds ship in the OS plays them instead, which makes level 4 the device's level
 *
 * On levels 1, 2 and 4, device effects play as the device plays them, and pulses as short bursts
 * of vibration among the layers, see [HapticPulse]. [play] has them play as click, tick or low
 * tick primitives instead if it's asked for accurate pulses, for which the layers fall silent
 * around them. The haptics engine of the OS plays them on top of the layers either way.
 *
 * Media audio is streamed from URLs or read in place from files, and for levels other than 3 kept
 * on disk as a WAV file.
 * Files on disk are reused across app restarts. Call [clearCache] to delete them.
 *
 * Call all functions from the main thread.
 *
 * @param context A `Context` of the app. The player keeps its application context, for resource
 * access and system services
 * @param format The format of the files the player plays. Players of the same format share the
 * files they preload
 */
open class HapticPlayer(context: Context, private val format: HapticFormat) {
    private val engine = HapticEngine.getInstance(context)

    /**
     * Describes the haptic capabilities of the current device, as `hapticlabsplayer-core`
     * determines them. Its `hapticSupportLevel` is 4 where the haptics engine of the OS plays
     * level 4, rather than the level of the vibrator.
     */
    val hapticsCapabilities: HapticCapabilities
        get() = engine.capabilities

    /**
     * The frequencies in hertz that the device's actuator plays the frequencies of the haptics
     * at, from the one for 0 to the one for 1, see [Layer.frequency]. As far as the device tells:
     * otherwise [FrequencyRange.DEFAULT], 80 Hz to 230 Hz, which actuators of phones typically
     * play. Level 3 plays them at these, while level 4 has Android map them, which may use less of
     * the range. [FrequencyRange.of] tells it without a player, from the device's capabilities.
     */
    val frequencyRange: FrequencyRange
        get() = engine.frequencyRange

    /**
     * Preload a haptic file for lower latency playback.
     *
     * Loads it in the background, rendering its OGG or extracting its media's audio first unless
     * that's on disk already. Keeps what it loaded in memory until [unload] or [unloadAll].
     *
     * @param path The path to the haptic file. Can be an absolute path in the filesystem or a path
     * in the assets directory
     * @param hapticSupportLevel The playback method to load for, as a
     * [HapticCapabilities.hapticSupportLevel] from 0 to 4, such as 3 to always play OGGs. Null for
     * the device's
     * @param loadedCallback Called once the load is done, from then on [play] starts right away
     * unless the file was unloaded meanwhile. Right away if it's preloaded already
     * @throws IllegalArgumentException for levels other than 0 to 4
     */
    @JvmOverloads
    fun preload(path: String, hapticSupportLevel: Int? = null, loadedCallback: () -> Unit = {}) {
        engine.preload(loadKeyOf(path, hapticSupportLevel), loadedCallback)
    }

    /**
     * Play a haptic file.
     *
     * Plays right away if it's preloaded for [hapticSupportLevel]. Otherwise, loads it in the
     * background first, like [preload], without keeping it in memory. On level 3, scales other
     * than 1 and an offset other than 0 play another OGG, so a file preloaded for that level loads
     * in the background then too, rendering that OGG unless it's on disk already.
     *
     * Media audio and OGGs that are too long to preload, or play from [seekMillis], take a moment
     * to be heard. The haptics wait for them, so that both play in sync.
     *
     * The scales and the offset change the haptics. [durationScale] also stretches the media's audio, keeping
     * its pitch, by 0.5 to 2: beyond that, the audio and the haptics drift apart. The media
     * otherwise plays as it is.
     *
     * Plays along with the playbacks playing already, whose haptics mix like the layers of one
     * file. On levels 1, 2 and 4, they play anew from when a playback starts or is aborted, which
     * briefly drops out on level 4. On level 3, the audio mixes the OGGs.
     *
     * Haptics that repeat play until the playback is aborted, and so does it.
     *
     * @param path The path to the haptic file. Can be an absolute path in the filesystem or a path
     * in the assets directory
     * @param hapticSupportLevel The playback method to play with, as a
     * [HapticCapabilities.hapticSupportLevel] from 0 to 4, such as 3 to always play OGGs. Null for
     * the device's
     * @param seekMillis Where to start playing, in milliseconds after the start, in the playback's
     * time, where [durationScale] stretched the haptics and the audio. Haptics, audio and OGGs that
     * started before then play from there on, except pulses and device effects, which can't start
     * part-way through
     * @param amplitudeScale What to multiply the amplitude of each layer of the haptics with, up to
     * full scale, from 0
     * @param frequencyOffset What to add to the frequencies of the haptics, from -1 to 1. They
     * stay from 0 to 1, see [Layer.frequency]
     * @param durationScale What to multiply the durations of the haptics with, greater than 0, such
     * as 2 to play them half as fast. Pulses stay pulses, a primitive each. Stretches the media's
     * audio too, by 0.5 to 2
     * @param accuratePulses Whether pulses play as primitives on levels 1, 2 and 4. The layers
     * then fall silent around each pulse, for about a tenth of a second, which the actuator takes
     * to play it whole and on time. By default, a pulse plays as a burst among the layers, which
     * leaves them as they are but is less crisp
     * @param audioVolume The volume of the media's audio, from 0 for silence to 1 for the volume
     * the file sets
     * @param startCallback Called when the playback starts, once its media is heard, unless it's
     * aborted before. Start what plays along with it here, such as the media's video, to keep it in
     * sync
     * @param completionCallback A callback to be called when the playback is complete
     * @return A callback that when called aborts the playback
     * @throws IllegalArgumentException for levels other than 0 to 4, and for the other parameters
     * outside of their ranges
     */
    @JvmOverloads
    fun play(
        path: String,
        hapticSupportLevel: Int? = null,
        seekMillis: Long = 0,
        amplitudeScale: Double = 1.0,
        frequencyOffset: Double = 0.0,
        durationScale: Double = 1.0,
        accuratePulses: Boolean = false,
        audioVolume: Double = 1.0,
        startCallback: (PlaybackStart) -> Unit = {},
        completionCallback: () -> Unit
    ): () -> Unit {
        require(seekMillis >= 0) { "seekMillis must not be negative: $seekMillis" }
        require(amplitudeScale.isFinite() && amplitudeScale >= 0) { "amplitudeScale must be 0 or more: $amplitudeScale" }
        require(frequencyOffset in -1.0..1.0) { "frequencyOffset must be from -1 to 1: $frequencyOffset" }
        require(durationScale.isFinite() && durationScale > 0) { "durationScale must be more than 0: $durationScale" }
        require(audioVolume in 0.0..1.0) { "audioVolume must be from 0 to 1: $audioVolume" }
        return engine.play(
            loadKeyOf(path, hapticSupportLevel),
            HapticScales(amplitudeScale, frequencyOffset, durationScale),
            accuratePulses,
            seekMillis,
            audioVolume.toFloat(),
            startCallback,
            completionCallback
        )
    }

    /**
     * Unload a haptic file previously loaded with [preload].
     *
     * Its files stay on disk.
     *
     * @param path The path the file was preloaded with
     * @param hapticSupportLevel The level the file was preloaded with
     * @throws IllegalArgumentException for levels other than 0 to 4
     */
    @JvmOverloads
    fun unload(path: String, hapticSupportLevel: Int? = null) {
        engine.unload(loadKeyOf(path, hapticSupportLevel))
    }

    /**
     * Unload all files of the player's format previously loaded with [preload].
     *
     * Their files stay on disk.
     */
    fun unloadAll() {
        engine.unloadAll(format)
    }

    /**
     * Delete the files rendered for haptic files from disk, in the background: those of all the
     * app's players, which share them.
     *
     * First unloads the haptic files preloaded from these files, OGGs and extracted media audio,
     * and cancels preloads in progress. These haptic files are rendered again when they play or
     * preload next.
     */
    fun clearCache() {
        engine.clearCache()
    }

    /**
     * Get what a haptic file plays, in the background.
     *
     * Reads the file and the metadata of its media, which streams a little of media at URLs.
     *
     * @param path The path to the haptic file. Can be an absolute path in the filesystem or a path
     * in the assets directory
     * @param metadataCallback A callback to be called with the metadata, or with null if the file
     * can't be read
     */
    fun getMetadata(path: String, metadataCallback: (HapticMetadata?) -> Unit) {
        engine.getMetadata(path, format, metadataCallback)
    }

    /**
     * @param hapticSupportLevel From 0 to 4, or null for the device's
     * @throws IllegalArgumentException for levels other than 0 to 4
     */
    private fun loadKeyOf(path: String, hapticSupportLevel: Int?): HapticEngine.LoadKey {
        require(hapticSupportLevel == null || hapticSupportLevel in 0..4) {
            "Unknown haptic support level: $hapticSupportLevel"
        }
        return HapticEngine.LoadKey(path, format, hapticSupportLevel ?: hapticsCapabilities.hapticSupportLevel)
    }
}
