package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class PulsesTest {
    private fun primitiveAt(frequency: Double) = Pulse(TimeSpan(0, 320), 1.0, frequency).primitive

    @Test
    fun playsPulsesAsThePrimitiveOfTheirFrequency() {
        assertEquals(
            listOf(Primitive.LOW_TICK, Primitive.LOW_TICK, Primitive.CLICK, Primitive.CLICK, Primitive.TICK, Primitive.TICK),
            listOf(0.0, 0.2, 0.25, 0.75, 0.8, 1.0).map { primitiveAt(it) }
        )
    }

    @Test
    fun tellsPrimitivesApartWhereHapticlabsStudiosExportDoes() {
        // At 113.5 Hz and 197.5 Hz of the 80 Hz to 230 Hz that frequencies stand for by default
        val range = FrequencyRange.DEFAULT

        assertEquals(Primitive.LOW_TICK, primitiveAt(range.frequencyOf(113.5)))
        assertEquals(Primitive.CLICK, primitiveAt(range.frequencyOf(114.0)))
        assertEquals(Primitive.CLICK, primitiveAt(range.frequencyOf(197.5)))
        assertEquals(Primitive.TICK, primitiveAt(range.frequencyOf(198.0)))
    }
}
