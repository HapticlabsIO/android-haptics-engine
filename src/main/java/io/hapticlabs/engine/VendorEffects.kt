package io.hapticlabs.engine

import io.hapticlabs.hapticlabsplayer.core.VendorHaptics
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** A point of an event's curve, between which the event fades */
internal data class HeCurvePoint(
    /** In milliseconds since the event's start */
    val millis: Long,
    /** From 0 to 1 */
    val intensity: Double,
    /** From -100 to 100, added to the event's frequency */
    val frequencyOffset: Int
)

/**
 * A vibration of "HE", the JSON format of the vendor engine, see [VendorHaptics]: its intensity
 * and frequency follow [curve].
 */
internal data class HeEvent(
    /** When it starts, in milliseconds since the start of its effect */
    val startMillis: Long,
    /** From 0 to 100, which the device maps onto the range of its actuator, see [heFrequencyOf] */
    val frequency: Int,
    /** At least [MIN_CURVE_POINT_COUNT] points, from the event's start to its end */
    val curve: List<HeCurvePoint>
) {
    val durationMillis: Long get() = curve.last().millis
}

/**
 * A version of the format, with what the engines that play it play of an effect: events back to
 * back, whose curves ramp from one control point of the envelope to the next.
 */
internal enum class HeFormat(val version: Int, val maxCurvePointCount: Int, private val maxPatternCount: Int) {
    /** The standard's: one pattern of events, whose curves engines are said to play with exactly 4 points */
    VERSION_1(1, 4, 1),

    /** RichTap's: patterns of events one after another, with curves of up to 16 points */
    VERSION_2(2, 16, 4);

    /** What an effect in this version holds of an envelope */
    val envelopeLimits = EnvelopeEffectLimits(
        maxControlPointCount = maxPatternCount * MAX_EVENTS_PER_PATTERN * (maxCurvePointCount - 1),
        minControlPointDuration = MIN_RAMP_MS,
        // So that an event of as many ramps as its curve holds lasts no longer than events may
        maxControlPointDuration = MAX_EVENT_MS / (maxCurvePointCount - 1),
        maxDuration = MAX_EFFECT_MS
    )

    companion object {
        /** @return The latest version that an engine of [engineVersion] plays, see [VendorHaptics.version] */
        fun playedBy(engineVersion: Int): HeFormat = if (engineVersion >= VERSION_2.version) VERSION_2 else VERSION_1
    }
}

/** The fewest points a curve has, which engines are said to play nothing of otherwise */
private const val MIN_CURVE_POINT_COUNT = 4

/** How many events a pattern has at most. The engine plays nothing of effects with more */
private const val MAX_EVENTS_PER_PATTERN = 16

/** How long an event lasts at most, in milliseconds: less than the 5 s the engine plays */
private const val MAX_EVENT_MS = 4000L

/** How long an effect lasts at most, in milliseconds: as long as effects were seen to play */
private const val MAX_EFFECT_MS = 10_000L

/** The format's times are whole milliseconds, and a ramp may be split into 3 */
private const val MIN_RAMP_MS = 10L

/**
 * @param frequency From 0 to 1, see [Layer.frequency]
 * @return The frequency of the format, from 0 to 100, that the device plays [frequency] at: both
 * stand for the range of its actuator, which the engine doesn't tell in hertz
 */
internal fun heFrequencyOf(frequency: Double): Int = (frequency.coerceIn(0.0, 1.0) * 100).roundToInt()

/** A point of an effect's envelope, in milliseconds since the effect's start */
private data class EffectPoint(val millis: Long, val amplitude: Double, val frequency: Double)

/**
 * @param effect An effect within the [HeFormat.envelopeLimits] of [format]
 * @return The events that play [effect]: back to back, each ramping through as many of its control
 * points as a curve of [format] holds
 */
internal fun heEventsOf(effect: EnvelopeEffect, format: HeFormat): List<HeEvent> {
    var millis = 0L
    val points = listOf(EffectPoint(0, effect.startAmplitude, effect.initialFrequency)) + effect.controlPoints.map {
        millis += it.duration
        EffectPoint(millis, it.amplitude, it.frequency)
    }
    // Each event starts on the point the one before it ended on
    return points.windowed(format.maxCurvePointCount, format.maxCurvePointCount - 1, partialWindows = true)
        .filter { it.size > 1 }
        .map { eventPoints ->
            val start = eventPoints.first()
            val frequency = heFrequencyOf(start.frequency)
            HeEvent(
                start.millis,
                frequency,
                withRampsSplitUpTo(MIN_CURVE_POINT_COUNT, eventPoints).map {
                    HeCurvePoint(it.millis - start.millis, it.amplitude, heFrequencyOf(it.frequency) - frequency)
                }
            )
        }
}

/**
 * @return [points] with their longest ramps halved until there are [count] of them, or until all
 * ramps are too short to halve
 */
private fun withRampsSplitUpTo(count: Int, points: List<EffectPoint>): List<EffectPoint> {
    val split = points.toMutableList()
    while (split.size < count) {
        val (index, longest) = split.zipWithNext().withIndex().maxBy { (_, ramp) -> ramp.second.millis - ramp.first.millis }
        val (from, to) = longest
        if (to.millis - from.millis < 2) {
            break
        }
        split.add(
            index + 1,
            EffectPoint((from.millis + to.millis) / 2, (from.amplitude + to.amplitude) / 2, (from.frequency + to.frequency) / 2)
        )
    }
    return split
}

/** @return [events] as an effect in [format] */
internal fun heJsonOf(events: List<HeEvent>, format: HeFormat): String {
    val metadata = """"Metadata":{"Version":${format.version},"Created":"","Description":"Hapticlabs"}"""
    return when (format) {
        HeFormat.VERSION_1 -> """{$metadata,"Pattern":${patternJsonOf(events, startMillis = 0, actuator = "")}}"""
        HeFormat.VERSION_2 -> {
            val patterns = events.chunked(MAX_EVENTS_PER_PATTERN).joinToString(",") { patternEvents ->
                val start = patternEvents.first().startMillis
                // On the first actuator, which is the one of phones
                """{"AbsoluteTime":$start,"Pattern":${patternJsonOf(patternEvents, start, actuator = """"Index":0,""")}}"""
            }
            """{$metadata,"PatternList":[$patterns]}"""
        }
    }
}

/**
 * @param startMillis When the pattern starts, in milliseconds since the start of the effect
 * @param actuator The JSON that names the actuator of each event, in the versions that have it
 */
private fun patternJsonOf(events: List<HeEvent>, startMillis: Long, actuator: String): String {
    val pattern = events.joinToString(",") { event ->
        val curve = event.curve.joinToString(",") {
            """{"Time":${it.millis},"Intensity":${thousandthsOf(it.intensity)},"Frequency":${it.frequencyOffset}}"""
        }
        """{"Event":{"Type":"continuous","RelativeTime":${event.startMillis - startMillis},"Duration":${event.durationMillis},""" +
            """$actuator"Parameters":{"Intensity":100,"Frequency":${event.frequency},"Curve":[$curve]}}}"""
    }
    return "[$pattern]"
}

/** @return [value] to 3 decimals, which a double is printed in full at, without an exponent */
private fun thousandthsOf(value: Double): Double = (value * 1000).roundToLong() / 1000.0
