package io.hapticlabs.engine

import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import io.hapticlabs.hapticlabsplayer.core.VendorHaptics

/** An effect that plays [startOffset] milliseconds after the start of the haptics it's of */
internal sealed interface TimedEffect {
    val startOffset: Long

    /**
     * How long after it starts the effect after it waits at least, in milliseconds, as starting
     * that stops this one: what a pulse that plays apart takes to play
     */
    val protectedMillis: Long get() = 0
}

/** An effect the vibrator plays */
internal class VibratorEffect(
    val effect: VibrationEffect,
    override val startOffset: Long,
    override val protectedMillis: Long = 0
) : TimedEffect

/** An effect the vendor engine plays, see [VendorHaptics] */
internal class VendorEffect(val effect: VendorHaptics.Effect, override val startOffset: Long) : TimedEffect

/**
 * Plays effects on the vibrator and on the vendor engine, one at a time, as the vibrator alone
 * does.
 *
 * The two don't yield to each other: while the vendor engine plays, the OS drops what the vibrator
 * is asked to play, and what the vendor engine starts while the vibrator plays cancels that and is
 * lost itself. So whichever played last is stopped before the other one plays.
 *
 * Call all functions from the main thread.
 *
 * @param vendorHaptics The vendor engine, if the device plays [VendorEffect]s
 */
internal class HapticsOutput(private val vibrator: Vibrator, private val vendorHaptics: VendorHaptics?) {
    /** The player of the vendor effect played last, unless it was stopped since */
    private var vendorPlayer: VendorHaptics.Player? = null

    /** Whether the vibrator was asked to play since it was last cancelled */
    private var mayVibratorPlay = false

    /** Plays [effect] instead of what's playing */
    fun play(effect: TimedEffect) {
        when (effect) {
            is VibratorEffect -> {
                stopVendorPlayer()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(effect.effect)
                    mayVibratorPlay = true
                }
            }

            is VendorEffect -> {
                if (mayVibratorPlay) {
                    vibrator.cancel()
                    mayVibratorPlay = false
                }
                // Its player takes over from the one playing, without the gap stopping that leaves
                vendorPlayer = vendorHaptics?.attempt("play an effect") {
                    newPlayer(effect.effect).also { start(it) }
                }
            }
        }
    }

    /**
     * Stops what's playing. Cancels the vibrator whether or not an effect of this plays on it, so
     * call it only while one may.
     */
    fun stop() {
        vibrator.cancel()
        mayVibratorPlay = false
        stopVendorPlayer()
    }

    private fun stopVendorPlayer() {
        vendorPlayer?.let { player -> vendorHaptics?.attempt("stop") { stop(player) } }
        vendorPlayer = null
    }
}
