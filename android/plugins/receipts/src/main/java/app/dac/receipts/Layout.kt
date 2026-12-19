package app.dac.receipts

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * Layout: putting recognised text back into the receipt's rows.
 *
 * Text recognition reads in blocks, and a receipt is a table: the item name on the left and
 * its price on the right often come back as separate pieces, sometimes in different blocks
 * altogether. Rows are rebuilt from where each piece sat on the page, so "Paneer tikka" and
 * "360.00" end up on the same line again. The document scanner flattens and straightens the
 * page, but a photo from the gallery can be tilted: a few degrees is enough to lift a price
 * onto the row above its name, so the page's tilt is measured and taken out first.
 */

/** A piece of recognised text and where it sat on the page (any units; y grows downward). */
data class OcrLine(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** The recogniser's confidence, 0..1 (1 if it doesn't say). */
    val confidence: Float = 1f,
) {
    val height: Float get() = bottom - top
}

/** One visual row of the receipt: its pieces, left to right. */
class Row(val parts: List<OcrLine>) {
    val text: String = parts.joinToString("  ") { it.text.trim() }
    val top: Float = parts.minOf { it.top }
    val bottom: Float = parts.maxOf { it.bottom }
    /** Typical letter height in the row: big rows are headings (often the shop's name). */
    val height: Float = parts.map { it.height }.sorted()[parts.size / 2]
    val confidence: Float = parts.map { it.confidence }.average().toFloat()
    override fun toString() = text
}

/**
 * Groups pieces into rows. A piece joins a row when it overlaps the row vertically by at
 * least half its own height and doesn't sit on top of a piece already there (two pieces
 * stacked in the same column are two rows, however close).
 */
fun rowsOf(lines: List<OcrLine>): List<Row> {
    val pieces = deskew(lines.filter { it.text.isNotBlank() && it.height > 0f }).sortedBy { (it.top + it.bottom) / 2 }
    val rows = mutableListOf<MutableList<OcrLine>>()
    for (p in pieces) {
        // only the last few rows can still take it: the pieces come in top-to-bottom order
        val home = rows.takeLast(3).lastOrNull { r ->
            val top = r.minOf { it.top }
            val bottom = r.maxOf { it.bottom }
            val typical = r.map { it.height }.sorted()[r.size / 2]
            val overlap = min(bottom, p.bottom) - max(top, p.top)
            val sideBySide = r.none { o -> min(o.right, p.right) - max(o.left, p.left) > 0.3f * min(o.right - o.left, p.right - p.left) }
            overlap >= 0.5f * min(p.height, typical) && sideBySide
        }
        if (home != null) home += p else rows += mutableListOf(p)
    }
    return rows.map { r -> Row(r.sortedBy { it.left }) }
}

/**
 * The page's tilt, as a slope (dy per dx), measured from the pieces themselves: two pieces
 * side by side at about the same height are usually on one row, so the slope between them is
 * the page's. Pieces on the rows just above and below pull equally both ways, so the median
 * is the tilt. 0 when there's too little to go on.
 *
 * "About the same height" first means level; on a steep slant that leaves out the pairs far
 * apart (a name and its amount across the bill), whose ends differ in height by more than a
 * line. So it's measured again, "the same height" now meaning along the tilt found, until it
 * settles: each round lets in the longer pairs the last one's tilt brings into line, and the
 * rows above and below stay out, as they would on a level page.
 */
fun skewOf(lines: List<OcrLine>, limit: Float = ROW_SLOPE): Float {
    var k = slopeAlong(lines, 0f, limit) ?: return 0f
    repeat(6) {
        val next = slopeAlong(lines, k, limit) ?: return k
        if (abs(next - k) < 0.002f) return next
        k = next
    }
    return k
}

/**
 * The steepest slope a pair of pieces counts toward when rows are grouped (about 8.5 degrees):
 * the pieces' text is already level then, and a wider one lets in pairs a row apart on a short
 * page. Straightening a photo before it is read uses [PAGE_SLOPE] (about 15 degrees), as a bill
 * photographed at a slant leans 12 degrees and more.
 */
const val ROW_SLOPE = 0.15f
const val PAGE_SLOPE = 0.27f

/** The median slope between pieces side by side, of a size, and within a line of each other along [tilt]; null with under three. */
private fun slopeAlong(lines: List<OcrLine>, tilt: Float, limit: Float): Float? {
    val slopes = mutableListOf<Float>()
    for (a in lines) for (b in lines) {
        if (b.left < a.right) continue                       // b strictly to the right of a
        val h = min(a.height, b.height)
        if (max(a.height, b.height) > 1.8f * h) continue      // different sizes: a heading and a price
        val dx = (b.left + b.right) / 2 - (a.left + a.right) / 2
        val dy = (b.top + b.bottom) / 2 - (a.top + a.bottom) / 2
        if (abs(dy - tilt * dx) > h) continue
        val k = dy / dx
        if (abs(k) <= limit) slopes += k
    }
    if (slopes.size < 3) return null
    slopes.sort()
    return slopes[slopes.size / 2]
}

/**
 * The pieces as if the page were level: each is moved up or down by the tilt across its
 * position, and its box loses the height the tilt added to it (a tilted line's upright box is
 * taller than its letters).
 */
fun deskew(lines: List<OcrLine>): List<OcrLine> {
    val k = skewOf(lines)
    if (abs(k) < 0.004f) return lines                        // under a quarter of a degree
    return lines.map { l ->
        val cx = (l.left + l.right) / 2
        val cy = (l.top + l.bottom) / 2 - k * cx
        val h = max(l.height - abs(k) * (l.right - l.left), 0.5f * l.height)
        l.copy(top = cy - h / 2, bottom = cy + h / 2)
    }
}

/** Rows from plain text (one row per line): for sources that only have text, and for tests. */
fun rowsOfText(text: String): List<Row> =
    text.lines().filter { it.isNotBlank() }.mapIndexed { i, s -> Row(listOf(OcrLine(s, 0f, i * 10f, 100f, i * 10f + 8f))) }
