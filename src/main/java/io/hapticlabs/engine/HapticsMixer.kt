package io.hapticlabs.engine

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Vibrator
import io.hapticlabs.hapticlabsplayer.core.LoadedEffect

/**
 * Plays the haptics of all playbacks on the levels with vibration effects, mixed as if their layers
 * were layers of one, as the vibrator plays one effect at a time. See [mixedHapticsOf].
 *
 * Whenever a playback starts, or stops before its haptics end, the mix plays anew from then on.
 * A pulse playing then plays on, see [playsOn].
 *
 * Haptics that repeat are mixed a stretch of time at a time, each scheduled shortly before the one
 * before it ends.
 *
 * Call all functions from the main thread.
 */
internal class HapticsMixer(private val loader: HapticLoader, private val vibrator: Vibrator) {
    // Of its own, so that dropping the effects it scheduled leaves other messages be
    private val handler = Handler(Looper.getMainLooper())
    private val playbacks = mutableListOf<HapticsPlayback>()

    /** When the haptics of the mix playing end, in milliseconds of uptime */
    private var mixEndUptime = 0L

    /** The pulses of the mix playing, in 48000ths of a second of uptime */
    private var mixPulses: Lazy<List<Pulse>> = lazyOf(emptyList())

    /**
     * Mixes in [loaded], unless its level plays no vibration effects.
     *
     * @param scales What the haptics are scaled by
     * @param startUptimeMillis When the start of the haptics plays, in milliseconds of uptime
     * @param seekMillis Where the haptics start playing, in milliseconds since their start, in the
     * time [scales] stretched. They start there at [startUptimeMillis] + [seekMillis], which is
     * now
     * @return A callback that stops the haptics, unless they ended
     */
    fun play(loaded: LoadedHaptics, scales: HapticScales, startUptimeMillis: Long, seekMillis: Long): () -> Unit {
        if (loaded.hapticSupportLevel !in HapticLoader.EFFECT_LEVELS) {
            return {}
        }
        val playback = HapticsPlayback(loaded, scales, startUptimeMillis)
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
        // Once its haptics end, the vibrator is still, so cancelling would only stop vibrations of
        // others
        val isMixPlaying = now < mixEndUptime
        val playingPulse = if (isMixPlaying) pulsePlayingAt(periodsOf(now), mixPulses.value) else null
        schedule(now, emptyList())
        // Before the effects scheduled play, which they do after this returns
        if (isMixPlaying && (playingPulse == null || !playsOn(playingPulse, mixPulses.value))) {
            vibrator.cancel()
        }
    }

    /**
     * Schedules the effects of the mix of [playbacks] from [from] on, in milliseconds of uptime:
     * all of it, or a stretch of it if haptics repeat, at whose end the next one follows.
     *
     * @param scheduledPulses The pulses scheduled before that may still play, in 48000ths of a
     * second of uptime. The mix plays around them
     */
    private fun schedule(from: Long, scheduledPulses: List<Pulse>) {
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
                playback.scales
            )
        }
        val originTime = periodsOf(origin)
        val single = placed.singleOrNull()?.first
        val effects: List<LoadedEffect>
        val pulses: Lazy<List<Pulse>>
        if (single != null && !single.repeats && single.scales == HapticScales.IDENTITY && single.startUptime == from) {
            // Created while loading
            effects = single.loaded.effects
            pulses = lazy { mixedPulsesOf(haptics) }
        } else {
            val mix = mixedHapticsOf(haptics, scheduledPulses.map { it.movedBy(-originTime) })
            // The latest playback's, where they play on different levels
            effects = loader.vibrationEffectsOf(mix, playbacks.last().loaded.hapticSupportLevel, from - origin)
            pulses = lazyOf(mix.pulses)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            for (effect in effects.filter { origin + it.startOffset >= from }) {
                handler.postAtTime({ vibrator.vibrate(effect.effect) }, origin + effect.startOffset)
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
