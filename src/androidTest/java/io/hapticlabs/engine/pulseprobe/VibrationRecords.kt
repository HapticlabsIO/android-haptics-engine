package io.hapticlabs.engine.pulseprobe

import android.app.Instrumentation
import io.hapticlabs.engine.vendorprobe.shell
import java.util.TimeZone

/**
 * Reads what the vibrator service says became of the effects it was asked to play, from
 * `dumpsys vibrator_manager`, which takes the shell.
 */
internal class VibrationRecords(private val instrumentation: Instrumentation) {
    /** The lines that were read already */
    private val knownLines = mutableSetOf<String>()

    /** @return The records of the effects that weren't there the last time, oldest first */
    fun takeNew(): List<VibrationRecord> =
        instrumentation.shell("dumpsys vibrator_manager")
            .substringAfter("Recent vibrations:")
            .substringBefore("Aggregated vibration history:")
            .lines()
            .filter { knownLines.add(it.trim()) }
            .mapNotNull { vibrationRecordOf(it, ownPackage = instrumentation.targetContext.packageName) }
            .sortedBy { it.createdMillisOfDay }
}

/**
 * @param records Of the effects asked for while this app played
 * @return Whether another app vibrated meanwhile, which stops what this app plays or keeps it from
 * playing
 */
internal fun isDisturbed(records: List<VibrationRecord>): Boolean = records.any { !it.isOwn || it.status.startsWith("ignored") }

/** What the vibrator service says of an effect, with its times in milliseconds of the day they're on */
internal class VibrationRecord(
    val status: String,
    val createdMillisOfDay: Long,
    val startMillisOfDay: Long?,
    val endMillisOfDay: Long?,
    /** Whether the effect is primitives alone */
    val isPrimitive: Boolean,
    /** Whether it's of an effect of this app */
    val isOwn: Boolean
) {
    /** @return What became of the effect and when, in milliseconds since [wallClockMillis] of `System.currentTimeMillis` */
    fun describedSince(wallClockMillis: Long): String {
        val since = { millisOfDay: Long? -> millisOfDay?.let { sinceMillisOfDay(millisOfDayOf(wallClockMillis), it) } }
        val kind = if (isPrimitive) "primitive" else "vibration"
        return "$kind $status, asked for at ${since(createdMillisOfDay)}, played from ${since(startMillisOfDay)} to ${since(endMillisOfDay)}"
    }
}

private val RECORD_PATTERN = Regex(
    """\d\d-\d\d (\S+) \|\s*\w+\s*\|\s*(\w+)\s*\|\s*duration:\s*-?\d+ms\s*\|\s*start:\s*(\S*)\s*\|\s*end:\s*(\S*)\s*\|.*\| played: (.*)"""
)
private val TIME_OF_DAY_PATTERN = Regex("""(\d\d):(\d\d):(\d\d)\.(\d{3})""")

/** How the vibrator service names primitives and presets, and the steps and ramps of vibrations, in what it played */
private val PRIMITIVE_PATTERN = Regex("Primitive=|PresetSegment")
private val VIBRATION_PATTERN = Regex("Step=|Pwle=")
private const val MILLIS_PER_DAY = 24 * 60 * 60 * 1000L

/** @return The record on [line] of `dumpsys vibrator_manager`, or null if it isn't one */
private fun vibrationRecordOf(line: String, ownPackage: String): VibrationRecord? {
    val (created, status, start, end, played) = RECORD_PATTERN.find(line)?.destructured ?: return null
    return VibrationRecord(
        status,
        millisOfDayOf(created) ?: return null,
        millisOfDayOf(start),
        millisOfDayOf(end),
        isPrimitive = PRIMITIVE_PATTERN.containsMatchIn(played) && !VIBRATION_PATTERN.containsMatchIn(played),
        isOwn = ownPackage in line
    )
}

/** @return [timeOfDay], as the vibrator service prints it, in milliseconds since midnight. Null if it's none */
private fun millisOfDayOf(timeOfDay: String): Long? = TIME_OF_DAY_PATTERN.matchEntire(timeOfDay)?.destructured?.let { (hours, minutes, seconds, millis) ->
    ((hours.toLong() * 60 + minutes.toLong()) * 60 + seconds.toLong()) * 1000 + millis.toLong()
}

/** @return [wallClockMillis] of `System.currentTimeMillis` in milliseconds since midnight, where the device is */
internal fun millisOfDayOf(wallClockMillis: Long): Long =
    Math.floorMod(wallClockMillis + TimeZone.getDefault().getOffset(wallClockMillis), MILLIS_PER_DAY)

/** @return How long after [fromMillisOfDay] [millisOfDay] is, in milliseconds, across midnight too */
internal fun sinceMillisOfDay(fromMillisOfDay: Long, millisOfDay: Long): Long =
    Math.floorMod(millisOfDay - fromMillisOfDay + MILLIS_PER_DAY / 2, MILLIS_PER_DAY) - MILLIS_PER_DAY / 2
