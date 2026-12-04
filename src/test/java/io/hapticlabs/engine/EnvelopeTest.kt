package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class EnvelopeTest {
    private fun layerOf(amplitude: List<Segment>, frequency: List<Segment>) = Layer(amplitude, frequency)

    private val silentLayer = layerOf(listOf(Segment(0, 0f, 0f, false)), listOf(Segment(0, 0f, 0f, false)))

    private fun layersWith(vararg layers: Pair<Int, Layer>): List<Layer> =
        List(LAYER_COUNT) { index -> layers.toMap()[index] ?: silentLayer }

    private fun envelopeOf(layers: List<Layer>, duration: Long) =
        mixedEnvelopesOf(layers.map { rampsOf(it, duration) }, listOf(TimeSpan(0, duration))).single()

    private fun assertEnvelopeEquals(expected: List<EnvelopePoint>, actual: List<EnvelopePoint>) {
        assertEquals("Point count of $actual", expected.size, actual.size)
        for ((expectedPoint, actualPoint) in expected.zip(actual)) {
            assertEquals("Time of $actualPoint", expectedPoint.time, actualPoint.time, 1e-9)
            assertEquals("Amplitude of $actualPoint", expectedPoint.amplitude, actualPoint.amplitude, 1e-9)
            assertEquals("Frequency of $actualPoint", expectedPoint.frequency, actualPoint.frequency, 1e-9)
        }
    }

    @Test
    fun followsASingleLayer() {
        // Hold 0.0625 while fading from a frequency of 0.25 to 0.53125 over 8192 ms
        val layers = layersWith(
            1 to layerOf(
                listOf(Segment(8192, 0.0625f, 0f, false)),
                listOf(Segment(8192, 0.25f, 0.53125f, true))
            )
        )

        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(0.0, 0.0625, 0.25),
                EnvelopePoint(8192.0, 0.0625, 0.53125)
            ),
            envelopeOf(layers, 393216)
        )
    }

    @Test
    fun addsAmplitudesUpToFullScale() {
        val layers = layersWith(
            0 to layerOf(listOf(Segment(100, 0.625f, 0.625f, false)), listOf(Segment(100, 0.25f, 0.25f, false))),
            1 to layerOf(listOf(Segment(100, 0f, 0.625f, true)), listOf(Segment(100, 0.5f, 0.5f, false)))
        )

        // The sum reaches full scale at (1 - 0.625) / 0.625 of the 100 ms
        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(0.0, 0.625, 0.25),
                EnvelopePoint(60.0, 1.0, 0.25),
                EnvelopePoint(100.0, 1.0, 0.25)
            ),
            envelopeOf(layers, 4800)
        )
    }

    @Test
    fun takesTheLoudestLayersFrequency() {
        val layers = layersWith(
            0 to layerOf(listOf(Segment(100, 0.75f, 0f, true)), listOf(Segment(100, 0.25f, 0.25f, false))),
            1 to layerOf(listOf(Segment(100, 0f, 0.75f, true)), listOf(Segment(100, 0.5f, 0.5f, false)))
        )

        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(0.0, 0.75, 0.25),
                EnvelopePoint(50.0, 0.75, 0.25),
                EnvelopePoint(50.0, 0.75, 0.5),
                EnvelopePoint(100.0, 0.75, 0.5)
            ),
            envelopeOf(layers, 4800)
        )
    }

    @Test
    fun takesTheLowestLayersFrequencyOnTies() {
        val layers = layersWith(
            2 to layerOf(listOf(Segment(100, 0.375f, 0.375f, false)), listOf(Segment(100, 0.5f, 0.5f, false))),
            3 to layerOf(listOf(Segment(100, 0.375f, 0.375f, false)), listOf(Segment(100, 0.75f, 0.75f, false)))
        )

        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(0.0, 0.75, 0.5),
                EnvelopePoint(100.0, 0.75, 0.5)
            ),
            envelopeOf(layers, 4800)
        )
    }

    @Test
    fun jumpsAfterHoldingAndHoldsTheLastValue() {
        // The amplitude holds 0.375 for 100 ms, then jumps to 0.625 and holds it until the
        // frequency's 200 ms are over
        val layers = layersWith(
            0 to layerOf(
                listOf(Segment(100, 0.375f, 0.625f, false)),
                listOf(Segment(200, 0.375f, 0.375f, false))
            )
        )

        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(0.0, 0.375, 0.375),
                EnvelopePoint(100.0, 0.375, 0.375),
                EnvelopePoint(100.0, 0.625, 0.375),
                EnvelopePoint(200.0, 0.625, 0.375)
            ),
            envelopeOf(layers, 9600)
        )
    }

    @Test
    fun leavesOutPointsOnStraightLines() {
        // The silent layer's frequency changes halfway, which changes nothing that plays
        val layers = layersWith(
            0 to layerOf(listOf(Segment(100, 0f, 0.75f, true)), listOf(Segment(100, 0.25f, 0.5f, true))),
            1 to layerOf(
                listOf(Segment(0, 0f, 0f, false)),
                listOf(Segment(50, 0.03125f, 0.0625f, true), Segment(50, 0.09375f, 0.09375f, false))
            )
        )

        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(0.0, 0.0, 0.25),
                EnvelopePoint(100.0, 0.75, 0.5)
            ),
            envelopeOf(layers, 4800)
        )
    }

    @Test
    fun mixesEachSpanOnItsOwn() {
        // Holds 0.375 for 50 ms, then jumps to 0.625
        val layers = layersWith(
            0 to layerOf(listOf(Segment(50, 0.375f, 0.625f, false)), listOf(Segment(100, 0.375f, 0.375f, false)))
        )

        val envelopes = mixedEnvelopesOf(layers.map { rampsOf(it, 4800) }, listOf(TimeSpan(0, 960), TimeSpan(1440, 4800)))

        assertEquals(2, envelopes.size)
        assertEnvelopeEquals(
            listOf(EnvelopePoint(0.0, 0.375, 0.375), EnvelopePoint(20.0, 0.375, 0.375)),
            envelopes[0]
        )
        assertEnvelopeEquals(
            listOf(
                EnvelopePoint(30.0, 0.375, 0.375),
                EnvelopePoint(50.0, 0.375, 0.375),
                EnvelopePoint(50.0, 0.625, 0.375),
                EnvelopePoint(100.0, 0.625, 0.375)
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
        EnvelopePoint(0.0, 0.0, 0.25),
        EnvelopePoint(100.0, 1.0, 0.5),
        EnvelopePoint(100.0, 0.5, 0.5),
        EnvelopePoint(200.0, 0.5, 0.5)
    )

    @Test
    fun startsEnvelopesPartWayThroughWhereTheyPass() {
        assertEnvelopeEquals(
            listOf(EnvelopePoint(25.0, 0.25, 0.3125)) + fadeAndJump.drop(1),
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
