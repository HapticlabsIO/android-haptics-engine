package io.hapticlabs.engine

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.VibrationEffect
import android.util.Log
import androidx.annotation.RequiresApi
import io.hapticlabs.hapticlabsplayer.core.HapticCapabilities
import io.hapticlabs.hapticlabsplayer.core.HapticDevice
import io.hapticlabs.hapticlabsplayer.core.HapticPrimitive
import io.hapticlabs.hapticlabsplayer.core.LoadedAudio
import io.hapticlabs.hapticlabsplayer.core.UncompressedOGGFile
import io.hapticlabs.hapticlabsplayer.core.VendorHaptics
import io.hapticlabs.hapticlabsplayer.core.sha256Hex
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.ceil
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

/**
 * Haptics that repeat after those of the file they were loaded from, see [HapticLoop].
 */
internal class LoadedLoop(val haptics: Haptics, val startMillis: Long, val cycleMillis: Long) {
    /**
     * @return When the first cycle starts as [scales] stretch it, in milliseconds since the start of
     * the playback
     */
    fun startMsScaledBy(scales: HapticScales): Long = (startMillis * scales.duration).roundToLong()

    /**
     * @return How long a cycle lasts as [scales] stretch it: a whole number of milliseconds, so that
     * cycles stay back to back wherever they play
     */
    fun cycleMsScaledBy(scales: HapticScales): Long = maxOf(1, (cycleMillis * scales.duration).roundToLong())
}

/**
 * A haptic file loaded for a haptic support level, ready to play.
 */
internal class LoadedHaptics(
    val haptics: Haptics,
    /** What repeats after [haptics] until the playback is aborted, if anything */
    val loop: LoadedLoop?,
    val hapticSupportLevel: Int,
    /**
     * The effects playing the haptics unscaled from the start, created while loading. None if they
     * repeat or there's a [nativeEffect]
     */
    val effects: List<TimedEffect>,
    /** The content's [HapticContent.nativeEffect], on the levels that play it */
    val nativeEffect: VibrationEffect?,
    /** The media's audio, unless it's in [oggs] */
    val audio: LoadedAudio?,
    /** On the OGG level, the OGGs with the haptics and the media's audio */
    val oggs: List<UncompressedOGGFile>,
    /** What the haptics in [oggs] are scaled by. Null without OGGs */
    val oggScales: HapticScales?,
    /** How long [audio] or the OGG with the media's audio last as rendered, in milliseconds */
    val renderedDurationMs: Long
) {
    /**
     * @return Whether this plays the haptics scaled by [scales], which only OGGs are rendered for
     */
    fun playsScaledBy(scales: HapticScales): Boolean = oggScales == null || oggScales == scales

    /**
     * @param scales What the haptics are scaled by. Must be what this plays, see [playsScaledBy]
     * @return How long this plays scaled by [scales], in milliseconds: until both the haptics and
     * the media end, like the duration of [HapticLoader.metadataOf], with the media as rendered and
     * stretched. Haptics that end on an amplitude other than 0 last until their trajectories end
     * instead of forever. Null if the haptics repeat, which never end
     */
    fun durationMsScaledBy(scales: HapticScales): Long? =
        if (loop != null) null else maxOf(hapticsDurationMsOf(haptics, scales), mediaDurationMsScaledBy(scales))

    /**
     * @return How long [audio] or [oggs] play scaled by [scales], in milliseconds. [audio] is
     * stretched as it plays, while [oggs] are rendered stretched
     */
    private fun mediaDurationMsScaledBy(scales: HapticScales): Long =
        if (audio != null) ceil(renderedDurationMs * scales.audioDuration).toLong() else renderedDurationMs

    companion object {
        /** What files that fail to load play */
        val NOTHING = LoadedHaptics(Haptics.NONE, null, 0, emptyList(), null, null, emptyList(), null, 0)
    }
}

/**
 * Media of a haptic file, with when it plays in milliseconds since the start of the haptics.
 */
internal class PlacedMedia(val media: LinkedMedia, val startMillis: Long, val durationMillis: Long?)

/**
 * Turns haptic files into effects, audio and OGGs, ready to play, and reads their metadata.
 *
 * OGGs and audio extracted from media are rendered through [renderCache], so each is rendered
 * once. Vibration effects are cheap to create: loading creates those playing the haptics unscaled
 * from the start, and [vibrationEffectsOf] creates others for each mix of playbacks.
 *
 * Media in the assets is read in place, which works for assets stored uncompressed, as media
 * formats are by default.
 *
 * Loading blocks, so load off the main thread.
 *
 * @param vendorHaptics The vendor engine, if it plays the envelope level on this device rather
 * than envelope effects
 * @param defaultHapticSupportLevel The level files play on by default. Native effects play on it
 * and above, but not on lower levels, which ask for haptics rendered for them
 */
internal class HapticLoader(
    private val context: Context,
    private val device: HapticDevice,
    private val renderCache: RenderCache,
    private val vendorHaptics: VendorHaptics? = null,
    private val defaultHapticSupportLevel: Int = device.capabilities.hapticSupportLevel
) {
    private val capabilities = device.capabilities

    /** The frequencies OGGs play at: those the device's actuator plays, as far as it tells */
    private val frequencyRange = frequencyRangeOf(capabilities)

    /**
     * @param path Path of the haptic file, absolute in the filesystem or in the assets
     * @param format The format of the file
     * @param hapticSupportLevel The playback method to load for, see
     * [HapticCapabilities.hapticSupportLevel]
     * @param oggScales What the haptics of OGGs are scaled by, as they're rendered into them
     * @throws Exception if the file can't be read or decoded, or its OGG can't be rendered
     */
    fun load(path: String, format: HapticFormat, hapticSupportLevel: Int, oggScales: HapticScales): LoadedHaptics {
        val location = fileLocationOf(path)
        val content = format.decode(FileSource(location))
        val haptics = hapticsOf(content)
        val loop = content.loop?.let { LoadedLoop(Haptics(it.layers, it.pulses, it.deviceEffects), it.startMillis, it.cycleMillis) }
        val placedMedia = placedMediaOf(content, location)

        if (hapticSupportLevel == OGG_LEVEL) {
            val linkedMedia = mediaTrackOf(placedMedia)?.media
            // Without haptics of its own and media, only what repeats plays
            val ogg = if (haptics.duration > 0 || linkedMedia != null) oggOf(haptics, linkedMedia, oggScales) else null
            val loopOgg = loop?.let { loopOggOf(it, oggScales) }
            return LoadedHaptics(
                haptics,
                loop,
                hapticSupportLevel,
                emptyList(),
                null,
                null,
                listOfNotNull(ogg?.let { UncompressedOGGFile(it.absolutePath, 0) }, loopOgg),
                oggScales,
                ogg?.let { durationOf(FileLocation.FileSystem(it)) } ?: 0
            )
        }

        val audioFile = audioFileOf(placedMedia)
        val audio = audioFile?.let { LoadedAudio(it.absolutePath) }
        val nativeEffect = content.nativeEffect?.takeIf {
            hapticSupportLevel in EFFECT_LEVELS && hapticSupportLevel >= defaultHapticSupportLevel
        }
        // What repeats is mixed a stretch at a time
        val effects = if (loop != null || nativeEffect != null) emptyList() else vibrationEffectsOf(
            mixedHapticsOf(listOf(PlacedHaptics(haptics, HapticScales.IDENTITY, 0))),
            hapticSupportLevel,
            0
        )
        return LoadedHaptics(
            haptics,
            loop,
            hapticSupportLevel,
            effects,
            nativeEffect,
            audio,
            emptyList(),
            null,
            audioFile?.let { durationOf(FileLocation.FileSystem(it)) } ?: 0
        )
    }

    /**
     * @return The OGG with [haptics] scaled by [oggScales], and the audio of [linkedMedia]
     * @throws Exception if the OGG can't be rendered
     */
    private fun oggOf(haptics: Haptics, linkedMedia: LinkedMedia?, oggScales: HapticScales): File {
        // OGGs carry the media audio next to the haptics. Identical files in different directories
        // link different media through relative paths, and links may set different volumes of the
        // same media, so the key includes both
        val oggKey = sha256Hex("${renderKeyOf(haptics, oggScales)} with ${keyOf(linkedMedia)}".byteInputStream())
        return renderCache.getOrRender("$oggKey.ogg") { oggFile ->
            linkedMedia?.let { openAudioTrack(it.source) }.use { audioTrack ->
                // The haptics are silent after they stop vibrating, so the OGG can end there
                val hapticsSeconds = (hapticsDurationOf(haptics) * oggScales.duration).toDouble(DurationUnit.SECONDS)
                writeHapticOgg(
                    oggFile,
                    HapticSynth(PlacedHaptics(haptics, oggScales, 0), frequencyRange),
                    ceil(hapticsSeconds * PERIODS_PER_SECOND).toLong(),
                    audioTrack,
                    volume = linkedMedia?.volume ?: FULL_VOLUME,
                    audioDurationScale = oggScales.audioDuration.toFloat()
                )
            }
        }
    }

    /**
     * @return The OGG with a cycle of [loop] scaled by [oggScales], as long as the cycle, to play on
     * repeat from where the first cycle starts
     * @throws Exception if the OGG can't be rendered
     */
    private fun loopOggOf(loop: LoadedLoop, oggScales: HapticScales): UncompressedOGGFile {
        val cycleMs = loop.cycleMsScaledBy(oggScales)
        val oggKey = sha256Hex("${renderKeyOf(loop.haptics, oggScales)} repeating every $cycleMs ms".byteInputStream())
        val ogg = renderCache.getOrRender("$oggKey.ogg") { oggFile ->
            writeHapticOgg(oggFile, HapticSynth(PlacedHaptics(loop.haptics, oggScales, 0), frequencyRange), periodsOf(cycleMs), null)
        }
        return UncompressedOGGFile(ogg.absolutePath, loop.startMsScaledBy(oggScales), loops = true)
    }

    /**
     * @return What OGGs of [haptics] scaled by [scales] are named by: everything they're rendered
     * from, as the data classes of layers and pulses describe it, and the frequencies they play at
     */
    private fun renderKeyOf(haptics: Haptics, scales: HapticScales): String =
        "${haptics.layers} ${haptics.pulses} scaled by $scales at $frequencyRange"

    /**
     * Reads the metadata of the media too, which streams a little of media at URLs.
     *
     * @param path Path of the haptic file, absolute in the filesystem or in the assets
     * @param format The format of the file
     * @throws Exception if the file can't be read or decoded
     */
    fun metadataOf(path: String, format: HapticFormat): HapticMetadata {
        val location = fileLocationOf(path)
        val content = format.decode(FileSource(location))
        val placedMedia = placedMediaOf(content, location)
        val vibrationDuration = if (content.loop != null) Duration.INFINITE else vibrationDurationOf(hapticsOf(content))
        // Media that can't be read counts as having neither audio nor video, and no duration
        val mediaMetadata = placedMedia.mapNotNull { placed ->
            try {
                readMetadata(placed.media.source) {
                    val mediaDurationMs = mediaDurationMs(placed.media.source, it)
                    MediaMetadata(
                        (placed.startMillis + minOf(mediaDurationMs, placed.durationMillis ?: mediaDurationMs)).milliseconds,
                        it.has(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO),
                        it.has(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to read the metadata of ${placed.media.source}", e)
                null
            }
        }
        return HapticMetadata(
            placedMedia.map { pathOf(it.media.source) },
            maxOf(vibrationDuration, mediaMetadata.maxOfOrNull { it.end } ?: Duration.ZERO),
            referencesAudio = mediaMetadata.any { it.hasAudio },
            referencesVideo = mediaMetadata.any { it.hasVideo }
        )
    }

    /**
     * What the metadata of media tells: when it ends since the start of the haptics, and what it has.
     */
    private class MediaMetadata(val end: Duration, val hasAudio: Boolean, val hasVideo: Boolean)

    /**
     * A haptic file at [location], for its format to decode.
     */
    private inner class FileSource(private val location: FileLocation) : HapticSource {
        override val bytes: ByteArray by lazy { readBytes(location) }

        override fun readSibling(relativePath: String): ByteArray = readBytes(location.sibling(relativePath))
    }

    private fun readBytes(location: FileLocation): ByteArray = when (location) {
        is FileLocation.Asset -> context.assets.open(location.path).use { it.readBytes() }
        is FileLocation.FileSystem -> location.file.readBytes()
    }

    /**
     * @return The media of [content] whose links are supported, with their volumes multiplied by
     * those their links set
     */
    private fun placedMediaOf(content: HapticContent, location: FileLocation): List<PlacedMedia> =
        content.media.mapNotNull { clip ->
            val linkedMedia = linkedMediaOf(clip.link.trim(), location)
            if (linkedMedia == null) {
                Log.w(TAG, "Ignoring link in $location that is neither an http(s) URL, a file URI nor a path: ${clip.link}")
            }
            linkedMedia?.let {
                PlacedMedia(it.copy(volume = it.volume * clip.volume), clip.startMillis, clip.durationMillis)
            }
        }

    /**
     * The audio that plays along with haptics from their start.
     */
    private class MediaTrack(
        val media: LinkedMedia,
        /** The WAV file that holds the audio already, if it's a mix. Null for media to extract it from */
        val mixedWav: File?
    )

    /**
     * @return The audio that plays along with the haptics from their start: that of [placedMedia],
     * if it's a single one that plays from the start to its end, or else all of them mixed into a
     * WAV file. Null without media, and for several media none of which has audio, which play
     * like media without audio that plays alone
     * @throws Exception if the media can't be mixed
     */
    private fun mediaTrackOf(placedMedia: List<PlacedMedia>): MediaTrack? {
        val first = placedMedia.firstOrNull() ?: return null
        if (placedMedia.size == 1 && first.startMillis == 0L && first.durationMillis == null) {
            return MediaTrack(first.media, null)
        }
        val mixedWav = mixedAudioOf(placedMedia)
        if (mixedWav.length() <= WAV_HEADER_SIZE) {
            return null
        }
        return MediaTrack(LinkedMedia(FileLocation.FileSystem(mixedWav), FULL_VOLUME), mixedWav)
    }

    /**
     * @return A WAV file with the audio of [placedMedia] mixed: each from its start, for its
     * duration and at its volume. Media without audio adds nothing, so the file holds no audio if
     * none of the media has any
     * @throws Exception if media can't be read
     */
    private fun mixedAudioOf(placedMedia: List<PlacedMedia>): File {
        val mixKey = placedMedia.joinToString("\n") {
            "${keyOf(it.media)} from ${it.startMillis} ms for ${it.durationMillis} ms"
        }
        return renderCache.getOrRender("${sha256Hex(mixKey.byteInputStream())}.wav") { wavFile ->
            MediaMix(wavFile).use { mix ->
                for (placed in placedMedia) {
                    val track = openAudioTrack(placed.media.source)
                    if (track == null) {
                        Log.w(TAG, "No decodable audio track in ${placed.media.source}")
                        continue
                    }
                    track.use {
                        val mixIn = mix.clipMixer(it.sampleRate, it.channelCount, placed.startMillis, placed.durationMillis)
                        it.decodeInto { pcm -> mixIn(pcm.scaledPcm(placed.media.volume)) }
                    }
                }
            }
        }
    }

    /**
     * @return The audio of [placedMedia] as a WAV file, or null if there is none or it can't be
     * read. The haptics play without it then
     */
    private fun audioFileOf(placedMedia: List<PlacedMedia>): File? = try {
        mediaTrackOf(placedMedia)?.let { it.mixedWav ?: extractedAudioOf(it.media) }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to mix the audio of the media", e)
        null
    }

    /**
     * @return What cached renders of [media] are named by. Data classes' toString() tells apart
     * both the kind and the location of media. Media at [FULL_VOLUME] is named by its source alone,
     * as it was before links set volumes
     */
    private fun keyOf(media: LinkedMedia?): String {
        val sourceKey = media?.source.toString()
        return if (media == null || media.volume == FULL_VOLUME) sourceKey else "$sourceKey at volume ${media.volume}"
    }

    /**
     * @return The first decodable audio track of [media], or null if it has none
     * @throws IOException if [media] can't be read
     */
    private fun openAudioTrack(media: MediaSource): DecodedAudioTrack? = when (media) {
        is MediaSource.Url -> {
            checkReachable(media.url)
            DecodedAudioTrack.open(media.url)
        }

        is FileLocation.Asset -> context.assets.openFd(media.path).use { DecodedAudioTrack.open(it) }
        is FileLocation.FileSystem -> DecodedAudioTrack.open(media.file.path)
    }

    /**
     * @return The audio of [media] as a WAV file at its volume, or null if it can't be extracted.
     * The haptics play without it then
     */
    private fun extractedAudioOf(media: LinkedMedia): File? = try {
        renderCache.getOrRender("${sha256Hex(keyOf(media).byteInputStream())}.wav") { wavFile ->
            val track = openAudioTrack(media.source) ?: throw IOException("No decodable audio track")
            track.use {
                WavWriter(wavFile, it.sampleRate, it.channelCount).use { wavWriter ->
                    it.decodeInto { pcm -> wavWriter.write(pcm.scaledPcm(media.volume)) }
                }
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to extract the audio of $media", e)
        null
    }

    /**
     * Fails fast if [url] can't be reached, as streaming from it retries for about 30 s first.
     *
     * @throws IOException if [url] can't be reached
     */
    private fun checkReachable(url: String) {
        val connection = URL(url).openConnection()
        connection.connectTimeout = REACHABILITY_TIMEOUT_MS
        connection.readTimeout = REACHABILITY_TIMEOUT_MS
        if (connection is HttpURLConnection) {
            connection.requestMethod = "HEAD"
            try {
                // Streaming handles whatever the server responds
                connection.responseCode
            } finally {
                connection.disconnect()
            }
        }
    }

    /**
     * @param startPosition In milliseconds since the start of [haptics]. Effects play from there
     * @return Effects for [haptics], where pulses play as primitives and device effects as
     * themselves, with offsets since the start of [haptics]. None on the OGG level, whose OGG plays
     * the haptics
     */
    fun vibrationEffectsOf(haptics: MixedHaptics, hapticSupportLevel: Int, startPosition: Long): List<TimedEffect> {
        if (hapticSupportLevel !in EFFECT_LEVELS) {
            return emptyList()
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Log.e(TAG, "No vibration effects supported on this device")
            return emptyList()
        }
        val envelopes = haptics.envelopes.map { envelopeFrom(startPosition.toDouble(), it) }
        // Neither a primitive nor a device effect can start part-way through
        val (deviceEffectPulses, pulses) = haptics.pulses
            .filter { it.span.start / PERIODS_PER_MILLISECOND >= startPosition }
            .partition { it.deviceEffect != null }
        val envelopeEffects: List<TimedEffect> = when (hapticSupportLevel) {
            ON_OFF_LEVEL, AMPLITUDE_LEVEL -> envelopes.mapNotNull { envelope ->
                amplitudeWaveformOf(envelope, isOnOff = hapticSupportLevel == ON_OFF_LEVEL)?.let {
                    VibratorEffect(VibrationEffect.createWaveform(it.timings, it.amplitudes, NO_REPEAT), it.startOffset)
                }
            }

            ENVELOPE_LEVEL -> when {
                vendorHaptics != null -> vendorEffectsOf(envelopes, vendorHaptics)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA -> {
                    val rampDownMillis = envelopeRampDownMillis()
                    envelopes.flatMap { envelopeEffectsOf(it, envelopeEffectLimits(rampDownMillis)) }.map {
                        VibratorEffect(it.endingSilent(rampDownMillis).toVibrationEffect(), it.startOffset)
                    }
                }

                else -> emptyList()
            }

            else -> return emptyList()
        }
        val primitives = device.loadPrimitives(pulses.map { it.toHapticPrimitive() }).map { VibratorEffect(it.effect, it.startOffset) }
        val deviceEffects = deviceEffectPulses.mapNotNull { pulse ->
            pulse.deviceEffect?.let { it.effect.createEffect(it.amplitudeScale.toFloat()) }
                ?.let { VibratorEffect(it, pulse.startOffset) }
        }
        return envelopeEffects + primitives + deviceEffects
    }

    /**
     * @return Effects of [vendor] for [envelopes], in the latest version of its format that it
     * plays. Parsed here rather than when they play, as that takes it a while. Without those it
     * doesn't parse
     */
    private fun vendorEffectsOf(envelopes: List<List<EnvelopePoint>>, vendor: VendorHaptics): List<TimedEffect> {
        val format = HeFormat.playedBy(vendor.version)
        return envelopes.flatMap { envelopeEffectsOf(it, format.envelopeLimits) }.mapNotNull { effect ->
            vendor.attempt("parse an effect") { createEffect(heJsonOf(heEventsOf(effect, format), format)) }
                ?.let { VendorEffect(it, effect.startOffset) }
        }
    }

    private fun Pulse.toHapticPrimitive() = HapticPrimitive(primitive.hapticlabsplayerName, amplitude.toFloat(), startOffset)

    /** When the pulse starts, in milliseconds since the start of the haptics */
    private val Pulse.startOffset: Long get() = (span.start / PERIODS_PER_MILLISECOND).roundToLong()

    /**
     * @return How long effects take to ramp down where they don't end silent, in milliseconds: as
     * short as the device's control points get, see [endingSilent]
     */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun envelopeRampDownMillis(): Long = maxOf(capabilities.envelopeEffectInfo?.minControlPointDurationMillis ?: 0, 1)

    /**
     * @return What the device's envelope effects support, less the room that ramping down within
     * [rampDownMillis] takes
     */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun envelopeEffectLimits(rampDownMillis: Long): EnvelopeEffectLimits {
        val info = capabilities.envelopeEffectInfo
        return EnvelopeEffectLimits(
            (info?.maxSize ?: 0) - 1,
            info?.minControlPointDurationMillis ?: 0,
            info?.maxControlPointDurationMillis ?: 0,
            (info?.maxDurationMillis ?: 0) - rampDownMillis
        )
    }

    /**
     * @return The effect as a basic envelope effect, which takes the amplitude as an intensity and
     * the frequency as a sharpness: Android maps them onto what the actuator plays perceivably
     */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun EnvelopeEffect.toVibrationEffect(): VibrationEffect {
        val builder = VibrationEffect.BasicEnvelopeBuilder().setInitialSharpness(initialFrequency.toFloat())
        for (controlPoint in controlPoints) {
            builder.addControlPoint(controlPoint.amplitude.toFloat(), controlPoint.frequency.toFloat(), controlPoint.duration)
        }
        return builder.build()
    }

    /**
     * @return The duration of [media] in milliseconds
     * @throws Exception if [media] can't be read
     */
    private fun durationOf(media: MediaSource): Long = readMetadata(media) { it.durationMs() }

    /**
     * @return What [read] reads from the metadata of [media]
     * @throws Exception if [media] can't be read
     */
    private fun <T> readMetadata(media: MediaSource, read: (MediaMetadataRetriever) -> T): T {
        val retriever = MediaMetadataRetriever()
        try {
            when (media) {
                is MediaSource.Url -> {
                    checkReachable(media.url)
                    retriever.setDataSource(media.url, emptyMap())
                }

                is FileLocation.Asset -> context.assets.openFd(media.path).use {
                    retriever.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                }

                is FileLocation.FileSystem -> retriever.setDataSource(media.file.absolutePath)
            }
            return read(retriever)
        } finally {
            retriever.release()
        }
    }

    private fun MediaMetadataRetriever.durationMs(): Long =
        extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0

    /**
     * Media that doesn't state its duration up front, like fragmented MP4s without an overall
     * duration, is reported as 0 long by [retriever]. Its duration is only known by reading it to
     * its end.
     *
     * @param retriever Reading the metadata of [media]
     * @return The duration of [media] in milliseconds
     * @throws Exception if [media] can't be read
     */
    private fun mediaDurationMs(media: MediaSource, retriever: MediaMetadataRetriever): Long =
        retriever.durationMs().takeIf { it > 0 } ?: lastSampleStartMs(media)

    /**
     * Reads all samples of [media], which streams all of it at URLs.
     *
     * @return When the last sample of any track of [media] starts in milliseconds, which is up to
     * a sample short of when it ends
     * @throws Exception if [media] can't be read
     */
    private fun lastSampleStartMs(media: MediaSource): Long {
        val extractor = MediaExtractor()
        try {
            when (media) {
                is MediaSource.Url -> {
                    checkReachable(media.url)
                    extractor.setDataSource(media.url, emptyMap())
                }

                is FileLocation.Asset -> context.assets.openFd(media.path).use {
                    extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                }

                is FileLocation.FileSystem -> extractor.setDataSource(media.file.absolutePath)
            }
            repeat(extractor.trackCount) { extractor.selectTrack(it) }

            var lastSampleStartUs = 0L
            while (extractor.sampleTrackIndex >= 0) {
                lastSampleStartUs = maxOf(lastSampleStartUs, extractor.sampleTime)
                extractor.advance()
            }
            return lastSampleStartUs / MICROSECONDS_PER_MILLISECOND
        } finally {
            extractor.release()
        }
    }

    /**
     * @param key One of the `MediaMetadataRetriever.METADATA_KEY_HAS_` keys
     */
    private fun MediaMetadataRetriever.has(key: Int): Boolean = extractMetadata(key) == "yes"

    companion object {
        /**
         * The version of how OGGs and extracted audio are rendered. Increase it whenever they change,
         * so that caches of older versions are dropped.
         */
        const val RENDER_VERSION = 3

        private const val TAG = "HapticLoader"

        // See HapticCapabilities.hapticSupportLevel
        private const val ON_OFF_LEVEL = 1
        private const val AMPLITUDE_LEVEL = 2
        private const val OGG_LEVEL = 3
        const val ENVELOPE_LEVEL = 4

        /** The levels that play vibration effects. Level 0 has no vibrator, and level 3's OGG plays the haptics */
        val EFFECT_LEVELS = setOf(ON_OFF_LEVEL, AMPLITUDE_LEVEL, ENVELOPE_LEVEL)

        private const val NO_REPEAT = -1
        private const val REACHABILITY_TIMEOUT_MS = 5000
        private const val MICROSECONDS_PER_MILLISECOND = 1000L
    }
}

private fun hapticsOf(content: HapticContent) = Haptics(content.layers, content.pulses, content.deviceEffects)

/**
 * @return How long [haptics] vibrate: until the last amplitude point of their layers and the end of
 * their last pulse and device effect, or [Duration.INFINITE] if a layer ends on an amplitude other
 * than 0, which it holds forever
 */
internal fun vibrationDurationOf(haptics: Haptics): Duration = maxOf(
    vibrationDurationOf(haptics.layers),
    millisecondsOf(haptics.pulsesEndTime),
    deviceEffectsEndMsOf(haptics, HapticScales.IDENTITY).milliseconds
)

/**
 * @return How long the layers and pulses of [haptics] play: until they stop vibrating, or until the
 * trajectories of the layers end if one ends on an amplitude other than 0
 */
private fun hapticsDurationOf(haptics: Haptics): Duration = maxOf(
    vibrationDurationOf(haptics.layers).takeIf { it.isFinite() } ?: millisecondsOf(haptics.duration),
    millisecondsOf(haptics.pulsesEndTime)
)

/**
 * @param time In 48000ths of a second
 */
private fun millisecondsOf(time: Long): Duration = (time / PERIODS_PER_MILLISECOND).milliseconds

/**
 * @return When the last device effect of [haptics] scaled by [scales] ends, in milliseconds since
 * the start of the haptics. Scaling moves when a device effect starts, not how long it lasts
 */
private fun deviceEffectsEndMsOf(haptics: Haptics, scales: HapticScales): Long =
    haptics.deviceEffects.maxOfOrNull { ceil(it.startMillis * scales.duration).toLong() + it.durationMillis } ?: 0

/**
 * @return How long [haptics] scaled by [scales] play, layers, pulses and device effects, see
 * [hapticsDurationOf], in milliseconds rounded up
 */
internal fun hapticsDurationMsOf(haptics: Haptics, scales: HapticScales): Long = maxOf(
    ceil((hapticsDurationOf(haptics) * scales.duration).toDouble(DurationUnit.MILLISECONDS)).toLong(),
    deviceEffectsEndMsOf(haptics, scales)
)
