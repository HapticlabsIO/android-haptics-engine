package io.hapticlabs.engine

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Plays the haptics of all playbacks on the levels with vibration effects, mixed as if their layers
 * were layers of one, as the device plays one effect at a time. See [mixedHapticsOf].
 *
 * Whenever a playback starts, or stops before its haptics end, the mix plays anew from then on.
 * A pulse playing then as an effect of its own plays on, see [playsOn].
 *
 * Starting an effect stops the one playing, so an effect waits for the one before it where that
 * is protected, see [TimedEffect.protectedMillis], however late the main thread is.
 *
 * Haptics that repeat are mixed a stretch of time at a time, each scheduled shortly before the one
 * before it ends.
 *
 * Call all functions from the main thread.
 */
internal class HapticsMixer(private val effectComposer: EffectComposer, private val output: HapticsOutput) {
    // Of its own, so that dropping the effects it scheduled leaves other messages be
    private val handler = Handler(Looper.getMainLooper())
    private val playbacks = mutableListOf<HapticsPlayback>()

    /** When the haptics of the mix playing end, in milliseconds of uptime */
    private var mixEndUptime = 0L

    /**
     * The pulses of the mix playing that play as effects of their own, in 48000ths of a second of
     * uptime
     */
    private var mixPulses: Lazy<List<Pulse>> = lazyOf(emptyList())

    /** Until when the effect playing is protected from the next one, in milliseconds of uptime */
    private var protectedUntilUptime = 0L

    /**
     * Mixes in [loaded], unless its level plays no vibration effects.
     *
     * @param scales What the haptics are scaled by
     * @param accuratePulses Whether the pulses are [Pulse.isAccurate]
     * @param startUptimeMillis When the start of the haptics plays, in milliseconds of uptime
     * @param seekMillis Where the haptics start playing, in milliseconds since their start, in the
     * time [scales] stretched. They start there at [startUptimeMillis] + [seekMillis], which is
     * now
     * @return A callback that stops the haptics, unless they ended
     */
    fun play(
        loaded: LoadedHaptics,
        scales: HapticScales,
        accuratePulses: Boolean,
        startUptimeMillis: Long,
        seekMillis: Long
    ): () -> Unit {
        if (loaded.hapticSupportLevel !in EffectComposer.EFFECT_LEVELS) {
            return {}
        }
        val playback = HapticsPlayback(loaded, scales, startUptimeMillis, accuratePulses)
        playbacks += playback
        // Rather than the uptime, which may have ticked on since the playback started, so that the
        // effects starting then play
        remix(startUptimeMillis + seekMillis)
        return {
            val stopTime = SystemClock.uptimeMillis()
            val wasPlaying = playbacks.remove(playback)
            if (wasPlaying && stopTime < playback.hapticsEndUptime) {
                remix(stopTime)
            }
        }
    }

    /**
     * Plays the mix of [playbacks] from [now] on, in milliseconds of uptime, instead of the mix
     * playing.
     */
    private fun remix(now: Long) {
        handler.removeCallbacksAndMessages(null)
        // Once its haptics end, the device is still, so stopping would only stop vibrations of
        // others
        val isMixPlaying = now < mixEndUptime
        val playingPulse = if (isMixPlaying) pulsePlayingAt(periodsOf(now), mixPulses.value) else null
        schedule(now, emptyList())
        // Before the effects scheduled play, which they do after this returns
        if (isMixPlaying && (playingPulse == null || !playsOn(playingPulse, mixPulses.value))) {
            output.stop()
            protectedUntilUptime = 0
        }
    }

    /**
     * Plays [effect] now, or once the effect before it is no longer protected: a main thread that
     * is late plays effects closer together than they're scheduled, where one would stop the other.
     */
    private fun play(effect: TimedEffect) {
        if (SystemClock.uptimeMillis() < protectedUntilUptime) {
            handler.postAtTime({ play(effect) }, protectedUntilUptime)
            return
        }
        output.play(effect)
        // From when the vibrator has it, which may take it a while
        protectedUntilUptime = SystemClock.uptimeMillis() + effect.protectedMillis
    }

    /**
     * Schedules the effects of the mix of [playbacks] from [from] on, in milliseconds of uptime:
     * all of it, or a stretch of it if haptics repeat, at whose end the next one follows. A
     * playback with a native effect playing alone, unscaled, from its start plays that instead.
     *
     * @param scheduledPulses The pulses scheduled before that may still play as effects of their
     * own, in 48000ths of a second of uptime. The mix plays around them
     */
    private fun schedule(from: Long, scheduledPulses: List<Pulse>) {
        val unscaledFromTheStart = playbacks.filter { it.hapticsEndUptime > from }.singleOrNull()
            ?.takeIf { it.scales == HapticScales.IDENTITY && it.startUptime == from }
        if (unscaledFromTheStart?.loaded?.nativeEffect != null) {
            // It plays all of the haptics, what repeats too, so no stretch follows
            handler.postAtTime({ play(VibratorEffect(unscaledFromTheStart.loaded.nativeEffect, 0)) }, from)
            mixEndUptime = unscaledFromTheStart.hapticsEndUptime
            // Its pulses play within it, so a mix taking over stops it
            mixPulses = lazyOf(emptyList())
            return
        }

        val until = stretchEndFrom(from)
        val placed = playbacks.mapNotNull { playback ->
            playback.partsPlaying(from, until).takeIf { it.isNotEmpty() }?.let { playback to it }
        }
        // The mix starts with its earliest part
        val origin = placed.minOfOrNull { (_, parts) -> parts.first().startUptime }
        if (origin == null) {
            mixEndUptime = 0
            mixPulses = lazyOf(scheduledPulses)
            return
        }

        val haptics = placed.map { (playback, parts) ->
            PlacedHaptics(
                parts.map { part ->
                    HapticsPart(
                        part.haptics,
                        periodsOf(part.startUptime - origin),
                        part.endUptime?.let { periodsOf(it - origin) } ?: Long.MAX_VALUE
                    )
                },
                playback.scales,
                playback.accuratePulses
            )
        }
        val originTime = periodsOf(origin)
        // The latest playback's, where they play on different levels
        val hapticSupportLevel = playbacks.last().loaded.hapticSupportLevel
        val pulsePlayback = effectComposer.pulsePlaybackOf(hapticSupportLevel)
        val single = placed.singleOrNull()?.first
        val effects: List<TimedEffect>
        val pulses: Lazy<List<Pulse>>
        if (single != null && !single.repeats && single.scales == HapticScales.IDENTITY && single.startUptime == from &&
            // Only overlaid pulses play the same whether or not they're accurate
            (!single.accuratePulses || pulsePlayback is PulsePlayback.Overlaid)
        ) {
            // Created while loading
            effects = single.loaded.effects
            pulses = lazy { mixedHapticsOf(haptics, pulsePlayback).apartPulses }
        } else {
            val mix = mixedHapticsOf(haptics, pulsePlayback, scheduledPulses.map { it.movedBy(-originTime) })
            effects = effectComposer.effectsOf(mix, hapticSupportLevel, from - origin)
            pulses = lazyOf(mix.apartPulses)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            for (effect in effects.filter { origin + it.startOffset >= from }) {
                handler.postAtTime({ play(effect) }, origin + effect.startOffset)
            }
        }
        mixEndUptime = until ?: playbacks.maxOf { it.hapticsEndUptime }
        mixPulses = lazy {
            scheduledPulses + pulses.value.map { it.movedBy(originTime) }
        }
        if (until != null) {
            // Ahead of time, so that mixing doesn't delay what starts the next stretch
            val nextScheduleUptime = until - STRETCH_LEAD_MS
            handler.postAtTime({
                schedule(until, mixPulses.value.filter { it.span.end > periodsOf(nextScheduleUptime) })
            }, nextScheduleUptime)
        }
    }

    /**
     * @return Until when to mix from [from] on, in milliseconds of uptime, if haptics repeat: where
     * a cycle of the earliest of them starts, once all other haptics ended and
     * [REPEATING_STRETCH_MS] passed. Null if none repeat, so that all of the mix is mixed at once
     */
    private fun stretchEndFrom(from: Long): Long? {
        val repeating = playbacks.firstOrNull { it.repeats } ?: return null
        val earliestEnd = maxOf(
            from + REPEATING_STRETCH_MS,
            playbacks.filter { !it.repeats }.maxOfOrNull { it.hapticsEndUptime } ?: 0
        )
        return repeating.cycleStartFrom(earliestEnd)
    }

    private fun Pulse.movedBy(periods: Long) = copy(span = TimeSpan(span.start + periods, span.end + periods))

    private companion object {
        /** How much of haptics that repeat is mixed at a time, at least, in milliseconds */
        const val REPEATING_STRETCH_MS = 10_000L

        /** How long before a stretch of haptics that repeat ends the next one is mixed */
        const val STRETCH_LEAD_MS = 200L
    }
}
