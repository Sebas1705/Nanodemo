package es.sebas1705.nanodemo.data.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GridColumnsTest {
    @Test
    fun `grids stay close to square`() {
        assertEquals(listOf(1, 2, 2, 2, 3, 3, 4, 4), listOf(1, 2, 3, 4, 5, 9, 10, 16).map(::gridColumns))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `an empty grid is rejected`() {
        gridColumns(0)
    }
}

class TfliteHeaderTest {
    @Test
    fun `only a flatbuffer with the TFL3 identifier counts as a model`() {
        assertTrue(isTfliteHeader(byteArrayOf(28, 0, 0, 0) + "TFL3".toByteArray()))
        assertFalse(isTfliteHeader("<!DOCTYPE html>".toByteArray()))
        assertFalse(isTfliteHeader(byteArrayOf(1, 2)))
    }
}
