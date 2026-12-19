package app.dac.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dac.R
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// =======================================================================================
// What the desk is made of: paper with a grain you feel more than see, the light on its edge
// and the shade where one sheet rests on another; the type a till prints in; an ink stamp; and
// the one key you press to add something.
// =======================================================================================

// ---------- grain ----------

private const val GrainTile = 160

/** One value per pixel, about -1..1, that repeats without a seam: specks, soft mottling and a few fibres. */
private fun grainField(seed: Long): FloatArray {
    val n = GrainTile
    val rnd = Random(seed)
    val fine = FloatArray(n * n) { rnd.nextGaussian().toFloat() }
    fun at(x: Int, y: Int) = fine[Math.floorMod(y, n) * n + Math.floorMod(x, n)]
    val out = FloatArray(n * n) { i ->
        val x = i % n
        val y = i / n
        var soft = 0f
        for (dy in -2..2) for (dx in -2..2) soft += at(x + dx, y + dy)
        0.30f * fine[i] + 0.11f * soft
    }
    repeat(46) {
        var x = rnd.nextFloat() * n
        var y = rnd.nextFloat() * n
        var a = rnd.nextFloat() * 6.283f
        val bend = (rnd.nextFloat() - 0.5f) * 0.12f
        val tone = if (rnd.nextBoolean()) 0.8f else -0.8f
        repeat(8 + rnd.nextInt(16)) {
            out[Math.floorMod(y.toInt(), n) * n + Math.floorMod(x.toInt(), n)] += tone
            x += cos(a); y += sin(a); a += bend
        }
    }
    return out
}

private fun tileOf(pixel: (Float) -> Int, seed: Long): ShaderBrush {
    val px = grainField(seed)
    val b = Bitmap.createBitmap(GrainTile, GrainTile, Bitmap.Config.ARGB_8888)
    b.setPixels(IntArray(px.size) { pixel(px[it]) }, 0, GrainTile, 0, 0, GrainTile, GrainTile)
    return ShaderBrush(ImageShader(b.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
}

/** Light and dark specks, a few parts in a hundred strong at most. */
private val Grain: ShaderBrush by lazy {
    tileOf({ v -> ((abs(v) * 6.5f).roundToInt().coerceAtMost(13) shl 24) or if (v > 0) 0xFFFFFF else 0x000000 }, 7)
}

/** Where a stamp's ink didn't take: mostly solid, with pinholes and thin patches. */
private val Pinholes: ShaderBrush by lazy {
    tileOf({ v -> ((((v - 0.35f) * 300f).toInt()).coerceIn(14, 235) shl 24) }, 23)
}

/** Paper's grain over whatever is drawn so far. [drift]: how far the paper has moved, so the grain goes with it. */
fun DrawScope.grain(drift: Float = 0f, strength: Float = 1f) {
    val d = Math.floorMod(drift.toInt(), GrainTile).toFloat()
    translate(0f, d) { drawRect(Grain, Offset(0f, -d), Size(size.width, size.height), alpha = strength) }
}

/** Grain on a sheet, under what's written on it. */
fun Modifier.grained(strength: Float = 1f): Modifier = drawBehind { grain(strength = strength) }

// ---------- edges ----------

/**
 * The shade [path] throws on the sheet it rests on: tight and dark right at the edge, where the
 * two touch, and gone a finger's width out. Drawn before the sheet itself, which hides the rest.
 */
fun DrawScope.contactShadow(path: Path, strength: Float = 1f) {
    translate(0f, -0.5.dp.toPx()) {
        for (i in ContactSteps.indices step 2) drawPath(path, Color.Black.copy(alpha = ContactSteps[i + 1] * strength), style = Stroke(ContactSteps[i].dp.toPx()))
    }
}

/** Width (dp) and darkness of each pass; only the outer half of a stroke shows. */
private val ContactSteps = floatArrayOf(18f, 0.018f, 12.5f, 0.024f, 8f, 0.034f, 4.5f, 0.055f, 2f, 0.12f)

/** Light caught along a sheet's top edge, gone by [reach] down its sides. */
fun DrawScope.edgeLight(path: Path, light: Color, reach: Dp = 46.dp, width: Dp = 1.6.dp) =
    drawPath(path, Brush.verticalGradient(listOf(light, light.copy(alpha = light.alpha * 0.18f)), 0f, reach.toPx()), style = Stroke(width.toPx()))

// ---------- print ----------

/** What a till prints in: every figure the same width. (ss04: plain zeros, so a row of them doesn't dazzle.) */
val Mono = FontFamily(Font(R.font.plexmono_medium, FontWeight.Medium), Font(R.font.plexmono_semibold, FontWeight.SemiBold))

/** An amount as printed. */
fun printed(size: Int, bold: Boolean = true) =
    TextStyle(fontFamily = Mono, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Medium, fontSize = size.sp, lineHeight = (size * 1.35f).sp, letterSpacing = (-0.2).sp, fontFeatureSettings = "ss04")

/** The small print around the amounts. */
val SmallPrint = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp, letterSpacing = 0.5.sp, fontFeatureSettings = "ss04")

// ---------- the stamp ----------

/**
 * A rubber stamp brought down once when it appears: it comes in fast and large, hits, and the
 * ink stays, a little uneven. Felt as it lands.
 */
@Composable
fun InkStamp(word: String, ink: Color, modifier: Modifier = Modifier, landed: () -> Unit = {}) {
    val t = remember { Animatable(0f) }
    val give = remember { Animatable(0f) }
    val haptics = rememberHaptics()
    LaunchedEffect(Unit) {
        t.animateTo(1f, tween(190, easing = FastOutLinearInEasing))
        haptics.heavy()
        landed()
        give.snapTo(1f)
        give.animateTo(0f, spring(dampingRatio = 0.38f, stiffness = 900f))
    }
    Box(
        modifier
            .graphicsLayer {
                val s = 2.5f - 1.5f * t.value - 0.07f * give.value
                scaleX = s; scaleY = s
                alpha = (t.value * 1.4f).coerceAtMost(1f) * 0.92f
                rotationZ = -9f - 7f * (1f - t.value)
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .drawWithContent {
                drawContent()
                // (the pinholes are part of the ink, not of what's under it)
                drawRect(Pinholes, blendMode = BlendMode.DstOut)
            }
            .border(2.6.dp, ink, RoundedCornerShape(7.dp))
            .padding(3.6.dp)
            .border(1.dp, ink, RoundedCornerShape(4.dp))
            .padding(horizontal = 11.dp, vertical = 2.dp),
    ) {
        Text(word, style = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.ExtraBold, fontSize = 23.sp, lineHeight = 29.sp, letterSpacing = 3.2.sp), color = ink, maxLines = 1, softWrap = false)
    }
}

// ---------- the key ----------

private val KeyTravel = 7.dp
private val KeyFace = 54.dp
private val KeyRound = 17.dp

/**
 * The one thing a screen is for, as a key: a cap standing on its own side wall, which goes all
 * the way down under a finger, clicks at the bottom and springs back. It always makes the full
 * trip, however quick the tap.
 */
@Composable
fun PhysicalKey(label: String, icon: ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = Palette
    val haptics = rememberHaptics()
    val src = remember { MutableInteractionSource() }
    val down = remember { Animatable(0f) }
    LaunchedEffect(src) {
        src.interactions.collect { i ->
            // (taken one after the other, so letting go early waits for the bottom; the way up
            // doesn't hold up the next press, and sets off at once: started a moment later it would
            // take that press's place, and the key would answer no more)
            if (i is PressInteraction.Press) { down.animateTo(1f, tween(55)); haptics.keyDown() }
            else if (i is PressInteraction.Release || i is PressInteraction.Cancel) {
                haptics.keyUp()
                launch(start = CoroutineStart.UNDISPATCHED) { down.animateTo(0f, spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMedium)) }
            }
        }
    }
    val face = p.brandFill
    val lit = remember(face) { lerp(face, Color.White, 0.13f) }
    val low = remember(face) { lerp(face, Color.Black, 0.05f) }
    val wall = remember(face) { lerp(face, Color.Black, 0.38f) }
    val well = if (p.dark) Color.Black else p.ink
    Box(
        modifier
            .drawBehind {
                val k = down.value.coerceIn(-0.4f, 1f)
                val travel = KeyTravel.toPx()
                val r = CornerRadius(KeyRound.toPx())
                val cap = Size(size.width, size.height - travel)
                // its shade on the paper: wide while it stands, tight when it's down
                for (i in 4 downTo 1) {
                    val out = i * (2.6f - 1.5f * k).dp.toPx()
                    drawRoundRect(well.copy(alpha = 0.055f), Offset(-out * 0.6f, travel + out * 0.35f), Size(size.width + out * 1.2f, cap.height + out * 0.65f), CornerRadius(r.x + out))
                }
                // the wall it stands on, then the cap
                drawRoundRect(wall, Offset(0f, travel), cap, r)
                val y = travel * 0.86f * k
                drawRoundRect(wall, Offset(0f, y + (travel - y) / 2), cap, r)
                drawRoundRect(Brush.verticalGradient(listOf(lit, low), y, y + cap.height), Offset(0f, y), cap, r)
                val w = 1.3.dp.toPx()
                drawRoundRect(
                    Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.04f)), y, y + cap.height * 0.6f),
                    Offset(w / 2, y + w / 2), Size(cap.width - w, cap.height - w), CornerRadius(r.x - w / 2), style = Stroke(w),
                )
            }
            .clickable(src, null, role = Role.Button, onClickLabel = label, onClick = onClick)
            .padding(bottom = KeyTravel),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.heightIn(min = KeyFace).graphicsLayer { translationY = KeyTravel.toPx() * 0.86f * down.value.coerceIn(-0.4f, 1f) }.padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            Icon(icon, null, tint = p.onBrand, modifier = Modifier.size(21.dp))
            Spacer(Modifier.width(9.dp))
            Text(label, style = MaterialTheme.typography.titleMedium, color = p.onBrand, maxLines = 1, softWrap = false)
        }
    }
}
