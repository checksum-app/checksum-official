package app.dac.ui

import android.content.Context
import android.graphics.RuntimeShader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import app.dac.DacApp
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** The balance cards' corner: closer to a bank card's than to the app's softer panels. */
val CardCorner = 18.dp

/**
 * A balance card's foil: how the card is tilted, from the phone's gravity sensor and from a
 * finger pressing on it, and how much it's moving. [holoTilt] turns the card in 3D;
 * [holoFoil] draws the foil and its light; [holoSpark] the light catching the card's corner;
 * [engraved] the figures' lit edges; [cardEdge] gives it thickness.
 *
 * The sensor's tilt is measured from a slowly following rest position, so however the phone
 * is held counts as level. While the phone moves (or a finger presses), the light follows the
 * tilt across the card; when it's still, the light drifts back to the card's top-right corner
 * and catches it there, sparking past the edge, clear of the figures.
 *
 * [enabled] is the "Shiny cards" setting: off, the cards are still and unlit (the gold stays
 * gold). With the phone's animations off ([calm]) the card stays still and the light stays on
 * its corner.
 */
@Stable
class Holo internal constructor(internal val calm: Boolean, internal val enabled: Boolean) {
    // from the sensor, -1..1 (about 17 degrees either way)
    internal var sx by mutableFloatStateOf(0f)
    internal var sy by mutableFloatStateOf(0f)
    /** How much the phone is moving, 0 (still) .. 1, rising fast and settling over a second or so. */
    internal var moving by mutableFloatStateOf(0f)
    // from a finger: where on the card it presses, -1..1, and how hard (0..1, eased)
    internal val px = Animatable(0f)
    internal val py = Animatable(0f)
    internal val press = Animatable(0f)

    internal val tx get() = (sx + px.value * 0.8f).coerceIn(-1.2f, 1.2f)
    internal val ty get() = (sy + py.value * 0.8f).coerceIn(-1.2f, 1.2f)
    /** 0: the light rests on the corner; 1: it follows the tilt. */
    internal val live get() = maxOf(moving, press.value)
    internal val still get() = calm || !enabled

    /** Where the light is, as a fraction of the card: on its top-right corner at rest, following the tilt while it moves. */
    internal fun sun(): Offset {
        val l = live
        val fx = 0.5f + tx * 0.6f
        val fy = 0.3f + ty * 0.6f
        return Offset(RestX + (fx - RestX) * l, RestY + (fy - RestY) * l)
    }

    /** Toward the light from the card's middle, as a unit vector (a card is about twice as wide as tall). */
    internal fun toLight(): Offset {
        val s = sun()
        val x = (s.x - 0.5f) * 2f
        val y = s.y - 0.5f
        val n = hypot(x, y)
        return if (n < 0.01f) Offset(0f, -1f) else Offset(x / n, y / n)
    }

    companion object {
        const val RestX = 0.97f
        const val RestY = 0.03f
        /** The least change in the tilt worth drawing. */
        const val Seen = 0.004f
    }
}

@Composable
fun rememberHolo(): Holo {
    val ctx = LocalContext.current
    val calm = remember {
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
    val on by ((ctx.applicationContext as? DacApp)?.foilOn ?: kotlinx.coroutines.flow.MutableStateFlow(true)).collectAsState()
    val holo = remember(on) { Holo(calm, on) }
    // (only while the app is on screen: kept on behind it, the sensor would go on using the battery)
    LifecycleStartEffect(holo) {
        if (holo.still) return@LifecycleStartEffect onStopOrDispose {}
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sm == null || sensor == null) return@LifecycleStartEffect onStopOrDispose {}
        val listener = object : SensorEventListener {
            var restX = Float.NaN
            var restY = 0f
            var lastX = 0f
            var lastY = 0f
            var peak = 0f
            var x1 = holo.sx
            var y1 = holo.sy
            var m1 = holo.moving
            override fun onSensorChanged(e: SensorEvent) {
                val gx = e.values[0] / SensorManager.GRAVITY_EARTH
                val gy = e.values[1] / SensorManager.GRAVITY_EARTH
                if (restX.isNaN()) { restX = gx; restY = gy; lastX = gx; lastY = gy }
                // the rest position follows over a few seconds: holding still settles the card and the light
                restX += (gx - restX) * 0.006f
                restY += (gy - restY) * 0.006f
                val x = ((restX - gx) / 0.3f).coerceIn(-1f, 1f)
                val y = ((gy - restY) / 0.3f).coerceIn(-1f, 1f)
                x1 += (x - x1) * 0.22f
                y1 += (y - y1) * 0.22f
                // movement: how fast the tilt is changing, held at its peak and let go slowly
                val speed = hypot(gx - lastX, gy - lastY) / 0.3f
                lastX = gx; lastY = gy
                peak = maxOf(peak * 0.985f, (speed * 30f).coerceIn(0f, 1f))
                m1 += (peak - m1) * (if (peak > m1) 0.25f else 0.05f)
                // shown once it's enough to see (a thirtieth of a degree): the sensor is never quite
                // still, and every change it was given drew the card again
                if (abs(x1 - holo.sx) > Holo.Seen) holo.sx = x1
                if (abs(y1 - holo.sy) > Holo.Seen) holo.sy = y1
                if (abs(m1 - holo.moving) > Holo.Seen) holo.moving = m1
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        onStopOrDispose { sm.unregisterListener(listener) }
    }
    return holo
}

/**
 * The card turning in 3D: with the phone as it tilts (a little more than the phone, so it
 * reads), and under a finger, which tips the card toward where it presses and follows it,
 * springing back on release. Taps still reach the card: the touches are watched, not taken.
 */
fun Modifier.holoTilt(holo: Holo): Modifier = composed {
    val scope = rememberCoroutineScope()
    val press = spring<Float>(dampingRatio = 0.55f, stiffness = 420f)
    val back = spring<Float>(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 220f)
    this
        .pointerInput(holo) {
            if (holo.still) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                fun aim(at: Offset) {
                    val nx = (at.x / size.width * 2f - 1f).coerceIn(-1f, 1f)
                    val ny = (at.y / size.height * 2f - 1f).coerceIn(-1f, 1f)
                    scope.launch { holo.px.animateTo(nx, press) }
                    scope.launch { holo.py.animateTo(ny, press) }
                }
                aim(down.position)
                scope.launch { holo.press.animateTo(1f, tween(160)) }
                while (true) {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) break
                    aim(c.position)
                }
                scope.launch { holo.px.animateTo(0f, back) }
                scope.launch { holo.py.animateTo(0f, back) }
                scope.launch { holo.press.animateTo(0f, tween(900)) }
            }
        }
        .graphicsLayer {
            if (holo.still) return@graphicsLayer
            // the edge the phone tips away goes away further; the pressed edge sinks
            rotationY = holo.px.value * 9f + holo.sx * 9f
            rotationX = -holo.py.value * 9f - holo.sy * 9f
            cameraDistance = 14f * density
        }
}

/** The card's edge, under it: a darker slab a few pixels down, so it reads as a thing with thickness. */
fun Modifier.cardEdge(bottom: Color, corner: Dp = CardCorner, depth: Dp = 3.dp): Modifier = drawBehind {
    val d = depth.toPx()
    val r = corner.toPx()
    drawRoundRect(lerp(bottom, Color.Black, 0.45f), Offset(0f, d), size, CornerRadius(r, r))
    drawRoundRect(Color.Black.copy(alpha = 0.18f), Offset(0f, d * 1.6f), size, CornerRadius(r, r))
}

/**
 * The foil's colours, all from the card's own: its top hue turned a little either way and
 * lifted, the hue itself, and the theme's ink on the card when that's a colour, else a warm
 * white. So the foil belongs to each theme and to each group's colours.
 */
fun foilColors(top: Color, ink: Color): List<Color> {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(top.toArgb(), hsv)
    fun shade(dh: Float, s: Float, v: Float) =
        Color(android.graphics.Color.HSVToColor(floatArrayOf((hsv[0] + dh + 360f) % 360f, (hsv[1] * s).coerceIn(0f, 1f), v)))
    val inkHsv = FloatArray(3).also { android.graphics.Color.colorToHSV(ink.toArgb(), it) }
    val warm = if (inkHsv[1] > 0.25f) ink else Color(0xFFFFF1DC)
    return listOf(shade(-38f, 0.85f, 0.95f), shade(0f, 0.55f, 1f), shade(42f, 0.85f, 0.95f), warm)
}

/**
 * A whole balance card in its finish: the slab under it, its surface, and the light on it.
 * Put [holoTilt] and [holoSpark] outside this, on the card's parent.
 */
fun Modifier.cardSkin(holo: Holo, skin: Skin): Modifier {
    val shape = RoundedCornerShape(CardCorner)
    return this
        .cardEdge(skin.edge)
        .then(if (skin.metal) Modifier.metalSurface(holo, skin, shape) else Modifier.meshHero(skin.top, skin.bottom, shape, edge = Color.Transparent, rings = false))
        .holoFoil(holo, skin.top, skin.ink, metal = skin.metal)
}

/** A panel cut into the card, for a figure: its floor is polished smooth on metal, darker on foil. */
fun Modifier.cardPanel(holo: Holo, skin: Skin, corner: Dp = 12.dp): Modifier {
    val shape = RoundedCornerShape(corner)
    if (!skin.metal) return debossed(shape, corner, fill = 0.20f, holo = holo)
    val (_, _, r2, r3, r4) = skin.ramp
    // lighter than the card under dark figures, deeper under pale ones
    val plate = Brush.verticalGradient(
        if (luminance(skin.ink) < 0.2f) listOf(lerp(skin.ramp[1], r2, 0.75f), lerp(r2, r3, 0.35f), lerp(r2, r3, 0.62f))
        else listOf(lerp(skin.ramp[0], skin.ramp[1], 0.7f), lerp(skin.ramp[1], r2, 0.35f), lerp(skin.ramp[1], r2, 0.7f)),
    )
    return debossed(shape, corner, fill = 0.05f, holo = holo, glint = skin.ramp[5], plate = plate).sheen(holo, lerp(r4, Color.White, 0.5f), corner)
}

/**
 * The foil, under the card's figures (so they always sit on top, sharp): fine slanted ridges
 * that catch the light, and bands of the card's own colours that flip as it tilts, with red,
 * green and blue a little apart so their edges split. Colour shows where light falls, not as
 * a wash. Faint guilloche lines, as printed on cards. Then the rim, over everything: brighter
 * on the side facing the light, darker away from it.
 *
 * [metal]: the surface does its own lighting ([metalSurface]); only the rim is drawn.
 */
fun Modifier.holoFoil(holo: Holo, top: Color, ink: Color, corner: Dp = CardCorner, metal: Boolean = false): Modifier = composed {
    val drift by rememberDrift(24_000, every = 2)
    val shader = remember { if (Build.VERSION.SDK_INT >= 33) runCatching { RuntimeShader(FoilShader) }.getOrNull() else null }
    val brush = remember(shader) { shader?.let { ShaderBrush(it) } }
    val colors = remember(top, ink) { foilColors(top, ink) }
    drawWithContent {
        val w = size.width
        val h = size.height
        val s = holo.sun()
        val sun = Offset(s.x * w, s.y * h)
        if (holo.enabled && !metal) {
            if (Build.VERSION.SDK_INT >= 33 && shader != null && brush != null) {
                shader.setFloatUniform("size", w, h)
                shader.setFloatUniform("tilt", holo.tx, holo.ty)
                shader.setFloatUniform("sun", sun.x, sun.y)
                shader.setFloatUniform("live", holo.live)
                listOf("c1", "c2", "c3", "c4").forEachIndexed { i, n -> colors[i].let { shader.setFloatUniform(n, it.red, it.green, it.blue) } }
                shader.setFloatUniform("drift", if (holo.calm) 0f else drift)
                shader.setFloatUniform("press", holo.press.value)
                drawRect(brush, blendMode = BlendMode.Screen)
            } else {
                // older phones: the light alone, a soft glow where it sits
                drawCircle(
                    Brush.radialGradient(listOf(Color.White.copy(alpha = 0.30f), Color.Transparent), center = sun, radius = h * 0.6f),
                    radius = h * 0.6f, center = sun, blendMode = BlendMode.Screen,
                )
            }
        }
        drawContent()
        // the rim, lit from the light's side
        val r = corner.toPx()
        val stroke = 1.5.dp.toPx()
        val away = Offset(w - sun.x, h - sun.y)
        drawRoundRect(
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = if (holo.enabled) 0.55f else 0.25f), Color.White.copy(alpha = 0.08f), Color.Black.copy(alpha = 0.22f)),
                start = sun, end = away,
            ),
            topLeft = Offset(stroke / 2, stroke / 2), size = Size(w - stroke, h - stroke),
            cornerRadius = CornerRadius(r - stroke / 2, r - stroke / 2), style = Stroke(stroke),
        )
    }
}

/**
 * The sun behind the card, peeking past its top-right corner: white light, not the card's
 * colour. A hot core on the rim with a starburst of fine uneven rays, red, green and blue a
 * little apart (as a lens splits them), a rainbow streak thrown off away from the card, and the
 * light wrapping round the card's edges from behind: a bright line hugging the rim and a glow
 * just outside it, strongest near the corner and fading along the top and right edges. Over the
 * card itself only what spills past its edge shows, since the card hides the sun.
 *
 * Strongest while the light rests on the corner; it fades as the light leaves it, and the rays
 * turn a little with the tilt and shimmer slowly. Put this outside the card's clip (on the card
 * before its surface, or on its parent the card fills). [dark]: what's behind the card is dark.
 */
fun Modifier.holoSpark(holo: Holo, dark: Boolean, corner: Dp = CardCorner): Modifier = composed {
    if (!holo.enabled) return@composed this
    val tw by rememberDrift(24_000, every = 2)
    val shader = remember { if (Build.VERSION.SDK_INT >= 33) runCatching { RuntimeShader(SunShader) }.getOrNull() else null }
    val brush = remember(shader) { shader?.let { ShaderBrush(it) } }
    drawWithContent {
        drawContent()
        val k = (1f - holo.live * 1.3f).coerceIn(0f, 1f)
        if (k < 0.02f) return@drawWithContent
        val t = if (holo.calm) 0.2f else tw
        val r = corner.toPx()
        val dp = 1.dp.toPx()
        // on the rim, where its curve faces up and to the right
        val c = Offset(size.width - r * 0.29f, r * 0.29f)
        if (Build.VERSION.SDK_INT >= 33 && shader != null && brush != null) {
            shader.setFloatUniform("sun", c.x, c.y)
            shader.setFloatUniform("card", size.width, size.height)
            shader.setFloatUniform("corner", r)
            shader.setFloatUniform("dp", dp)
            shader.setFloatUniform("k", k)
            shader.setFloatUniform("rot", holo.tx * 0.15f)
            shader.setFloatUniform("phase", t * 2f * PI.toFloat())
            shader.setFloatUniform("outside", if (dark) 0.32f else 1f)
            val pad = 70 * dp
            drawRect(brush, Offset(-pad, -pad), Size(size.width + pad * 2, size.height + pad * 2), blendMode = BlendMode.Screen)
        } else {
            // older phones: a white glow and a few rays
            drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.45f * k), Color.Transparent), center = c, radius = 60 * dp), 60 * dp, c, blendMode = BlendMode.Screen)
            listOf(0f to 140f, PI.toFloat() / 2f to 60f, PI.toFloat() / 4f to 40f, -PI.toFloat() / 4f to 40f).forEach { (ang, len) ->
                val d = Offset(cos(ang), sin(ang)) * (len * dp)
                drawLine(
                    Brush.linearGradient(0f to Color.Transparent, 0.5f to Color.White.copy(alpha = 0.85f * k), 1f to Color.Transparent, start = c - d, end = c + d),
                    c - d, c + d, 1.4f * dp, StrokeCap.Round, blendMode = BlendMode.Screen,
                )
            }
        }
    }
}

/**
 * Figures cut into the card: the edge away from the light catches it (a bright rim in the
 * card's light colours, [lights], with a glint that slides along as the card tilts), the edge
 * toward it sits in shadow. The figure itself is drawn as it is, on top, so it stays sharp and
 * readable whatever the light does.
 */
fun Modifier.engraved(holo: Holo, lights: List<Color>, shade: Color = Color.Black.copy(alpha = 0.35f)): Modifier = drawWithContent {
    val l = holo.toLight()
    val o = 1.1.dp.toPx()
    val pad = 4.dp.toPx()
    val area = Rect(-pad, -pad, size.width + pad, size.height + pad)
    // the wall on the light's side, in shadow
    layer(area, Offset(l.x * o * 0.7f, l.y * o * 0.7f), SolidBrushOf(shade))
    // the far wall, catching the light, brightest where the glint is
    val g = (0.5f + (holo.sun().x - 0.5f) * 1.1f).coerceIn(0.05f, 0.95f)
    val base = if (holo.enabled) 0.55f else 0.4f
    val shine = Brush.horizontalGradient(
        0f to lights[0].copy(alpha = base),
        (g - 0.22f).coerceAtLeast(0.01f) to lights[1].copy(alpha = base),
        g to Color.White,
        (g + 0.22f).coerceAtMost(0.99f) to lights[2].copy(alpha = base),
        1f to lights[3].copy(alpha = base),
        startX = 0f, endX = size.width,
    )
    layer(area, Offset(-l.x * o, -l.y * o), shine)
    drawContent()
}

/**
 * A reflection behind figures on polished metal: a soft glow with a slanted streak through it,
 * sliding across with the light as the card turns and fading when it's still. [spill] lets the
 * glow run past the element's bounds (for a figure on the open card); otherwise it stays
 * inside a rounded box of [corner] (a panel).
 */
fun Modifier.sheen(holo: Holo, color: Color, corner: Dp = 0.dp, spill: Boolean = false): Modifier = drawBehind {
    if (!holo.enabled) return@drawBehind
    val a = 0.06f + 0.55f * holo.live
    val w = size.width
    val h = size.height
    val gx = w * (0.5f + holo.tx * 0.9f).coerceIn(-0.2f, 1.2f)
    val c = Offset(gx, h * 0.45f)
    val glow = Brush.radialGradient(listOf(color.copy(alpha = a), color.copy(alpha = a * 0.35f), Color.Transparent), center = c, radius = if (spill) h * 1.3f else w * 0.5f)
    val span = h * 0.9f
    val streak = Brush.linearGradient(
        0f to Color.Transparent, 0.42f to Color.Transparent, 0.5f to color.copy(alpha = a * 0.8f), 0.58f to Color.Transparent, 1f to Color.Transparent,
        start = Offset(gx - span, h * 0.5f + span * 0.6f), end = Offset(gx + span, h * 0.5f - span * 0.6f),
    )
    if (spill) {
        drawCircle(glow, h * 1.3f, c)
    } else {
        val r = corner.toPx()
        drawRoundRect(glow, cornerRadius = CornerRadius(r, r))
        drawRoundRect(streak, cornerRadius = CornerRadius(r, r))
    }
}

private fun SolidBrushOf(c: Color) = androidx.compose.ui.graphics.SolidColor(c)

/** The content, moved by [by] and coloured by [brush] (keeping only its shape). */
private fun ContentDrawScope.layer(area: Rect, by: Offset, brush: Brush) {
    drawIntoCanvas { canvas ->
        canvas.saveLayer(area, Paint())
        translate(by.x, by.y) { this@layer.drawContent() }
        drawRect(brush, area.topLeft, area.size, blendMode = BlendMode.SrcIn)
        canvas.restore()
    }
}

/**
 * A metal card's surface, in place of [meshHero]: satin metal in the finish's own steps, with
 * broad soft reflections of the room that slide as the card tilts, an engraving (faint while
 * the card is still; flaring bright, with glints, where the light crosses it as it turns), a
 * bevelled rim and an inset hairline. Older phones get a still gradient of the same metal.
 */
fun Modifier.metalSurface(holo: Holo, skin: Skin, shape: Shape, corner: Dp = CardCorner): Modifier = composed {
    val shader = remember { if (Build.VERSION.SDK_INT >= 33) runCatching { RuntimeShader(MetalShader) }.getOrNull() else null }
    val brush = remember(shader) { shader?.let { ShaderBrush(it) } }
    this
        .shadow(14.dp, shape, ambientColor = Color.Black.copy(alpha = 0.30f), spotColor = skin.ramp[0].copy(alpha = 0.55f))
        .clip(shape)
        .drawBehind {
            val w = size.width
            val h = size.height
            if (Build.VERSION.SDK_INT >= 33 && shader != null && brush != null) {
                val s = holo.sun()
                shader.setFloatUniform("size", w, h)
                shader.setFloatUniform("tilt", holo.tx, holo.ty)
                shader.setFloatUniform("sun", s.x * w, s.y * h)
                shader.setFloatUniform("corner", corner.toPx())
                shader.setFloatUniform("dp", density)
                shader.setFloatUniform("live", if (holo.enabled) holo.live else 0f)
                skin.ramp.forEachIndexed { i, c -> shader.setFloatUniform("c$i", c.red, c.green, c.blue) }
                shader.setFloatUniform("cut", skin.engraving.ordinal.toFloat())
                drawRect(brush)
            } else {
                drawRect(
                    Brush.linearGradient(
                        listOf(skin.ramp[4], skin.ramp[3], skin.ramp[2], skin.ramp[3]),
                        start = Offset.Zero, end = Offset(w, h),
                    ),
                )
            }
        }
}

/**
 * A figure's panel pressed into the card: a darker recess with a shadow along its top edge and
 * light catching its bottom lip. Not glass: printed and embossed, like the rest of the card.
 */
fun Modifier.debossed(shape: Shape, corner: Dp, fill: Float = 0.20f, holo: Holo? = null, glint: Color = Color.White, plate: Brush? = null): Modifier = this
    .drawBehind {
        val r = corner.toPx()
        val s = 1.dp.toPx()
        // a plate: the recess's floor is polished smooth, so no engraving shows through under the figure
        if (plate != null) drawRoundRect(plate, cornerRadius = CornerRadius(r, r))
        drawRoundRect(Color.Black.copy(alpha = fill), cornerRadius = CornerRadius(r, r))
        val inset = Offset(s / 2, s / 2)
        val box = Size(size.width - s, size.height - s)
        if (holo == null) {
            // the top lip in shadow, the bottom one catching light
            drawRoundRect(
                Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent, Color.White.copy(alpha = 0.22f))),
                topLeft = inset, size = box, cornerRadius = CornerRadius(r, r), style = Stroke(s),
            )
            return@drawBehind
        }
        // the lip toward the light in shadow, the far one catching it
        val l = holo.toLight()
        val mid = Offset(size.width / 2, size.height / 2)
        val near = mid + Offset(l.x * size.width / 2, l.y * size.height / 2)
        val far = mid - Offset(l.x * size.width / 2, l.y * size.height / 2)
        drawRoundRect(
            Brush.linearGradient(listOf(Color.Black.copy(alpha = 0.38f), Color.Transparent, glint.copy(alpha = 0.40f)), start = near, end = far),
            topLeft = inset, size = box, cornerRadius = CornerRadius(r, r), style = Stroke(s * 1.2f),
        )
        // and a glint running along the lip with the tilt, brighter as the light comes over the card
        val g = (0.5f + (holo.sun().x - 0.5f) * 1.6f).coerceIn(0.02f, 0.98f)
        val a = if (holo.enabled) 0.45f + 0.5f * holo.live else 0.25f
        drawRoundRect(
            Brush.horizontalGradient(
                0f to Color.Transparent, (g - 0.18f).coerceAtLeast(0.005f) to Color.Transparent, g to Color.White.copy(alpha = a),
                (g + 0.18f).coerceAtMost(0.995f) to Color.Transparent, 1f to Color.Transparent,
                startX = 0f, endX = size.width,
            ),
            topLeft = inset, size = box, cornerRadius = CornerRadius(r, r), style = Stroke(s * 1.4f),
        )
    }

private const val FoilShader = """
uniform float2 size;
uniform float2 tilt;
uniform float2 sun;
uniform float live;
uniform float3 c1;
uniform float3 c2;
uniform float3 c3;
uniform float3 c4;
uniform float drift;
uniform float press;

// a loop through the card's own foil colours
float3 pal(float t) {
    float s = fract(t) * 4.0;
    if (s < 1.0) return mix(c1, c2, smoothstep(0.0, 1.0, s));
    if (s < 2.0) return mix(c2, c3, smoothstep(0.0, 1.0, s - 1.0));
    if (s < 3.0) return mix(c3, c4, smoothstep(0.0, 1.0, s - 2.0));
    return mix(c4, c1, smoothstep(0.0, 1.0, s - 3.0));
}

half4 main(float2 p) {
    float2 uv = p / size;

    // the lenticules: ridges 6 px apart, slanted, each a little cylinder
    float u = (p.x + p.y * 0.35) / 6.0;
    float ridge = floor(u);
    float across = fract(u) * 2.0 - 1.0;
    float glint = pow(max(0.0, 1.0 - abs(across - tilt.x * 0.7)), 5.0);

    // the slice each ridge shows: bands that flip as the view angle changes
    float slice = (ridge * 6.0) / size.x;
    float phase = slice * 1.1 + uv.y * 0.5 + tilt.x * 0.9 + tilt.y * 0.55 + drift;
    float split = 0.06 + 0.05 * length(tilt) + 0.03 * press;
    float3 band = float3(pal(phase - split).r, pal(phase).g, pal(phase + split).b);

    // the light: wide and soft while it travels, tight on the corner at rest
    float spread = mix(1.9, 1.0, live);
    float2 q = (p - sun) / float2(size.x * 0.55, size.y * 0.8) * spread;
    float r2 = dot(q, q);
    float glow = exp(-r2 * 2.0);
    float3 hot = float3(exp(-r2 * 7.0), exp(-r2 * 8.5), exp(-r2 * 10.5));
    // the streak: along the card's top edge at rest, slanting across it while it moves
    float2 along = normalize(mix(float2(1.0, 0.0), float2(1.0, -0.4), live));
    float off = dot(p - sun, float2(-along.y, along.x)) / size.y;
    float streak = exp(-off * off * mix(110.0, 30.0, live)) * exp(-r2 * 0.6);

    // the light shows the foil: colour where it falls, little elsewhere
    float strength = 0.05 + 0.30 * glow + 0.08 * press;
    float3 col = band * strength;
    col += band * glint * (0.03 + 0.26 * glow);

    // guilloche: two families of fine wavy lines, as printed on cards
    float g1 = abs(sin((p.y + 9.0 * sin(p.x / 37.0)) / 4.0));
    float g2 = abs(sin((p.x * 0.6 - p.y + 11.0 * sin(p.y / 29.0)) / 4.5));
    float lines = smoothstep(0.93, 1.0, max(g1, g2));
    col += band * lines * (0.025 + 0.10 * glow);

    col += hot * (0.26 + 0.10 * press);
    col += mix(float3(1.0, 0.97, 0.90), band, 0.3) * streak * 0.28;

    col = clamp(col, 0.0, 1.0);
    return half4(half3(col), max(col.r, max(col.g, col.b)));
}
"""

private const val MetalShader = """
uniform float2 size;
uniform float2 tilt;
uniform float2 sun;
uniform float corner;
uniform float dp;
uniform float live;
uniform float cut;
uniform float3 c0;
uniform float3 c1;
uniform float3 c2;
uniform float3 c3;
uniform float3 c4;
uniform float3 c5;

float hash(float2 p) { return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453); }

float noise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 u = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), u.x),
               mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), u.x), u.y);
}

// from shadow to the white-hot glint, through the metal's own steps
float3 ramp(float l) {
    if (l < 0.25) return mix(c0, c1, l / 0.25);
    if (l < 0.50) return mix(c1, c2, (l - 0.25) / 0.25);
    if (l < 0.70) return mix(c2, c3, (l - 0.50) / 0.20);
    if (l < 0.85) return mix(c3, c4, (l - 0.70) / 0.15);
    return mix(c4, c5, clamp((l - 0.85) / 0.2, 0.0, 1.0));
}

float box(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

// the engraving: overlapping rounds, each cut as a few concentric rings with short bridges
// across the band between two of them; later rounds lie over earlier ones, so most show as
// arcs. Staggered rows, each round nudged and sized a little by chance, so it reads as drawn,
// not tiled. Returns the distance to the nearest cut, in pattern units.
float rings(float2 p) {
    float row0 = floor(p.y * 2.0);
    float top = -1e9;
    float best = 1e9;
    for (int j = -2; j <= 2; j++) {
        for (int i = -1; i <= 1; i++) {
            float row = row0 + float(j);
            float col = floor(p.x) + float(i);
            float2 id = float2(col, row);
            float2 ctr = float2(col + 0.5 * mod(row, 2.0), row * 0.5)
                + (float2(hash(id), hash(id + 7.3)) - 0.5) * 0.22;
            float rad = 0.62 + 0.14 * hash(id + 3.1);
            float2 v = p - ctr;
            float r = length(v);
            float order = row + 0.9 * hash(id + 11.7);
            if (r < rad && order > top) {
                top = order;
                float d = abs(r - rad);
                d = min(d, abs(r - rad * 0.70));
                d = min(d, abs(r - rad * 0.42));
                // the bridges: short spokes across the band between the inner rings
                float a = atan(v.y, v.x) + hash(id + 5.5) * 6.2831;
                float step = 6.2831 / 5.0;
                float s = a - step * floor(a / step + 0.5);
                if (r > rad * 0.42 && r < rad * 0.70) d = min(d, r * abs(sin(s)));
                best = d;
            }
        }
    }
    return best;
}

// rows of overlapping scales, each a few arcs, the row below lying over the one above
float scales(float2 p) {
    float row0 = floor(p.y * 4.0);
    float top = -1e9;
    float best = 1e9;
    for (int j = -3; j <= 2; j++) {
        for (int i = -1; i <= 1; i++) {
            float row = row0 + float(j);
            float2 ctr = float2(floor(p.x) + float(i) + 0.5 * mod(row, 2.0), row * 0.25 + 0.5);
            float r = length(p - ctr);
            if (r < 0.5 && row > top) {
                top = row;
                float d = min(abs(r - 0.49), abs(r - 0.36));
                best = min(d, abs(r - 0.23));
            }
        }
    }
    return best;
}

// long waves, one under another
float waves(float2 p) {
    float y = p.y * 3.4 + 0.42 * sin(p.x * 2.6) + 0.16 * sin(p.x * 5.3 + p.y * 2.0);
    return abs(fract(y) - 0.5) / 3.4;
}

half4 main(float2 p) {
    float2 uv = p / size;
    float2 c = p - size * 0.5;

    // a satin sheet: a little brighter toward the top left, with only the finest grain
    float l = 0.62 - 0.12 * (uv.x * 0.4 + uv.y * 0.8);
    l += (noise(p * 0.35) - 0.5) * 0.015;

    // the room reflected: broad soft bands that slide as the card tilts
    float e = uv.x * 1.0 + uv.y * 0.5 + tilt.x * 0.7 + tilt.y * 0.4;
    float band = 0.5 + 0.5 * sin(e * 5.0);
    l += 0.13 * sin(e * 5.0) + 0.06 * sin(e * 11.0 + 1.3);

    // the light: a soft glow where it falls
    float2 q = (p - sun) / float2(size.x * 0.16, size.y * 0.30);
    float2 q2 = (p - sun) / float2(size.x * 0.40, size.y * 0.75);
    float near = exp(-dot(q2, q2));
    l += 0.28 * exp(-dot(q, q)) + 0.10 * near;

    // the engraving: faint cuts while the card is still; as it turns, the cuts the light
    // passes over flare bright, with glints along them
    float unit = 44.0 * dp;
    float2 at = p / unit + float2(0.37, 0.21);
    float ld = (cut < 0.5 ? rings(at) : cut < 1.5 ? scales(at * 0.56) / 0.56 : cut < 2.5 ? waves(at * 0.5) / 0.5 : 1.0) * unit;
    float line = 1.0 - smoothstep(0.45 * dp, 1.15 * dp, ld);
    float wide = 1.0 - smoothstep(0.0, 2.4 * dp, ld);
    float turn = clamp(live, 0.0, 1.0);
    l += line * (-0.05 + (0.78 * near + 0.18 * band) * turn);
    float sparkle = pow(noise(p / (4.0 * dp) + tilt * float2(7.0, 5.0)), 12.0);
    l += wide * sparkle * 3.0 * near * turn;

    // the bevelled rim: lit on the light's side, shaded on the other
    float edge = -box(c, size * 0.5, corner);
    float bevel = 1.0 - smoothstep(0.0, 4.0 * dp, edge);
    float2 n = normalize(c + float2(0.001, 0.0));
    float facing = dot(n, normalize(sun - size * 0.5 + float2(0.001, 0.0)));
    l += bevel * (0.28 * facing - 0.06);

    // an inset hairline, cut, with its lower lip catching light
    float hair = 1.0 - smoothstep(0.0, 0.9 * dp, abs(edge - 9.0 * dp));
    float lip = 1.0 - smoothstep(0.0, 0.9 * dp, abs(edge - 10.2 * dp));
    l += -0.16 * hair + 0.08 * lip;

    return half4(half3(ramp(l)), 1.0);
}
"""

private const val SunShader = """
uniform float2 sun;
uniform float2 card;
uniform float corner;
uniform float dp;
uniform float k;
uniform float rot;
uniform float phase;
uniform float outside;

float box(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

// fine, uneven rays: several angular frequencies (whole numbers, so they meet round the circle)
float rays(float a) {
    return pow(0.5 + 0.5 * cos(a * 7.0 + 1.0), 22.0)
         + 0.8 * pow(0.5 + 0.5 * cos(a * 11.0 + 2.3 + phase), 30.0)
         + 0.6 * pow(0.5 + 0.5 * cos(a * 17.0 + 0.7 - phase), 46.0)
         + 0.45 * pow(0.5 + 0.5 * cos(a * 29.0 + 4.1), 70.0);
}

// the burst at a distance scaled by s (a little apart per colour: the lens's aberration)
float burst(float2 d, float s) {
    float r = length(d) / dp * s;
    float a = atan(d.y, d.x) + rot;
    float len = 12.0 + 22.0 * (0.5 + 0.5 * sin(a * 5.0 + 1.7));
    float ray = rays(a) * exp(-r / len) * smoothstep(1.5, 5.0, r);
    float core = 0.9 * exp(-r * r / 14.0) + 0.30 * exp(-r / 7.0) + 0.06 * exp(-r / 30.0);
    return core + ray * 0.75;
}

half4 main(float2 p) {
    float2 d = p - sun;
    float3 c = float3(burst(d, 0.95), burst(d, 1.0), burst(d, 1.06));

    // a rainbow streak thrown off away from the card, as a camera lens does
    float r = length(d) / dp;
    float a = atan(d.y, d.x);
    float toward = max(cos(a + 1.95), 0.0);
    float arc = exp(-pow((r - 34.0) / 6.0, 2.0)) * pow(toward, 16.0);
    float3 spectrum = 0.5 + 0.5 * cos(6.2831 * ((r - 34.0) / 13.0 + float3(0.0, 0.33, 0.67)));
    c += spectrum * arc * 0.22;

    // the card hides the sun: on it, only what spills past its edge
    float e = box(p - card * 0.5, card * 0.5, corner);
    float inside = 1.0 - smoothstep(-2.0 * dp, 0.5 * dp, e);
    c *= mix(1.0, 0.35, inside * (1.0 - exp(-r / 16.0)));

    // the light wrapping round the edges from behind: a line hugging the rim, a glow just outside
    float near = exp(-length(d) / (card.x * 0.22));
    float rim = exp(-abs(e) / (0.8 * dp)) * (0.05 + 0.7 * near);
    float halo = (e > 0.0 ? exp(-e / (5.0 * dp)) : 0.0) * (0.02 + 0.3 * near);
    c += float3(1.0, 0.97, 0.92) * (rim * 0.7 + halo * 0.4);

    // past the card's edge, against the page: on a dark page much softer, as a white page hides it
    c *= mix(outside, 1.0, 1.0 - smoothstep(-1.0 * dp, 3.0 * dp, e));
    c = clamp(c * k * 0.85, 0.0, 1.0);
    return half4(half3(c), max(c.r, max(c.g, c.b)));
}
"""
