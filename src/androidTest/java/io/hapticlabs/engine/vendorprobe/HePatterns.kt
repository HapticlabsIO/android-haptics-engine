package io.hapticlabs.engine.vendorprobe

import org.json.JSONArray
import org.json.JSONObject

/** A point of a continuous event's curve, between which the event fades */
internal data class CurvePoint(
    /** In milliseconds since the event's start */
    val millis: Int,
    /** From 0 to 1, multiplied with the event's intensity */
    val intensity: Double,
    /** From -100 to 100, added to the event's frequency */
    val frequencyOffset: Int = 0
)

/** An event of a pattern, at full intensity */
internal sealed interface HeEvent {
    /** When it starts, in milliseconds since the start of its pattern */
    val startMillis: Int

    /** From 0 to 100, which the device maps to the range of its actuator */
    val frequency: Int
}

/** A vibration that follows [curve] */
internal data class Continuous(
    override val startMillis: Int,
    val durationMillis: Int,
    val curve: List<CurvePoint>,
    override val frequency: Int = HePatterns.DEFAULT_FREQUENCY
) : HeEvent

/** A short hit */
internal data class Transient(
    override val startMillis: Int,
    override val frequency: Int = HePatterns.DEFAULT_FREQUENCY
) : HeEvent

/** Events that start [startMillis] into an HE 2.0 file */
internal data class HePattern(val startMillis: Int, val events: List<HeEvent>)

/**
 * Builds haptics in "HE", the JSON format of IEEE 2861.3 that `android.os.DynamicEffect.create`
 * parses, and curves that tell from the vibration what of them a device plays.
 */
internal object HePatterns {
    /** What RichTap plays where a frequency is left out, said to be the actuator's resonance */
    const val DEFAULT_FREQUENCY = 56

    /** How long the curves take to rise and fall, in milliseconds */
    private const val EDGE_MS = 10

    private const val LOW_INTENSITY = 0.3
    private const val MAX_CURVE_POINTS = 16

    /** @return [events] as HE 1.0, the version of the standard, whose events are one pattern */
    fun version1(events: List<HeEvent>): String =
        JSONObject()
            .put("Metadata", metadataOf(version = 1))
            .put("Pattern", JSONArray(events.map { jsonOf(it) }))
            .toString()

    /**
     * @return [patterns] as HE 2.0, RichTap's extension, which lists patterns and names the
     * actuator of each event
     */
    fun version2(patterns: List<HePattern>): String =
        JSONObject()
            .put("Metadata", metadataOf(version = 2))
            .put("PatternList", JSONArray(patterns.map { pattern ->
                JSONObject()
                    .put("AbsoluteTime", pattern.startMillis)
                    .put("Pattern", JSONArray(pattern.events.map { jsonOf(it, actuatorIndex = 0) }))
            }))
            .toString()

    /** @return 4 points, the fewest RichTap is said to play: up to [intensity], held, and down */
    fun plateau(durationMillis: Int, intensity: Double = 1.0, frequencyOffsets: IntRange = 0..0): List<CurvePoint> =
        listOf(
            CurvePoint(0, 0.0, frequencyOffsets.first),
            CurvePoint(EDGE_MS, intensity, frequencyOffsets.first),
            CurvePoint(durationMillis - EDGE_MS, intensity, frequencyOffsets.last),
            CurvePoint(durationMillis, 0.0, frequencyOffsets.last)
        )

    /** @return 4 points at full intensity throughout, though the standard has curves start and end at 0 */
    fun constant(durationMillis: Int): List<CurvePoint> =
        listOf(0, EDGE_MS, durationMillis - EDGE_MS, durationMillis).map { CurvePoint(it, 1.0) }

    /**
     * @return 16 points, the most the format allows: full intensity for the first half and
     * [LOW_INTENSITY] for the second. A device that plays fewer points plays another shape
     */
    fun twoLevels(durationMillis: Int): List<CurvePoint> {
        val half = durationMillis / 2
        val pointsPerLevel = (MAX_CURVE_POINTS - 2) / 2
        val high = spread(EDGE_MS, half - EDGE_MS, pointsPerLevel).map { CurvePoint(it, 1.0) }
        val low = spread(half + EDGE_MS, durationMillis - EDGE_MS, pointsPerLevel).map { CurvePoint(it, LOW_INTENSITY) }
        return listOf(CurvePoint(0, 0.0)) + high + low + CurvePoint(durationMillis, 0.0)
    }

    private fun spread(from: Int, to: Int, count: Int): List<Int> = List(count) { from + (to - from) * it / (count - 1) }

    private fun metadataOf(version: Int): JSONObject =
        JSONObject().put("Version", version).put("Created", "").put("Description", "probe")

    private fun jsonOf(event: HeEvent, actuatorIndex: Int? = null): JSONObject {
        val parameters = JSONObject().put("Intensity", 100).put("Frequency", event.frequency)
        val json = JSONObject().put("RelativeTime", event.startMillis).put("Parameters", parameters)
        when (event) {
            is Transient -> json.put("Type", "transient")
            is Continuous -> {
                json.put("Type", "continuous").put("Duration", event.durationMillis)
                parameters.put("Curve", JSONArray(event.curve.map {
                    JSONObject().put("Time", it.millis).put("Intensity", it.intensity).put("Frequency", it.frequencyOffset)
                }))
            }
        }
        actuatorIndex?.let { json.put("Index", it) }
        return JSONObject().put("Event", json)
    }
}
