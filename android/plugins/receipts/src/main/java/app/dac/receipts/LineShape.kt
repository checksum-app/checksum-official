package app.dac.receipts

import kotlin.math.abs
import kotlin.math.max

/*
 * The shape of each line of text on a photographed page. Paper curls, and a bill held in the
 * hand leans more at one end than the other, so turning the whole page level still leaves some
 * lines slanted or bowed. An upright box round such a line takes in the lines above and below
 * it. The line finder has drawn where each line really runs: its middle is followed from there,
 * the line is cut out along it, and the lines' own slopes say where each would sit on flat paper.
 */

/**
 * One line of text on a page, in the page's pixels. [left]..[bottom] is the upright box round
 * it. Its middle runs along a gentle curve (level, slanted or bowed), [half] its height from
 * the middle to its edge, with the margin the reader wants.
 */
class LineShape internal constructor(
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val half: Float,
    /** How steeply it runs (dy per dx) and where its middle is at its centre, as one straight line. */
    val slope: Float, val centre: Float,
    /** It's long enough for its slope to say something about the page. */
    val telling: Boolean,
    private val from: Float, private val to: Float,   // the middles of its first and last columns of text
    private val curve: DoubleArray,                   // along it, -1 at [from] to 1 at [to]
) {
    /** The height of its middle at [x]; past its ends, as at them. */
    fun middle(x: Float): Float {
        val span = (to - from) / 2
        val u = if (span <= 0f) 0.0 else ((x.coerceIn(from, to) - from) / span - 1.0)
        return (curve[0] + u * (curve[1] + u * curve[2])).toFloat()
    }
}

/**
 * The shape of a line from the finder's map: [count] text pixels in each column of its region,
 * their rows adding up to [sum], the first column at [x0] on the map. [sx], [sy]: page pixels
 * to a map pixel. [box] is its upright box on the page.
 */
internal fun shapeOf(box: IntArray, x0: Int, count: IntArray, sum: LongArray, sx: Float, sy: Float): LineShape {
    val cols = count.indices.filter { count[it] > 0 }
    val xs = DoubleArray(cols.size) { (cols[it] + x0).toDouble() }
    val ys = DoubleArray(cols.size) { sum[cols[it]].toDouble() / count[cols[it]] }
    // its thickness is a typical column's, whatever its slant; the map draws text a little thin,
    // so it's grown back out as the boxes are (DB's "unclip")
    val sorted = cols.map { count[it] }.sorted()
    val thick = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2f
    val wide = count.size.toFloat()
    val margin = thick * wide * 1.6f / (2f * (wide + thick))
    val mid = (xs.first() + xs.last()) / 2; val span = (xs.last() - xs.first()) / 2
    val us = DoubleArray(xs.size) { if (span == 0.0) 0.0 else (xs[it] - mid) / span }
    val straight = fit(us, ys, if (span == 0.0) 0 else 1)
    // a few letters show no slant, and only a long line shows a bend
    val curve = when {
        cols.size < 8 -> fit(us, ys, 0)
        cols.size > 6 * max(thick, 1f) -> fit(us, ys, 2)
        else -> straight
    }
    return LineShape(
        box[0], box[1], box[2], box[3],
        half = (thick / 2 + margin) * sy,
        slope = if (span == 0.0) 0f else (straight[1] / span * sy / sx).toFloat(),
        centre = (straight[0] * sy).toFloat(),
        telling = cols.size >= 8 && cols.size >= 3 * thick,
        from = (xs.first() * sx).toFloat(), to = (xs.last() * sx).toFloat(),
        curve = DoubleArray(3) { curve[it] * sy },
    )
}

/** The curve of [degree] (0 to 2) through the points by least squares: constant, x, x². */
private fun fit(xs: DoubleArray, ys: DoubleArray, degree: Int): DoubleArray {
    val n = degree + 1
    val a = Array(n) { DoubleArray(n + 1) }
    for (i in xs.indices) {
        val p = doubleArrayOf(1.0, xs[i], xs[i] * xs[i])
        for (r in 0 until n) { for (c in 0 until n) a[r][c] += p[r] * p[c]; a[r][n] += p[r] * ys[i] }
    }
    return solved(a).copyOf(3)
}

/** Solves the rows of [a] (coefficients, then the right-hand side); an unknown nothing settles is 0. */
private fun solved(a: Array<DoubleArray>): DoubleArray {
    val n = a.size
    for (c in 0 until n) {
        val best = (c until n).maxBy { abs(a[it][c]) }
        val t = a[c]; a[c] = a[best]; a[best] = t
        if (abs(a[c][c]) < 1e-12) continue
        for (r in 0 until n) if (r != c) {
            val f = a[r][c] / a[c][c]
            for (k in c..n) a[r][k] -= f * a[c][k]
        }
    }
    return DoubleArray(n) { if (abs(a[it][it]) < 1e-12) 0.0 else a[it][n] / a[it][it] }
}

/**
 * Where each line's middle would be if the page ([width] by [height]) were flat. One smooth
 * slope over the page is fitted to the lines' own slopes (it may change across the page and
 * down it), and each line is moved by how far that slope has carried it from the middle of the
 * page. With too few lines to tell, they stay where they are.
 */
internal fun flatMiddles(lines: List<LineShape>, width: Int, height: Int): List<Float> {
    fun terms(x: Double, y: Double) = doubleArrayOf(1.0, x, y, x * y, y * y)
    fun across(l: LineShape) = (l.left + l.right) / 2.0 / width - 0.5
    val telling = lines.filter { it.telling && abs(it.slope) < 0.35f }
    if (telling.size < 6) return lines.map { (it.top + it.bottom) / 2f }
    val at = telling.map { terms(across(it), (it.top + it.bottom) / 2.0 / height - 0.5) }
    val size = telling.map { (it.right - it.left) / width.toDouble() }   // a long line says more
    val hold = doubleArrayOf(0.0, 0.05, 0.05, 0.1, 0.1).map { it * size.sum() * 0.05 }   // few lines: a plainer slope
    var weight = size
    var c = DoubleArray(5)
    repeat(8) {
        val a = Array(5) { DoubleArray(6) }
        for (i in at.indices) for (r in 0 until 5) {
            for (k in 0 until 5) a[r][k] += weight[i] * at[i][r] * at[i][k]
            a[r][5] += weight[i] * at[i][r] * telling[i].slope
        }
        for (r in 0 until 5) a[r][r] += hold[r]
        c = solved(a)
        // a line that runs its own way (a logo, a stamp, a signature) counts for less each time
        weight = at.indices.map { i -> size[i] / max(abs(at[i].indices.sumOf { k -> at[i][k] * c[k] } - telling[i].slope), 0.01) }
    }
    return lines.map { l ->
        val x = across(l); val y = l.centre / height - 0.5
        // the slope added up from the page's middle to the line's (it's straight in x, so this is exact)
        val drop = (c[0] + c[2] * y + c[4] * y * y) * x + (c[1] + c[3] * y) * x * x / 2
        (l.centre - drop * width).toFloat()
    }
}
