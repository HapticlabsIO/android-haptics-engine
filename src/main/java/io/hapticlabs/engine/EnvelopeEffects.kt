package io.hapticlabs.engine

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * What the actuator's envelope effects support, from `VibratorEnvelopeEffectInfo`. Durations are
 * in milliseconds.
 */
internal data class EnvelopeEffectLimits(
    val maxControlPointCount: Int,
    val minControlPointDuration: Long,
    val maxControlPointDuration: Long,
    val maxDuration: Long
)

/**
 * A control point of an envelope effect, reached by ramping from the previous one.
 */
internal data class ControlPoint(
    /** From 0 to 1 */
    val amplitude: Double,
    /** From 0 to 1, see [Layer.frequency] */
    val frequency: Double,
    /** How long the ramp from the previous control point takes, in milliseconds */
    val duration: Long
)

/**
 * An envelope effect, as `VibrationEffect.BasicEnvelopeBuilder` builds it: it starts at
 * [initialFrequency] and ramps through its control points.
 */
internal data class EnvelopeEffect(
    /** Milliseconds from the start of the haptics */
    val startOffset: Long,
    /** From 0 to 1 */
    val initialFrequency: Double,
    val controlPoints: List<ControlPoint>,
    /**
     * The amplitude the envelope has where the effect starts: other than 0 where a stretch is
     * split. Envelope effects of the OS start silent whatever it is
     */
    val startAmplitude: Double = 0.0
) {
    /** How long it lasts, in milliseconds */
    val duration: Long get() = controlPoints.sumOf { it.duration }
}

/**
 * @param millis After the start of the effect and before its end, in milliseconds from the start
 * of the haptics
 * @return The effect until [millis], and the effect from then on, where the envelope is as far
 * along its ramp as the time is
 */
internal fun EnvelopeEffect.splitAt(millis: Long): Pair<EnvelopeEffect, EnvelopeEffect> {
    require(millis > startOffset && millis < startOffset + duration) { "$millis isn't within the effect" }
    var rampStart = startOffset
    var amplitude = startAmplitude
    var frequency = initialFrequency
    for ((index, controlPoint) in controlPoints.withIndex()) {
        val rampEnd = rampStart + controlPoint.duration
        if (millis <= rampEnd) {
            val fraction = (millis - rampStart).toDouble() / controlPoint.duration
            val splitAmplitude = Line(amplitude, controlPoint.amplitude).valueAt(fraction)
            val splitFrequency = Line(frequency, controlPoint.frequency).valueAt(fraction)
            val before = controlPoints.take(index) + ControlPoint(splitAmplitude, splitFrequency, millis - rampStart)
            // A split on a control point leaves nothing of its ramp to the effect after
            val after = listOfNotNull(controlPoint.copy(duration = rampEnd - millis).takeIf { it.duration > 0 }) +
                    controlPoints.drop(index + 1)
            return copy(controlPoints = before) to EnvelopeEffect(millis, splitFrequency, after, splitAmplitude)
        }
        rampStart = rampEnd
        amplitude = controlPoint.amplitude
        frequency = controlPoint.frequency
    }
    error("Unreachable: $millis is within the effect")
}

/**
 * @return The effect ending silent, as basic envelope effects of the OS must, without lasting
 * longer: unless its last control point is silent already, its last [rampDuration] milliseconds
 * ramp down instead. A last ramp too short to keep a part as long as that ramps down as a whole
 */
internal fun EnvelopeEffect.endingSilent(rampDuration: Long): EnvelopeEffect {
    val last = controlPoints.lastOrNull() ?: return this
    return when {
        last.amplitude <= 0.0 -> this
        last.duration < 2 * rampDuration -> copy(controlPoints = controlPoints.dropLast(1) + last.copy(amplitude = 0.0))
        else -> {
            val (kept, _) = splitAt(startOffset + duration - rampDuration)
            kept.copy(controlPoints = kept.controlPoints + ControlPoint(0.0, last.frequency, rampDuration))
        }
    }
}

/**
 * A control point at a time rather than after a duration, in milliseconds from the start.
 */
private data class TimedPoint(val time: Long, val amplitude: Double, val frequency: Double)

/**
 * Approximates the envelope with envelope effects that the actuator supports.
 *
 * Each stretch of sound between silences becomes its own effects. Jumps become ramps of the
 * shortest duration the actuator supports, points closer together are left out, and stretches
 * with more control points or a longer duration than an effect supports are split up. Envelope
 * effects of the OS start silent, so with them the haptics briefly drop out where they're split.
 */
internal fun envelopeEffectsOf(envelope: List<EnvelopePoint>, limits: EnvelopeEffectLimits): List<EnvelopeEffect> {
    // A control point lasting 0 ms would be a jump, which envelope effects don't make
    val minControlPointDuration = max(limits.minControlPointDuration, 1L)
    val maxControlPointDuration = min(limits.maxControlPointDuration, limits.maxDuration)
    if (limits.maxControlPointCount < 1 || maxControlPointDuration < minControlPointDuration) {
        return emptyList()
    }

    return soundingStretchesOf(envelope).flatMap { stretch ->
        val points = withoutPointsCloserThan(minControlPointDuration, stretch).map { it.withinFullScale() }
        val splitPoints = withRampsSplitAfter(maxControlPointDuration, points)
        effectsOf(splitPoints, limits.maxControlPointCount, limits.maxDuration)
    }
}

/**
 * @return Each stretch of the envelope where it isn't silent, from the silent point before it to
 * the silent point after it or the envelope's end
 */
private fun soundingStretchesOf(envelope: List<EnvelopePoint>): List<List<EnvelopePoint>> {
    val stretches = mutableListOf<List<EnvelopePoint>>()
    var stretch: MutableList<EnvelopePoint>? = null
    for ((index, point) in envelope.withIndex()) {
        val isSilent = point.amplitude <= 0.0
        if (stretch == null) {
            if (!isSilent) {
                // Sound at the very start starts from silence at the same time
                stretch = mutableListOf(envelope.getOrNull(index - 1) ?: point.copy(amplitude = 0.0), point)
            }
        } else {
            stretch += point
            if (isSilent) {
                stretches += stretch
                stretch = null
            }
        }
    }
    stretch?.let { stretches += it }
    return stretches
}

/**
 * Rounds the stretch's times to milliseconds, leaving out points closer than [minDuration] to the
 * previous one.
 *
 * Points ending a jump or the stretch aren't left out but delayed instead, so the jump or the
 * stretch's end becomes a ramp of [minDuration].
 *
 * @return The points, the first being the silent start of the stretch
 */
private fun withoutPointsCloserThan(minDuration: Long, stretch: List<EnvelopePoint>): List<TimedPoint> {
    val start = stretch.first()
    val points = mutableListOf(TimedPoint(start.time.roundToLong(), 0.0, start.frequency))
    for (index in 1 until stretch.size) {
        val point = stretch[index]
        val earliestTime = points.last().time + minDuration
        val time = point.time.roundToLong()
        val isJumpEnd = stretch[index - 1].time == point.time
        when {
            time >= earliestTime -> points += TimedPoint(time, point.amplitude, point.frequency)
            isJumpEnd || index == stretch.lastIndex ->
                points += TimedPoint(earliestTime, point.amplitude, point.frequency)
        }
    }
    return points
}

private fun TimedPoint.withinFullScale() = copy(amplitude = amplitude.coerceIn(0.0, 1.0), frequency = frequency.coerceIn(0.0, 1.0))

/**
 * Splits ramps longer than [maxDuration] into equal ramps along the same line.
 */
private fun withRampsSplitAfter(maxDuration: Long, points: List<TimedPoint>): List<TimedPoint> {
    val splitPoints = mutableListOf(points.first())
    for ((previous, point) in points.zipWithNext()) {
        val duration = point.time - previous.time
        val rampCount = ceil(duration.toDouble() / maxDuration).toInt()
        for (ramp in 1 until rampCount) {
            val fraction = ramp.toDouble() / rampCount
            splitPoints += TimedPoint(
                previous.time + (duration * fraction).roundToLong(),
                previous.amplitude + (point.amplitude - previous.amplitude) * fraction,
                previous.frequency + (point.frequency - previous.frequency) * fraction
            )
        }
        splitPoints += point
    }
    return splitPoints
}

/**
 * Groups the points into effects of at most [maxControlPointCount] control points and
 * [maxDuration] milliseconds, each starting at the previous effect's last point.
 *
 * @param points The points, the first being where the first effect starts
 */
private fun effectsOf(points: List<TimedPoint>, maxControlPointCount: Int, maxDuration: Long): List<EnvelopeEffect> {
    val effects = mutableListOf<EnvelopeEffect>()
    var effectStart = points.first()
    var controlPoints = mutableListOf<ControlPoint>()
    for ((previous, point) in points.zipWithNext()) {
        if (controlPoints.size == maxControlPointCount || point.time - effectStart.time > maxDuration) {
            effects += EnvelopeEffect(effectStart.time, effectStart.frequency, controlPoints, effectStart.amplitude)
            effectStart = previous
            controlPoints = mutableListOf()
        }
        controlPoints += ControlPoint(point.amplitude, point.frequency, point.time - previous.time)
    }
    if (controlPoints.isNotEmpty()) {
        effects += EnvelopeEffect(effectStart.time, effectStart.frequency, controlPoints, effectStart.amplitude)
    }
    return effects
}
