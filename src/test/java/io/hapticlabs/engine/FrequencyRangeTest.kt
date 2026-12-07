package io.hapticlabs.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FrequencyRangeTest {
    private val range = FrequencyRange(100.0, 300.0)

    @Test
    fun playsFrequenciesFrom0To1AlongItsRange() {
        assertEquals(listOf(100.0, 150.0, 200.0, 300.0), listOf(0.0, 0.25, 0.5, 1.0).map { range.hertzOf(it) })
    }

    @Test
    fun playsFrequenciesBeyond0To1AtItsEnds() {
        assertEquals(100.0, range.hertzOf(-0.5), 0.0)
        assertEquals(300.0, range.hertzOf(1.5), 0.0)
    }

    @Test
    fun findsTheFrequencyThatPlaysAtHertz() {
        assertEquals(listOf(0.0, 0.25, 1.0), listOf(100.0, 150.0, 300.0).map { range.frequencyOf(it) })
    }

    @Test
    fun findsTheEndsOfItsRangeForHertzBeyondIt() {
        assertEquals(0.0, range.frequencyOf(50.0), 0.0)
        assertEquals(1.0, range.frequencyOf(1000.0), 0.0)
    }

    @Test
    fun rejectsRangesWithoutFrequencies() {
        assertThrows(IllegalArgumentException::class.java) { FrequencyRange(200.0, 200.0) }
        assertThrows(IllegalArgumentException::class.java) { FrequencyRange(300.0, 100.0) }
        assertThrows(IllegalArgumentException::class.java) { FrequencyRange(-10.0, 100.0) }
    }

    @Test
    fun takesActuatorsThatDontTellToPlay80To230Hz() {
        assertEquals(FrequencyRange(80.0, 230.0), FrequencyRange.DEFAULT)
    }
}
