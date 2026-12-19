package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A long scrolled screenshot is cut into pages, between its lines of text. */
class LongPictureTest {
    /** Lines of text 40 px tall every 100 px, with blank paper between. */
    private fun text(from: Int, to: Int) = FloatArray(to - from) { if ((from + it) % 100 < 40) 20f else 0f }

    @Test fun cutsFallBetweenLines() {
        val cuts = cutsOf(1080, 9000, 8, ::text)
        assertEquals(0, cuts.first())
        assertEquals(9000, cuts.last())
        assertEquals(6, cuts.size)
        cuts.drop(1).dropLast(1).forEach { assertTrue("$it", it % 100 in 45..99) }
        assertTrue(cuts.zipWithNext().all { (a, b) -> b - a <= 2.8f * 1080 })
    }

    @Test fun anOrdinaryPhotoStaysWhole() {
        assertEquals(listOf(0, 4000), cutsOf(3000, 4000, 8, ::text))
        assertEquals(listOf(0, 2400), cutsOf(1080, 2400, 8, ::text))
    }

    @Test fun neverMorePagesThanTheAppKeeps() {
        assertEquals(9, cutsOf(1080, 40_000, 8, ::text).size)
        assertEquals(3, cutsOf(1080, 40_000, 2, ::text).size)
        // a picture with nothing on it, and one with no gap at all
        assertEquals(6, cutsOf(1080, 9000, 8) { a, b -> FloatArray(b - a) }.size)
        assertEquals(6, cutsOf(1080, 9000, 8) { a, b -> FloatArray(b - a) { 30f } }.size)
    }
}
