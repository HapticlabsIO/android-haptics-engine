package io.hapticlabs.engine

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * What the actuator's envelope effects support, from `VibratorEnvelopeEffectInfo` and
 * `VibratorFrequencyProfile`. Durations are in milliseconds.
 */
internal data class EnvelopeEffectLimits(
    val maxControlPointCount: Int,
    val minControlPointDuration: Long,
    val maxControlPointDuration: Long,
    val maxDuration: Long,
    val minFrequencyHz: Double,
    val maxFrequencyHz: Double
)

/**
 * A control point of an envelope effect, reached by ramping from the previous one.
 */
internal data class ControlPoint(
    /** From 0 to 1 */
    val amplitude: Double,
    val frequencyHz: Double,
    /** How long the ramp from the previous control point takes, in milliseconds */
    val duration: Long
)

/**
 * An envelope effect, as `VibrationEffect.WaveformEnvelopeBuilder` builds it: it starts silent at
 * [initialFrequencyHz] and ramps through its control points.
 */
internal data class EnvelopeEffect(
    /** Milliseconds from the start of the haptics */
    val startOffset: Long,
    val initialFrequencyHz: Double,
    val controlPoints: List<ControlPoint>
)

/**
 * A control point at a time rather than after a duration, in milliseconds from the start.
 */
private data class TimedPoint(val time: Long, val amplitude: Double, val frequencyHz: Double)

/**
 * Approximates the envelope with envelope effects that the actuator supports.
 *
 * Each stretch of sound between silences becomes its own effects. Jumps become ramps of the
 * shortest duration the actuator supports, points closer together are left out, and stretches
 * with more control points or a longer duration than an effect supports are split up. As each
 * effect starts silent, the haptics briefly drop out where they're split.
 */
internal fun envelopeEffectsOf(envelope: List<EnvelopePoint>, limits: EnvelopeEffectLimits): List<EnvelopeEffect> {
    // A control point lasting 0 ms would be a jump, which envelope effects don't make
    val minControlPointDuration = max(limits.minControlPointDuration, 1L)
    val maxControlPointDuration = min(limits.maxControlPointDuration, limits.maxDuration)
    if (limits.maxControlPointCount < 1 || maxControlPointDuration < minControlPointDuration) {
        return emptyList()
    }

    return soundingStretchesOf(envelope).flatMap { stretch ->
        val points = withoutPointsCloserThan(minControlPointDuration, stretch)
            .map { it.clampedTo(limits) }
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
    val points = mutableListOf(TimedPoint(start.time.roundToLong(), 0.0, start.frequencyHz))
    for (index in 1 until stretch.size) {
        val point = stretch[index]
        val earliestTime = points.last().time + minDuration
        val time = point.time.roundToLong()
        val isJumpEnd = stretch[index - 1].time == point.time
        when {
            time >= earliestTime -> points += TimedPoint(time, point.amplitude, point.frequencyHz)
            isJumpEnd || index == stretch.lastIndex ->
                points += TimedPoint(earliestTime, point.amplitude, point.frequencyHz)
        }
    }
    return points
}

private fun TimedPoint.clampedTo(limits: EnvelopeEffectLimits) = copy(
    amplitude = amplitude.coerceIn(0.0, 1.0),
    frequencyHz = frequencyHz.coerceIn(limits.minFrequencyHz, limits.maxFrequencyHz)
)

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
                previous.frequencyHz + (point.frequencyHz - previous.frequencyHz) * fraction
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
            effects += EnvelopeEffect(effectStart.time, effectStart.frequencyHz, controlPoints)
            effectStart = previous
            controlPoints = mutableListOf()
        }
        controlPoints += ControlPoint(point.amplitude, point.frequencyHz, point.time - previous.time)
    }
    if (controlPoints.isNotEmpty()) {
        effects += EnvelopeEffect(effectStart.time, effectStart.frequencyHz, controlPoints)
    }
    return effects
}
