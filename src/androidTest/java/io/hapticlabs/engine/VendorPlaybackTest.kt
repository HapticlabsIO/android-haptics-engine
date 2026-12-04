package io.hapticlabs.engine

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.hapticlabs.engine.TestHaptics.BUSY_VIBRATION
import io.hapticlabs.engine.TestHaptics.CLICK_BETWEEN_LONG_VIBRATIONS
import io.hapticlabs.engine.TestHaptics.LONG_VIBRATION
import io.hapticlabs.engine.vendorprobe.Acceleration
import io.hapticlabs.engine.vendorprobe.NANOS_PER_MS
import io.hapticlabs.engine.vendorprobe.VibrationRecorder
import io.hapticlabs.engine.vendorprobe.shakeEnvelopeOf
import io.hapticlabs.engine.vendorprobe.showProbeActivity
import io.hapticlabs.hapticlabsplayer.core.HapticDevice
import io.hapticlabs.hapticlabsplayer.core.VendorHaptics
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Plays on the devices that play level 4 through the haptics engine of their OS, see
 * [VendorHaptics], and tells from the accelerometer whether they vibrate.
 */
@RunWith(AndroidJUnit4::class)
class VendorPlaybackTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var player: HapticPlayer

    @Before
    fun setUp() {
        assumeTrue(
            "The device plays level 4 through the vendor engine",
            HapticDevice(context).capabilities.run { supportsVendorHaptics && !supportsEnvelopeEffects }
        )
        instrumentation.showProbeActivity()
        instrumentation.runOnMainSync { player = HapticPlayer(context, TestFormat) }
    }

    // What the players of the app share outlives each test
    @After
    fun tearDown() {
        if (::player.isInitialized) {
            instrumentation.runOnMainSync { player.unloadAll() }
        }
    }

    /** @return How much the device shakes from [fromMillis] until [untilMillis] since [startNanos], in m/s² */
    private fun shakeOf(readings: List<Acceleration>, startNanos: Long, fromMillis: Long, untilMillis: Long): Double {
        val fromNanos = startNanos + fromMillis * NANOS_PER_MS
        val untilNanos = startNanos + untilMillis * NANOS_PER_MS
        return shakeEnvelopeOf(readings, fromNanos, untilNanos, untilNanos - fromNanos).single()
    }

    @Test
    fun ratesTheDeviceTheLevelItPlaysOn() {
        assertEquals(4, player.hapticsCapabilities.hapticSupportLevel)
    }

    /** @return The path of a new [TestFormat] file playing [haptics], preloaded for the device's level */
    private fun preloadedFile(haptics: TestHaptics): String {
        val path = temporaryFolder.newFile().apply { writeBytes(testFileOf(haptics)) }.absolutePath
        val loaded = CountDownLatch(1)
        instrumentation.runOnMainSync { player.preload(path) { loaded.countDown() } }
        assertTrue(loaded.await(20, TimeUnit.SECONDS))
        return path
    }

    /**
     * Plays the preloaded file at [path] to its end, and asserts that the device shakes throughout
     * each of [windows], in milliseconds since the start.
     */
    private fun assertShakesDuring(path: String, recorder: VibrationRecorder, vararg windows: LongRange) {
        SystemClock.sleep(STILL_MS)
        val startNanos = AtomicLong()
        val completion = CountDownLatch(1)
        instrumentation.runOnMainSync {
            player.play(
                path,
                startCallback = { start ->
                    val millisSinceStart = SystemClock.uptimeMillis() - start.uptimeMillis
                    startNanos.set(SystemClock.elapsedRealtimeNanos() - millisSinceStart * NANOS_PER_MS)
                }
            ) { completion.countDown() }
        }
        assertTrue(completion.await(30, TimeUnit.SECONDS))
        // Until the readings of its end have arrived
        SystemClock.sleep(100)

        val start = startNanos.get()
        val readings = recorder.take(start - STILL_MS * NANOS_PER_MS, start + windows.maxOf { it.last } * NANOS_PER_MS)
        val still = shakeOf(readings, start, -STILL_MS, -20)
        val shaking = maxOf(4 * still, 0.2)
        for (window in windows) {
            val shake = shakeOf(readings, start, window.first, window.last)
            assertTrue("Shakes by $shake m/s² from ${window.first} to ${window.last} ms, and by $still m/s² when still", shake > shaking)
        }
    }

    @Test
    fun vibratesBeforeAndAfterAClickOfTheVibratorEachTimeAFilePlays() {
        val path = preloadedFile(CLICK_BETWEEN_LONG_VIBRATIONS)

        VibrationRecorder(context).use { recorder ->
            // 300 ms each, less the time the actuator takes to start
            assertShakesDuring(path, recorder, 60L..290L, 370L..600L)
            // With the effects the engine parsed for the first time
            assertShakesDuring(path, recorder, 60L..290L, 370L..600L)
        }
    }

    @Test
    fun vibratesOnWhereAnEffectIsAsLongAsEffectsMayBe() {
        val path = preloadedFile(LONG_VIBRATION)

        // The end of the first effect, and the next one
        VibrationRecorder(context).use { assertShakesDuring(path, it, 9000L..9900L, 10200L..10900L) }
    }

    @Test
    fun vibratesOnWhereAnEffectHoldsAsManyRampsAsEffectsMay() {
        val path = preloadedFile(BUSY_VIBRATION)

        // The first and last patterns of the first effect, and the next one in the second version of
        // the format. Many effects in the first
        VibrationRecorder(context).use { assertShakesDuring(path, it, 1000L..2000L, 8500L..9500L, 9700L..9950L) }
    }

    private companion object {
        /** How long the device is recorded before it plays, in milliseconds */
        const val STILL_MS = 300L
    }
}
