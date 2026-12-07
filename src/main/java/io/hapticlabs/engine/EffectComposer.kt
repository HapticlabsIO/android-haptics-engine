package io.hapticlabs.engine

import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import io.hapticlabs.hapticlabsplayer.core.HapticDevice
import io.hapticlabs.hapticlabsplayer.core.HapticPrimitive
import io.hapticlabs.hapticlabsplayer.core.VendorHaptics
import kotlin.math.roundToLong

/**
 * Turns mixed haptics into the effects that play them on a haptic support level of this device,
 * and tells how those play pulses, which haptics are mixed for, see [PulsePlayback].
 *
 * The vendor engine plays pulses as transients on top of the layers. Elsewhere a pulse is a burst
 * among the layers unless it's accurate, see [PulsePlayback.InSilence]. An accurate pulse is a
 * primitive: from Android 17 on a preset in the same effect as the layers, with
 * `VibrationEffect.Builder`, which drops nothing, and before that an effect of its own, where
 * starting an effect stops the one playing. Either way the actuator takes a silence around a
 * primitive, see [handoverSilenceOf].
 *
 * Effects are cheap to create, except those of the vendor engine, which parses them.
 *
 * @param vendorHaptics The vendor engine, if it plays the envelope level on this device rather
 * than envelope effects
 * @param composesTimelines Whether the OS plays vibrations and primitives in one effect
 */
internal class EffectComposer(
    private val device: HapticDevice,
    private val vibrator: Vibrator,
    private val vendorHaptics: VendorHaptics? = null,
    private val composesTimelines: Boolean = hasVibrationEffectBuilder()
) {
    private val capabilities = device.capabilities

    /** How long the device plays each primitive, in milliseconds */
    private val primitiveMillis: Map<Primitive, Long> = Primitive.entries.associateWith { primitive ->
        val deviceMillis = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            vibrator.getPrimitiveDurations(primitive.androidId).first().toLong()
        } else {
            0
        }
        // Not told, and for primitives the device doesn't play, which play as a waveform instead
        if (deviceMillis > 0) deviceMillis else primitive.fallbackMillis
    }

    /** How effects play pulses among waveforms, and among envelope effects */
    private val pulsesAmongWaveforms = pulsePlaybackAfter(WAVEFORM_RELEASE_MS)
    private val pulsesAmongEnvelopes = pulsePlaybackAfter(ENVELOPE_RELEASE_MS)

    /** @return How effects of [hapticSupportLevel] play pulses, for mixing the haptics they play */
    fun pulsePlaybackOf(hapticSupportLevel: Int): PulsePlayback = when {
        hapticSupportLevel != ENVELOPE_LEVEL -> pulsesAmongWaveforms
        vendorHaptics != null -> PulsePlayback.Overlaid
        else -> pulsesAmongEnvelopes
    }

    /**
     * @param releaseMillis How long the vibrator takes after a vibration ends until it starts a
     * primitive
     */
    private fun pulsePlaybackAfter(releaseMillis: Long): PulsePlayback {
        val silenceOf = { primitive: Primitive -> handoverSilenceOf(primitive, releaseMillis) }
        return PulsePlayback.InSilence(inOneEffect = composesTimelines, silenceOf)
    }

    /**
     * @return The silence in which [primitive] plays whole and on time between two vibrations, the
     * first of which the vibrator takes [releaseMillis] to end
     */
    private fun handoverSilenceOf(primitive: Primitive, releaseMillis: Long): PulseSilence =
        PulseSilence(periodsOf(releaseMillis), periodsOf(PRIMITIVE_LATENCY_MS + primitiveMillis.getValue(primitive)))

    /**
     * @param haptics Mixed for the [pulsePlaybackOf] [hapticSupportLevel]
     * @param startPosition In milliseconds since the start of [haptics]. Effects play from there
     * @return Effects for [haptics], with offsets since the start of [haptics]. None on the levels
     * without vibration effects
     */
    fun effectsOf(haptics: MixedHaptics, hapticSupportLevel: Int, startPosition: Long): List<TimedEffect> {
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
        val deviceEffects = deviceEffectPulses.mapNotNull { pulse ->
            pulse.deviceEffect?.let { it.effect.createEffect(it.amplitudeScale.toFloat()) }
                ?.let { VibratorEffect(it, pulse.startOffset) }
        }
        if (hapticSupportLevel == ENVELOPE_LEVEL && vendorHaptics != null) {
            return vendorEffectsOf(envelopes, pulses, vendorHaptics) + deviceEffects
        }
        val vibrations = when {
            hapticSupportLevel != ENVELOPE_LEVEL -> waveformsOf(envelopes, isOnOff = hapticSupportLevel == ON_OFF_LEVEL)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA -> envelopeVibrationsOf(envelopes)
            else -> emptyList()
        }
        val effects = if (composesTimelines && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && Build.VERSION.SDK_INT_FULL >= TIMELINE_API) {
            timelineEffectsOf(vibrations, pulses, deviceEffectPulses.map { it.startOffset })
        } else {
            vibrations.map { VibratorEffect(it.effect, it.startOffset) } + primitiveEffectsOf(pulses)
        }
        return effects + deviceEffects
    }

    /** @return A waveform of amplitude steps for each of [envelopes] that isn't silent throughout */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun waveformsOf(envelopes: List<List<EnvelopePoint>>, isOnOff: Boolean): List<Vibration> = envelopes.mapNotNull { envelope ->
        amplitudeWaveformOf(envelope, isOnOff)?.let {
            Vibration(VibrationEffect.createWaveform(it.timings, it.amplitudes, NO_REPEAT), it.startOffset, it.timings.sum())
        }
    }

    /** @return The envelope effects that play [envelopes] on the device, each ending silent */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun envelopeVibrationsOf(envelopes: List<List<EnvelopePoint>>): List<Vibration> =
        envelopes.flatMap { envelopeEffectsOf(it, envelopeEffectLimits()) }
            .map { it.endingSilent(MIN_RAMP_MS) }
            .map { Vibration(it.toBasicEnvelopeBuilder().build(), it.startOffset, it.duration) }

    /**
     * @return A primitive for each of [pulses], or what the device plays in place of it, protected
     * for as long as the layers are silent for it
     */
    private fun primitiveEffectsOf(pulses: List<Pulse>): List<TimedEffect> = pulses.flatMap { pulse ->
        val protectedMillis = ((pulse.span.end - pulse.span.start) / PERIODS_PER_MILLISECOND).toLong()
        device.loadPrimitives(listOf(HapticPrimitive(pulse.primitive.hapticlabsplayerName, pulse.amplitude.toFloat(), pulse.startOffset)))
            .map { VibratorEffect(it.effect, it.startOffset, protectedMillis) }
    }

    /**
     * @return Effects of [vendor] that play [envelopes] with [pulses] as transients on top, in the
     * latest version of its format that it plays. Parsed here rather than when they play, as that
     * takes it a while. Without those it doesn't parse
     */
    private fun vendorEffectsOf(envelopes: List<List<EnvelopePoint>>, pulses: List<Pulse>, vendor: VendorHaptics): List<TimedEffect> {
        val format = HeFormat.playedBy(vendor.version)
        val heEffects = heEffectsOf(
            envelopes.flatMap { envelopeEffectsOf(it, format.eventLimits) },
            pulses.map { heTransientOf(it.startOffset, it.amplitude, it.frequency) },
            format
        )
        return heEffects.mapNotNull { effect ->
            vendor.attempt("parse an effect") { createEffect(heJsonOf(effect, format)) }
                ?.let { VendorEffect(it, effect.startMillis) }
        }
    }

    /**
     * @param deviceEffectStarts When the device effects start, in milliseconds since the start of
     * the haptics. Each is an effect of its own, which stops the one playing
     * @return An effect for each run of [vibrations] and [pulses] between device effects, in which
     * the OS plays them one after the other, the pulses as presets
     */
    @RequiresApi(TIMELINE_API)
    private fun timelineEffectsOf(vibrations: List<Vibration>, pulses: List<Pulse>, deviceEffectStarts: List<Long>): List<TimedEffect> {
        val elements = (vibrations + pulses.map { Preset(it, it.startOffset) }).sortedBy { it.startOffset }
        return elements.groupBy { element -> deviceEffectStarts.count { it <= element.startOffset } }.values.map { run ->
            val start = run.first().startOffset
            val builder = VibrationEffect.Builder()
            // Of what the builder holds so far, which it lets nothing overlap, in milliseconds since the start
            var end = 0L
            for (element in run) {
                val elementStart = maxOf(element.startOffset - start, end)
                when (element) {
                    is Vibration -> builder.addEvents(elementStart, element.effect.events)
                    is Preset ->
                        builder.addPreset(elementStart, VibrationEffect.Preset.create(element.pulse.primitive.androidId, element.pulse.amplitude.toFloat()))
                }
                end = elementStart + element.builderMillis
            }
            VibratorEffect(builder.build(), start)
        }
    }

    /** What an effect of `VibrationEffect.Builder` plays */
    private sealed interface TimelineElement {
        /** When it starts, in milliseconds since the start of the haptics */
        val startOffset: Long

        /** How long the builder takes it to last, in milliseconds */
        val builderMillis: Long
    }

    /** A waveform or an envelope effect, which lasts [duration] milliseconds */
    private class Vibration(val effect: VibrationEffect, override val startOffset: Long, val duration: Long) : TimelineElement {
        override val builderMillis: Long get() = duration
    }

    private class Preset(val pulse: Pulse, override val startOffset: Long) : TimelineElement {
        // As long as the device plays it, which the builder doesn't know
        override val builderMillis: Long get() = 1
    }

    /** When the pulse starts, in milliseconds since the start of the haptics */
    private val Pulse.startOffset: Long get() = (span.start / PERIODS_PER_MILLISECOND).roundToLong()

    /**
     * @return What the device's envelope effects support, less the control point that ramping down
     * may add, see [endingSilent]. But for how short a control point may be, see [MIN_RAMP_MS]
     */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun envelopeEffectLimits(): EnvelopeEffectLimits {
        val info = capabilities.envelopeEffectInfo
        return EnvelopeEffectLimits(
            (info?.maxSize ?: 0) - 1,
            MIN_RAMP_MS,
            info?.maxControlPointDurationMillis ?: 0,
            info?.maxDurationMillis ?: 0
        )
    }

    /**
     * @return The effect as a basic envelope effect, which takes the amplitude as an intensity and
     * the frequency as a sharpness: Android maps them onto what the actuator plays perceivably
     */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun EnvelopeEffect.toBasicEnvelopeBuilder(): VibrationEffect.BasicEnvelopeBuilder {
        val builder = VibrationEffect.BasicEnvelopeBuilder().setInitialSharpness(initialFrequency.toFloat())
        for (controlPoint in controlPoints) {
            builder.addControlPoint(controlPoint.amplitude.toFloat(), controlPoint.frequency.toFloat(), controlPoint.duration)
        }
        return builder
    }

    companion object {
        private const val TAG = "EffectComposer"

        // See HapticCapabilities.hapticSupportLevel
        private const val ON_OFF_LEVEL = 1
        private const val AMPLITUDE_LEVEL = 2
        const val ENVELOPE_LEVEL = 4

        /** The levels that play vibration effects. Level 0 has no vibrator, and level 3's OGG plays the haptics */
        val EFFECT_LEVELS = setOf(ON_OFF_LEVEL, AMPLITUDE_LEVEL, ENVELOPE_LEVEL)

        private const val NO_REPEAT = -1

        /**
         * How short the ramps of envelope effects get, in milliseconds: as short as their durations
         * can be told. Shorter than the minimum control point duration devices report, 20 ms on a
         * Pixel 10 Pro, which is the ramp devices must be able to play rather than the shortest
         * they take: Android passes shorter ones on, and that vibrator plays them, so that jumps
         * and bursts are as short as the haptics have them. Other vibrators weren't tried
         */
        private const val MIN_RAMP_MS = 1L

        /** The version of Android that has `VibrationEffect.Builder`, as [Build.VERSION.SDK_INT_FULL] */
        private const val TIMELINE_API = Build.VERSION_CODES_FULL.CINNAMON_BUN_2

        // Measured on a Pixel 10 Pro with PulseHandoverProbeTest. A primitive shakes the device
        // about 30 ms after it's asked for, if the vibration before it ended this long before:
        // else the vibrator is still busy with that, and the primitive plays later
        private const val WAVEFORM_RELEASE_MS = 60L
        private const val ENVELOPE_RELEASE_MS = 40L

        // How long after a primitive is asked for the device has played it, less how long the
        // primitive lasts. A vibration asked for sooner starts no sooner, or on other devices
        // might stop the primitive
        private const val PRIMITIVE_LATENCY_MS = 45L

        /** @return Whether the OS has `VibrationEffect.Builder`, which plays vibrations and primitives in one effect */
        @ChecksSdkIntAtLeast(api = TIMELINE_API)
        fun hasVibrationEffectBuilder(): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && Build.VERSION.SDK_INT_FULL >= TIMELINE_API
    }
}

/** The primitive as `VibrationEffect.Composition` and `VibrationEffect.Preset` name it */
private val Primitive.androidId: Int
    @RequiresApi(Build.VERSION_CODES.S)
    get() = when (this) {
        Primitive.LOW_TICK -> VibrationEffect.Composition.PRIMITIVE_LOW_TICK
        Primitive.CLICK -> VibrationEffect.Composition.PRIMITIVE_CLICK
        Primitive.TICK -> VibrationEffect.Composition.PRIMITIVE_TICK
    }

/**
 * How long hapticlabsplayer-core's waveform in place of the primitive lasts, in milliseconds, which
 * is also how long Android has devices aim for
 */
private val Primitive.fallbackMillis: Long
    get() = when (this) {
        Primitive.LOW_TICK -> 12
        Primitive.CLICK -> 12
        Primitive.TICK -> 5
    }
