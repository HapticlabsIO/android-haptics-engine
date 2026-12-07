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

/** An event of "HE", the JSON format of the vendor engine, see [VendorHaptics] */
internal sealed interface HeEvent {
    /** When it starts, in milliseconds since the start of the haptics */
    val startMillis: Long

    /** When it ends, in milliseconds since the start of the haptics */
    val endMillis: Long
}

/** A vibration whose intensity and frequency follow [curve] */
internal data class HeContinuous(
    override val startMillis: Long,
    /** From 0 to 100, which the device maps onto the range of its actuator, see [heFrequencyOf] */
    val frequency: Int,
    /** At least [MIN_CURVE_POINT_COUNT] points, from the event's start to its end */
    val curve: List<HeCurvePoint>
) : HeEvent {
    val durationMillis: Long get() = curve.last().millis
    override val endMillis: Long get() = startMillis + durationMillis
}

/** A short hit, which plays on top of the vibration of a [HeContinuous] */
internal data class HeTransient(
    override val startMillis: Long,
    /** From 0 to 100 */
    val intensity: Int,
    /** From 0 to 100, like [HeContinuous.frequency] */
    val frequency: Int
) : HeEvent {
    override val endMillis: Long get() = startMillis
}

/** An effect of the format: [patterns] of events, which the engine plays one after another */
internal class HeEffect(val patterns: List<List<HeEvent>>) {
    /** When it starts, in milliseconds since the start of the haptics */
    val startMillis: Long get() = patterns.first().first().startMillis
}

/**
 * A version of the format, with what the engines that play it play of an effect.
 */
internal enum class HeFormat(val version: Int, val maxCurvePointCount: Int, val maxPatternCount: Int) {
    /** The standard's: one pattern of events, whose curves engines are said to play with exactly 4 points */
    VERSION_1(1, 4, 1),

    /** RichTap's: patterns of events one after another, with curves of up to 16 points */
    VERSION_2(2, 16, 4);

    /** What an event in this version holds of an envelope, whose curve ramps from one control point to the next */
    val eventLimits = EnvelopeEffectLimits(
        maxControlPointCount = maxCurvePointCount - 1,
        minControlPointDuration = MIN_RAMP_MS,
        // So that an event of as many ramps as its curve holds lasts no longer than events may
        maxControlPointDuration = MAX_EVENT_MS / (maxCurvePointCount - 1),
        maxDuration = MAX_EVENT_MS
    )

    companion object {
        /** @return The latest version that an engine of [engineVersion] plays, see [VendorHaptics.version] */
        fun playedBy(engineVersion: Int): HeFormat = if (engineVersion >= VERSION_2.version) VERSION_2 else VERSION_1
    }
}

/** The fewest points a curve has, which engines are said to play nothing of otherwise */
private const val MIN_CURVE_POINT_COUNT = 4

/** How long an event lasts at least, in milliseconds, for its curve to have that many points */
private const val MIN_EVENT_MS = MIN_CURVE_POINT_COUNT - 1L

/** How many events a pattern has at most. The engine plays nothing of effects with more */
internal const val MAX_EVENTS_PER_PATTERN = 16

/** How long an event lasts at most, in milliseconds: less than the 5 s the engine plays */
private const val MAX_EVENT_MS = 4000L

/** How long an effect lasts at most, in milliseconds: as long as effects were seen to play */
internal const val MAX_EFFECT_MS = 10_000L

/** The format's times are whole milliseconds, and a ramp may be split into 3 */
private const val MIN_RAMP_MS = 10L

private const val FULL_INTENSITY = 100

/**
 * @param frequency From 0 to 1, see [Layer.frequency]
 * @return The frequency of the format, from 0 to 100, that the device plays [frequency] at: both
 * stand for the range of its actuator, which the engine doesn't tell in hertz
 */
internal fun heFrequencyOf(frequency: Double): Int = (frequency.coerceIn(0.0, 1.0) * FULL_INTENSITY).roundToInt()

/**
 * @param startMillis When the pulse starts, in milliseconds since the start of the haptics
 * @param amplitude From 0 to 1
 * @param frequency From 0 to 1
 */
internal fun heTransientOf(startMillis: Long, amplitude: Double, frequency: Double): HeTransient =
    HeTransient(startMillis, (amplitude.coerceIn(0.0, 1.0) * FULL_INTENSITY).roundToInt(), heFrequencyOf(frequency))

/**
 * What a pattern holds: an envelope effect that an event plays, which can still be split, or a
 * transient.
 */
private sealed interface PatternElement {
    val startMillis: Long
    val endMillis: Long
}

private data class Vibration(val effect: EnvelopeEffect) : PatternElement {
    override val startMillis: Long get() = effect.startOffset
    override val endMillis: Long get() = effect.startOffset + effect.duration
}

private data class Hit(val transient: HeTransient) : PatternElement {
    override val startMillis: Long get() = transient.startMillis
    override val endMillis: Long get() = transient.endMillis
}

/**
 * @param envelopeEffects Each within the [HeFormat.eventLimits] of [format], so that one event
 * plays it, and none overlapping another
 * @param transients The pulses, which play on top of [envelopeEffects]
 * @return The effects that play both, each within what engines of [format] play. Each starts when
 * its first event does, where it takes over from the effect before it
 */
internal fun heEffectsOf(envelopeEffects: List<EnvelopeEffect>, transients: List<HeTransient>, format: HeFormat): List<HeEffect> {
    val elements = (envelopeEffects.map(::Vibration) + transients.map(::Hit)).sortedBy { it.startMillis }
    val patterns = patternsOf(elements).map { pattern ->
        pattern.map { element ->
            when (element) {
                is Vibration -> heContinuousOf(element.effect)
                is Hit -> element.transient
            }
        }
    }
    val effects = mutableListOf<MutableList<List<HeEvent>>>()
    for (pattern in patterns) {
        val effect = effects.lastOrNull()
        val effectStart = effect?.first()?.first()?.startMillis
        if (effect != null && effectStart != null && effect.size < format.maxPatternCount &&
            pattern.maxOf { it.endMillis } - effectStart <= MAX_EFFECT_MS
        ) {
            effect += pattern
        } else {
            effects += mutableListOf(pattern)
        }
    }
    return effects.map(::HeEffect)
}

/**
 * @param elements In the order they start in
 * @return [elements] in patterns of as many events and as long as engines play. What still vibrates
 * when a pattern starts is split there and goes on in it, as the engine plays one pattern at a
 * time, and an effect takes over from the one before it
 */
private fun patternsOf(elements: List<PatternElement>): List<List<PatternElement>> {
    val patterns = mutableListOf<MutableList<PatternElement>>()
    for (element in elements) {
        val pattern = patterns.lastOrNull()
        if (pattern != null && pattern.size < MAX_EVENTS_PER_PATTERN &&
            element.endMillis - pattern.first().startMillis <= MAX_EFFECT_MS
        ) {
            pattern += element
            continue
        }
        val next = mutableListOf<PatternElement>()
        val vibratingIndex = pattern?.indexOfLast {
            it is Vibration && it.startMillis < element.startMillis && element.startMillis < it.endMillis
        } ?: -1
        val vibrating = pattern?.getOrNull(vibratingIndex)
        if (pattern != null && vibrating is Vibration) {
            val (before, after) = vibrating.effect.splitAt(element.startMillis)
            // A part too short for a curve is left out, which is too short to feel too
            if (before.duration >= MIN_EVENT_MS) pattern[vibratingIndex] = Vibration(before) else pattern.removeAt(vibratingIndex)
            if (after.duration >= MIN_EVENT_MS) next += Vibration(after)
        }
        next += element
        patterns += next
    }
    return patterns
}

/** A point of an effect's envelope, in milliseconds since the effect's start */
private data class EffectPoint(val millis: Long, val amplitude: Double, val frequency: Double)

/**
 * @param effect An effect within the [HeFormat.eventLimits] of the format
 * @return The event that plays [effect], ramping through its control points
 */
internal fun heContinuousOf(effect: EnvelopeEffect): HeContinuous {
    var millis = 0L
    val points = listOf(EffectPoint(0, effect.startAmplitude, effect.initialFrequency)) + effect.controlPoints.map {
        millis += it.duration
        EffectPoint(millis, it.amplitude, it.frequency)
    }
    val frequency = heFrequencyOf(effect.initialFrequency)
    return HeContinuous(
        effect.startOffset,
        frequency,
        withRampsSplitUpTo(MIN_CURVE_POINT_COUNT, points).map {
            HeCurvePoint(it.millis, it.amplitude, heFrequencyOf(it.frequency) - frequency)
        }
    )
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

/** @return [effect] in [format], with its times since its start */
internal fun heJsonOf(effect: HeEffect, format: HeFormat): String {
    val metadata = """"Metadata":{"Version":${format.version},"Created":"","Description":"Hapticlabs"}"""
    return when (format) {
        HeFormat.VERSION_1 -> """{$metadata,"Pattern":${patternJsonOf(effect.patterns.single(), effect.startMillis, actuator = "")}}"""
        HeFormat.VERSION_2 -> {
            val patterns = effect.patterns.joinToString(",") { pattern ->
                val start = pattern.first().startMillis
                // On the first actuator, which is the one of phones
                """{"AbsoluteTime":${start - effect.startMillis},"Pattern":${patternJsonOf(pattern, start, actuator = """"Index":0,""")}}"""
            }
            """{$metadata,"PatternList":[$patterns]}"""
        }
    }
}

/**
 * @param startMillis When the pattern starts, in milliseconds since the start of the haptics
 * @param actuator The JSON that names the actuator of each event, in the versions that have it
 */
private fun patternJsonOf(events: List<HeEvent>, startMillis: Long, actuator: String): String {
    val pattern = events.joinToString(",") { event ->
        val relativeTime = event.startMillis - startMillis
        when (event) {
            is HeContinuous -> {
                val curve = event.curve.joinToString(",") {
                    """{"Time":${it.millis},"Intensity":${thousandthsOf(it.intensity)},"Frequency":${it.frequencyOffset}}"""
                }
                """{"Event":{"Type":"continuous","RelativeTime":$relativeTime,"Duration":${event.durationMillis},""" +
                    """$actuator"Parameters":{"Intensity":$FULL_INTENSITY,"Frequency":${event.frequency},"Curve":[$curve]}}}"""
            }

            is HeTransient ->
                """{"Event":{"Type":"transient","RelativeTime":$relativeTime,""" +
                    """$actuator"Parameters":{"Intensity":${event.intensity},"Frequency":${event.frequency}}}}"""
        }
    }
    return "[$pattern]"
}

/** @return [value] to 3 decimals, which a double is printed in full at, without an exponent */
private fun thousandthsOf(value: Double): Double = (value * 1000).roundToLong() / 1000.0
