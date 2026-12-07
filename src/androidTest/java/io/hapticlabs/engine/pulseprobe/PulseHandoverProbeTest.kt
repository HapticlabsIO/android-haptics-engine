package io.hapticlabs.engine.pulseprobe

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.hapticlabs.engine.vendorprobe.NANOS_PER_MS
import io.hapticlabs.engine.vendorprobe.VibrationRecorder
import io.hapticlabs.engine.vendorprobe.shakeEnvelopeOf
import io.hapticlabs.engine.vendorprobe.showProbeActivity
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Finds out how much silence a primitive needs on this device to play between two vibrations: a
 * vibration ends [Trial.leadMillis] before the primitive is asked for, and the next is asked for
 * [Trial.tailMillis] after it. Each of the three is an effect of its own, as on the levels and
 * Android versions that can't hold them in one effect, or with the argument `composed=true` they
 * are one effect of `VibrationEffect.Builder`. The silences that `EffectComposer` leaves around
 * pulses are from what this found.
 *
 * It writes a row per trial to a CSV, which Gradle pulls into
 * `build/outputs/connected_android_test_additional_output`: what the vibrator service says became
 * of each effect, whether another app vibrated meanwhile, which disturbs the trial, and how the
 * device shook around the primitive, see [VibrationRecorder].
 *
 * It's a probe rather than a test of the engine, so it only runs when asked for, with
 * `-Pandroid.testInstrumentationRunnerArguments.pulseHandoverProbe=true`. The arguments `surrounds`,
 * `primitives`, `leads`, `tails` and `trials` choose what it tries, see [trials].
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
class PulseHandoverProbeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val vibrator = checkNotNull(context.getSystemService(Vibrator::class.java))
    private val arguments = InstrumentationRegistry.getArguments()

    private val vibrationRecords = VibrationRecords(instrumentation)

    /** Whether a trial's vibrations and primitive are one effect, which takes Android 17 */
    private val isComposed = arguments.getString("composed") == "true"

    @Before
    fun onlyWhenAskedFor() {
        assumeTrue(
            "Runs with -Pandroid.testInstrumentationRunnerArguments.$ARGUMENT=true",
            arguments.getString(ARGUMENT) == "true"
        )
    }

    @Test
    fun reportsWhatBecomesOfPrimitivesBetweenVibrations() {
        instrumentation.showProbeActivity()
        val directory = (arguments.getString("additionalTestOutputDir")?.let(::File) ?: checkNotNull(context.getExternalFilesDir(null)))
            .apply { mkdirs() }
        val csvFile = File(directory, "pulse-handover.csv")
        val thread = HandlerThread("PulseHandoverProbe").apply { start() }
        try {
            VibrationRecorder(context).use { recorder ->
                csvFile.printWriter().use { csv ->
                    val shakeColumns = (-SHAKE_BEFORE_MS until SHAKE_AFTER_MS step SHAKE_WINDOW_MS).joinToString(",") { "shake_$it" }
                    csv.println("surround,primitive,lead,tail,trial,disturbed,${EffectRole.entries.joinToString(",") { it.columns }},$shakeColumns")
                    // What was there before isn't about the trials
                    vibrationRecords.takeNew()
                    for (trial in trials()) {
                        csv.println(run(trial, Handler(thread.looper), recorder))
                        csv.flush()
                    }
                }
            }
        } finally {
            thread.quitSafely()
        }
        Log.i(TAG, "Trials written to $csvFile")
        assertTrue(csvFile.length() > 0)
    }

    /**
     * @return The trials the arguments ask for, each combination [trialCount] times: of
     * `surrounds` (of [Surround], those the device plays by default), `primitives` (of
     * [PRIMITIVES], all by default), `leads` and `tails` (in milliseconds, "none" for no vibration
     * after)
     */
    private fun trials(): List<Trial> {
        val surrounds = listArgument("surrounds")?.map { Surround.valueOf(it.uppercase(Locale.ROOT)) }
            ?: Surround.entries.filter { it.isPlayedBy(vibrator) }
        val primitives = listArgument("primitives") ?: PRIMITIVES.keys.toList()
        val leads = listArgument("leads")?.map { it.toLong() } ?: listOf(0L)
        val tails = listArgument("tails")?.map { it.toLongOrNull() } ?: listOf(null)
        val trialCount = arguments.getString("trials")?.toInt() ?: DEFAULT_TRIAL_COUNT
        return surrounds.flatMap { surround ->
            primitives.flatMap { primitive ->
                leads.flatMap { lead ->
                    tails.flatMap { tail -> List(trialCount) { Trial(surround, primitive, lead, tail, it) } }
                }
            }
        }
    }

    private fun listArgument(name: String): List<String>? = arguments.getString(name)?.split(",")?.map { it.trim() }

    /** @return The row of [trial] for the CSV, once it played */
    private fun run(trial: Trial, handler: Handler, recorder: VibrationRecorder): String {
        val startUptime = SystemClock.uptimeMillis() + PREPARE_MS
        val pulseUptime = startUptime + BEFORE_MS
        val untilPulseMillis = pulseUptime - SystemClock.uptimeMillis()
        val pulseNanos = SystemClock.elapsedRealtimeNanos() + untilPulseMillis * NANOS_PER_MS
        val pulseWallClock = System.currentTimeMillis() + untilPulseMillis

        if (isComposed) {
            val effect = composedEffectOf(trial)
            handler.postAtTime({ vibrator.vibrate(effect) }, startUptime)
        } else {
            handler.postAtTime({ vibrator.vibrate(trial.surround.vibrationOf(BEFORE_MS - trial.leadMillis)) }, startUptime)
            PRIMITIVES[trial.primitive]?.let { primitiveId ->
                val primitive = VibrationEffect.startComposition().addPrimitive(primitiveId).compose()
                handler.postAtTime({ vibrator.vibrate(primitive) }, pulseUptime)
            }
            trial.tailMillis?.let { tail ->
                handler.postAtTime({ vibrator.vibrate(trial.surround.vibrationOf(AFTER_MS)) }, pulseUptime + tail)
            }
        }
        // Until all of it played and faded, and its readings arrived
        SystemClock.sleep(pulseUptime + (trial.tailMillis ?: 0) + AFTER_MS + SETTLE_MS - SystemClock.uptimeMillis())

        val newRecords = vibrationRecords.takeNew()
        val records = newRecords.filter { it.isOwn }.associateBy { record ->
            val createdSincePulse = sinceMillisOfDay(millisOfDayOf(pulseWallClock), record.createdMillisOfDay)
            when {
                record.isPrimitive -> EffectRole.PULSE
                createdSincePulse < 0 -> EffectRole.BEFORE
                else -> EffectRole.AFTER
            }
        }
        val recordColumns = EffectRole.entries.joinToString(",") { role ->
            records[role]?.let { record ->
                val pulseMillisOfDay = millisOfDayOf(pulseWallClock)
                listOf(
                    record.status,
                    sinceMillisOfDay(pulseMillisOfDay, record.createdMillisOfDay),
                    record.startMillisOfDay?.let { sinceMillisOfDay(pulseMillisOfDay, it) } ?: "",
                    record.endMillisOfDay?.let { sinceMillisOfDay(pulseMillisOfDay, it) } ?: ""
                ).joinToString(",")
            } ?: ",,,"
        }
        val fromNanos = pulseNanos - SHAKE_BEFORE_MS * NANOS_PER_MS
        val untilNanos = pulseNanos + SHAKE_AFTER_MS * NANOS_PER_MS
        val shake = shakeEnvelopeOf(recorder.take(fromNanos, untilNanos), fromNanos, untilNanos, SHAKE_WINDOW_MS * NANOS_PER_MS)
            .joinToString(",") { String.format(Locale.ROOT, "%.3f", it) }
        return "${trial.surround},${trial.primitive},${trial.leadMillis},${trial.tailMillis ?: "none"},${trial.index},${isDisturbed(newRecords)},$recordColumns,$shake"
    }

    /**
     * @return The vibration before the primitive, the primitive and the vibration after it of
     * [trial] as one effect
     */
    private fun composedEffectOf(trial: Trial): VibrationEffect {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.CINNAMON_BUN_2) {
            "Android ${Build.VERSION.RELEASE} has no VibrationEffect.Builder"
        }
        val builder = VibrationEffect.Builder()
            .addEvents(0, trial.surround.vibrationOf(BEFORE_MS - trial.leadMillis).events)
        PRIMITIVES[trial.primitive]?.let { builder.addPreset(BEFORE_MS, VibrationEffect.Preset.create(it)) }
        trial.tailMillis?.let { builder.addEvents(BEFORE_MS + it, trial.surround.vibrationOf(AFTER_MS).events) }
        return builder.build()
    }

    private companion object {
        const val TAG = "PulseHandoverProbe"
        const val ARGUMENT = "pulseHandoverProbe"
        const val DEFAULT_TRIAL_COUNT = 10

        /** How long before the vibration before the primitive a trial is scheduled, in milliseconds */
        const val PREPARE_MS = 100L

        /** How long after the start of the vibration before it the primitive is asked for, in milliseconds */
        const val BEFORE_MS = 250L

        /** How long the vibration after the primitive lasts, in milliseconds */
        const val AFTER_MS = 200L
        const val SETTLE_MS = 150L

        /** From when before the primitive until when after it the CSV has how the device shook, in milliseconds */
        const val SHAKE_BEFORE_MS = 100L
        const val SHAKE_AFTER_MS = 400L
        const val SHAKE_WINDOW_MS = 10L
    }
}

/** The primitives pulses play as, by the names of the argument. Any other name plays none, as a control */
private val PRIMITIVES = mapOf(
    "click" to VibrationEffect.Composition.PRIMITIVE_CLICK,
    "tick" to VibrationEffect.Composition.PRIMITIVE_TICK,
    "lowTick" to VibrationEffect.Composition.PRIMITIVE_LOW_TICK
)

/** What a trial plays around the primitive: the kind of effect a haptic support level plays layers as */
private enum class Surround {
    /** Level 1: a waveform that is on */
    ON_OFF {
        override fun vibrationOf(durationMillis: Long): VibrationEffect =
            VibrationEffect.createWaveform(longArrayOf(durationMillis), intArrayOf(FULL_AMPLITUDE), NO_REPEAT)
    },

    /** Level 2: a waveform of an amplitude, weak so that the primitive stands out */
    AMPLITUDE {
        override fun vibrationOf(durationMillis: Long): VibrationEffect =
            VibrationEffect.createWaveform(longArrayOf(durationMillis), intArrayOf(WEAK_AMPLITUDE), NO_REPEAT)
    },

    /** Level 4: a basic envelope effect, as weak, with ramps as short as the engine's */
    ENVELOPE {
        override fun isPlayedBy(vibrator: Vibrator): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && vibrator.areEnvelopeEffectsSupported()

        override fun vibrationOf(durationMillis: Long): VibrationEffect {
            check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA)
            return VibrationEffect.BasicEnvelopeBuilder()
                .setInitialSharpness(SHARPNESS)
                .addControlPoint(WEAK_INTENSITY, SHARPNESS, RAMP_MS)
                .addControlPoint(WEAK_INTENSITY, SHARPNESS, durationMillis - 2 * RAMP_MS)
                .addControlPoint(0f, SHARPNESS, RAMP_MS)
                .build()
        }
    };

    open fun isPlayedBy(vibrator: Vibrator): Boolean = true

    abstract fun vibrationOf(durationMillis: Long): VibrationEffect

    private companion object {
        const val FULL_AMPLITUDE = 255
        const val WEAK_AMPLITUDE = 64
        const val WEAK_INTENSITY = 0.25f
        const val SHARPNESS = 0.5f
        const val RAMP_MS = 1L
        const val NO_REPEAT = -1
    }
}

private class Trial(
    val surround: Surround,
    val primitive: String,
    /** How long before the primitive is asked for the vibration before it ends, in milliseconds */
    val leadMillis: Long,
    /** How long after the primitive the vibration after it is asked for, in milliseconds. Null for none */
    val tailMillis: Long?,
    val index: Int
)

/** Which of a trial's effects a record of the vibrator service is of */
private enum class EffectRole {
    BEFORE, PULSE, AFTER;

    /** The columns of the CSV about the effect. Its times are in milliseconds since the primitive was asked for */
    val columns: String
        get() = name.lowercase(Locale.ROOT).let { "${it}_status,${it}_created,${it}_start,${it}_end" }
}
