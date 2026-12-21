package app.dac.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SweepGradientShader
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dac.plugin.SourceState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * A receipt being read. The bill floats in a night-blue window lit by a slow aurora; a beam of
 * light moves down it with the reading, each line of text lights up as it's read, sparks rise
 * off the beam, a glow circles the card, and a bar fills as it goes. Everything that moves runs
 * off one frame clock that's only read while drawing, so the animation redraws without
 * recomposing. With the phone's animations off, only how far it has read changes.
 */

private val Cyan = Color(0xFF22D3EE)
private val Violet = Color(0xFFA78BFA)
private val Glow = listOf(Brandmark.Emerald, Brandmark.MintSoft, Cyan, Violet, Brandmark.Emerald)
private val SparkColors = listOf(Brandmark.MintSoft, Color(0xFF67E8F9), Color(0xFFC4B5FD), Color(0xFFFDE68A), Color.White, Brandmark.Mint)

private class Mote(val x: Float, val period: Float, val phase: Float, val size: Float, val color: Color, val drift: Float, val onBeam: Boolean)

/** While a source works: the picture it's working on, coming alive as it goes, and what it's doing. */
@Composable
fun ReadingCard(state: SourceState.Working, onCancel: () -> Unit) {
    // the clock, in seconds
    val clock = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        if (animationsOff()) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) withFrameNanos { clock.floatValue = (it - start) / 1_000_000_000f }
    }
    val sparks = remember {
        val r = java.util.Random(7)
        List(36) { i ->
            Mote(r.nextFloat(), 1.3f + r.nextFloat() * 1.7f, r.nextFloat() * 10f, 1.6f + r.nextFloat() * 2.4f, SparkColors[i % SparkColors.size], r.nextFloat() - 0.5f, i % 3 != 0)
        }
    }
    val photo = state.image?.let { rememberPhoto(it, 1400) }
    val marks = state.marks
    val done = min(state.done, marks.size)
    // when each line lit up, for its flash
    val litAt = remember(marks) { FloatArray(marks.size) { -10f } }
    LaunchedEffect(marks, done) { if (!animationsOff()) for (i in 0 until done) if (litAt[i] < -1f) litAt[i] = clock.floatValue }
    // the beam, as a fraction down the bill: sweeping while the lines are found, then following the reading
    val beam = remember { Animatable(0f) }
    val finding = marks.isEmpty()
    LaunchedEffect(finding, done) {
        if (finding) {
            // (it would jump between the ends with every frame)
            if (animationsOff()) return@LaunchedEffect
            while (true) {
                beam.animateTo(1f, tween(1500, easing = FastOutSlowInEasing))
                beam.animateTo(0f, tween(1500, easing = FastOutSlowInEasing))
            }
        } else {
            beam.animateTo(marks.getOrNull(done - 1)?.bottom ?: marks.first().top, spring(dampingRatio = 1f, stiffness = 55f))
        }
    }
    val progress by animateFloatAsState(state.progress ?: 0f, spring(dampingRatio = 1f, stiffness = 45f), label = "progress")
    val shine by rememberInfiniteTransition(label = "shine").animateFloat(
        -400f, 1200f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "x",
    )
    val shape = RoundedCornerShape(26.dp)
    val track = Line

    Column(
        Modifier.fillMaxWidth()
            .drawBehind { glowRing(clock.floatValue, 26.dp.toPx()) }
            .clip(shape).background(Card).padding(10.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().height(236.dp).clip(RoundedCornerShape(18.dp))
                .drawBehind { stage(clock.floatValue, photo, marks, done, litAt, beam.value, sparks) },
        ) {
            Text(
                "CHECKSUM READER", fontSize = 10.sp, letterSpacing = 1.6.sp, fontWeight = FontWeight.Bold,
                color = Color.White.copy(alpha = 0.72f), modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
            )
            Text(
                "On this phone", fontSize = 10.sp, letterSpacing = 0.4.sp, fontWeight = FontWeight.Medium,
                color = Brandmark.MintPale.copy(alpha = 0.85f),
                modifier = Modifier.align(Alignment.TopEnd).padding(9.dp).clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.08f)).border(1.dp, Brandmark.MintSoft.copy(alpha = 0.3f), RoundedCornerShape(50))
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            )
        }
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 2.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                AnimatedContent(
                    state.message,
                    transitionSpec = { (fadeIn(tween(260)) + slideInVertically { it / 2 }) togetherWith (fadeOut(tween(160)) + slideOutVertically { -it / 2 }) },
                    label = "stage",
                ) { m ->
                    Text(
                        m, fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.titleMedium.copy(
                            brush = Brush.linearGradient(listOf(Ink, Ink, Brand, Brandmark.Mint, Cyan, Ink, Ink), start = Offset(shine, 0f), end = Offset(shine + 420f, 0f)),
                        ),
                    )
                }
                Text(
                    if (marks.isNotEmpty()) "Line $done of ${marks.size}. Nothing leaves your phone" else "On your phone. Nothing is uploaded.",
                    style = MaterialTheme.typography.bodySmall, color = Muted,
                )
            }
            Text(
                "Cancel", style = MaterialTheme.typography.labelLarge, color = Muted, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, Line, RoundedCornerShape(50)).bouncyClick(onClick = onCancel)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        Canvas(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(7.dp)) { glowBar(progress, clock.floatValue, track) }
        Spacer(Modifier.height(8.dp))
    }
}

/** A slowly turning ring of light around the card: emerald, mint, cyan, violet. */
private fun DrawScope.glowRing(t: Float, radius: Float) {
    val shader = SweepGradientShader(center, Glow)
    shader.setLocalMatrix(android.graphics.Matrix().apply { setRotate(t * 75f, center.x, center.y) })
    val brush = ShaderBrush(shader)
    val breathe = 0.8f + 0.2f * sin(t * 2.1f)
    for ((w, a) in listOf(18.dp to 0.07f, 10.dp to 0.14f, 5.dp to 0.3f, 1.6.dp to 1f)) {
        drawRoundRect(brush, cornerRadius = CornerRadius(radius), style = Stroke(w.toPx()), alpha = a * (if (a < 1f) breathe else 1f))
    }
}

/** The window: aurora, the bill, its lines lighting up, the beam, and the sparks. */
private fun DrawScope.stage(t: Float, photo: ImageBitmap?, marks: List<Rect>, done: Int, litAt: FloatArray, beamF: Float, sparks: List<Mote>) {
    val w = size.width
    val h = size.height
    drawRect(Brush.verticalGradient(listOf(Brandmark.Navy, Brandmark.Night)))
    fun blob(c: Color, cx: Float, cy: Float, r: Float, a: Float) =
        drawCircle(Brush.radialGradient(listOf(c.copy(alpha = a), Color.Transparent), Offset(cx, cy), r), r, Offset(cx, cy))
    blob(Brandmark.Emerald, w * (0.22f + 0.12f * sin(t * 0.5f)), h * (0.35f + 0.2f * cos(t * 0.37f)), w * 0.6f, 0.42f)
    blob(Cyan, w * (0.78f + 0.1f * cos(t * 0.43f)), h * (0.7f + 0.15f * sin(t * 0.31f)), w * 0.55f, 0.3f)
    blob(Color(0xFF8B5CF6), w * (0.55f + 0.2f * sin(t * 0.29f + 1f)), h * (0.12f + 0.1f * cos(t * 0.5f)), w * 0.5f, 0.3f)

    // the bill, 70% of the width, panned so the beam stays in view on a long one
    val pad = 16.dp.toPx()
    val dw = w * 0.7f
    val iw = photo?.width?.toFloat() ?: 1f
    val ih = photo?.height?.toFloat() ?: 2.2f
    val dh = dw * ih / iw
    val x0 = (w - dw) / 2
    val y0 = if (dh <= h - 2 * pad) (h - dh) / 2 else (h / 2 - beamF * dh).coerceIn(h - pad - dh, pad)
    val bill = Rect(x0, y0, x0 + dw, y0 + dh)
    val beamY = y0 + beamF * dh
    val r6 = 6.dp.toPx()
    drawRoundRect(Brandmark.MintSoft.copy(alpha = 0.16f), Offset(x0 - r6, y0 - r6), Size(dw + 2 * r6, dh + 2 * r6), CornerRadius(10.dp.toPx()))
    if (photo != null) {
        drawImage(photo, dstOffset = IntOffset(x0.roundToInt(), y0.roundToInt()), dstSize = IntSize(dw.roundToInt(), dh.roundToInt()))
    } else {
        // no photo yet: a ghost of a slip
        drawRoundRect(Color.White.copy(alpha = 0.1f), bill.topLeft, bill.size, CornerRadius(6.dp.toPx()))
        for (k in 0 until 14) {
            val ly = y0 + dh * (0.08f + 0.065f * k)
            drawLine(Color.White.copy(alpha = 0.16f), Offset(x0 + dw * 0.12f, ly), Offset(x0 + dw * (if (k % 3 == 0) 0.55f else 0.88f), ly), 3.dp.toPx())
        }
    }
    clipRect(x0, y0, x0 + dw, y0 + dh) {
        // read: a faint emerald wash; still to read: in the dusk
        drawRect(Brandmark.Emerald.copy(alpha = 0.07f), bill.topLeft, Size(dw, (beamY - y0).coerceAtLeast(0f)))
        drawRect(Brandmark.Night.copy(alpha = 0.42f), Offset(x0, beamY), Size(dw, (y0 + dh - beamY).coerceAtLeast(0f)))
    }

    // the lines: dashed while waiting, lit as they're read (with a flash as each one lands)
    val cr = CornerRadius(3.dp.toPx())
    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
    val thin = 1.dp.toPx()
    marks.forEachIndexed { i, m ->
        val r = Rect(x0 + m.left * dw, y0 + m.top * dh, x0 + m.right * dw, y0 + m.bottom * dh)
        if (r.bottom < 0f || r.top > h) return@forEachIndexed
        if (i < done) {
            val lit = litAt.getOrElse(i) { -10f }
            val flash = if (lit < -1f) 0f else (1f - (t - lit) / 0.9f).coerceIn(0f, 1f)
            if (flash > 0f) {
                val g = 5.dp.toPx() * flash
                drawRoundRect(Brandmark.MintSoft.copy(alpha = 0.35f * flash), Offset(r.left - g, r.top - g), Size(r.width + 2 * g, r.height + 2 * g), CornerRadius(cr.x + g))
            }
            drawRoundRect(Brandmark.Mint.copy(alpha = 0.18f + 0.35f * flash), r.topLeft, r.size, cr)
            drawRoundRect(Brandmark.MintSoft.copy(alpha = 0.55f + 0.45f * flash), r.topLeft, r.size, cr, style = Stroke(thin))
        } else {
            drawRoundRect(Color.White.copy(alpha = 0.28f), r.topLeft, r.size, cr, style = Stroke(thin, pathEffect = dash))
        }
    }

    // the beam
    val bx0 = x0 - 14.dp.toPx()
    val bx1 = x0 + dw + 14.dp.toPx()
    val up = 48.dp.toPx()
    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Brandmark.Mint.copy(alpha = 0.32f)), beamY - up, beamY), Offset(bx0, beamY - up), Size(bx1 - bx0, up))
    drawRect(Brush.verticalGradient(listOf(Cyan.copy(alpha = 0.22f), Color.Transparent), beamY, beamY + 16.dp.toPx()), Offset(bx0, beamY), Size(bx1 - bx0, 16.dp.toPx()))
    val line = Brush.horizontalGradient(listOf(Color.Transparent, Brandmark.Mint, Color.White, Brandmark.Mint, Color.Transparent), bx0, bx1)
    drawLine(line, Offset(bx0, beamY), Offset(bx1, beamY), 7.dp.toPx(), alpha = 0.3f)
    drawLine(line, Offset(bx0, beamY), Offset(bx1, beamY), 2.dp.toPx())
    val px = bx0 + (bx1 - bx0) * (0.5f + 0.42f * sin(t * 2.3f))
    val pr = 16.dp.toPx()
    drawCircle(Brush.radialGradient(listOf(Color.White, Brandmark.MintSoft.copy(alpha = 0.6f), Color.Transparent), Offset(px, beamY), pr), pr, Offset(px, beamY))

    // sparks: most rise off the beam, the rest drift up through the window
    val path = Path()
    for (s in sparks) {
        val age = ((t + s.phase) % s.period) / s.period
        val at = if (s.onBeam) Offset(bx0 + s.x * (bx1 - bx0) + s.drift * age * 28.dp.toPx(), beamY - age * 76.dp.toPx())
        else Offset(s.x * w + sin(t * 0.8f + s.phase) * 8.dp.toPx(), h * (1.05f - 1.1f * age))
        val a = (sin(age * PI).toFloat() * (0.65f + 0.35f * sin(t * 9f + s.phase * 3f))).coerceIn(0f, 1f)
        star(path, at, s.size.dp.toPx() * (if (s.onBeam) 1f - 0.4f * age else 1f), s.color, a)
    }
}

/** A four-pointed twinkle with a soft halo. */
private fun DrawScope.star(path: Path, c: Offset, r: Float, color: Color, a: Float) {
    if (a <= 0.01f) return
    drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.45f * a), Color.Transparent), c, r * 3.2f), r * 3.2f, c)
    val l = r * 1.9f
    path.reset()
    path.moveTo(c.x, c.y - l)
    path.quadraticTo(c.x, c.y, c.x + l, c.y)
    path.quadraticTo(c.x, c.y, c.x, c.y + l)
    path.quadraticTo(c.x, c.y, c.x - l, c.y)
    path.quadraticTo(c.x, c.y, c.x, c.y - l)
    path.close()
    drawPath(path, color.copy(alpha = a))
}

/** How far along: a gradient bar with light running along it and a glowing tip. */
private fun DrawScope.glowBar(progress: Float, t: Float, track: Color) {
    val h = size.height
    val cr = CornerRadius(h / 2)
    drawRoundRect(track, cornerRadius = cr)
    val fill = size.width * progress.coerceIn(0.03f, 1f)
    drawRoundRect(Brush.horizontalGradient(listOf(Brandmark.Emerald, Brandmark.Mint, Cyan, Violet), 0f, size.width), size = Size(fill, h), cornerRadius = cr)
    val band = 36.dp.toPx()
    val sx = ((t * 0.7f) % 1f) * (fill + 2 * band) - band
    clipRect(right = fill) {
        drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.6f), Color.Transparent), sx - band / 2, sx + band / 2))
    }
    val tip = Offset(fill, h / 2)
    val gr = 11.dp.toPx() * (0.85f + 0.15f * sin(t * 6f))
    drawCircle(Brush.radialGradient(listOf(Color.White, Cyan.copy(alpha = 0.55f), Color.Transparent), tip, gr), gr, tip)
}
