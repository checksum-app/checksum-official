package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

/** Lines of text on paper that isn't flat: each one's own shape, and the rows they make once the page is flattened. */
class LineShapeTest {
    private val w = 1000; private val h = 1400

    /** A line as the finder draws it, [thick] px tall between [x0] and [x1], its middle at [at] each x (map and page the same size). */
    private fun line(x0: Int, x1: Int, thick: Int = 16, sx: Float = 1f, sy: Float = 1f, at: (Int) -> Double): LineShape {
        val tops = IntArray(x1 - x0) { (at(x0 + it) - (thick - 1) / 2.0).roundToInt() }
        val count = IntArray(x1 - x0) { thick }
        val sum = LongArray(x1 - x0) { i -> (0 until thick).sumOf { (tops[i] + it).toLong() } }
        val box = intArrayOf((x0 * sx).toInt(), ((tops.min() - 8) * sy).toInt(), (x1 * sx).toInt(), ((tops.max() + thick + 8) * sy).toInt())
        return shapeOf(box, x0, count, sum, sx, sy)
    }

    @Test fun levelLineIsCutLevel() {
        val l = line(100, 500) { 300.0 }
        for (x in listOf(0f, 100f, 300f, 499f, 900f)) assertEquals(300f, l.middle(x), 0.6f)
        assertEquals(0f, l.slope, 0.001f)
    }

    /** A slanted line's box is three times its height; its own height isn't. */
    @Test fun slantedLineKeepsItsOwnHeight() {
        val l = line(100, 600) { 300 + 0.1 * (it - 100) }
        assertEquals(0.1f, l.slope, 0.003f)
        assertEquals(300f, l.middle(100f), 1f)
        assertEquals(350f, l.middle(600f), 1f)
        assertEquals(line(100, 600) { 300.0 }.half, l.half, 0.01f)
        assertTrue(l.bottom - l.top > 1.5 * 2 * l.half)
    }

    @Test fun bowedLineIsFollowed() {
        val bow = { x: Int -> 300 + 30 * ((x - 400) / 300.0).let { it * it } }
        val l = line(100, 700, at = bow)
        for (x in listOf(100, 250, 400, 550, 699)) assertEquals(bow(x).toFloat(), l.middle(x.toFloat()), 1.2f)
    }

    /** Past its last letter a line stays at that height: a bend isn't carried on into the margin. */
    @Test fun endsAreHeld() {
        val l = line(100, 700) { 300 + 30 * ((it - 400) / 300.0).let { u -> u * u } }
        assertEquals(l.middle(699f), l.middle(760f), 0.01f)
        assertEquals(l.middle(100f), l.middle(40f), 0.01f)
    }

    /** Two letters, or a dot: no slant is read into them. */
    @Test fun shortPiecesAreLevel() {
        val l = line(100, 106) { 300 + 0.5 * (it - 100) }
        assertEquals(l.middle(100f), l.middle(105f), 0.001f)
        assertTrue(!l.telling)
    }

    /** The finder looks at a smaller picture than the page: the shape comes back in the page's pixels. */
    @Test fun shapeIsInPagePixels() {
        val l = line(100, 400, sx = 2f, sy = 3f) { 200 + 0.1 * (it - 100) }
        assertEquals(0.15f, l.slope, 0.005f)
        assertEquals(600f, l.middle(200f), 3f)
        assertEquals(690f, l.middle(800f), 3f)
    }

    // a bill that leans one way at the top and the other at the bottom, as paper held in the hand does
    private fun curled(x: Int, y: Int) = y + 0.16 * (y / h.toDouble() - 0.4) * (x - 500) + 40 * ((x - 500) / 500.0).let { it * it }
    private val rows = (0 until 24).map { 120 + it * 46 }
    private fun bill(at: (Int, Int) -> Double) = rows.flatMap { y -> listOf(line(60, 420) { at(it, y) }, line(840, 930) { at(it, y) }) }

    @Test fun curledPageIsFlattened() {
        val lines = bill(::curled)
        val flat = flatMiddles(lines, w, h)
        for (i in rows.indices) assertTrue("row $i is ${flat[2 * i]} and ${flat[2 * i + 1]}", abs(flat[2 * i] - flat[2 * i + 1]) < 12)
    }

    /** Names and prices on a curled bill end up on the same rows, where their boxes on the photo don't put them. */
    @Test fun curledBillKeepsPricesInTheirRows() {
        val lines = bill(::curled)
        fun paired(pieces: List<OcrLine>) = rowsOf(pieces).map { r -> r.parts.map { it.text.drop(1) } }.count { it.size == 2 && it[0] == it[1] }
        val text = lines.indices.map { (if (it % 2 == 0) "n" else "p") + it / 2 }
        val flat = flatMiddles(lines, w, h)
        assertEquals(rows.size, paired(lines.mapIndexed { i, l -> OcrLine(text[i], l.left.toFloat(), flat[i] - l.half, l.right.toFloat(), flat[i] + l.half) }))
        assertTrue(paired(lines.mapIndexed { i, l -> OcrLine(text[i], l.left.toFloat(), l.top.toFloat(), l.right.toFloat(), l.bottom.toFloat()) }) < rows.size)
    }

    @Test fun flatPageStaysAsItIs() {
        val lines = bill { _, y -> y.toDouble() }
        flatMiddles(lines, w, h).forEachIndexed { i, y -> assertEquals(rows[i / 2].toFloat(), y, 1f) }
    }

    /** A stamp at its own angle doesn't lean the page. */
    @Test fun oneCrookedLineIsOutvoted() {
        val lines = bill { _, y -> y.toDouble() } + line(300, 700) { 1250 + 0.3 * (it - 500) }
        val flat = flatMiddles(lines, w, h)
        for (i in rows.indices) assertEquals(flat[2 * i], flat[2 * i + 1], 4f)
    }

    @Test fun tooFewLinesAreLeftAlone() {
        val lines = listOf(line(60, 400) { 100 + 0.1 * it }, line(60, 400) { 200 + 0.1 * it })
        assertEquals(lines.map { (it.top + it.bottom) / 2f }, flatMiddles(lines, w, h))
    }
}
