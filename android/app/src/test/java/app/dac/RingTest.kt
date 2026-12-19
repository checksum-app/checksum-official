package app.dac

import app.dac.ui.ringSpans
import app.dac.ui.sliceAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The "Who paid" ring: what's drawn is what a tap finds, and nobody's slice lies over another's. */
class RingTest {
    private val least = 21f

    private fun at(shares: List<Float>) = ringSpans(shares, shares, 1f, least, -90f)

    private fun checkRing(spans: List<Pair<Float, Float>>, shown: List<Boolean>, round: Float = 360f) {
        assertEquals(round, spans.sumOf { it.second.toDouble() }.toFloat(), 0.05f)
        spans.zipWithNext { (a, w), (b, _) -> assertEquals(a + w, b, 0.01f) }
        spans.forEachIndexed { k, (a, w) ->
            assertTrue("slice $k is $w wide", w >= 0f)
            if (shown[k] && w > 0.5f) for (f in listOf(0.1f, 0.5f, 0.9f)) assertEquals(k, sliceAt(spans, a + w * f))
        }
    }

    @Test fun aSliverIsWideEnoughToSeeAndTap() {
        val s = listOf(0.97f, 0.01f, 0.01f, 0.01f)
        val spans = at(s)
        checkRing(spans, s.map { true })
        spans.drop(1).forEach { assertEquals(least, it.second, 0.01f) }
        // taps went by the shares alone, and found the big one's neighbour from the first sliver on
        val middleOfTheFirst = spans[1].first + spans[1].second / 2
        assertEquals(1, sliceAt(spans, middleOfTheFirst))
    }

    @Test fun nobodyPaidNothing() {
        val s = listOf(0.6f, 0f, 0.4f)
        val spans = at(s)
        assertEquals(0f, spans[1].second, 0f)
        checkRing(spans, s.map { it > 0f })
        assertNull(sliceAt(at(listOf(0f, 0f)), 10f))
    }

    /** Twenty people with an equal share each wanted more than the whole ring. */
    @Test fun aBigGroupGoesRoundOnce() {
        for (n in listOf(17, 18, 20, 30, 60)) checkRing(at(List(n) { 1f / n }), List(n) { true })
    }

    /** Making room for every sliver left a group of eighteen with eighteen equal slices. */
    @Test fun aBigGroupsSizesStillMeanSomething() {
        val paid = listOf(11f, 10f, 10f, 9f, 8f, 8f, 7f, 7f, 6f, 6f, 5f, 4f, 3f, 2f, 2f, 1f, 0.6f, 0.4f)
        val s = paid.map { it / paid.sum() }
        val widths = at(s).map { it.second }
        widths.zipWithNext { a, b -> assertTrue("$a then $b", a >= b - 0.01f) }
        assertEquals(11f / 5f, widths[0] / widths[10], 0.01f)
        assertTrue("the biggest is ${widths[0]}", widths[0] > 3 * widths.last())
        // and the same while it first fills
        val filling = ringSpans(s.map { 0f }, s, 0.2f, least, -90f).map { it.second }
        assertEquals(11f / 5f, filling[0] / filling[10], 0.01f)
    }

    @Test fun anyRingAtAnyMoment() {
        val rnd = Random(7)
        repeat(3_000) {
            val n = rnd.nextInt(1, 26)
            fun shares(): List<Float> {
                val raw = List(n) { if (rnd.nextInt(4) == 0) 0f else rnd.nextFloat().let { f -> if (rnd.nextBoolean()) f * f * f * f else f } }
                val sum = raw.sum()
                return if (sum <= 0f) List(n) { i -> if (i == 0) 1f else 0f } else raw.map { it / sum }
            }
            val to = shares()
            // the first time it grows in from nothing; after that it goes from one view to the other
            val from = if (rnd.nextInt(3) == 0) List(n) { 0f } else shares()
            val t = listOf(0f, 0.05f, 0.5f, 0.97f, 1f).random(rnd)
            val whole = 360f * (from.sum() + (to.sum() - from.sum()) * t)
            checkRing(ringSpans(from, to, t, least, -90f), List(n) { k -> from[k] + (to[k] - from[k]) * t > 0f }, whole)
        }
    }
}
