package app.dac.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.core.view.WindowCompat
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

// The story is drawn in the brand colours on every theme, like the logo.
private val Navy = Color(0xFF0D2149)
private val Deep = Color(0xFF081633)
private val Emerald = Color(0xFF00875A)
private val Glow = Color(0xFF00A86B)
private val Mint = Color(0xFF34D399)
private val Sun = Color(0xFFF5C451)
private val Sky = Color(0xFF7CC4FF)
private val White = Color.White

/** How long each chapter stays up before the next one, unless you hold it. */
private const val SECONDS = 6f

private class Friend(val name: String, val color: Color)

private val Raj = Friend("Raj", Mint)
private val Sam = Friend("Sam", Sun)
private val Mia = Friend("Mia", Sky)

private class Chapter(
    val kicker: String,
    val title: String,
    val body: String,
    /** The plugin this chapter needs, picked on the next screen. */
    val addOn: String? = null,
    val art: @Composable (t: Float) -> Unit,
)

private val chapters = listOf(
    Chapter("Friday", "Meet Raj, Sam\nand Mia.", "Three friends, one weekend away, and a pile of small bills nobody wants to keep track of.") { FriendsArt(it) },
    Chapter("Friday, 9 pm", "Dinner comes\nto ₹2,340.", "Raj pays and adds it. Checksum splits it three ways, down to the paisa.") { DinnerArt(it) },
    Chapter("Saturday, 1 pm", "A long bill?\nScan it.", "The phone reads the items, tax and total on its own. Nothing is sent away to be read.", "Receipt scanner") { ScanArt(it) },
    Chapter("Saturday, 1 pm", "Mia only had\nthe soup.", "Split by item, so everyone pays for what they had. Tax is shared out fairly too.") { ItemsArt(it) },
    Chapter("Saturday, 4 pm", "Sam doesn't have\nthe app. Fine.", "Add Sam anyway. Raj keeps Sam's share, and hands it all over when Sam joins.") { GhostStoryArt(it) },
    Chapter("Sunday, 11 am", "No signal on\nthe beach.", "Phones sync with each other over Wi-Fi, Bluetooth or a QR code. No internet needed.") { SyncStoryArt(it) },
    Chapter("Sunday, 6 pm", "Time to\nsettle up.", "Checksum works out who pays whom. Pay in cash, or straight from your UPI app.", "UPI payments") { SettleArt(it) },
    Chapter("Monday", "And nobody else\nsaw a thing.", "No accounts, no servers, no ads. Your money stays on your phones, and only there.") { PrivateArt(it) },
)

/** Where the backdrop's glow sits on each chapter, so the light drifts as the story moves on. */
private val glows = listOf(
    Offset(0.2f, 0.15f), Offset(0.8f, 0.25f), Offset(0.3f, 0.35f), Offset(0.75f, 0.2f),
    Offset(0.25f, 0.3f), Offset(0.7f, 0.4f), Offset(0.5f, 0.2f), Offset(0.5f, 0.32f),
)

/**
 * First run, part one: a short story told in full-screen chapters, like a status update.
 * Each chapter fills its bar at the top and moves on by itself. Tap the right side for the
 * next one, the left side to go back, and hold anywhere to pause. With animations turned
 * off in system settings nothing moves on by itself; taps still work.
 */
@Composable
fun StoryIntro(index: Int, onIndex: (Int) -> Unit, finish: () -> Unit) {
    val ctx = LocalContext.current
    val haptics = rememberHaptics()
    val calm = remember {
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
    var elapsed by remember { mutableFloatStateOf(0f) }
    var held by remember { mutableStateOf(false) }
    val last = index == chapters.lastIndex
    // The gesture handler outlives recompositions (and the compiler keeps the functions below
    // across them), so they read the chapter from state rather than capturing [index].
    val now by rememberUpdatedState(index)
    val move by rememberUpdatedState(onIndex)
    val end by rememberUpdatedState(finish)
    fun go(i: Int, felt: Boolean = true) {
        if (i == now || i !in chapters.indices) return
        elapsed = 0f
        if (felt) haptics.tick()
        move(i)
    }
    fun forward() {
        if (now == chapters.lastIndex) { haptics.confirm(); end() } else go(now + 1)
    }
    fun back() {
        if (now == 0) elapsed = 0f else go(now - 1)
    }

    BackHandler(enabled = index > 0) { back() }
    LightBarIcons()

    // The clock for this chapter. It counts frames itself rather than using an animation, so
    // the system animation speed can't make chapters flash past.
    LaunchedEffect(index, held) {
        if (held) return@LaunchedEffect
        if (calm) { elapsed = SECONDS; return@LaunchedEffect }
        var then = withFrameNanos { it }
        while (elapsed < SECONDS) {
            val now = withFrameNanos { it }
            // (a long gap is time spent away from the app, not time spent looking at this)
            elapsed = (elapsed + ((now - then) / 1e9f).coerceAtMost(0.1f)).coerceAtMost(SECONDS)
            then = now
        }
        if (!last) go(index + 1, felt = false)
    }

    val glow by animateOffsetAsState(glows[index % glows.size], tween(1400), label = "glow")
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(0f to Emerald, 0.55f to Navy, 1f to Deep)),
    ) {
        // a phone on its side has no room for the words under the picture, so they go next to it
        val low = maxHeight < 560.dp
        val side = low && maxWidth >= 520.dp
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width * glow.x, size.height * glow.y)
            drawCircle(Brush.radialGradient(listOf(Glow.copy(alpha = 0.45f), Color.Transparent), c, size.minDimension * 0.7f), size.minDimension * 0.7f, c)
        }
        // Taps and holds land here, under the buttons.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(rtl) {
                    detectTapGestures(
                        onPress = { held = true; tryAwaitRelease(); held = false },
                        onLongPress = { },
                        onTap = { o -> if ((o.x < size.width * 0.3f) != rtl) back() else forward() },
                    )
                }
                .semantics {
                    contentDescription = chapters[index].title.replace("\n", " ") + ". " + chapters[index].body
                    onClick(label = if (last) "Get started" else "Next part") { forward(); true }
                    customActions = listOf(CustomAccessibilityAction("Previous part") { back(); true })
                },
        )
        val picture: @Composable (Modifier) -> Unit = { m ->
            Box(m, contentAlignment = Alignment.Center) {
                AnimatedContent(
                    index,
                    transitionSpec = { fadeIn(tween(420, delayMillis = 120)) togetherWith fadeOut(tween(200)) },
                    label = "art",
                ) { i ->
                    Box(Modifier.shrunk(300.dp, 280.dp), contentAlignment = Alignment.Center) {
                        chapters[i].art(if (i == index) elapsed else SECONDS)
                    }
                }
            }
        }
        val words: @Composable () -> Unit = {
            AnimatedContent(
                index,
                transitionSpec = {
                    val up = targetState > initialState
                    (slideInVertically(tween(420)) { if (up) it / 4 else -it / 4 } + fadeIn(tween(420))) togetherWith
                        (slideOutVertically(tween(220)) { if (up) -it / 6 else it / 6 } + fadeOut(tween(220)))
                },
                label = "words",
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            ) { i ->
                val ch = chapters[i]
                Column(Modifier.fillMaxWidth()) {
                    Text(ch.kicker.uppercase(), color = Mint, style = MaterialTheme.typography.labelLarge, letterSpacing = 1.5.sp)
                    Spacer(Modifier.height(if (low) 4.dp else 8.dp))
                    Text(ch.title, color = White, style = if (low) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displaySmall)
                    Spacer(Modifier.height(if (low) 6.dp else 10.dp))
                    Text(ch.body, color = White.copy(alpha = 0.82f), style = MaterialTheme.typography.bodyLarge)
                    if (ch.addOn != null) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "${ch.addOn}: an add-on you can pick next",
                            color = White, style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, White.copy(alpha = 0.35f), RoundedCornerShape(50))
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
        val foot: @Composable () -> Unit = {
            Box(Modifier.fillMaxWidth().height(if (low) 64.dp else 96.dp), contentAlignment = if (side) Alignment.CenterStart else Alignment.Center) {
                when {
                    last -> Text(
                        "Your turn", color = Navy, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(50)).background(White)
                            .bouncyClick { haptics.confirm(); finish() }.padding(vertical = if (low) 12.dp else 16.dp),
                    )
                    index == 0 -> Text("Tap for the next part. Hold to pause.", color = White.copy(alpha = 0.6f), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(10.dp))
            Bars(index, elapsed / SECONDS)
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Checksum", color = White, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Spacer(Modifier.weight(1f))
                if (held) Text("Paused", color = White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(end = 8.dp))
                if (!last) {
                    Text(
                        "Skip", color = White, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(White.copy(alpha = 0.14f))
                            .bouncyClick { finish() }.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            if (side) {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    picture(Modifier.weight(0.9f).fillMaxHeight().padding(bottom = 12.dp))
                    Column(Modifier.weight(1.1f)) { words(); foot() }
                }
            } else {
                picture(Modifier.weight(1f).fillMaxWidth())
                words()
                foot()
            }
        }
    }
}

/**
 * Lays a picture out at its own size, then shrinks the whole of it to the room there is. Given
 * less room to lay itself out in, its parts would slide over each other.
 */
private fun Modifier.shrunk(width: Dp, height: Dp) = layout { picture, room ->
    val w = width.roundToPx()
    val h = height.roundToPx()
    val placed = picture.measure(Constraints.fixed(w, h))
    val k = minOf(1f, if (room.hasBoundedWidth) room.maxWidth / w.toFloat() else 1f, if (room.hasBoundedHeight) room.maxHeight / h.toFloat() else 1f)
    layout((w * k).roundToInt(), (h * k).roundToInt()) {
        placed.placeWithLayer(0, 0) { scaleX = k; scaleY = k; transformOrigin = TransformOrigin(0f, 0f) }
    }
}

/** The bars at the top: done ones full, the current one filling. */
@Composable
private fun Bars(index: Int, fill: Float) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        chapters.indices.forEach { i ->
            val f = when { i < index -> 1f; i == index -> fill.coerceIn(0f, 1f); else -> 0f }
            Box(Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(50)).background(White.copy(alpha = 0.28f))) {
                Box(Modifier.fillMaxWidth(f).height(3.dp).background(White))
            }
        }
    }
}

/** Light status and navigation bar icons over the dark story, put back as they were after. */
@Composable
private fun LightBarIcons() {
    val view = LocalView.current
    val dark = Palette.dark
    DisposableEffect(view, dark) {
        val ctl = view.context.activity()?.window?.let { WindowCompat.getInsetsController(it, view) }
        ctl?.isAppearanceLightStatusBars = false
        ctl?.isAppearanceLightNavigationBars = false
        onDispose {
            ctl?.isAppearanceLightStatusBars = !dark
            ctl?.isAppearanceLightNavigationBars = !dark
        }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

// ---- timing helpers: everything below is drawn from the chapter's own clock, t seconds ----

/** 0 before [start], 1 after [start] + [dur], eased in between. */
private fun phase(t: Float, start: Float, dur: Float): Float {
    val x = ((t - start) / dur).coerceIn(0f, 1f)
    return 1f - (1f - x).pow(3)
}

/** Like [phase] but overshoots a little before settling, for things that pop in. */
private fun pop(t: Float, start: Float, dur: Float = 0.5f): Float {
    val x = ((t - start) / dur).coerceIn(0f, 1f) - 1f
    return 1f + 2.70158f * x * x * x + 1.70158f * x * x
}

private fun lerp(a: Float, b: Float, f: Float) = a + (b - a) * f

private fun Modifier.popIn(p: Float) = graphicsLayer { scaleX = p; scaleY = p; alpha = p.coerceIn(0f, 1f) }

/** A friend's face: a filled circle with their initial, or a dashed outline while they don't have the app. */
@Composable
private fun Face(f: Friend, size: Dp, ghost: Float = 0f) {
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = this.size.minDimension / 2
            drawCircle(f.color.copy(alpha = lerp(1f, 0.16f, ghost)), r)
            if (ghost > 0f) {
                val w = 2.dp.toPx()
                drawCircle(
                    White.copy(alpha = 0.9f * ghost), r - w / 2,
                    style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))),
                )
            }
        }
        Text(
            f.name.take(1), color = if (ghost > 0.5f) White else Navy,
            fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = with(LocalDensity.current) { (size * 0.42f).toSp() },
        )
    }
}

@Composable
private fun StoryPill(text: String, bg: Color = Mint, fg: Color = Navy, modifier: Modifier = Modifier) {
    Text(
        text, color = fg, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge,
        modifier = modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** Box scope helper: place a child with its centre at (x, y) dp from the box's centre. */
private fun Modifier.at(x: Float, y: Float) = offset(x.dp, y.dp)

// ---- the pictures, one per chapter ----

@Composable
private fun FriendsArt(t: Float) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(Raj, Sam, Mia).forEachIndexed { i, f ->
            val bob = sin((t * 0.8f + i / 3f) * 2 * PI).toFloat() * 6f
            Column(Modifier.offset(y = bob.dp).popIn(pop(t, 0.2f + i * 0.35f)), horizontalAlignment = Alignment.CenterHorizontally) {
                Face(f, if (i == 1) 96.dp else 78.dp)
                Spacer(Modifier.height(10.dp))
                Text(f.name, color = White, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/** The bill's total breaks into three equal shares that drop to each friend. */
@Composable
private fun DinnerArt(t: Float) {
    val s = phase(t, 1.0f, 1.1f)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            "₹2,340", color = White, style = MaterialTheme.typography.displayMedium, fontFamily = Display,
            modifier = Modifier.at(0f, -86f).popIn(pop(t, 0.1f)).graphicsLayer { alpha = 1f - s * 0.75f },
        )
        listOf(Raj, Sam, Mia).forEachIndexed { i, f ->
            val x = (i - 1) * 92f
            StoryPill("₹780", modifier = Modifier.at(lerp(0f, x, s), lerp(-80f, 14f, s)).graphicsLayer { alpha = s })
            Box(Modifier.at(x, 88f).popIn(pop(t, 0.15f + i * 0.1f))) { Face(f, 58.dp) }
        }
        Text(
            "Even split, nothing left over", color = Mint, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.at(0f, 136f).graphicsLayer { alpha = phase(t, 2.6f, 0.6f) },
        )
    }
}

/** A receipt with a scan line running down it, each row turning green as it is read. */
@Composable
private fun ScanArt(t: Float) {
    val sweep = phase(t, 0.5f, 2.6f)
    val rows = listOf(0.55f, 0.75f, 0.45f, 0.65f, 0.5f, 0.7f)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(170.dp, 240.dp)) {
            val w = size.width
            val h = size.height
            // paper with a torn bottom edge
            val paper = Path().apply {
                moveTo(0f, 0f); lineTo(w, 0f); lineTo(w, h - 10.dp.toPx())
                val teeth = 9
                for (k in teeth downTo 1) {
                    val x = w * (k - 0.5f) / teeth
                    lineTo(x, h); lineTo(w * (k - 1) / teeth, h - 10.dp.toPx())
                }
                close()
            }
            drawPath(paper, White)
            val top = 46.dp.toPx()
            val gap = 24.dp.toPx()
            drawRoundRect(Navy.copy(alpha = 0.85f), Offset(w * 0.25f, 16.dp.toPx()), Size(w * 0.5f, 10.dp.toPx()), CornerRadius(5.dp.toPx()))
            val y = top - 12.dp.toPx() + sweep * (gap * rows.size + 8.dp.toPx())
            rows.forEachIndexed { k, len ->
                val ry = top + k * gap
                val read = y > ry + 4.dp.toPx()
                val c = if (read) Emerald else Navy.copy(alpha = 0.22f)
                drawRoundRect(c, Offset(14.dp.toPx(), ry), Size((w * 0.62f) * len, 8.dp.toPx()), CornerRadius(4.dp.toPx()))
                drawRoundRect(c, Offset(w - 46.dp.toPx(), ry), Size(32.dp.toPx(), 8.dp.toPx()), CornerRadius(4.dp.toPx()))
            }
            if (sweep in 0.001f..0.999f) {
                drawRect(Brush.verticalGradient(listOf(Color.Transparent, Glow.copy(alpha = 0.35f)), y - 28.dp.toPx(), y), Offset(0f, y - 28.dp.toPx()), Size(w, 28.dp.toPx()))
                drawLine(Glow, Offset(-8.dp.toPx(), y), Offset(w + 8.dp.toPx(), y), 3.dp.toPx(), StrokeCap.Round)
            }
        }
        StoryPill("6 items read", modifier = Modifier.at(64f, 112f).popIn(pop(t, 3.3f)))
    }
}

/** Three lines of the bill, each picking up the faces of the people who had it. */
@Composable
private fun ItemsArt(t: Float) {
    val lines = listOf(
        Triple("Paneer thali", "₹420", listOf(Raj, Sam)),
        Triple("Tomato soup", "₹180", listOf(Mia)),
        Triple("Lassi x3", "₹240", listOf(Raj, Sam, Mia)),
    )
    Column(Modifier.widthIn(max = 300.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        lines.forEachIndexed { k, (item, price, who) ->
            val mine = who == listOf(Mia)
            val lit = mine && t > 2.6f
            Row(
                Modifier.fillMaxWidth().popIn(pop(t, 0.1f + k * 0.2f)).clip(RoundedCornerShape(18.dp))
                    .background(White.copy(alpha = if (lit) 0.18f else 0.1f))
                    .border(1.5.dp, if (lit) Mint else Color.Transparent, RoundedCornerShape(18.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(item, color = White, style = MaterialTheme.typography.titleSmall)
                    Text(price, color = White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                    who.forEachIndexed { j, f -> Box(Modifier.popIn(pop(t, 0.9f + k * 0.45f + j * 0.12f))) { Face(f, 30.dp) } }
                }
            }
        }
    }
}

/** Sam as a dashed outline, until Sam gets the app and fills in. */
@Composable
private fun GhostStoryArt(t: Float) {
    val joined = phase(t, 3.4f, 0.7f)
    val bob = sin(t * 1.6f).toFloat() * 6f * (1f - joined)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.offset(y = bob.dp).popIn(pop(t, 0.1f) * (1f + 0.08f * sin(joined * PI).toFloat()))) {
            Face(Sam, 120.dp, ghost = 1f - joined)
        }
        Spacer(Modifier.height(18.dp))
        Box(contentAlignment = Alignment.Center) {
            StoryPill("Not on the app yet", bg = White.copy(alpha = 0.14f), fg = White, modifier = Modifier.graphicsLayer { alpha = phase(t, 0.6f, 0.4f) * (1f - joined) })
            StoryPill("Joined, with every expense", modifier = Modifier.popIn(if (joined > 0f) pop(t, 3.6f) else 0f))
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Face(Raj, 40.dp)
            Text("keeps Sam's share till then", color = White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Two phones passing little packets back and forth, no tower in sight. */
@Composable
private fun SyncStoryArt(t: Float) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(260.dp, 200.dp)) {
            val w = size.width * 0.24f
            val h = w * 1.85f
            val y = (size.height - h) / 2
            val left = Offset(size.width * 0.06f, y)
            val right = Offset(size.width * 0.94f - w, y)
            for (o in listOf(left, right)) {
                drawRoundRect(White, o, Size(w, h), CornerRadius(w * 0.2f), style = Stroke(3.5.dp.toPx()))
                drawRoundRect(White.copy(alpha = 0.5f), Offset(o.x + w * 0.35f, o.y + h - 10.dp.toPx()), Size(w * 0.3f, 3.dp.toPx()), CornerRadius(2.dp.toPx()))
            }
            val y0 = size.height / 2
            val x0 = left.x + w + 10.dp.toPx()
            val x1 = right.x - 10.dp.toPx()
            drawLine(White.copy(alpha = 0.3f), Offset(x0, y0), Offset(x1, y0), 2.5.dp.toPx(), StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(8f, 10f)))
            for (k in 0 until 3) {
                val p = (t / 1.6f + k / 3f) % 1f
                val x = if (k == 1) x1 - (x1 - x0) * p else x0 + (x1 - x0) * p
                val hop = sin(p * PI).toFloat() * 20.dp.toPx()
                drawCircle(Mint.copy(alpha = 0.35f + 0.65f * sin(p * PI).toFloat()), 7.dp.toPx(), Offset(x, y0 - hop))
            }
            // a crossed-out signal mark above, for "no internet"
            val c = Offset(size.width / 2, 22.dp.toPx())
            for (k in 1..3) {
                val r = k * 7.dp.toPx()
                drawArc(White.copy(alpha = 0.5f), 225f, 90f, false, Offset(c.x - r, c.y + 14.dp.toPx() - r), Size(r * 2, r * 2), style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
            }
            drawLine(Sun, Offset(c.x - 18.dp.toPx(), c.y - 10.dp.toPx()), Offset(c.x + 18.dp.toPx(), c.y + 14.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
        }
        Box(Modifier.at(-94f, 104f)) { Face(Raj, 36.dp) }
        Box(Modifier.at(94f, 104f)) { Face(Mia, 36.dp) }
    }
}

/** Two arrows into Raj with what each owes, then ticks once they've paid. */
@Composable
private fun SettleArt(t: Float) {
    val paid = phase(t, 3.4f, 0.5f)
    val spots = mapOf(Raj to Offset(0f, -80f), Sam to Offset(-96f, 70f), Mia to Offset(96f, 70f))
    val faceR = 32f
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val a1 = phase(t, 0.5f, 1.0f)
        val a2 = phase(t, 1.3f, 1.0f)
        Canvas(Modifier.size(300.dp, 280.dp)) {
            val c = Offset(size.width / 2, size.height / 2)
            fun arrow(from: Offset, to: Offset, f: Float) {
                if (f <= 0f) return
                val d = hypot(to.x - from.x, to.y - from.y)
                val ux = (to.x - from.x) / d
                val uy = (to.y - from.y) / d
                val gap = (faceR + 8f)
                val s = Offset(c.x + (from.x + ux * gap).dp.toPx(), c.y + (from.y + uy * gap).dp.toPx())
                val e0 = Offset(c.x + (to.x - ux * gap).dp.toPx(), c.y + (to.y - uy * gap).dp.toPx())
                val e = Offset(lerp(s.x, e0.x, f), lerp(s.y, e0.y, f))
                val col = if (paid > 0.5f) Mint else White
                drawLine(col, s, e, 3.dp.toPx(), StrokeCap.Round)
                val ang = atan2(uy, ux)
                val head = 10.dp.toPx()
                for (side in listOf(-1, 1)) {
                    val a = ang + PI.toFloat() + side * 0.5f
                    drawLine(col, e, Offset(e.x + cos(a) * head, e.y + sin(a) * head), 3.dp.toPx(), StrokeCap.Round)
                }
            }
            arrow(spots.getValue(Sam), spots.getValue(Raj), a1)
            arrow(spots.getValue(Mia), spots.getValue(Raj), a2)
        }
        spots.entries.forEachIndexed { i, (f, o) ->
            Column(Modifier.at(o.x, o.y + 10f).popIn(pop(t, 0.05f + i * 0.1f)), horizontalAlignment = Alignment.CenterHorizontally) {
                Box { Face(f, 64.dp); if (f != Raj) Tick(paid, Modifier.align(Alignment.TopEnd)) }
                Text(f.name, color = White, style = MaterialTheme.typography.labelLarge)
            }
        }
        StoryPill("₹1,020", bg = White, modifier = Modifier.at(-74f, -12f).popIn(if (a1 > 0.9f) pop(t, 1.4f) else 0f))
        StoryPill("₹640", bg = White, modifier = Modifier.at(74f, -12f).popIn(if (a2 > 0.9f) pop(t, 2.2f) else 0f))
    }
}

@Composable
private fun Tick(p: Float, modifier: Modifier) {
    if (p <= 0f) return
    Box(modifier.size(24.dp).popIn(p).clip(CircleShape).background(Emerald).border(2.dp, White, CircleShape), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(12.dp)) {
            val w = size.width
            drawLine(White, Offset(w * 0.1f, w * 0.55f), Offset(w * 0.4f, w * 0.82f), 2.dp.toPx(), StrokeCap.Round)
            drawLine(White, Offset(w * 0.4f, w * 0.82f), Offset(w * 0.92f, w * 0.2f), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

/** A phone holding a shield, with the three friends circling it, all inside. */
@Composable
private fun PrivateArt(t: Float) {
    val draw = phase(t, 0.3f, 1.2f)
    val tick = phase(t, 1.3f, 0.6f)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(260.dp)) {
            val c = Offset(size.width / 2, size.height / 2)
            val ring = size.minDimension * 0.44f
            drawCircle(White.copy(alpha = 0.18f), ring, c, style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()))))
            val pw = 84.dp.toPx()
            val ph = 150.dp.toPx()
            drawRoundRect(White, Offset(c.x - pw / 2, c.y - ph / 2), Size(pw, ph), CornerRadius(18.dp.toPx()), style = Stroke(3.5.dp.toPx()))
            // the shield, filling in from the bottom
            val sw = 50.dp.toPx()
            val sh = 60.dp.toPx()
            val top = c.y - sh / 2
            val shield = Path().apply {
                moveTo(c.x, top)
                lineTo(c.x + sw / 2, top + sh * 0.18f)
                lineTo(c.x + sw / 2, top + sh * 0.5f)
                quadraticTo(c.x + sw / 2, top + sh * 0.85f, c.x, top + sh)
                quadraticTo(c.x - sw / 2, top + sh * 0.85f, c.x - sw / 2, top + sh * 0.5f)
                lineTo(c.x - sw / 2, top + sh * 0.18f)
                close()
            }
            drawPath(shield, Emerald.copy(alpha = draw))
            drawPath(shield, Mint, style = Stroke(2.5.dp.toPx()))
            if (tick > 0f) {
                val a = Offset(c.x - sw * 0.22f, c.y + sh * 0.02f)
                val b = Offset(c.x - sw * 0.04f, c.y + sh * 0.18f)
                val e = Offset(c.x + sw * 0.26f, c.y - sh * 0.14f)
                val f1 = (tick * 2f).coerceAtMost(1f)
                val f2 = ((tick - 0.5f) * 2f).coerceIn(0f, 1f)
                drawLine(White, a, Offset(lerp(a.x, b.x, f1), lerp(a.y, b.y, f1)), 4.dp.toPx(), StrokeCap.Round)
                if (f2 > 0f) drawLine(White, b, Offset(lerp(b.x, e.x, f2), lerp(b.y, e.y, f2)), 4.dp.toPx(), StrokeCap.Round)
            }
        }
        listOf(Raj, Sam, Mia).forEachIndexed { i, f ->
            val a = t * 0.5f + i * (2 * PI.toFloat() / 3)
            val r = 114f
            Box(Modifier.at(cos(a) * r, sin(a) * r).popIn(pop(t, 0.2f + i * 0.15f))) { Face(f, 34.dp) }
        }
    }
}
