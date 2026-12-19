package app.dac.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** The middle of a tile by area. (The average of its corners leans to whichever side has more of them.) */
internal fun middle(p: List<Offset>): Offset {
    var a = 0f; var x = 0f; var y = 0f
    val o = p[0]   // worked out from a corner, so large coordinates don't lose the small differences
    for (i in 1 until p.size - 1) {
        val b = p[i] - o; val c = p[i + 1] - o
        val t = b.x * c.y - c.x * b.y
        a += t; x += t * (b.x + c.x) / 3f; y += t * (b.y + c.y) / 3f
    }
    return if (kotlin.math.abs(a) < 0.001f) o else Offset(o.x + x / a, o.y + y / a)
}

/** A cell of the spending map: one item (or "Other"), its value, label and colour. */
data class VItem(val key: String, val label: String, val value: Long, val color: Color)

private class P(val x: Double, val y: Double)

/**
 * Weighted Voronoi treemap (power diagram + Lloyd relaxation with adaptive weights,
 * after Nocaj & Brandes): partitions a w×h rectangle into convex cells whose areas
 * are proportional to [values]. Deterministic (seeded), ~100 iterations: fine for the
 * few dozen items a group has. Returns one polygon per value.
 */
fun voronoiTreemap(values: List<Double>, w: Double, h: Double, iterations: Int = 110): List<List<Offset>> {
    val n = values.size
    if (n == 0) return emptyList()
    val rect = listOf(P(0.0, 0.0), P(w, 0.0), P(w, h), P(0.0, h))
    if (n == 1) return listOf(rect.map { Offset(it.x.toFloat(), it.y.toFloat()) })
    val total = values.sum()
    val target = values.map { it / total * w * h }
    val rnd = Random(42)
    val sx = DoubleArray(n) { w * (0.1 + 0.8 * rnd.nextDouble()) }
    val sy = DoubleArray(n) { h * (0.1 + 0.8 * rnd.nextDouble()) }
    val wt = DoubleArray(n) { target[it] / Math.PI * 0.25 }
    var cells: List<List<P>> = emptyList()

    repeat(iterations) {
        cells = (0 until n).map { i ->
            var poly = rect
            for (j in 0 until n) {
                if (j == i || poly.isEmpty()) continue
                // Keep p with |p-si|^2 - wi <= |p-sj|^2 - wj  <=>  a·p <= c
                val ax = sx[j] - sx[i]
                val ay = sy[j] - sy[i]
                val c = (sx[j] * sx[j] + sy[j] * sy[j] - sx[i] * sx[i] - sy[i] * sy[i] - wt[j] + wt[i]) / 2
                poly = clip(poly, ax, ay, c)
            }
            poly
        }
        for (i in 0 until n) {
            val a = area(cells[i])
            if (a > 1e-6) {
                val (cx, cy) = centroid(cells[i], a)
                sx[i] = cx; sy[i] = cy
                wt[i] = max(wt[i] * (target[i] / a).coerceIn(0.75, 1.33), 1e-3)
            } else {
                wt[i] = wt[i] * 1.5 + 1.0
            }
        }
        // A site's weight may not "swallow" a neighbour's site, or that cell vanishes.
        for (i in 0 until n) {
            var nearest = Double.MAX_VALUE
            for (j in 0 until n) if (j != i) nearest = min(nearest, (sx[i] - sx[j]).let { it * it } + (sy[i] - sy[j]).let { it * it })
            wt[i] = min(wt[i], nearest * 0.9)
        }
    }
    return cells.map { c -> c.map { Offset(it.x.toFloat(), it.y.toFloat()) } }
}

/** Sutherland–Hodgman: keep the part of a convex polygon where ax*x + ay*y <= c. */
private fun clip(poly: List<P>, ax: Double, ay: Double, c: Double): List<P> {
    val out = ArrayList<P>(poly.size + 2)
    for (k in poly.indices) {
        val p = poly[k]
        val q = poly[(k + 1) % poly.size]
        val fp = ax * p.x + ay * p.y - c
        val fq = ax * q.x + ay * q.y - c
        if (fp <= 0) out.add(p)
        if ((fp < 0 && fq > 0) || (fp > 0 && fq < 0)) {
            val t = fp / (fp - fq)
            out.add(P(p.x + t * (q.x - p.x), p.y + t * (q.y - p.y)))
        }
    }
    return out
}

private fun area(poly: List<P>): Double {
    var s = 0.0
    for (k in poly.indices) {
        val p = poly[k]; val q = poly[(k + 1) % poly.size]
        s += p.x * q.y - q.x * p.y
    }
    return abs(s) / 2
}

private fun centroid(poly: List<P>, a: Double): Pair<Double, Double> {
    var cx = 0.0; var cy = 0.0
    for (k in poly.indices) {
        val p = poly[k]; val q = poly[(k + 1) % poly.size]
        val cr = p.x * q.y - q.x * p.y
        cx += (p.x + q.x) * cr; cy += (p.y + q.y) * cr
    }
    val signed = if (poly.size >= 3) poly.indices.sumOf { k -> val p = poly[k]; val q = poly[(k + 1) % poly.size]; p.x * q.y - q.x * p.y } / 2 else a
    return cx / (6 * signed) to cy / (6 * signed)
}

private fun inside(poly: List<Offset>, pt: Offset): Boolean {
    var hit = false
    var j = poly.size - 1
    for (i in poly.indices) {
        val a = poly[i]; val b = poly[j]
        if ((a.y > pt.y) != (b.y > pt.y) && pt.x < (b.x - a.x) * (pt.y - a.y) / (b.y - a.y) + a.x) hit = !hit
        j = i
    }
    return hit
}

/**
 * The map itself: soft, lit tiles that grow in when the map first scrolls into view.
 * Tap a tile to select it (the rest dim and it glows); tap it again, or tap the
 * selection card's close, to clear. Big tiles carry their label and amount.
 */
@Composable
fun VoronoiMap(items: List<VItem>, height: Dp, selected: String?, onSelect: (String?) -> Unit) {
    val gap = Card
    val dark = Palette.dark
    val body = Body
    val measurer = rememberTextMeasurer()
    val haptics = rememberHaptics()
    // the tap handler outlives recompositions: read the live selection, not the first one
    val current by rememberUpdatedState(selected)
    val seen = rememberSeen()
    val grow = remember { Animatable(0f) }
    LaunchedEffect(items, seen.value) {
        if (!seen.value) return@LaunchedEffect
        grow.snapTo(0f); grow.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 120f))
    }
    // the selection fades in and out instead of snapping; the last one is kept while fading out
    var lit by remember { mutableStateOf(selected) }
    if (selected != null) lit = selected
    val focus by animateFloatAsState(if (selected != null) 1f else 0f, tween(280), label = "focus")
    BoxWithConstraints(Modifier.fillMaxWidth().height(height).onSeen(seen)) {
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.toPx() }
        val hPx = with(density) { height.toPx() }
        // the tiles with the items they were worked out for: after a sync takes an expense away, the
        // old tiles stay up until the new ones are ready, and they'd outnumber the new items
        val map by produceState(emptyList<VItem>() to emptyList<List<Offset>>(), items, wPx, hPx) {
            value = items to withContext(Dispatchers.Default) { voronoiTreemap(items.map { it.value.toDouble() }, wPx.toDouble(), hPx.toDouble()) }
        }
        val (shown, cells) = map
        Canvas(
            Modifier.fillMaxWidth().height(height).pointerInput(map) {
                detectTapGestures { pt ->
                    val key = shown.getOrNull(cells.indexOfFirst { it.size >= 3 && inside(it, pt) })?.key
                    haptics.tick()
                    onSelect(key?.takeIf { it != current })
                }
            },
        ) {
            val corner = 10.dp.toPx()
            val gapW = 4.dp.toPx()
            cells.forEachIndexed { i, poly ->
                if (poly.size < 3) return@forEachIndexed
                val item = shown[i]
                val cx = poly.sumOf { it.x.toDouble() }.toFloat() / poly.size
                val cy = poly.sumOf { it.y.toDouble() }.toFloat() / poly.size
                // the big tiles lead and the small ones follow, so the map fills in rather than pops
                val g = (grow.value * (1.15f - 0.15f * i / cells.size)).coerceIn(0f, 1f)
                if (g <= 0f) return@forEachIndexed
                val pts = poly.map { p -> Offset(cx + (p.x - cx) * g, cy + (p.y - cy) * g) }
                val path = roundedPolygon(pts, corner)
                val isLit = lit == item.key
                val dim = if (isLit) 0f else focus
                val xs = pts.map { it.x }; val ys = pts.map { it.y }
                val top = Offset(xs.min(), ys.min()); val bottom = Offset(xs.max(), ys.max())
                if (isLit) glowPath(path, item.color, 18.dp.toPx(), (if (dark) 0.75f else 0.4f) * focus)
                // lit from the top-left: a lighter edge into the full colour, so tiles have depth
                val c = item.color
                drawPath(
                    path,
                    Brush.linearGradient(
                        listOf(lerp(c, Color.White, if (dark) 0.16f else 0.12f), c, lerp(c, Color.Black, if (dark) 0.22f else 0.1f)),
                        start = top, end = bottom,
                    ),
                    alpha = 1f - 0.7f * dim,
                )
                // the surface shows between tiles: a clean gap, not a drawn outline
                drawPath(path, gap, style = Stroke(width = gapW))
                if (isLit && focus > 0f) drawPath(path, lerp(c, Color.White, 0.55f).copy(alpha = focus), style = Stroke(width = 2.dp.toPx()))
                // label tiles with room, in black or white, whichever reads on that colour
                val cw = (xs.max() - xs.min()) * 0.78f
                val ch = ys.max() - ys.min()
                if (cw > 56.dp.toPx() && ch > 34.dp.toPx() && g > 0.9f) {
                    val fg = if (c.luminance() > 0.3f) Color(0xFF111111) else Color.White
                    // (a line each: a long name on two lines pushed the amount off)
                    val lines = listOf(item.label, rupeesShort(item.value)).map { line ->
                        measurer.measure(
                            line,
                            style = TextStyle(color = fg.copy(alpha = 1f - 0.6f * dim), fontFamily = body, fontWeight = FontWeight.Bold, fontSize = 12.sp, lineHeight = 15.sp, textAlign = TextAlign.Center),
                            constraints = Constraints(maxWidth = cw.toInt()),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val tw = lines.maxOf { it.size.width } / 2f + 4.dp.toPx()   // (never right up to the edge)
                    val (mx, my) = middle(pts)
                    val th = lines.sumOf { it.size.height } / 2f
                    // a corner tile can be wide and still have no room where the words go: they'd run
                    // off its slanted side, so it goes without (a tap says what it is)
                    if (listOf(Offset(mx - tw, my - th), Offset(mx + tw, my - th), Offset(mx - tw, my + th), Offset(mx + tw, my + th)).all { inside(pts, it) }) {
                        var y = my - th
                        lines.forEach { l -> drawText(l, topLeft = Offset(mx - l.size.width / 2f, y)); y += l.size.height }
                    }
                }
            }
        }
    }
}
