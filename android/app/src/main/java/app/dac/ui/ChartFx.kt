package app.dac.ui

import android.graphics.BlurMaskFilter
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import kotlin.math.hypot
import kotlin.math.min

/*
 * Shared drawing for the stats charts: the soft light a mark gives off on the theme's
 * surface, rounded cells, and "play the entrance once it's actually on screen".
 */

/** Whether the blur below is real: before Android 9 a hardware canvas ignores it. */
private val blurWorks = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

/**
 * A soft halo in [color] behind an arc: the mark looks lit from within. On dark themes it
 * reads as a glow; callers pass a smaller [alpha] on light themes, where it's a shadow-like
 * bloom. Skipped where blur isn't supported, rather than drawn as a hard duplicate.
 */
fun DrawScope.glowArc(
    color: Color, startDeg: Float, sweepDeg: Float, center: Offset, radius: Float,
    stroke: Float, blur: Float, alpha: Float,
) {
    if (!blurWorks || alpha <= 0f || sweepDeg <= 0f) return
    drawIntoCanvas { c ->
        c.nativeCanvas.drawArc(
            center.x - radius, center.y - radius, center.x + radius, center.y + radius, startDeg, sweepDeg, false,
            haloStroke(color, stroke, blur, alpha),
        )
    }
}

/** The same halo behind a straight line. */
fun DrawScope.glowLine(color: Color, from: Offset, to: Offset, stroke: Float, blur: Float, alpha: Float) {
    if (!blurWorks || alpha <= 0f || stroke <= 0f) return
    drawIntoCanvas { c -> c.nativeCanvas.drawLine(from.x, from.y, to.x, to.y, haloStroke(color, stroke, blur, alpha)) }
}

private fun haloStroke(color: Color, stroke: Float, blur: Float, alpha: Float) =
    android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = android.graphics.Paint.Cap.ROUND
        this.color = color.copy(alpha = alpha).toArgb()
        maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
    }

/** The same halo around a filled shape. */
fun DrawScope.glowPath(path: Path, color: Color, blur: Float, alpha: Float) {
    if (!blurWorks || alpha <= 0f) return
    drawIntoCanvas { c ->
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.FILL
            this.color = color.copy(alpha = alpha).toArgb()
            maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        }
        c.nativeCanvas.drawPath(path.asAndroidPath(), p)
    }
}

/**
 * A convex polygon with its corners rounded by up to [radius] (less on short edges, so a
 * sliver never turns inside out). Gives the spending map soft tiles instead of shards.
 */
fun roundedPolygon(points: List<Offset>, radius: Float): Path = Path().apply {
    val n = points.size
    if (n < 3) return@apply
    fun cut(from: Offset, toward: Offset): Offset {
        val d = hypot(toward.x - from.x, toward.y - from.y)
        if (d < 0.001f) return from
        val t = min(radius / d, 0.5f)
        return Offset(from.x + (toward.x - from.x) * t, from.y + (toward.y - from.y) * t)
    }
    for (k in 0 until n) {
        val p = points[k]
        val prev = points[(k - 1 + n) % n]
        val next = points[(k + 1) % n]
        val a = cut(p, prev)
        val b = cut(p, next)
        if (k == 0) moveTo(a.x, a.y) else lineTo(a.x, a.y)
        quadraticTo(p.x, p.y, b.x, b.y)
    }
    close()
}

/**
 * Remembers whether this element has been on screen yet. Charts sit far down a scrolling
 * list; starting their entrance at composition would play it unseen, so they wait for
 * [onSeen] and animate the moment the user scrolls them into view.
 */
@Composable
fun rememberSeen(): MutableState<Boolean> = remember { mutableStateOf(false) }

fun Modifier.onSeen(seen: MutableState<Boolean>): Modifier = onGloballyPositioned {
    // bounds are clipped to the scrolling viewport: any visible height means on screen
    if (!seen.value && it.boundsInWindow().height > 1f) seen.value = true
}
