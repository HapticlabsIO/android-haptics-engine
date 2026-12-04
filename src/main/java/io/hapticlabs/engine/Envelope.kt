package io.hapticlabs.engine

import kotlin.math.abs
import kotlin.math.min

/**
 * A point of the mixed haptics. Between points, amplitude and frequency change linearly, and two
 * points at the same time make a jump.
 */
internal data class EnvelopePoint(
    /** Milliseconds since the start */
    val time: Double,
    /** From 0 to 1, where 1 is full scale */
    val amplitude: Double,
    val frequencyHz: Double
)

/**
 * A stretch of time, from [start] until [end] in 48000ths of a second.
 */
internal data class TimeSpan(val start: Long, val end: Long)

internal const val PERIODS_PER_MILLISECOND = 48.0
internal const val FULL_SCALE_AMPLITUDE = 65535.0
internal const val CENTIHERTZ_PER_HERTZ = 100.0

// Far below what actuators resolve, so leaving out points within them changes nothing
private const val AMPLITUDE_TOLERANCE = 1e-6
private const val FREQUENCY_TOLERANCE_HZ = 1e-4

/**
 * A layer's amplitude and frequency trajectories, as ramps back to back from 0.
 */
internal data class LayerRamps(val amplitude: List<Ramp>, val frequency: List<Ramp>)

/**
 * @return The ramps the synth plays for [layer], from 0 until [duration]
 */
internal fun rampsOf(layer: Layer, duration: Long) =
    LayerRamps(rampsOf(layer.amplitude, duration), rampsOf(layer.frequency, duration))

/**
 * Mixes the layers into one envelope per span, for actuators that play one amplitude and frequency
 * at a time.
 *
 * Amplitudes add up, up to full scale, like the synth's samples do for layers in phase. The
 * frequency is the loudest layer's, the lowest layer's on ties.
 *
 * @param layers Lowest first, each with ramps until the end of [spans] at least
 * @param spans When each envelope starts and ends, in order and not overlapping
 */
internal fun mixedEnvelopesOf(layers: List<LayerRamps>, spans: List<TimeSpan>): List<List<EnvelopePoint>> {
    if (layers.isEmpty()) {
        // Haptics of device effects alone play nothing in between
        return spans.map { emptyList() }
    }
    val amplitudeCursors = layers.map { RampCursor(it.amplitude) }
    val frequencyCursors = layers.map { RampCursor(it.frequency) }
    val rampBoundaries = (amplitudeCursors + frequencyCursors)
        .flatMap { it.ramps }
        .flatMap { listOf(it.startTime, it.endTime) }
        .toSortedSet()
    return spans.map { span ->
        val breakpoints = sortedSetOf(span.start, span.end).apply { addAll(rampBoundaries.subSet(span.start, span.end)) }
        mixedEnvelopeBetween(breakpoints, amplitudeCursors, frequencyCursors)
    }
}

/**
 * @param startTime In milliseconds since the start
 * @return The part of [envelope] from [startTime] on. Where the envelope passes [startTime], it
 * starts with a point there
 */
internal fun envelopeFrom(startTime: Double, envelope: List<EnvelopePoint>): List<EnvelopePoint> {
    val firstKeptIndex = envelope.indexOfFirst { it.time >= startTime }
    if (firstKeptIndex < 0) {
        return emptyList()
    }
    val kept = envelope.subList(firstKeptIndex, envelope.size)
    val before = envelope.getOrNull(firstKeptIndex - 1)
    val after = kept.first()
    if (before == null || after.time == startTime) {
        return kept
    }
    val fraction = (startTime - before.time) / (after.time - before.time)
    val pointAtStart = EnvelopePoint(
        startTime,
        Line(before.amplitude, after.amplitude).valueAt(fraction),
        Line(before.frequencyHz, after.frequencyHz).valueAt(fraction)
    )
    return listOf(pointAtStart) + kept
}

/**
 * @param breakpoints The times the envelope starts, ends and may change slope at, in order. None of
 * them may be before the breakpoints of the previous call with the same cursors
 * @return The mixed envelope from the first until the last breakpoint
 */
private fun mixedEnvelopeBetween(
    breakpoints: Set<Long>,
    amplitudeCursors: List<RampCursor>,
    frequencyCursors: List<RampCursor>
): List<EnvelopePoint> {
    val points = mutableListOf<EnvelopePoint>()
    for ((start, end) in breakpoints.zipWithNext()) {
        // Between breakpoints, every trajectory changes linearly
        val amplitudes = amplitudeCursors.map { it.lineWithin(start, end) }
        val frequencies = frequencyCursors.map { it.lineWithin(start, end) }
        val totalAmplitude = Line(amplitudes.sumOf { it.startValue }, amplitudes.sumOf { it.endValue })

        for ((pieceStart, pieceEnd) in fractionsWhereMixChanges(amplitudes, totalAmplitude).zipWithNext()) {
            val pieceMiddle = (pieceStart + pieceEnd) / 2
            val loudestFrequency = frequencies[amplitudes.indices.maxBy { amplitudes[it].valueAt(pieceMiddle) }]
            for (fraction in listOf(pieceStart, pieceEnd)) {
                points += EnvelopePoint(
                    (start + (end - start) * fraction) / PERIODS_PER_MILLISECOND,
                    min(totalAmplitude.valueAt(fraction), FULL_SCALE_AMPLITUDE) / FULL_SCALE_AMPLITUDE,
                    loudestFrequency.valueAt(fraction) / CENTIHERTZ_PER_HERTZ
                )
            }
        }
    }
    return simplified(points)
}

/**
 * A value changing linearly from [startValue] at [startTime] to [endValue] at [endTime], both in
 * 48000ths of a second.
 */
internal data class Ramp(val startTime: Long, val endTime: Long, val startValue: Double, val endValue: Double) {
    fun valueAt(time: Long): Double =
        startValue + (endValue - startValue) * (time - startTime) / (endTime - startTime)
}

/**
 * A value changing linearly from [startValue] to [endValue] over an interval, indexed by the
 * fraction of the interval that has passed.
 */
internal data class Line(val startValue: Double, val endValue: Double) {
    fun valueAt(fraction: Double) = startValue + (endValue - startValue) * fraction
}

/**
 * Steps through a trajectory's ramps, for times that follow each other.
 */
internal class RampCursor(val ramps: List<Ramp>) {
    private var index = 0

    /**
     * @return The ramp playing at [time], after any jump there. [time] must be within the ramps
     */
    fun rampAt(time: Long): Ramp {
        while (ramps[index].endTime <= time) {
            index++
        }
        return ramps[index]
    }

    /**
     * @return The trajectory between [start] and [end], which must not span a ramp's start or end
     */
    fun lineWithin(start: Long, end: Long): Line {
        val ramp = rampAt(start)
        return Line(ramp.valueAt(start), ramp.valueAt(end))
    }
}

/**
 * @return The ramps the synth plays for the segments of a trajectory, back to back from 0 until
 * [duration]
 */
internal fun rampsOf(segments: List<Segment>, duration: Long): List<Ramp> {
    val ramps = mutableListOf<Ramp>()
    var time = 0L
    for (segment in segments.filter { it.duration > 0 }) {
        val endValue = if (segment.fades) segment.endValue else segment.startValue
        ramps += Ramp(time, time + segment.duration, segment.startValue.toDouble(), endValue.toDouble())
        time += segment.duration
    }

    // After its last segment, the synth holds that segment's end value
    if (time < duration) {
        val heldValue = (segments.lastOrNull()?.endValue ?: 0).toDouble()
        ramps += Ramp(time, duration, heldValue, heldValue)
    }
    return ramps
}

/**
 * @return The fractions of an interval, from 0 to 1, between which the loudest layer stays the
 * same and the total amplitude doesn't cross full scale
 */
private fun fractionsWhereMixChanges(amplitudes: List<Line>, totalAmplitude: Line): List<Double> {
    val fractions = sortedSetOf(0.0, 1.0)
    for (i in amplitudes.indices) {
        for (j in i + 1 until amplitudes.size) {
            crossingOf(amplitudes[i], amplitudes[j])?.let { fractions += it }
        }
    }
    crossingOf(totalAmplitude, Line(FULL_SCALE_AMPLITUDE, FULL_SCALE_AMPLITUDE))?.let { fractions += it }
    return fractions.toList()
}

/**
 * @return The fraction of the interval where the lines cross, or null if they don't cross within it
 */
private fun crossingOf(a: Line, b: Line): Double? {
    val startDifference = a.startValue - b.startValue
    val endDifference = a.endValue - b.endValue
    if (startDifference == 0.0 || endDifference == 0.0 || (startDifference > 0) == (endDifference > 0)) {
        return null
    }
    return startDifference / (startDifference - endDifference)
}

/**
 * @return The points, without duplicates and points on straight lines between their neighbors
 */
private fun simplified(points: List<EnvelopePoint>): List<EnvelopePoint> {
    val kept = mutableListOf<EnvelopePoint>()
    for (point in points) {
        if (kept.lastOrNull() == point) {
            continue
        }
        while (kept.size >= 2 && liesOnLineBetween(kept[kept.size - 2], kept.last(), point)) {
            kept.removeAt(kept.lastIndex)
        }
        kept += point
    }
    return kept
}

private fun liesOnLineBetween(before: EnvelopePoint, middle: EnvelopePoint, after: EnvelopePoint): Boolean {
    // Points at the same time make a jump, which is no straight line
    if (!(before.time < middle.time && middle.time < after.time)) {
        return false
    }
    val fraction = (middle.time - before.time) / (after.time - before.time)
    return abs(Line(before.amplitude, after.amplitude).valueAt(fraction) - middle.amplitude) < AMPLITUDE_TOLERANCE &&
            abs(Line(before.frequencyHz, after.frequencyHz).valueAt(fraction) - middle.frequencyHz) < FREQUENCY_TOLERANCE_HZ
}
