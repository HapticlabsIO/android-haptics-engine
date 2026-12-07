package io.hapticlabs.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.hapticlabs.hapticlabsplayer.core.HapticCapabilities
import io.hapticlabs.hapticlabsplayer.core.HapticDevice
import io.hapticlabs.hapticlabsplayer.core.HapticMediaPlayer
import io.hapticlabs.hapticlabsplayer.core.getVibrator
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * What the [HapticPlayer]s of an app share, so that the haptics of all their playbacks mix and
 * what they render is rendered once: the files they loaded, the cache on disk, and the mixer of
 * their haptics.
 *
 * Call all functions from the main thread.
 */
internal class HapticEngine private constructor(context: Context) {
    private val device = HapticDevice(context)

    /**
     * The vendor engine, where it plays the envelope level: unless the vibrator plays envelope
     * effects and the OS plays those and primitives in one effect, as the vendor engine does
     */
    private val vendorHaptics =
        if (device.capabilities.supportsEnvelopeEffects && EffectComposer.hasVibrationEffectBuilder()) null else device.vendorHaptics

    /**
     * What the device plays, with the level this plays on by default: the envelope level where
     * the vendor engine plays it, whatever lower level the vibrator is of
     */
    val capabilities: HapticCapabilities = device.capabilities.let {
        if (vendorHaptics != null && it.supportsOnOff) it.copy(hapticSupportLevel = EffectComposer.ENVELOPE_LEVEL) else it
    }

    /** The frequencies the device's actuator plays, as far as it tells */
    val frequencyRange: FrequencyRange = FrequencyRange.of(device.capabilities)
    private val mediaPlayer = HapticMediaPlayer(context)
    private val renderCache = RenderCache(File(context.cacheDir, CACHE_DIRECTORY), HapticLoader.RENDER_VERSION)
    private val effectComposer = EffectComposer(device, getVibrator(context), vendorHaptics)
    private val loader = HapticLoader(context, device, renderCache, effectComposer, capabilities.hapticSupportLevel)
    private val hapticsMixer = HapticsMixer(effectComposer, HapticsOutput(getVibrator(context), vendorHaptics))
    private val loadExecutor = newBackgroundExecutor("HapticPlayer")

    // Separate from loading, so that reading metadata doesn't wait for renders
    private val metadataExecutor = newBackgroundExecutor("HapticPlayer metadata")
    private val mainHandler = Handler(Looper.getMainLooper())

    private val preloaded = HashMap<LoadKey, LoadedHaptics>()
    private val preloading = HashMap<LoadKey, Preload>()

    init {
        loadExecutor.execute { renderCache.dropStaleFiles() }
    }

    /** See [HapticPlayer.preload] */
    fun preload(key: LoadKey, loadedCallback: () -> Unit) {
        if (preloaded.containsKey(key)) {
            Log.w(TAG, "Tried to preload an already preloaded file: $key. Call unload() first.")
            loadedCallback()
            return
        }
        preloading[key]?.let {
            Log.w(TAG, "Tried to preload an already preloading file: $key. Call unload() first.")
            it.loadedCallbacks.add(loadedCallback)
            return
        }

        val preload = Preload(mutableListOf(loadedCallback))
        preloading[key] = preload
        loadInBackground(key, HapticScales.IDENTITY) { loaded ->
            if (preloading[key] === preload) {
                preloading.remove(key)
                preloaded[key] = loaded
                loaded.audio?.let { mediaPlayer.preloadAudio(it.path) }
                loaded.oggs.forEach { mediaPlayer.preloadOGG(it.uncompressedPath) }
            }
            preload.loadedCallbacks.forEach { it() }
        }
    }

    /**
     * See [HapticPlayer.play]
     *
     * @return A callback that when called aborts the playback, which completes it too
     */
    fun play(
        key: LoadKey,
        scales: HapticScales,
        accuratePulses: Boolean,
        seekMillis: Long,
        audioVolume: Float,
        startCallback: (PlaybackStart) -> Unit,
        completionCallback: () -> Unit
    ): () -> Unit {
        val playLoaded = { loaded: LoadedHaptics ->
            playLoaded(loaded, scales, accuratePulses, seekMillis, audioVolume, startCallback, completionCallback)
        }
        preloaded[key]?.takeIf { it.playsScaledBy(scales) }?.let {
            return playLoaded(it)
        }

        var isAborted = false
        var abortPlayback: (() -> Unit)? = null
        loadInBackground(key, scales) { loaded ->
            if (!isAborted) {
                abortPlayback = playLoaded(loaded)
            }
        }
        return {
            val startedPlayback = abortPlayback
            if (startedPlayback != null) {
                startedPlayback()
            } else if (!isAborted) {
                // Aborted while loading, so it won't play and complete
                completionCallback()
            }
            isAborted = true
        }
    }

    /**
     * Plays [loaded], scaled by [scales], see [HapticPlayer.play].
     *
     * @return A callback that when called aborts the playback, which completes it too
     */
    private fun playLoaded(
        loaded: LoadedHaptics,
        scales: HapticScales,
        accuratePulses: Boolean,
        seekMillis: Long,
        audioVolume: Float,
        startCallback: (PlaybackStart) -> Unit,
        completionCallback: () -> Unit
    ): () -> Unit {
        // Identifies the completion this playback scheduled, so that aborting drops it
        val completionToken = Any()
        var stopHaptics = {}
        val complete = {
            mainHandler.removeCallbacksAndMessages(completionToken)
            stopHaptics()
            completionCallback()
        }
        val stopMedia = mediaPlayer.play(
            loaded.audio,
            loaded.oggs,
            seekMillis,
            audioVolume,
            scales.audioDuration.toFloat()
        ) { startUptime ->
            // Once the media is heard, which takes a while with MediaPlayers, to play in sync
            stopHaptics = hapticsMixer.play(loaded, scales, accuratePulses, startUptime, seekMillis)
            startCallback(PlaybackStart(startUptime, 1 / scales.audioDuration))
            // Haptics that repeat play until they're aborted
            loaded.durationMsScaledBy(scales)?.let { durationMs ->
                mainHandler.postAtTime({ complete() }, completionToken, startUptime + durationMs)
            }
        }
        return {
            stopMedia()
            complete()
        }
    }

    /** See [HapticPlayer.unload] */
    fun unload(key: LoadKey) {
        val wasPreloading = preloading.remove(key) != null
        val loaded = preloaded.remove(key)
        if (loaded == null) {
            if (!wasPreloading) {
                Log.w(TAG, "Tried to unload a non-loaded file: $key")
            }
            return
        }
        loaded.audio?.let { mediaPlayer.unload(it.path) }
        loaded.oggs.forEach { mediaPlayer.unload(it.uncompressedPath) }
    }

    /** See [HapticPlayer.unloadAll] */
    fun unloadAll(format: HapticFormat) {
        (preloading.keys + preloaded.keys).filter { it.format == format }.forEach { unload(it) }
    }

    /** See [HapticPlayer.clearCache] */
    fun clearCache() {
        // Those playing files that are about to be deleted. Audio is only ever extracted from media
        // into the cache
        preloaded.filterValues { it.oggs.isNotEmpty() || it.audio != null }.keys.forEach { unload(it) }
        // They may load files that are about to be deleted
        preloading.clear()
        // On the loading thread, so that it doesn't delete files while they're rendered
        loadExecutor.execute { renderCache.clear() }
    }

    /** See [HapticPlayer.getMetadata] */
    fun getMetadata(path: String, format: HapticFormat, metadataCallback: (HapticMetadata?) -> Unit) {
        runInBackground(metadataExecutor, metadataCallback) {
            try {
                loader.metadataOf(path, format)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to read the metadata of ${format.name} file: $path", e)
                null
            }
        }
    }

    /**
     * @param oggScales What the haptics of OGGs are scaled by, as they're rendered into them
     */
    private fun loadInBackground(key: LoadKey, oggScales: HapticScales, onLoaded: (LoadedHaptics) -> Unit) {
        runInBackground(loadExecutor, onLoaded) {
            try {
                loader.load(key.path, key.format, key.hapticSupportLevel, oggScales)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load file: $key", e)
                LoadedHaptics.NOTHING
            }
        }
    }

    /**
     * Runs [task] on [executor] and passes its result to [onDone] on the main thread.
     */
    private fun <T> runInBackground(executor: Executor, onDone: (T) -> Unit, task: () -> T) {
        executor.execute {
            val result = task()
            mainHandler.post { onDone(result) }
        }
    }

    /**
     * A load started by [preload], with the callbacks waiting for it.
     */
    private class Preload(val loadedCallbacks: MutableList<() -> Unit>)

    /**
     * A haptic file, its format and the playback method it's loaded for, as each loads differently.
     */
    data class LoadKey(val path: String, val format: HapticFormat, val hapticSupportLevel: Int) {
        override fun toString() = "${format.name} file $path at haptic support level $hapticSupportLevel"
    }

    companion object {
        private const val TAG = "HapticPlayer"
        private const val CACHE_DIRECTORY = "hapticlabsHapticsEngineCache"

        private var instance: HapticEngine? = null

        /**
         * @return The app's engine, created on the first call. There's one, so that the vibrator,
         * which plays one effect at a time, plays the mix of all playbacks
         */
        fun getInstance(context: Context): HapticEngine =
            instance ?: HapticEngine(context.applicationContext).also { instance = it }
    }
}

/**
 * @return An executor running tasks one after another on a thread named [threadName], which
 * doesn't keep the app alive
 */
private fun newBackgroundExecutor(threadName: String): ExecutorService = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, threadName).apply { isDaemon = true }
}
