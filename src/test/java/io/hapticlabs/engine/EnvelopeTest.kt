package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class EnvelopeTest {
    private fun layerOf(amplitude: List<Segment>, frequency: List<Segment>) = Layer(amplitude, frequency)

    private val silentLayer = layerOf(listOf(Segment(0, 0, 0, false)), listOf(Segment(0, 0, 0, false)))

    private fun layersWith(vararg layers: Pair<Int, Layer>): List<Layer> =
        List(LAYER_COUNT) { index -> layers.toMap()[index] ?: silentLayer }

    private fun envelopeOf(layers: List<Layer>, duration: Long) =
        mixedEnvelopesOf(layers.map { rampsOf(it, duration) }, listOf(TimeSpan(0, duration))).single()

    private fun assertEnvelopeEquals(expected: List<EnvelopePoint>, actual: List<EnvelopePoint>) {
        assertEquals("Point count of $actual", expected.size, actual.size)
        for ((expectedPoint, actualPoint) in expected.zip(actual)) {
            assertEquals("Time of $actualPoint", expectedPoint.time, actualPoint.time, 1e-9)
            assertEquals("Amplitude of $actualPoint", expectedPoint.amplitude, actualPoint.amplitude, 1e-9)
            assertEquals("Frequency of $actualPoint", expectedPoint.frequencyHz, actualPoint.frequencyHz, 1e-9)
        }
    }

    @Test
    fun followsASingleLayer() {
        // Hold 4096 while fading from 100 Hz to 215.2 Hz over 8192 ms
        val layers = layersWith(
            1 to layerOf(
                listOf(Segment(393216, 4096, 0, false)),
                listOf(Segment(393216, 10000, 21520, true))
            )
        )

        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(0.0, 4096 / 65535.0, 100.0),
                EnvelopePoint(8192.0, 4096 / 65535.0, 215.2)
            ),
            envelopeOf(layers, 393216)
        )
    }

    @Test
    fun addsAmplitudesUpToFullScale() {
        val layers = layersWith(
            0 to layerOf(listOf(Segment(4800, 40000, 40000, false)), listOf(Segment(4800, 10000, 10000, false))),
            1 to layerOf(listOf(Segment(4800, 0, 40000, true)), listOf(Segment(4800, 20000, 20000, false)))
        )

        // The sum reaches 65535 at (65535 - 40000) / 40000 of the 100 ms
        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(0.0, 40000 / 65535.0, 100.0),
                EnvelopePoint(63.8375, 1.0, 100.0),
                EnvelopePoint(100.0, 1.0, 100.0)
            ),
            envelopeOf(layers, 4800)
        )
    }

    @Test
    fun takesTheLoudestLayersFrequency() {
        val layers = layersWith(
            0 to layerOf(listOf(Segment(4800, 60000, 0, true)), listOf(Segment(4800, 10000, 10000, false))),
            1 to layerOf(listOf(Segment(4800, 0, 60000, true)), listOf(Segment(4800, 20000, 20000, false)))
        )

        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(0.0, 60000 / 65535.0, 100.0),
                EnvelopePoint(50.0, 60000 / 65535.0, 100.0),
                EnvelopePoint(50.0, 60000 / 65535.0, 200.0),
                EnvelopePoint(100.0, 60000 / 65535.0, 200.0)
            ),
            envelopeOf(layers, 4800)
        )
    }

    @Test
    fun takesTheLowestLayersFrequencyOnTies() {
        val layers = layersWith(
            2 to layerOf(listOf(Segment(4800, 30000, 30000, false)), listOf(Segment(4800, 20000, 20000, false))),
            3 to layerOf(listOf(Segment(4800, 30000, 30000, false)), listOf(Segment(4800, 30000, 30000, false)))
        )

        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(0.0, 60000 / 65535.0, 200.0),
                EnvelopePoint(100.0, 60000 / 65535.0, 200.0)
            ),
            envelopeOf(layers, 4800)
        )
    }

    @Test
    fun jumpsAfterHoldingAndHoldsTheLastValue() {
        // The amplitude holds 30000 for 100 ms, then jumps to 50000 and holds it until the
        // frequency's 200 ms are over
        val layers = layersWith(
            0 to layerOf(
                listOf(Segment(4800, 30000, 50000, false)),
                listOf(Segment(9600, 15000, 15000, false))
            )
        )

        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(0.0, 30000 / 65535.0, 150.0),
                EnvelopePoint(100.0, 30000 / 65535.0, 150.0),
                EnvelopePoint(100.0, 50000 / 65535.0, 150.0),
                EnvelopePoint(200.0, 50000 / 65535.0, 150.0)
            ),
            envelopeOf(layers, 9600)
        )
    }

    @Test
    fun leavesOutPointsOnStraightLines() {
        // The silent layer's frequency changes halfway, which changes nothing that plays
        val layers = layersWith(
            0 to layerOf(listOf(Segment(4800, 0, 60000, true)), listOf(Segment(4800, 10000, 20000, true))),
            1 to layerOf(
                listOf(Segment(0, 0, 0, false)),
                listOf(Segment(2400, 1000, 2000, true), Segment(2400, 3000, 3000, false))
            )
        )

        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(0.0, 0.0, 100.0),
                EnvelopePoint(100.0, 60000 / 65535.0, 200.0)
            ),
            envelopeOf(layers, 4800)
        )
    }

    @Test
    fun mixesEachSpanOnItsOwn() {
        // Holds 30000 for 50 ms, then jumps to 50000
        val layers = layersWith(
            0 to layerOf(listOf(Segment(2400, 30000, 50000, false)), listOf(Segment(4800, 15000, 15000, false)))
        )

        val envelopes = mixedEnvelopesOf(layers.map { rampsOf(it, 4800) }, listOf(TimeSpan(0, 960), TimeSpan(1440, 4800)))

        assertEquals(2, envelopes.size)
        assertEnvelopeEquals(
            listOf(EnvelopePoint(0.0, 30000 / 65535.0, 150.0), EnvelopePoint(20.0, 30000 / 65535.0, 150.0)),
            envelopes[0]
        )
        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(30.0, 30000 / 65535.0, 150.0),
                EnvelopePoint(50.0, 30000 / 65535.0, 150.0),
                EnvelopePoint(50.0, 50000 / 65535.0, 150.0),
                EnvelopePoint(100.0, 50000 / 65535.0, 150.0)
            ),
            envelopes[1]
        )
    }

    @Test
    fun isEmptyWithoutHaptics() {
        assertEquals(emptyList<EnvelopePoint>(), envelopeOf(layersWith(), 0))
    }

    @Test
    fun isEmptyWithoutLayers() {
        assertEquals(
            listOf(emptyList<EnvelopePoint>(), emptyList()),
            mixedEnvelopesOf(emptyList(), listOf(TimeSpan(0, 960), TimeSpan(2400, 4800)))
        )
    }

    private val fadeAndJump = listOf(
        EnvelopePoint(0.0, 0.0, 100.0),
        EnvelopePoint(100.0, 1.0, 200.0),
        EnvelopePoint(100.0, 0.5, 200.0),
        EnvelopePoint(200.0, 0.5, 200.0)
    )

    @Test
    fun startsEnvelopesPartWayThroughWhereTheyPass() {
        assertEnvelopeEquals(
            listOf(EnvelopePoint(25.0, 0.25, 125.0)) + fadeAndJump.drop(1),
            envelopeFrom(25.0, fadeAndJump)
        )
    }

    @Test
    fun startsEnvelopesAtTheirPointsAtTheStart() {
        // Including both points of a jump there
        assertEnvelopeEquals(fadeAndJump.drop(1), envelopeFrom(100.0, fadeAndJump))
    }

    @Test
    fun keepsEnvelopesStartingLater() {
        assertEnvelopeEquals(fadeAndJump, envelopeFrom(0.0, fadeAndJump))
    }

    @Test
    fun dropsEnvelopesEndingEarlier() {
        assertEquals(emptyList<EnvelopePoint>(), envelopeFrom(250.0, fadeAndJump))
    }

    private companion object {
        /** How many layers the tests mix, most of them silent */
        const val LAYER_COUNT = 5
    }
}
