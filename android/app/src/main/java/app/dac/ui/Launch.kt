package app.dac.ui

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.dac.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

// ---------------------------------------------------------------------------------------
// Checksum launch animation.
//
// A frame-accurate port of the brand's launch piece: the same 200-unit artboard, paths,
// gradients and keyframes (each cubic-bezier applied per segment, as CSS does), and the
// currency spiral from the original script. One clock (ms) drives everything and is read
// at draw time, so the animation itself never recomposes.
//
// 0-1430 a dark stage: seven currency glyphs orbit, then spiral into the seam while the
// mark charges up. 1350 flash. 1430 the halves flip to navy and emerald, a white shockwave
// floods the screen from the seam. 1475 the halves split on a blade of light, sparks fly.
// 1580 sheen, and the wordmark rises letter by letter; 1950 "sum" turns emerald.
//
// Exit: the mark and wordmark fly up and dock into the home screen's header, where the
// same lockup is waiting, while the white stage opens like an iris onto the app. The
// brand's colours never change; only the ink of the word eases into the theme's.
// ---------------------------------------------------------------------------------------

/** Brand colours. These are the same on every theme. */
object Brandmark {
    val Green = Color(0xFF00A86B)
    val Navy = Color(0xFF0D2149)
    val Mint = Color(0xFF34D399)
    val MintSoft = Color(0xFF6EE7B7)
    val MintPale = Color(0xFFA7F3D0)
    val Emerald = Color(0xFF10B981)
    val Snow = Color(0xFFF8FAFC)

    /** The dark stage the launch opens on (also the window background). */
    val Night = Color(0xFF0B1120)
}

/** The brand's wordmark face. */
val Jakarta = FontFamily(
    (400..800 step 100).map { w ->
        Font(R.font.jakarta, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
    },
)

private const val HALF =
    "M 58 32 L 142 32 C 156 32 166 42 166 56 L 166 69 C 166 80 158 86 148 86 L 134 86 C 125 86 121 77 126 69 " +
        "L 131 62 L 76 62 C 71 62 68.5 66.5 71.5 70.5 L 91 95.5 L 60 95.5 L 38 63 C 30 50 38 32 58 32 Z"

private val halfPath: Path by lazy { PathParser().parsePathString(HALF).toPath() }

// ---- keyframes -------------------------------------------------------------------------

private fun ease(x1: Float, y1: Float, x2: Float, y2: Float): Easing = CubicBezierEasing(x1, y1, x2, y2)

private val EaseOut = ease(0f, 0f, 0.58f, 1f)            // CSS "ease-out"
private val Pop = ease(0.22f, 1f, 0.36f, 1f)              // the mark's charge-up
private val Burst = ease(0.16f, 1f, 0.3f, 1f)             // --smooth-out
private val SpringPop = ease(0.34f, 1.56f, 0.64f, 1f)        // --spring-pop
private val Rise = ease(0.22f, 1.35f, 0.36f, 1f)          // --spring-snap
private val DockX = ease(0.62f, 0f, 0.18f, 1f)            // the flight to the header: x
private val DockY = ease(0.78f, 0f, 0.22f, 1f)            // ... y lags, so the path arcs
private val Iris = ease(0.55f, 0f, 0.25f, 1f)

/**
 * One property of a CSS keyframe animation: [stops] are (offset 0..1, value) pairs, eased
 * per segment. Before [start] it holds the first value (or [before]); after, the last.
 */
private fun kf(t: Float, start: Float, dur: Float, easing: Easing, vararg stops: Pair<Float, Float>, before: Float = stops.first().second): Float {
    if (t < start) return before
    val p = ((t - start) / dur).coerceIn(0f, 1f)
    for (i in 0 until stops.size - 1) {
        val (a, va) = stops[i]
        val (b, vb) = stops[i + 1]
        if (p <= b) {
            val u = if (b > a) easing.transform((p - a) / (b - a)) else 1f
            return va + (vb - va) * u
        }
    }
    return stops.last().second
}

private fun mix(a: Color, b: Color, f0: Float): Color {
    val f = f0.coerceIn(0f, 1f)
    return Color(
    a.red + (b.red - a.red) * f,
    a.green + (b.green - a.green) * f,
    a.blue + (b.blue - a.blue) * f,
    a.alpha + (b.alpha - a.alpha) * f,
    )
}

/** Three-stop colour keyframe (0%, mid, 100%), eased per segment. */
private fun kfColor(t: Float, start: Float, dur: Float, easing: Easing, c0: Color, mid: Float, c1: Color, c2: Color): Color {
    if (t < start) return c0
    val p = ((t - start) / dur).coerceIn(0f, 1f)
    return if (p <= mid) mix(c0, c1, easing.transform(p / mid)) else mix(c1, c2, easing.transform((p - mid) / (1 - mid)))
}

private fun lerpF(a: Float, b: Float, f: Float) = a + (b - a) * f

// ---- the hand-off to the home header ---------------------------------------------------

/**
 * Where the home header's lockup sits, so the launch can land its mark and wordmark
 * exactly on top of it, and whether the header has taken over drawing them.
 */
@Stable
class BrandDock(handedOver: Boolean) {
    var mark by mutableStateOf<Rect?>(null)
    var word by mutableStateOf<Rect?>(null)
    var handedOver by mutableStateOf(handedOver)
    var landed by mutableIntStateOf(0)
}

val LocalBrandDock = staticCompositionLocalOf { BrandDock(true) }

/** The word's ink in the header: brand navy on a pale cover, pale on a deep one. */
val brandInk: Color @Composable get() = Palette.let { if (contrast(Brandmark.Navy, it.cover) >= 4.5f) Brandmark.Navy else it.onCover }

/** "sum": brand green or its brighter mint, whichever shows on the cover; where neither does, the word's own ink. */
val brandSum: Color @Composable get() {
    val cover = Palette.cover
    val green = listOf(Brandmark.Green, Brandmark.Mint).maxBy { contrast(it, cover) }
    return if (contrast(green, cover) >= 3f && apartPlain(green, cover) > 25f) green else brandInk
}

/** The tile the mark sits on in the header: the app icon's paper, the same on every theme. */
private val TileTop = Color(0xFFFFFFFF)
private val TileBottom = Color(0xFFE9F5EE)
private const val TILE_RADIUS = 0.3f // of the tile's side

private fun DrawScope.tile(alpha: Float) {
    val r = size.minDimension * TILE_RADIUS
    drawRoundRect(Brush.verticalGradient(listOf(TileTop, TileBottom)), cornerRadius = CornerRadius(r), alpha = alpha)
    drawRoundRect(Brandmark.Green.copy(alpha = 0.22f), cornerRadius = CornerRadius(r), style = Stroke(1.dp.toPx()), alpha = alpha)
}

/** The finished mark on a 200-unit artboard scaled to the canvas. */
private fun DrawScope.restingMark() {
    val u = size.width / 200f
    withTransform({ scale(u, u, Offset.Zero) }) {
        drawPath(halfPath, Brandmark.Navy)
        withTransform({ scale(1f, -1f, Offset(100f, 100f)) }) { drawPath(halfPath, Brandmark.Green) }
    }
}

// ---- the screen ------------------------------------------------------------------------

private const val ANIM_MS = 2450f
private const val HOLD_MS = 220L
private const val EXIT_MS = 820

/**
 * Full-screen launch. Plays the animation, then flies the lockup into the header recorded
 * in [dock] (or, with nowhere to land, lets it melt away) while the stage irises open onto
 * the app. Calls [onDone] once the header has taken over. A tap skips to the exit.
 */
@Composable
fun LaunchScreen(dock: BrandDock, onDone: () -> Unit) {
    val clock = remember { Animatable(0f) }
    val exit = remember { Animatable(0f) }
    val skipped = remember { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val sounds = rememberSounds()
    var stream by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    var markStart by remember { mutableStateOf<Rect?>(null) }
    var maskStart by remember { mutableStateOf<Rect?>(null) }
    var wordStart by remember { mutableStateOf<Rect?>(null) }
    // where it lands, settled as it sets off: the header can go while it's on its way (a file
    // opened from another app goes straight to its group)
    var markEnd by remember { mutableStateOf<Rect?>(null) }
    var wordEnd by remember { mutableStateOf<Rect?>(null) }
    val ink = brandInk
    val sumInk = brandSum

    LaunchedEffect(Unit) {
        // the score is timed to this clock: start them together (it waits a moment, at most,
        // for the sound to load; the stage is still dark then, so nothing visible is held up)
        stream = sounds?.playLaunch() ?: 0
        // (skipped while the sound was loading: there's nothing to play it to)
        if (skipped.value) sounds?.fadeOut(stream)
        else untilReplaced { clock.animateTo(ANIM_MS, tween(ANIM_MS.toInt(), easing = LinearEasing)) }
        if (!skipped.value) delay(HOLD_MS)
        markEnd = dock.mark
        wordEnd = dock.word
        exit.animateTo(1f, tween(EXIT_MS, easing = LinearEasing))
        dock.handedOver = true
        if (dock.mark != null) {
            dock.landed++
            haptics.tick()
        }
        onDone()
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .semantics { contentDescription = "Checksum" }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                if (!skipped.value && exit.value == 0f) {
                    skipped.value = true
                    scope.launch { clock.snapTo(ANIM_MS) }
                    // skipped: the score would now be out of step, so it fades rather than plays on
                    sounds?.fadeOut(stream)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val markSize: Dp = min(260f, maxWidth.value * 0.68f).dp
        val fontDp: Dp = (maxWidth.value * 0.08f).coerceIn(34.4f, 44f).dp

        // the stage: dark, then the white blast, then the iris onto the app
        Stage(clock, exit, markStart)

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Mark(
                clock, exit,
                Modifier
                    .size(markSize)
                    .onGloballyPositioned { if (markStart == null) markStart = it.boundsInRoot() }
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0f, 0f)
                        val e = exit.value
                        val from = markStart
                        val to = markEnd
                        if (from != null && to != null && e > 0f) {
                            val s = to.width / from.width
                            val antic = kf(e, 0f, 1f, EaseOut, 0f to 0f, 0.16f to 1f, 0.45f to 0f)
                            val k = lerpF(1f, s, DockY.transform(e)) * (1f + 0.05f * antic)
                            scaleX = k
                            scaleY = k
                            // keep the centre still during the anticipation swell
                            val swell = (k - lerpF(1f, s, DockY.transform(e))) * from.width / 2f
                            translationX = (to.left - from.left) * DockX.transform(e) - swell
                            translationY = (to.top - from.top) * DockY.transform(e) - swell
                        } else if (e > 0f) {
                            val k = 1f - 0.14f * e
                            scaleX = k
                            scaleY = k
                            translationX = from?.let { it.width * 0.07f * e } ?: 0f
                            translationY = from?.let { it.width * 0.07f * e } ?: 0f
                            alpha = 1f - Iris.transform(e)
                        }
                    },
                tiled = markEnd != null,
            )
            Box(
                Modifier
                    .offset(y = (-8).dp)
                    .onGloballyPositioned { if (maskStart == null) maskStart = it.boundsInRoot() }
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0f, 0f)
                        val e = exit.value
                        val m = maskStart
                        val w = wordStart
                        val to = wordEnd
                        if (m != null && w != null && to != null && e > 0f) {
                            val s = to.width / w.width
                            val k = lerpF(1f, s, DockY.transform(e))
                            scaleX = k
                            scaleY = k
                            translationX = (to.left - m.left - s * (w.left - m.left)) * DockX.transform(e)
                            translationY = (to.top - m.top - s * (w.top - m.top)) * DockY.transform(e)
                        } else if (e > 0f) {
                            alpha = 1f - Iris.transform(e)
                            translationY = -12.dp.toPx() * e
                        }
                    }
                    .clipToBounds()
                    .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp),
            ) {
                Wordmark(
                    fontDp,
                    ink = { mix(Brandmark.Navy, ink, exit.value) },
                    sumInk = { i ->
                        // navy until the cascade reaches the letter, then emerald, then the theme's
                        val c = kfColor(clock.value, 1950f + i * 55f, 380f, Rise, Brandmark.Navy, 0.45f, Brandmark.Emerald, Brandmark.Green)
                        mix(c, sumInk, exit.value)
                    },
                    modifier = Modifier.onGloballyPositioned { if (wordStart == null) wordStart = it.boundsInRoot() },
                    letter = { i -> launchLetter(clock, i) },
                    sumOverlay = { i -> SumPulse(clock, i, fontDp) },
                )
                Shimmer(clock)
            }
        }
    }
}

/** Dark stage, the white shockwave that floods it, and finally the iris onto the app. */
@Composable
private fun Stage(clock: Animatable<Float, *>, exit: Animatable<Float, *>, mark: Rect?) {
    Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        val t = clock.value
        val w = size.width
        val h = size.height
        drawRect(Brandmark.Night)
        val gc = Offset(w * 0.5f, h * 0.42f)
        val far = max(hypot(gc.x, gc.y), hypot(w - gc.x, h - gc.y))
        drawRect(Brush.radialGradient(0f to Brandmark.Mint.copy(alpha = 0.14f), 0.55f to Color.Transparent, center = gc, radius = far))

        val u = (mark?.width ?: 0f) / 200f
        val seam = mark?.let { Offset(it.left + 76f * u, it.top + 100f * u) } ?: Offset(w / 2f, h * 0.46f)
        val blast = kf(t, 1430f, 620f, Burst, 0f to 0f, 1f to 1f)
        if (blast > 0f) {
            val r = 1.3f * max(w, h) * blast
            drawCircle(Brandmark.Mint.copy(alpha = 0.45f), r + 2.dp.toPx(), seam, style = Stroke(4.dp.toPx()))
            drawCircle(Color.White, r, seam)
        }

        // exit: an iris opens from the mark's centre, edged with the brand's light
        val e = Iris.transform(((exit.value - 0.12f) / 0.88f).coerceIn(0f, 1f))
        if (e > 0f) {
            val c = mark?.center ?: Offset(w / 2f, h / 2f)
            val reach = max(max(hypot(c.x, c.y), hypot(w - c.x, c.y)), max(hypot(c.x, h - c.y), hypot(w - c.x, h - c.y)))
            val r = (reach + 24.dp.toPx()) * e
            drawCircle(Color.Black, r, c, blendMode = BlendMode.Clear)
            val fade = 1f - e
            drawCircle(Brandmark.Mint.copy(alpha = 0.55f * fade), r + 5.dp.toPx(), c, style = Stroke(10.dp.toPx()))
            drawCircle(Brandmark.Green.copy(alpha = 0.9f * fade), r + 1.dp.toPx(), c, style = Stroke(2.dp.toPx()))
        }
    }
}

// ---- the mark --------------------------------------------------------------------------

private class Spark(
    val circle: Boolean, val x: Float, val y: Float, val r: Float, val w: Float, val h: Float, val color: Color,
    val start: Float, val dur: Float, val mx: Float, val my: Float, val ms: Float, val ex: Float, val ey: Float,
)

private val Sparks = listOf(
    Spark(true, 54f, 98f, 2.8f, 0f, 0f, Brandmark.Green, 1475f, 480f, -15f, -12f, 1.1f, -34f, -22f),
    Spark(false, 44f, 98.5f, 0f, 5.5f, 3f, Brandmark.Navy, 1490f, 440f, -22f, 1f, 1f, -42f, 2f),
    Spark(true, 56f, 102f, 2.2f, 0f, 0f, Brandmark.Mint, 1480f, 460f, -13f, 12f, 1f, -30f, 24f),
    Spark(true, 68f, 96f, 2f, 0f, 0f, Brandmark.Green, 1485f, 500f, -8f, -18f, 1f, -16f, -32f),
    Spark(true, 154f, 98f, 2.8f, 0f, 0f, Brandmark.Mint, 1475f, 480f, 15f, -13f, 1.1f, 34f, -22f),
    Spark(false, 158f, 98.5f, 0f, 5.5f, 3f, Brandmark.Green, 1490f, 440f, 22f, 0f, 1f, 42f, -1f),
    Spark(true, 152f, 102f, 2.2f, 0f, 0f, Brandmark.Navy, 1480f, 460f, 14f, 12f, 1f, 31f, 22f),
    Spark(true, 144f, 104f, 2f, 0f, 0f, Brandmark.Mint, 1485f, 500f, 9f, 17f, 1f, 18f, 31f),
)

@Composable
private fun Mark(clock: Animatable<Float, *>, exit: Animatable<Float, *>, modifier: Modifier, tiled: Boolean) {
    val measurer = rememberTextMeasurer()
    val glyphs = remember { listOf("$", "€", "£", "₹", "¥", "₩", "₺") }

    Canvas(modifier) {
        val t = clock.value
        val e = exit.value
        val u = size.width / 200f // px per artboard unit

        // the tile the mark lands on fades in during the flight
        if (tiled && e > 0f) tile(kf(e, 0.25f, 0.6f, EaseOut, 0f to 0f, 1f to 1f))

        // -- rig: charge-up pop, then a gentle idle float (settled again before it docks)
        val rigO = kf(t, 0f, 1850f, Pop, 0f to 0f, 0.15f to 1f, 1f to 1f)
        val rigSx = kf(t, 0f, 1850f, Pop, 0f to 0.74f, 0.15f to 0.88f, 0.56f to 0.90f, 0.75f to 0.84f, 0.83f to 1.08f, 0.91f to 0.985f, 1f to 1f)
        val rigSy = kf(t, 0f, 1850f, Pop, 0f to 0.74f, 0.15f to 0.88f, 0.56f to 0.90f, 0.75f to 0.85f, 0.83f to 1.05f, 0.91f to 1.01f, 1f to 1f)
        val rigTy = kf(t, 0f, 1850f, Pop, 0f to 6f, 0.15f to 0f, 0.75f to 0f, 0.83f to -2f, 0.91f to 0f, 1f to 0f)
        val idle = if (t > 2050f) ((t - 2050f) / 4200f) else 0f
        val idleWave = (1 - cos(idle * 2 * PI.toFloat())) / 2 * (1f - min(1f, e * 3f))
        val rigTyAll = rigTy - 4f * idleWave
        val rigIdleS = 1f + 0.012f * idleWave

        // -- halves: pressed together while charging, then spring apart and settle
        val topTx = kf(t, 1475f, 460f, SpringPop, 0f to 0f, 0.35f to -3.5f, 0.68f to 1.2f, 1f to 0f)
        val topTy = kf(t, 1475f, 460f, SpringPop, 0f to 4.5f, 0.35f to -4.5f, 0.68f to 1.2f, 1f to 0f)
        val topR = kf(t, 1475f, 460f, SpringPop, 0f to 0f, 0.35f to -1.2f, 0.68f to 0.4f, 1f to 0f)

        // inverted on the dark stage, then flipped to the brand colours by the blast
        val topFill = kfColor(t, 1430f, 220f, EaseOut, Brandmark.Mint, 0.25f, Color.White, Brandmark.Navy)
        val botFill = kfColor(t, 1430f, 220f, EaseOut, Brandmark.Snow, 0.25f, Brandmark.MintSoft, Brandmark.Green)

        val top = Path().apply { addPath(halfPath); transform(halfMatrix(topTx, topTy, topR, mirror = false)) }
        val bottom = Path().apply { addPath(halfPath); transform(halfMatrix(-topTx, -topTy, -topR, mirror = true)) }
        val both = Path().apply { op(top, bottom, PathOperation.Union) }

        withTransform({ scale(u, u, Offset.Zero) }) {
            // -- glow, ring and echo behind the mark, from the seam at (76, 100)
            val glowO = kf(t, 1430f, 600f, EaseOut, 0f to 0f, 0.25f to 0.68f, 1f to 0f)
            val glowS = kf(t, 1430f, 600f, EaseOut, 0f to 0.35f, 0.25f to 1.15f, 1f to 1.58f)
            if (glowO > 0f) circleAt(76f, 100f, glowS) {
                drawCircle(
                    Brush.radialGradient(
                        0f to Brandmark.Green.copy(alpha = 0.56f),
                        0.55f to Brandmark.Navy.copy(alpha = 0.2f),
                        1f to Brandmark.Navy.copy(alpha = 0f),
                        center = Offset(76f, 100f), radius = 76f,
                    ),
                    radius = 76f, center = Offset(76f, 100f), alpha = glowO,
                )
            }
            val ringP = kf(t, 1430f, 560f, Burst, 0f to 0f, 1f to 1f, before = -1f)
            if (ringP >= 0f && ringP < 1f) circleAt(76f, 100f, 0.32f + (1.62f - 0.32f) * ringP) {
                drawCircle(Brandmark.Green, 68f, Offset(76f, 100f), alpha = 0.88f * (1 - ringP), style = Stroke(5.5f + (0.5f - 5.5f) * ringP))
            }
            val echoP = kf(t, 1475f, 660f, Burst, 0f to 0f, 1f to 1f, before = -1f)
            if (echoP >= 0f && echoP < 1f) circleAt(76f, 100f, 0.38f + (1.85f - 0.38f) * echoP) {
                drawCircle(Brandmark.Mint, 68f, Offset(76f, 100f), alpha = 0.52f * (1 - echoP), style = Stroke(2.5f + (0.4f - 2.5f) * echoP))
            }

            // -- the mark, inside the rig
            withTransform({
                translate(0f, rigTyAll)
                scale(rigSx * rigIdleS, rigSy * rigIdleS, Offset(100f, 100f))
            }) {
                if (rigO > 0f) {
                    drawPath(top, topFill, alpha = rigO)
                    drawPath(bottom, botFill, alpha = rigO)
                    val sheenO = kf(t, 1580f, 560f, Burst, 0f to 0f, 0.2f to 0.82f, 0.75f to 0.58f, 1f to 0f)
                    val sheenX = kf(t, 1580f, 560f, Burst, 0f to -170f, 1f to 230f, before = -190f)
                    if (sheenO > 0f) clipPath(both) { skewedBand(sheenX, -30f, 70f, 260f, Color.White, 0.92f, sheenO) }
                    val glintO = kf(t, 1700f, 480f, Burst, 0f to 0f, 0.3f to 0.62f, 1f to 0f)
                    val glintX = kf(t, 1700f, 480f, Burst, 0f to -160f, 1f to 220f, before = -180f)
                    if (glintO > 0f) clipPath(bottom) { skewedBand(glintX, 90f, 46f, 120f, Brandmark.MintPale, 0.85f, glintO) }
                }
            }
        }

        // -- currencies: orbit the mark, then spiral into the seam (from the original script)
        if (t < 1430f) {
            glyphs.forEachIndexed { i, g ->
                val b = (i.toFloat() / glyphs.size) * 2f * PI.toFloat() - PI.toFloat() / 2f
                val x: Float
                val y: Float
                val sc: Float
                val op: Float
                if (t <= 1050f) {
                    val tt = t / 1050f
                    val a = b + 1.65f * tt + 1.85f * tt * tt
                    val r = 104f - 12f * (1f - (1f - tt) * (1f - tt))
                    x = 100f + cos(a) * r
                    y = 100f + sin(a) * r
                    sc = 0.65f + 0.35f * min(1f, t / 260f)
                    op = min(1f, t / 220f)
                } else {
                    val uu = (t - 1050f) / 380f
                    val ei = uu.pow(2.1f)
                    val a2 = b + 3.5f + 2.2f * uu + 1.7f * uu * uu
                    val r2 = 92f * (1f - ei)
                    val k = uu.pow(1.3f)
                    x = 100f + (76f - 100f) * k + cos(a2) * r2
                    y = 100f + sin(a2) * r2
                    sc = max(0.18f, 1f - 0.8f * ei)
                    op = if (uu < 0.84f) 1f else max(0f, 1f - (uu - 0.84f) / 0.16f)
                }
                val light = i % 2 == 0
                val colour = if (light) Brandmark.Snow else Brandmark.Mint
                val style = TextStyle(
                    fontFamily = Jakarta, fontWeight = FontWeight.ExtraBold, fontSize = (28f * u).toSp(),
                    shadow = Shadow(colour.copy(alpha = if (light) 0.45f else 0.55f), Offset.Zero, 10f * u),
                )
                val layout = measurer.measure(g, style)
                val c = Offset(x * u, y * u)
                withTransform({ scale(sc, sc, c) }) {
                    drawText(layout, color = colour, topLeft = c - Offset(layout.size.width / 2f, layout.size.height / 2f), alpha = op)
                }
            }
        }

        withTransform({ scale(u, u, Offset.Zero) }) {
            // -- the flash where the currencies land
            val flashO = kf(t, 1350f, 280f, EaseOut, 0f to 0f, 0.32f to 0.95f, 1f to 0f)
            val flashS = kf(t, 1350f, 280f, EaseOut, 0f to 0.2f, 0.32f to 1.15f, 1f to 2.1f)
            if (flashO > 0f) circleAt(76f, 100f, flashS) {
                drawCircle(
                    Brush.radialGradient(
                        0f to Color.White,
                        0.45f to Brandmark.Mint.copy(alpha = 0.85f),
                        1f to Brandmark.Green.copy(alpha = 0f),
                        center = Offset(76f, 100f), radius = 22f,
                    ),
                    radius = 22f, center = Offset(76f, 100f), alpha = flashO,
                )
            }

            // -- the blade that splits the halves, and its sparks
            val bladeO = kf(t, 1475f, 340f, Burst, 0f to 0f, 0.26f to 1f, 1f to 0f)
            val bladeSx = kf(t, 1475f, 340f, Burst, 0f to 0.08f, 0.26f to 1.22f, 1f to 1.55f)
            val bladeSy = kf(t, 1475f, 340f, Burst, 0f to 2f, 0.26f to 1.2f, 1f to 0.15f)
            if (bladeO > 0f) withTransform({ scale(bladeSx, bladeSy, Offset(76f, 100f)) }) {
                drawRoundRect(
                    Brush.horizontalGradient(
                        0f to Brandmark.Mint.copy(alpha = 0f),
                        0.22f to Brandmark.Mint.copy(alpha = 0.95f),
                        0.5f to Color.White,
                        0.78f to Brandmark.Mint.copy(alpha = 0.95f),
                        1f to Brandmark.Mint.copy(alpha = 0f),
                        startX = 14f, endX = 186f,
                    ),
                    topLeft = Offset(14f, 97.5f), size = Size(172f, 5f), cornerRadius = CornerRadius(2.5f), alpha = bladeO,
                )
            }
            for (s in Sparks) {
                val o = kf(t, s.start, s.dur, Burst, 0f to 0f, 0.22f to 1f, 1f to 0f)
                if (o <= 0f) continue
                val dx = kf(t, s.start, s.dur, Burst, 0f to 0f, 0.22f to s.mx, 1f to s.ex)
                val dy = kf(t, s.start, s.dur, Burst, 0f to 0f, 0.22f to s.my, 1f to s.ey)
                val k = kf(t, s.start, s.dur, Burst, 0f to 0.3f, 0.22f to s.ms, 1f to 0.1f)
                val cx = (if (s.circle) s.x else s.x + s.w / 2f) + dx
                val cy = (if (s.circle) s.y else s.y + s.h / 2f) + dy
                if (s.circle) drawCircle(s.color, s.r * k, Offset(cx, cy), alpha = o)
                else drawRoundRect(
                    s.color, Offset(cx - s.w * k / 2f, cy - s.h * k / 2f), Size(s.w * k, s.h * k),
                    CornerRadius(1.5f * k), alpha = o,
                )
            }
        }
    }
}

/** Transform of one half about the artboard centre: optional mirror, then translate and rotate. */
private fun halfMatrix(tx: Float, ty: Float, deg: Float, mirror: Boolean): Matrix = Matrix().apply {
    translate(100f, 100f)
    translate(tx, ty)
    rotateZ(deg)
    translate(-100f, -100f)
    if (mirror) {
        translate(0f, 200f)
        scale(1f, -1f)
    }
}

private inline fun DrawScope.circleAt(cx: Float, cy: Float, s: Float, block: DrawScope.() -> Unit) =
    withTransform({ scale(s, s, Offset(cx, cy)) }, block)

/** A soft vertical band of light, skewed -24 degrees, at horizontal offset [x]. */
private fun DrawScope.skewedBand(x: Float, y: Float, w: Float, h: Float, color: Color, peak: Float, alpha: Float) {
    val skew = Matrix().apply { this[1, 0] = tan(-24f * PI.toFloat() / 180f) }
    withTransform({
        translate(x, 0f)
        transform(skew)
    }) {
        drawRect(
            Brush.horizontalGradient(
                0f to color.copy(alpha = 0f), 0.5f to color.copy(alpha = peak), 1f to color.copy(alpha = 0f),
                startX = 0f, endX = w, tileMode = TileMode.Clamp,
            ),
            topLeft = Offset(0f, y), size = Size(w, h), alpha = alpha,
        )
    }
}

// ---- the wordmark ----------------------------------------------------------------------

/**
 * "Checksum" laid out letter by letter, so the launch can animate each one and the
 * header can draw the identical shape at a smaller size. "sum" takes [sumInk].
 */
@Composable
private fun Wordmark(
    size: Dp,
    ink: () -> Color,
    sumInk: (Int) -> Color,
    modifier: Modifier = Modifier,
    letter: (Int) -> Modifier = { Modifier },
    sumOverlay: @Composable (Int) -> Unit = {},
) {
    val density = LocalDensity.current
    val fontSize = with(density) { size.toSp() } // independent of the font-size setting
    val style = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.ExtraBold, fontSize = fontSize, lineHeight = 1.08.em)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(size * -0.04f)) {
        "Checksum".forEachIndexed { i, ch ->
            val sum = i >= 5
            Box(letter(i)) {
                BasicText(ch.toString(), style = style, color = if (sum) ({ sumInk(i - 5) }) else ink)
                if (sum) sumOverlay(i - 5)
            }
        }
    }
}

private fun launchLetter(clock: Animatable<Float, *>, i: Int): Modifier = Modifier.graphicsLayer {
    val t = clock.value
    val start = 1580f + i * 35f
    alpha = kf(t, start, 460f, Rise, 0f to 0f, 0.65f to 1f, 1f to 1f)
    translationY = kf(t, start, 460f, Rise, 0f to 1.15f, 1f to 0f) * size.height
    var s = kf(t, start, 460f, Rise, 0f to 0.92f, 1f to 1f)
    if (i >= 5) s *= kf(t, 1950f + (i - 5) * 55f, 380f, Rise, 0f to 1f, 0.45f to 1.09f, 1f to 1f)
    scaleX = s
    scaleY = s
    val blur = kf(t, start, 460f, Rise, 0f to 4f, 0.65f to 0f, 1f to 0f)
    renderEffect = if (Build.VERSION.SDK_INT >= 31 && blur > 0.05f) BlurEffect(blur * density, blur * density) else null
}

/** The brief emerald glow on each letter of "sum" as the cascade passes it. */
@Composable
private fun SumPulse(clock: Animatable<Float, *>, i: Int, size: Dp) {
    val density = LocalDensity.current
    val fontSize = with(density) { size.toSp() }
    val ch = "sum"[i].toString()
    val s0 = 1950f + i * 55f
    val style = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.ExtraBold, fontSize = fontSize, lineHeight = 1.08.em)
    BasicText(
        ch,
        style = style.copy(shadow = Shadow(Brandmark.Green.copy(alpha = 0.42f), Offset.Zero, 14f * density.density)),
        color = { Brandmark.Emerald },
        modifier = Modifier.graphicsLayer { alpha = kf(clock.value, s0, 380f, Rise, 0f to 0f, 0.45f to 1f, 1f to 0f) },
    )
}

/** A glint across the word, just after it lands. */
@Composable
private fun BoxScope.Shimmer(clock: Animatable<Float, *>) {
    Canvas(Modifier.matchParentSize()) {
        val p = kf(clock.value, 1720f, 650f, Burst, 0f to 0f, 1f to 1f, before = -1f)
        if (p < 0f || p >= 1f) return@Canvas
        val w = size.width
        val x = w * (-1.2f + 2.5f * p)
        val skew = Matrix().apply { this[1, 0] = tan(-15f * PI.toFloat() / 180f) }
        withTransform({ translate(x, 0f); transform(skew) }) {
            drawRect(
                Brush.horizontalGradient(
                    0.35f to Color.White.copy(alpha = 0f), 0.5f to Color.White.copy(alpha = 0.7f), 0.65f to Color.White.copy(alpha = 0f),
                    startX = 0f, endX = w,
                ),
                size = Size(w, size.height),
            )
        }
    }
}

// ---- the header lockup -----------------------------------------------------------------

/**
 * The home header's logo: the mark on its tile and the wordmark, in brand colours on every
 * theme. It reports where it sits so the launch can land on it, stays invisible until the
 * launch hands over, and gives a small bounce when it does. Tapping it goes home.
 */
@Composable
fun BrandLockup(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val dock = LocalBrandDock.current
    // (another screen is up: there's nowhere for the launch to land its logo)
    DisposableEffect(dock) { onDispose { dock.mark = null; dock.word = null } }
    val pop = remember { Animatable(1f) }
    LaunchedEffect(dock.landed) {
        if (dock.landed > 0) {
            pop.snapTo(1f)
            pop.animateTo(1.1f, tween(90))
            pop.animateTo(1f, spring(dampingRatio = 0.38f, stiffness = Spring.StiffnessMediumLow))
        }
    }
    val ink = brandInk
    val sum = brandSum
    Row(
        modifier
            .graphicsLayer { alpha = if (dock.handedOver) 1f else 0f }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .semantics { contentDescription = "Checksum, home" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(
            Modifier
                .size(50.dp)
                .onGloballyPositioned { dock.mark = it.boundsInRoot() }
                .graphicsLayer {
                    scaleX = pop.value
                    scaleY = pop.value
                },
        ) {
            tile(1f)
            restingMark()
        }
        Box(Modifier.padding(start = 10.dp)) {
            Wordmark(
                29.dp,
                ink = { ink },
                sumInk = { _ -> sum },
                modifier = Modifier.onGloballyPositioned { dock.word = it.boundsInRoot() },
            )
        }
    }
}
