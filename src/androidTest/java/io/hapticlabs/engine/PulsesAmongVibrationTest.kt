package io.hapticlabs.engine

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.hapticlabs.engine.TestHaptics.CLICK_AT_300
import io.hapticlabs.engine.TestHaptics.LOW_TICK_AT_300
import io.hapticlabs.engine.TestHaptics.TICK_AT_300
import io.hapticlabs.engine.TestHaptics.WEAK_VIBRATION
import io.hapticlabs.engine.pulseprobe.VibrationRecord
import io.hapticlabs.engine.pulseprobe.VibrationRecords
import io.hapticlabs.engine.pulseprobe.isDisturbed
import io.hapticlabs.engine.pulseprobe.millisOfDayOf
import io.hapticlabs.engine.pulseprobe.sinceMillisOfDay
import io.hapticlabs.engine.vendorprobe.NANOS_PER_MS
import io.hapticlabs.engine.vendorprobe.VibrationRecorder
import io.hapticlabs.engine.vendorprobe.shakeEnvelopeOf
import io.hapticlabs.engine.vendorprobe.showProbeActivity
import io.hapticlabs.hapticlabsplayer.core.HapticDevice
import io.hapticlabs.hapticlabsplayer.core.getVibrator
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.util.Locale
import kotlin.math.ceil

/**
 * Whether a pulse in the middle of a vibration plays as the primitive it is on the levels with
 * vibration effects, however their effects play pulses, see [PulsePlayback]. It tells from the
 * accelerometer, see [VibrationRecorder], so the device must lie still. The device vibrates for a
 * few minutes.
 *
 * Each pulse plays [trialCount] times, 7 by default. The argument `pulseTrials` sets another
 * count, such as 60 to tell with confidence that at least 95% of pulses play.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
class PulsesAmongVibrationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = HapticDevice(context)
    private val vibrator = getVibrator(context)
    private val vibrationRecords = VibrationRecords(instrumentation)
    private val trialCount = InstrumentationRegistry.getArguments().getString("pulseTrials")?.toInt() ?: DEFAULT_TRIAL_COUNT

    @Before
    fun requiresPrimitives() {
        assumeTrue(
            "The device plays no primitives",
            vibrator.areAllPrimitivesSupported(
                VibrationEffect.Composition.PRIMITIVE_CLICK,
                VibrationEffect.Composition.PRIMITIVE_TICK,
                VibrationEffect.Composition.PRIMITIVE_LOW_TICK
            )
        )
        instrumentation.showProbeActivity()
    }

    @Test
    fun playsAccuratePulsesAmongOnOffVibration() {
        assertPulsesPlay(Engine(hapticSupportLevel = 1, composesTimelines = false), ALL_PULSES)
    }

    @Test
    fun playsAccuratePulsesAmongAmplitudeVibration() {
        assertPulsesPlay(Engine(hapticSupportLevel = 2, composesTimelines = false), ALL_PULSES)
    }

    @Test
    fun playsAccuratePulsesAmongEnvelopeEffects() {
        assumeTrue("The device plays no envelope effects", device.capabilities.supportsEnvelopeEffects)

        assertPulsesPlay(Engine(hapticSupportLevel = 4, composesTimelines = false), ALL_PULSES)
    }

    private fun assumeOsPlaysVibrationsAndPrimitivesInOneEffect() {
        assumeTrue(
            "Android ${Build.VERSION.RELEASE} has no VibrationEffect.Builder",
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.CINNAMON_BUN_2
        )
    }

    @Test
    fun playsPulsesAndOnOffVibrationInOneEffect() {
        assumeOsPlaysVibrationsAndPrimitivesInOneEffect()

        assertPulsesPlay(Engine(hapticSupportLevel = 1, composesTimelines = true), ALL_PULSES)
    }

    @Test
    fun playsPulsesAndAmplitudeVibrationInOneEffect() {
        assumeOsPlaysVibrationsAndPrimitivesInOneEffect()

        assertPulsesPlay(Engine(hapticSupportLevel = 2, composesTimelines = true), ALL_PULSES)
    }

    @Test
    fun playsPulsesAndEnvelopesInOneEffect() {
        assumeTrue("The device plays no envelope effects", device.capabilities.supportsEnvelopeEffects)
        assumeOsPlaysVibrationsAndPrimitivesInOneEffect()

        assertPulsesPlay(Engine(hapticSupportLevel = 4, composesTimelines = true), ALL_PULSES)
    }

    @Test
    fun leavesAPulseItsSilenceWhileTheMainThreadIsLate() {
        val engine = Engine(hapticSupportLevel = 2, composesTimelines = false)
        val vibrationWithPulse = engine.load(WEAK_VIBRATION, TICK_AT_300)
        val silenceMillis = engine.silenceAfterPulseOf(vibrationWithPulse)

        VibrationRecorder(context).use { recorder ->
            repeat(trialCount) {
                // Busy from before the pulse is due until after the vibration after it is, so that
                // both would be asked for at once
                val trial = undisturbed {
                    engine.play(vibrationWithPulse, accuratePulses = true, recorder, RECORDED_AFTER_PULSE_MS, mainThreadStallMillis = silenceMillis + 30)
                }

                val pulse = trial.records.single { it.isPrimitive }
                val vibrationAfter = trial.records.filter { !it.isPrimitive }.maxBy { it.createdMillisOfDay }
                val pause = sinceMillisOfDay(pulse.createdMillisOfDay, vibrationAfter.createdMillisOfDay)
                assertTrue(
                    "The vibration was asked for $pause ms after the pulse, which takes $silenceMillis ms",
                    pause >= silenceMillis - CLOCK_TOLERANCE_MS
                )
            }
        }
    }

    @Test
    fun keepsVibratingWhileAPulsePlaysAsABurst() {
        assertKeepsVibratingThroughABurst(Engine(hapticSupportLevel = 2, composesTimelines = false))
    }

    @Test
    fun keepsVibratingWhileAPulsePlaysAsABurstInOneEffect() {
        assumeTrue("The device plays no envelope effects", device.capabilities.supportsEnvelopeEffects)
        assumeOsPlaysVibrationsAndPrimitivesInOneEffect()

        assertKeepsVibratingThroughABurst(Engine(hapticSupportLevel = 4, composesTimelines = true))
    }

    /** Asserts that a vibration with a pulse that isn't accurate in its middle doesn't drop out for it */
    private fun assertKeepsVibratingThroughABurst(engine: Engine) {
        val vibrationWithPulse = engine.load(WEAK_VIBRATION, CLICK_AT_300)

        VibrationRecorder(context).use { recorder ->
            // Until the vibration is about to end
            val shake = undisturbed { engine.play(vibrationWithPulse, accuratePulses = false, recorder, AFTER_PULSE_MS - 50) }.shake

            assertTrue("Shake per $WINDOW_MS ms: $shake", shake.min() >= shake.sorted()[shake.size / 2] / 2)
        }
    }

    /**
     * Asserts that at least 95% of [pulses] in the middle of a vibration play: that the device
     * shakes for each about as it does for the pulse alone, once the vibration has stopped for it.
     */
    private fun assertPulsesPlay(engine: Engine, pulses: List<TestHaptics>) {
        val results = mutableListOf<String>()
        var playedCount = 0
        VibrationRecorder(context).use { recorder ->
            for (pulse in pulses) {
                val alone = engine.load(pulse)
                val amongVibration = engine.load(WEAK_VIBRATION, pulse)
                val silenceMillis = engine.silenceAfterPulseOf(amongVibration)
                val bumpAlone = List(CALIBRATION_COUNT) {
                    bumpOf(undisturbed { engine.play(alone, accuratePulses = true, recorder, RECORDED_AFTER_PULSE_MS) }, silenceMillis)
                }.sorted()[CALIBRATION_COUNT / 2]
                val trials = List(trialCount) {
                    undisturbed { engine.play(amongVibration, accuratePulses = true, recorder, RECORDED_AFTER_PULSE_MS) }
                }
                val (played, lost) = trials.partition { bumpOf(it, silenceMillis) >= MIN_BUMP_RATIO * bumpAlone }
                playedCount += played.size
                results += String.format(Locale.ROOT, "%s: %d of %d played. Alone it shakes %.2f m/s² more", pulse, played.size, trialCount, bumpAlone)
                results += lost.map { trial ->
                    val shake = trial.shake.joinToString(" ") { String.format(Locale.ROOT, "%.2f", it) }
                    "  Lost: shake per $WINDOW_MS ms from ${BEFORE_PULSE_WINDOWS * WINDOW_MS} ms before it: $shake\n" +
                            trial.records.joinToString("\n") { "    ${it.describedSince(trial.startWallClock)}" }
                }
            }
        }
        val pulseCount = pulses.size * trialCount
        val summary = "$playedCount of $pulseCount pulses played on $engine\n${results.joinToString("\n")}"
        Log.i(TAG, summary)
        assertTrue(summary, playedCount >= ceil(MIN_PLAYED_RATIO * pulseCount))
    }

    /**
     * @param silenceMillis How long after the pulse the vibration after it is asked for
     * @return How much more the device shook for the pulse of [trial] than before it, in m/s²: the
     * most that two windows in a row, from when the pulse was asked for until the vibration after
     * it played, are above the quietest window before them. What a vibration that still fades
     * shakes the device isn't above what it did before
     */
    private fun bumpOf(trial: Trial, silenceMillis: Long): Double {
        // The vibrator service starts the vibration once the pulse has played, which may be late
        val vibrationAfterStart = trial.records.filter { !it.isPrimitive }
            .mapNotNull { it.startMillisOfDay }
            .map { sinceMillisOfDay(millisOfDayOf(trial.startWallClock), it) - PULSE_MS }
            .filter { it > 0 }
            .minOrNull()
        // The windows before the one in which the vibration starts, so that it isn't taken for the pulse.
        // In one effect, the vibration starts no sooner than it's due, a window later for a late pulse
        val windowCount = ((vibrationAfterStart ?: (silenceMillis + WINDOW_MS)) / WINDOW_MS).toInt()
            .coerceIn(2, trial.shake.size - BEFORE_PULSE_WINDOWS)
        return (BEFORE_PULSE_WINDOWS until BEFORE_PULSE_WINDOWS + windowCount - 1).maxOf { first ->
            (trial.shake[first] + trial.shake[first + 1]) / 2 - trial.shake.take(first).min()
        }
    }

    /** How the device shook around a pulse, and what the vibrator service says of the effects that played */
    private class Trial(
        /** When the haptics started to play, in `System.currentTimeMillis` */
        val startWallClock: Long,
        /**
         * Per window of [WINDOW_MS], from [BEFORE_PULSE_WINDOWS] windows before the pulse was asked
         * for. 0 for windows without readings
         */
        val shake: List<Double>,
        val records: List<VibrationRecord>
    )

    /** @return The trial that [play] plays, once it ran without another app vibrating meanwhile */
    private fun undisturbed(play: () -> Trial): Trial {
        vibrationRecords.takeNew()
        repeat(MAX_ATTEMPT_COUNT) {
            val trial = play()
            val records = vibrationRecords.takeNew()
            if (!isDisturbed(records)) {
                return Trial(trial.startWallClock, trial.shake, records)
            }
        }
        throw AssertionError("Another app vibrated in each of $MAX_ATTEMPT_COUNT attempts")
    }

    /** The parts of the engine that play haptics as effects of [hapticSupportLevel] */
    private inner class Engine(private val hapticSupportLevel: Int, private val composesTimelines: Boolean) {
        private val effectComposer = EffectComposer(device, vibrator, composesTimelines = composesTimelines)
        private val loader =
            HapticLoader(context, device, RenderCache(temporaryFolder.newFolder(), HapticLoader.RENDER_VERSION), effectComposer)
        private val mixer = HapticsMixer(effectComposer, HapticsOutput(vibrator, null))
        private val mainHandler = Handler(Looper.getMainLooper())

        fun load(vararg haptics: TestHaptics): LoadedHaptics {
            val file = temporaryFolder.newFile().apply { writeBytes(testFileOf(*haptics)) }
            return loader.load(file.absolutePath, TestFormat, hapticSupportLevel, HapticScales.IDENTITY)
        }

        /** @return How long the layers stay silent after the pulse of [loaded] starts, in milliseconds */
        fun silenceAfterPulseOf(loaded: LoadedHaptics): Long {
            val placed = PlacedHaptics(loaded.haptics, HapticScales.IDENTITY, 0, accuratePulses = true)
            val pulse = mixedHapticsOf(listOf(placed), effectComposer.pulsePlaybackOf(hapticSupportLevel)).pulses.single()
            return ((pulse.span.end - pulse.span.start) / PERIODS_PER_MILLISECOND).toLong()
        }

        /**
         * Plays [loaded], whose pulse is [PULSE_MS] in.
         *
         * @param mainThreadStallMillis How long the main thread, which plays the effects, is busy
         * from just before the pulse is due
         * @return How the device shook until [untilMillisAfterPulse] after the pulse was asked for
         */
        fun play(
            loaded: LoadedHaptics,
            accuratePulses: Boolean,
            recorder: VibrationRecorder,
            untilMillisAfterPulse: Long,
            mainThreadStallMillis: Long = 0
        ): Trial {
            var startNanos = 0L
            var startWallClock = 0L
            instrumentation.runOnMainSync {
                val startUptime = SystemClock.uptimeMillis()
                startNanos = SystemClock.elapsedRealtimeNanos()
                startWallClock = System.currentTimeMillis()
                if (mainThreadStallMillis > 0) {
                    mainHandler.postAtTime({ SystemClock.sleep(mainThreadStallMillis) }, startUptime + PULSE_MS - 1)
                }
                mixer.play(loaded, HapticScales.IDENTITY, accuratePulses, startUptime, 0)
            }
            // Until it played and faded, and its readings arrived
            SystemClock.sleep(PULSE_MS + AFTER_PULSE_MS + SETTLE_MS)
            val fromNanos = startNanos + (PULSE_MS - BEFORE_PULSE_WINDOWS * WINDOW_MS) * NANOS_PER_MS
            val untilNanos = startNanos + (PULSE_MS + untilMillisAfterPulse) * NANOS_PER_MS
            val shake = shakeEnvelopeOf(recorder.take(fromNanos, untilNanos), fromNanos, untilNanos, WINDOW_MS * NANOS_PER_MS)
            return Trial(startWallClock, shake.map { if (it.isNaN()) 0.0 else it }, emptyList())
        }

        override fun toString() = "level $hapticSupportLevel" + if (composesTimelines) " in one effect" else ""
    }

    private companion object {
        const val TAG = "PulsesAmongVibration"
        const val DEFAULT_TRIAL_COUNT = 7
        const val CALIBRATION_COUNT = 3
        const val MAX_ATTEMPT_COUNT = 5
        val ALL_PULSES = listOf(CLICK_AT_300, TICK_AT_300, LOW_TICK_AT_300)

        /** When the pulse of the test haptics starts, in milliseconds */
        const val PULSE_MS = 300L

        /** How long the test haptics last after their pulse starts, in milliseconds */
        const val AFTER_PULSE_MS = 300L

        /** Until when after the pulse the device is recorded, in milliseconds: until any pulse has played, a late one too */
        const val RECORDED_AFTER_PULSE_MS = 200L
        const val SETTLE_MS = 150L
        const val WINDOW_MS = 10L

        /** How many windows before the pulse tell how quiet the device got for it */
        const val BEFORE_PULSE_WINDOWS = 3

        /**
         * How much more than before it a pulse shakes the device at least, of what it does alone.
         * Right after strong vibration, a tick shakes it about half as much
         */
        const val MIN_BUMP_RATIO = 0.3
        const val MIN_PLAYED_RATIO = 0.95

        /** How far the times of the vibrator service and of the app are apart at most, in milliseconds */
        const val CLOCK_TOLERANCE_MS = 3L
    }
}
