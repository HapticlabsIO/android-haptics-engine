package io.hapticlabs.engine.vendorprobe

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A reading of the accelerometer, in m/s² */
internal data class Acceleration(
    /** When it was read, in nanoseconds of [SystemClock.elapsedRealtimeNanos] */
    val elapsedNanos: Long,
    val x: Float,
    val y: Float,
    val z: Float
)

/**
 * Records the device's accelerometer, which its own actuator shakes, to tell whether and when the
 * device vibrates while nobody holds it.
 */
internal class VibrationRecorder(context: Context) : SensorEventListener, AutoCloseable {
    private val sensorManager = checkNotNull(context.getSystemService(SensorManager::class.java))
    private val thread = HandlerThread("VibrationRecorder").apply { start() }
    private val readings = mutableListOf<Acceleration>()

    /**
     * What to add to the timestamps of events to get [SystemClock.elapsedRealtimeNanos], which
     * they are in on most devices but not on all. Null before the first event
     */
    private var clockOffsetNanos: Long? = null

    /** The accelerometer, or null if the device has none */
    val sensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    init {
        sensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST, Handler(thread.looper))
        }
    }

    /**
     * @return The readings from [fromNanos] until [untilNanos] of
     * [SystemClock.elapsedRealtimeNanos]. Drops all readings recorded so far
     */
    fun take(fromNanos: Long, untilNanos: Long): List<Acceleration> = synchronized(readings) {
        readings.filter { it.elapsedNanos in fromNanos until untilNanos }.also { readings.clear() }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val offset = clockOffsetNanos ?: run {
            val behind = SystemClock.elapsedRealtimeNanos() - event.timestamp
            // An event arrives shortly after it's read, so more than that is another clock
            (if (abs(behind) < MAX_DELIVERY_NANOS) 0 else behind).also { clockOffsetNanos = it }
        }
        synchronized(readings) {
            readings += Acceleration(event.timestamp + offset, event.values[0], event.values[1], event.values[2])
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    override fun close() {
        sensorManager.unregisterListener(this)
        thread.quitSafely()
    }

    private companion object {
        const val MAX_DELIVERY_NANOS = 1_000_000_000L
    }
}

private val AXES: List<(Acceleration) -> Float> = listOf(Acceleration::x, Acceleration::y, Acceleration::z)

/**
 * @return How much the device shakes in each window of [windowNanos] from [fromNanos] until
 * [untilNanos], in m/s²: how far [readings] are from their window's mean, as an RMS over the axes,
 * which leaves out gravity. NaN for windows with less than 2 readings
 */
internal fun shakeEnvelopeOf(readings: List<Acceleration>, fromNanos: Long, untilNanos: Long, windowNanos: Long): List<Double> {
    val readingsByWindow = readings
        .filter { it.elapsedNanos in fromNanos until untilNanos }
        .groupBy { (it.elapsedNanos - fromNanos) / windowNanos }
    return List(((untilNanos - fromNanos) / windowNanos).toInt()) { window ->
        val windowReadings = readingsByWindow[window.toLong()].orEmpty()
        if (windowReadings.size < 2) {
            Double.NaN
        } else {
            sqrt(AXES.sumOf { axis -> varianceOf(windowReadings.map { axis(it).toDouble() }) })
        }
    }
}

/**
 * @return When the device starts to shake, in milliseconds since [startNanos]: the first of
 * [readings] from then on that is further from the mean of those before than they vary. Null if
 * none is, or if there are too few before to tell
 */
internal fun shakeOnsetMillisOf(readings: List<Acceleration>, startNanos: Long): Double? {
    val (before, after) = readings.partition { it.elapsedNanos < startNanos }
    if (before.size < MIN_READINGS_BEFORE) {
        return null
    }
    val stillRanges = AXES.map { axis ->
        val values = before.map { axis(it).toDouble() }
        val mean = values.average()
        val reach = maxOf(ONSET_DEVIATIONS * sqrt(varianceOf(values)), MIN_ONSET_ACCELERATION)
        (mean - reach)..(mean + reach)
    }
    val onset = after.firstOrNull { reading ->
        AXES.indices.any { AXES[it](reading).toDouble() !in stillRanges[it] }
    }
    return onset?.let { (it.elapsedNanos - startNanos).toDouble() / NANOS_PER_MS }
}

/** @return [envelope] as a row of bars, full at [fullScale], with a "?" for NaN */
internal fun sparklineOf(envelope: List<Double>, fullScale: Double): String = envelope.joinToString("") { value ->
    if (value.isNaN()) "?" else "${BARS[(value / fullScale * BARS.lastIndex).roundToInt().coerceIn(BARS.indices)]}"
}

private fun varianceOf(values: List<Double>): Double {
    val mean = values.average()
    return values.sumOf { (it - mean) * (it - mean) } / values.size
}

internal const val NANOS_PER_MS = 1_000_000L

private const val BARS = " ▁▂▃▄▅▆▇█"
private const val MIN_READINGS_BEFORE = 10

/** How many standard deviations off a reading is to count as shaking */
private const val ONSET_DEVIATIONS = 8.0

/** What a reading is off by at least to count as shaking, in m/s², for sensors that hardly vary */
private const val MIN_ONSET_ACCELERATION = 0.1
