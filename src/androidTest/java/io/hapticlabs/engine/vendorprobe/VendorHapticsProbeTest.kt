package io.hapticlabs.engine.vendorprobe

import android.app.ActivityManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.hapticlabs.engine.vendorprobe.HePatterns.constant
import io.hapticlabs.engine.vendorprobe.HePatterns.plateau
import io.hapticlabs.engine.vendorprobe.HePatterns.twoLevels
import io.hapticlabs.engine.vendorprobe.HePatterns.version1
import io.hapticlabs.engine.vendorprobe.HePatterns.version2
import io.hapticlabs.hapticlabsplayer.core.HapticDevice
import io.hapticlabs.hapticlabsplayer.core.VendorHaptics
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.PrintWriter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Finds out what the haptics engine some Android builds ship in the OS plays on this device, see
 * [VendorHaptics], and whether the device vibrates then, see [VibrationRecorder]. It writes what
 * it finds to a report and the accelerometer's readings to a CSV, which Gradle pulls into
 * `build/outputs/connected_android_test_additional_output`.
 *
 * It's a probe rather than a test of the engine, so it only runs when asked for, with
 * `-Pandroid.testInstrumentationRunnerArguments.vendorHapticsProbe=true`. The device vibrates for
 * up to a minute then.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.O)
class VendorHapticsProbeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val vibrator = checkNotNull(context.getSystemService(Vibrator::class.java))

    /** The lines of `dumpsys vibrator_manager` that were reported, or there before the trials */
    private val knownVibratorManagerLines = mutableSetOf<String>()

    /** What the bars of all trials are relative to, in m/s²: the strongest shake of the first */
    private var fullScaleShake: Double? = null

    @Before
    fun onlyWhenAskedFor() {
        assumeTrue(
            "Runs with -Pandroid.testInstrumentationRunnerArguments.$ARGUMENT=true",
            InstrumentationRegistry.getArguments().getString(ARGUMENT) == "true"
        )
    }

    @Test
    fun reportsWhatTheVendorEnginePlays() {
        val directory = outputDirectory()
        val reportFile = File(directory, "$FILE_NAME.txt")
        Report(reportFile).use { report ->
            report.section("Foreground")
            report.line(instrumentation.showProbeActivity())
            reportDevice(report)
            report.section("Classes an app can load")
            KNOWN_VENDOR_CLASSES.forEach { report.lines(describeClass(it)) }
            val api = VendorHaptics.load()
            report.section("Engine")
            report.lines(api?.describe() ?: listOf("None, so only the controls play"))

            reportTrials(report, File(directory, "$FILE_NAME-acceleration.csv"), controlTrials() + api?.let(::vendorTrials).orEmpty())
            report.section("dumpsys vibrator_manager")
            report.line(instrumentation.shell("dumpsys vibrator_manager"))
        }
        Log.i(TAG, "Report written to $reportFile")
        assertTrue(reportFile.length() > 0)
    }

    /** Where Gradle pulls files from after the tests, else the app's own files */
    private fun outputDirectory(): File {
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File)
            ?: checkNotNull(context.getExternalFilesDir(null))
        directory.mkdirs()
        return directory
    }

    private fun reportDevice(report: Report) {
        val processState = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
        report.section("Device")
        report.line("${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}), Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.DISPLAY}")
        report.line(Build.FINGERPRINT)
        report.line("${HapticDevice(context).capabilities}")
        report.line("Target SDK of this app: ${context.applicationInfo.targetSdkVersion}")
        report.line("Hidden APIs kept from this app, as from apps by default: ${hiddenApisAreEnforced()}")
        report.line("Importance of this process, where 100 is the foreground: ${processState.importance}")
        report.line("Shared libraries: ${context.packageManager.systemSharedLibraryNames?.sorted()}")
        report.section("System properties")
        report.lines(instrumentation.shell("getprop").lines().filter { PROPERTY_PATTERN.containsMatchIn(it) })
    }

    /**
     * @return Whether the OS keeps its hidden APIs from this app, in which case it can't find a
     * method that's hidden from all apps
     */
    private fun hiddenApisAreEnforced(): Boolean =
        try {
            Class.forName("dalvik.system.VMRuntime").getDeclaredMethod("setHiddenApiExemptions", Array<String>::class.java)
            false
        } catch (_: ReflectiveOperationException) {
            true
        }

    private fun reportTrials(report: Report, readingsFile: File, trials: List<Trial>) {
        VibrationRecorder(context).use { recorder ->
            report.section("Accelerometer")
            report.line(recorder.sensor?.let { "${it.name} by ${it.vendor}, read every ${it.minDelay} µs at least" } ?: "None")
            // What was there before isn't about the trials
            newVibratorManagerLines()
            readingsFile.printWriter().use { readingsCsv ->
                readingsCsv.println("trial,millis,x,y,z")
                trials.forEachIndexed { index, trial -> run(index + 1, trial, report, recorder, readingsCsv) }
            }
        }
    }

    private fun run(index: Int, trial: Trial, report: Report, recorder: VibrationRecorder, readingsCsv: PrintWriter) {
        report.section("Trial $index: ${trial.name}")
        val startWallClockMillis = System.currentTimeMillis()
        // The time before the start is for preparing, and tells how the device shakes when it's still
        val fromNanos = SystemClock.elapsedRealtimeNanos()
        val startNanos = fromNanos + LEAD_MS * NANOS_PER_MS
        val untilNanos = startNanos + trial.observeMillis * NANOS_PER_MS
        val trialRun = TrialRun(startNanos)
        trial.play(trialRun)
        sleepUntil(untilNanos)
        trialRun.cleanUp()
        vibrator.cancel()
        // Until what played has faded, and its readings and logs have arrived
        SystemClock.sleep(SETTLE_MS)

        report.lines(trialRun.notes)
        val readings = recorder.take(fromNanos, untilNanos)
        reportShake(report, readings, fromNanos, startNanos, untilNanos)
        for (reading in readings) {
            val millis = (reading.elapsedNanos - startNanos).toDouble() / NANOS_PER_MS
            readingsCsv.println(String.format(Locale.ROOT, "%d,%.3f,%.4f,%.4f,%.4f", index, millis, reading.x, reading.y, reading.z))
        }
        report.lines(newVibratorManagerLines().map { "dumpsys: $it" })
        report.lines(vendorLogLinesSince(startWallClockMillis).map { "logcat: $it" })
    }

    private fun reportShake(report: Report, readings: List<Acceleration>, fromNanos: Long, startNanos: Long, untilNanos: Long) {
        val envelope = shakeEnvelopeOf(readings, fromNanos, untilNanos, WINDOW_MS * NANOS_PER_MS)
        val fullScale = fullScaleShake
            ?: maxOf(envelope.filterNot { it.isNaN() }.maxOrNull() ?: 0.0, MIN_FULL_SCALE_SHAKE).also { fullScaleShake = it }
        val leadWindowCount = (LEAD_MS / WINDOW_MS).toInt()
        val readingsPerSecond = readings.size * NANOS_PER_SECOND / (untilNanos - fromNanos)
        val onset = shakeOnsetMillisOf(readings, startNanos)?.let { String.format(Locale.ROOT, "after %.1f ms", it) } ?: "none"
        report.line("${readings.size} readings at $readingsPerSecond Hz. Onset of shaking: $onset")
        report.line("Shake per $WINDOW_MS ms from -$LEAD_MS ms, in m/s²: ${envelope.joinToString(" ") { String.format(Locale.ROOT, "%.2f", it) }}")
        report.line(
            String.format(Locale.ROOT, "Bars, full at %.2f m/s², from the start: ", fullScale) +
                "${sparklineOf(envelope.take(leadWindowCount), fullScale)}|${sparklineOf(envelope.drop(leadWindowCount), fullScale)}|"
        )
    }

    /**
     * @return The lines of `dumpsys vibrator_manager` about this app or the vendor engine that
     * weren't there the last time
     */
    private fun newVibratorManagerLines(): List<String> =
        instrumentation.shell("dumpsys vibrator_manager").lines()
            .map { it.trim() }
            .filter { context.packageName in it || VENDOR_PATTERN.containsMatchIn(it) }
            .filter { knownVibratorManagerLines.add(it) }

    /** @return What the OS logged about vibrating since [wallClockMillis] of [System.currentTimeMillis] */
    private fun vendorLogLinesSince(wallClockMillis: Long): List<String> {
        val since = String.format(Locale.ROOT, "%d.%03d", wallClockMillis / 1000, wallClockMillis % 1000)
        return instrumentation.shell("logcat -d -v threadtime -T $since").lines()
            .filter { VENDOR_PATTERN.containsMatchIn(it) || VIBRATION_LOG_PATTERN.containsMatchIn(it) }
            .filterNot { TAG in it || LOG_NOISE_PATTERN.containsMatchIn(it) }
            .take(MAX_LOG_LINES_PER_TRIAL)
    }

    private fun sleepUntil(elapsedNanos: Long) {
        val remainingMillis = (elapsedNanos - SystemClock.elapsedRealtimeNanos()) / NANOS_PER_MS
        if (remainingMillis > 0) {
            SystemClock.sleep(remainingMillis)
        }
    }

    /** Vibrates with [usage] of [VibrationAttributes], where the OS has them, else with the default */
    private fun oneShot(durationMillis: Long, amplitude: Int = FULL_AMPLITUDE, usage: Int? = null) {
        val effect = VibrationEffect.createOneShot(durationMillis, amplitude)
        if (usage != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(usage))
        } else {
            vibrator.vibrate(effect)
        }
    }

    /** What tells whether the accelerometer picks up vibrations, and what it reads without any */
    private fun controlTrials(): List<Trial> = listOf(
        Trial("Control: a Vibrator one-shot of 400 ms", 700) { at(0, "Vibrator one-shot") { oneShot(400) } },
        Trial("Control: nothing plays", 400) {}
    )

    private fun vendorTrials(api: VendorHaptics): List<Trial> {
        /**
         * Parses [heJson] and creates its player ahead of the trial's start, as a player of the
         * engine would while loading.
         *
         * @return The player, or null if the engine creates none
         */
        fun TrialRun.prepare(label: String, heJson: String): VendorHaptics.Player? {
            note("$label = $heJson")
            var player: VendorHaptics.Player? = null
            onMain("prepare $label") {
                val effect = api.createEffect(heJson) ?: return@onMain "no effect"
                player = api.newPlayer(effect).also { created -> afterwards("$label.stop()") { api.stop(created) } }
                api.describeEffect(effect)
            }
            return player
        }

        fun TrialRun.start(millis: Long, label: String, player: VendorHaptics.Player?, vararg arguments: Int) =
            at(millis, "$label.start(${arguments.joinToString()})") {
                player?.let { api.start(it, *arguments) } ?: "not prepared"
            }

        fun TrialRun.stop(millis: Long, label: String, player: VendorHaptics.Player?) =
            at(millis, "$label.stop()") { player?.let { api.stop(it) } ?: "not prepared" }

        fun playing(name: String, observeMillis: Long, heJson: String, vararg startArguments: Int) =
            Trial(name, observeMillis) { start(0, "A", prepare("A", heJson), *startArguments) }

        val held = listOf(Continuous(0, 400, plateau(400)))
        val levels = listOf(Continuous(0, 400, twoLevels(400)))
        val hits = listOf(Transient(0, frequency = 20), Transient(150), Transient(300, frequency = 90))
        val short = listOf(Continuous(0, 200, plateau(200)))
        val backToBack = { count: Int -> List(count) { Continuous(it * 50, 50, plateau(50)) } }
        val eventsAt = { frequencies: List<Int> ->
            frequencies.mapIndexed { index, frequency -> Continuous(index * 300, 250, plateau(250), frequency) }
        }
        val strong = version1(listOf(Continuous(0, 600, plateau(600))))
        val weak = version1(listOf(Continuous(0, 600, plateau(600, intensity = 0.4))))

        return listOf(
            playing("HE 1.0, an event with a curve of 4 points", 700, version1(held)),
            playing("HE 1.0, an event with a curve of 16 points on two levels", 700, version1(levels)),
            playing("HE 1.0, transients at frequencies 20, 56 and 90", 700, version1(hits)),
            playing("HE 2.0, an event with a curve of 4 points", 700, version2(listOf(HePattern(0, held)))),
            playing("HE 2.0, an event with a curve of 16 points on two levels", 700, version2(listOf(HePattern(0, levels)))),
            playing("HE 2.0, transients at frequencies 20, 56 and 90", 700, version2(listOf(HePattern(0, hits)))),
            playing(
                "HE 2.0, two patterns of an event of 200 ms each, 300 ms apart",
                800,
                version2(listOf(HePattern(0, short), HePattern(300, short)))
            ),
            playing(
                "HE 1.0, events at frequencies 0, 56 and 100",
                1100,
                version1(eventsAt(listOf(0, 56, 100)))
            ),
            playing("HE 1.0, events at frequencies 20, 40 and 80", 1100, version1(eventsAt(listOf(20, 40, 80)))),
            playing(
                "HE 1.0, events at intensities 0.25, 0.5, 0.75 and 1",
                1400,
                version1(listOf(0.25, 0.5, 0.75, 1.0).mapIndexed { index, intensity ->
                    Continuous(index * 300, 250, plateau(250, intensity))
                })
            ),
            playing(
                "HE 1.0, an event whose curve starts and ends at full intensity",
                700,
                version1(listOf(Continuous(0, 400, constant(400))))
            ),
            playing(
                "HE 1.0, a transient 300 ms into a weak event",
                900,
                version1(listOf(Continuous(0, 600, plateau(600, intensity = 0.4)), Transient(300)))
            ),
            playing(
                "HE 1.0, an event sweeping from frequency 0 to 100",
                900,
                version1(listOf(Continuous(0, 600, plateau(600, frequencyOffsets = -50..50), frequency = 50)))
            ),
            playing("HE 1.0, 16 events back to back, the most said to play", 1100, version1(backToBack(16))),
            playing("HE 1.0, 17 events back to back", 1100, version1(backToBack(17))),
            Trial("HE 1.0, an event of 6 s, longer than said to play, stopped after 600 ms", 900) {
                val player = prepare("A", version1(listOf(Continuous(0, 6000, plateau(6000)))))
                start(0, "A", player)
                stop(600, "A", player)
            },
            playing("start(1, 0, 255): once at full amplitude", 700, version1(held), 1, 0, FULL_AMPLITUDE),
            playing("start(1, 0, 64): once at a quarter of the amplitude", 700, version1(held), 1, 0, 64),
            playing("start(1, 0, 255, 100): once at frequency 100", 700, version1(held), 1, 0, FULL_AMPLITUDE, 100),
            playing("start(2, 100, 255): 200 ms twice, 100 ms apart", 900, version1(short), 2, 100, FULL_AMPLITUDE),
            Trial("B starts while A plays", 1100) {
                val a = prepare("A", strong)
                val b = prepare("B", weak)
                start(0, "A", a)
                start(250, "B", b)
            },
            Trial("B starts 10 ms before A ends, their curves rising and falling", 900) {
                val a = prepare("A", version1(listOf(Continuous(0, 300, plateau(300)))))
                val b = prepare("B", version1(listOf(Continuous(0, 300, plateau(300)))))
                start(0, "A", a)
                start(290, "B", b)
            },
            Trial("B starts 10 ms before A ends, their curves at full intensity throughout", 900) {
                val a = prepare("A", version1(listOf(Continuous(0, 300, constant(300)))))
                val b = prepare("B", version1(listOf(Continuous(0, 300, constant(300)))))
                start(0, "A", a)
                start(290, "B", b)
            },
            Trial("A is stopped after B started", 1100) {
                val a = prepare("A", strong)
                val b = prepare("B", weak)
                start(0, "A", a)
                start(250, "B", b)
                stop(300, "A", a)
            },
            Trial("stop() while playing", 800) {
                val a = prepare("A", strong)
                start(0, "A", a)
                stop(200, "A", a)
            },
            Trial("Vibrator.cancel() while playing", 800) {
                start(0, "A", prepare("A", strong))
                at(200, "Vibrator.cancel()") { vibrator.cancel() }
            },
            Trial("A Vibrator one-shot of 100 ms while playing", 1100) {
                start(0, "A", prepare("A", weak))
                at(200, "Vibrator one-shot") { oneShot(100) }
            },
            Trial("A Vibrator one-shot of 100 ms with the usage MEDIA while playing", 1100) {
                start(0, "A", prepare("A", weak))
                at(200, "Vibrator one-shot") { oneShot(100, usage = VibrationAttributes.USAGE_MEDIA) }
            },
            Trial("A Vibrator one-shot of 100 ms right after stop()", 1100) {
                val a = prepare("A", weak)
                start(0, "A", a)
                stop(200, "A", a)
                at(200, "Vibrator one-shot") { oneShot(100) }
            },
            Trial("Starting while a weak Vibrator one-shot of 800 ms plays", 1100) {
                val a = prepare("A", version1(short))
                at(0, "Vibrator one-shot") { oneShot(800, amplitude = 100) }
                start(250, "A", a)
            },
            Trial("Starting right after cancelling a weak Vibrator one-shot of 800 ms", 1100) {
                val a = prepare("A", version1(short))
                at(0, "Vibrator one-shot") { oneShot(800, amplitude = 100) }
                at(250, "Vibrator.cancel()") { vibrator.cancel() }
                start(250, "A", a)
            }
        )
    }

    /** Something to play and observe for [observeMillis] from its start */
    private class Trial(val name: String, val observeMillis: Long, val play: TrialRun.() -> Unit)

    /** What a trial does, noted with when and how it went, in milliseconds since [startNanos] */
    private inner class TrialRun(private val startNanos: Long) {
        val notes = mutableListOf<String>()
        private val cleanUps = mutableListOf<() -> Unit>()

        fun note(text: String) {
            notes += text
        }

        /** Does [action] once [millis] passed since the trial's start */
        fun at(millis: Long, what: String, action: () -> Any?) {
            sleepUntil(startNanos + millis * NANOS_PER_MS)
            onMain(what, action)
        }

        /** Does [action] on the main thread, where the engine plays from */
        fun onMain(what: String, action: () -> Any?) {
            var calledNanos = 0L
            var returnedNanos = 0L
            var outcome = ""
            instrumentation.runOnMainSync {
                calledNanos = SystemClock.elapsedRealtimeNanos()
                outcome = outcomeOf(action)
                returnedNanos = SystemClock.elapsedRealtimeNanos()
            }
            notes += String.format(
                Locale.ROOT,
                "%+.1f ms: %s -> %s, in %.1f ms",
                (calledNanos - startNanos).toDouble() / NANOS_PER_MS,
                what,
                outcome,
                (returnedNanos - calledNanos).toDouble() / NANOS_PER_MS
            )
        }

        /** Does [action] once the trial was observed */
        fun afterwards(what: String, action: () -> Any?) {
            cleanUps += { onMain(what, action) }
        }

        fun cleanUp() = cleanUps.forEach { it() }
    }

    /** Text written line by line, so that what was found stays if the probe dies */
    private class Report(file: File) : AutoCloseable {
        private val writer = file.printWriter()

        fun section(title: String) {
            line("")
            line("== $title")
        }

        fun line(text: String) {
            writer.println(text)
            writer.flush()
        }

        fun lines(texts: List<String>) = texts.forEach(::line)

        override fun close() = writer.close()
    }

    private companion object {
        const val TAG = "VendorHapticsProbe"
        const val ARGUMENT = "vendorHapticsProbe"
        const val FILE_NAME = "vendor-haptics-probe"

        /** How long before a trial's start its readings start, in milliseconds */
        const val LEAD_MS = 300L
        const val SETTLE_MS = 300L

        /** How long the stretches are that the shaking is told for, in milliseconds */
        const val WINDOW_MS = 25L
        const val NANOS_PER_SECOND = 1_000_000_000L
        const val FULL_AMPLITUDE = 255

        /** What the bars are relative to at least, in m/s², if the accelerometer picks up nothing */
        const val MIN_FULL_SCALE_SHAKE = 0.05
        const val MAX_LOG_LINES_PER_TRIAL = 150

        /** What names the vendor engine in dumps and logs */
        val VENDOR_PATTERN = Regex("(?i)dynamic.?effect|richtap|hapticplayer|AACTrack|HedBuffer|HedTrack|\\bHed\\b|ignored_")

        val VIBRATION_LOG_PATTERN = Regex("(?i)vibrat|haptic|linear.?motor")

        /** What the OS logs value by value about each effect, which the report has as a whole */
        val LOG_NOISE_PATTERN = Regex("patternHeInfo is|(idx|hedBuf) :\\d+ , effect|Dumping vibrator manager")

        /** The system properties that tell the OS build and its haptics apart */
        val PROPERTY_PATTERN = Regex(
            "(?i)haptic|richtap|vibrat|motor|ro\\.build\\.(display\\.id|version\\.(incremental|release))|region|" +
                "mod_device|os\\.version|ui\\.version|oplusrom|product\\.locale"
        )
    }
}
