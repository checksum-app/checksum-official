package app.dac.ui

import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableLongStateOf
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.basicMarquee
import android.os.Build
import app.dac.DacApp
import app.dac.HapticManager
import app.dac.SoundManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs

// ---------- haptics ----------

/**
 * The screens' haptic vocabulary, played through the app's [HapticManager]: tap, tick
 * (selection and stepping), confirm (saved or synced), reject (didn't work), destructive
 * (deleted), send, swipe threshold, and heavy (a drag dropped on its target).
 */
class Haptics(private val view: View, private val manager: HapticManager?, private val sounds: SoundManager? = null) {
    private fun play(e: HapticManager.Effect) {
        if (manager != null) manager.play(e, view) else runCatching { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
    }
    fun tap() = play(HapticManager.Effect.Click)
    fun tick() = play(HapticManager.Effect.ScrubTick)
    fun confirm() = play(HapticManager.Effect.Confirmed)
    /** It didn't work. Every reject follows something you pressed, so it is heard as well as felt. */
    fun reject() { play(HapticManager.Effect.Error); sounds?.play(SoundManager.Sfx.Error) }
    fun destructive() = play(HapticManager.Effect.Destructive)
    fun send() = play(HapticManager.Effect.Send)
    fun swipeThreshold() = play(HapticManager.Effect.SwipeThreshold)
    fun heavy() = play(HapticManager.Effect.Drop)
    fun working() = play(HapticManager.Effect.Working)
    fun burst() = play(HapticManager.Effect.Burst)
    fun keyDown() = play(HapticManager.Effect.KeyDown)
    fun keyUp() = play(HapticManager.Effect.KeyUp)
}

/**
 * While [active]: a soft tick-tick-tick every so often, so a wait you started (a scan being
 * read, a sync) can be felt to be going on. Only for waits the user is watching: background
 * work stays silent.
 */
@Composable
fun WorkingHaptics(active: Boolean) {
    val haptics = rememberHaptics()
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        kotlinx.coroutines.delay(250)
        while (true) {
            haptics.working()
            kotlinx.coroutines.delay(420)
        }
    }
}

@Composable
fun rememberHaptics(): Haptics {
    val v = LocalView.current
    // previews and tests run without the app: the View's own haptics stand in
    return remember(v) { (v.context.applicationContext as? DacApp).let { Haptics(v, it?.haptics, it?.sounds) } }
}

/**
 * The app's sounds, for outcomes only (see [SoundManager]): null in previews. Unlike
 * haptics they are played at a handful of chosen moments, never from a generic tap.
 */
@Composable
fun rememberSounds(): SoundManager? {
    val v = LocalView.current
    return remember(v) { (v.context.applicationContext as? DacApp)?.sounds }
}

// ---------- press feel ----------

/** Click with a springy shrink while pressed, a ripple, and a tap haptic. [onHold]: a long press. */
fun Modifier.bouncyClick(enabled: Boolean = true, haptic: Boolean = true, onHold: (() -> Unit)? = null, onClick: () -> Unit): Modifier = composed {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.95f else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "press",
    )
    val h = rememberHaptics()
    this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .combinedClickable(src, ripple(), enabled = enabled, onLongClick = onHold) {
            if (haptic) h.tap()
            onClick()
        }
}

/** A slow band of light sweeping across: used on settlements. */
fun Modifier.goldShimmer(): Modifier = composed {
    val bright = LocalPalette.current.goldBright
    val t by rememberInfiniteTransition(label = "shimmer").animateFloat(
        -1f, 2f, infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart), label = "x",
    )
    drawWithContent {
        drawContent()
        val w = size.width
        val x = t * w
        drawRect(
            Brush.linearGradient(
                listOf(Color.Transparent, bright.copy(alpha = 0.28f), Color.Transparent),
                start = Offset(x - w * 0.35f, 0f),
                end = Offset(x, size.height),
            ),
        )
    }
}

/** Gold, for settlements only: a flat gold ground with a slow shine sweeping across. */
fun Modifier.goldTexture(shape: androidx.compose.ui.graphics.Shape): Modifier = composed {
    this.clip(shape).background(GoldTint).goldShimmer()
}

// ---------- people ----------

private fun hashSlot(name: String, n: Int) = Math.floorMod(name.fold(7) { h, c -> h * 31 + c.code }, n)

/**
 * A person's identity colour: their slot in the group (creator first, then join order),
 * so it never changes when someone joins. Outside a group, a stable hash.
 */
@Composable
@ReadOnlyComposable
fun personColorOf(name: String): Color {
    val p = LocalPalette.current
    val slot = LocalPeople.current[name] ?: hashSlot(name, p.people.size)
    return p.people[slot % p.people.size]
}

/** The same hue, darkened on light themes so names stay readable as text. */
@Composable
@ReadOnlyComposable
fun nameColor(name: String): Color {
    val c = personColorOf(name)
    return if (LocalPalette.current.dark) c else lerp(c, Color.Black, 0.28f)
}

/**
 * Opens a person's ledger in the group on screen. Screens that show one group provide it,
 * so every [Name] and [Avatar] there is a link; elsewhere (forms, pickers) it stays null.
 */
val LocalOpenMember = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** People without the app who were handed to someone: ghost name -> who they are now. */
val LocalHanded = staticCompositionLocalOf<Map<String, String>> { emptyMap() }

/** Names in the group on screen that are ghosts (no phone): drawn with a dashed ring. */
val LocalGhosts = staticCompositionLocalOf<Set<String>> { emptySet() }

/** The first letter, whole: an emoji is several chars, and half of one shows as a box. "" for none. */
fun String.firstLetter(): String {
    if (isEmpty()) return ""
    val one = offsetByCodePoints(0, 1)
    if (one == 1) return take(1)
    // (a flag or a family is several emoji drawn as one)
    val end = BreakIterator.getCharacterInstance().also { it.setText(this) }.next()
    return substring(0, maxOf(end, one))
}

/** "AR" for Asha Rao, "B" for Bala. */
fun initialsOf(name: String): String =
    name.trim().split(" ").filter { it.isNotEmpty() }.take(2).joinToString("") { it.firstLetter().uppercase() }.ifEmpty { "?" }

/** Makes a name or avatar open that person's ledger, when the screen allows it. */
@Composable
fun Modifier.personLink(name: String): Modifier {
    val open = LocalOpenMember.current ?: return this
    // (handed over, they have no ledger of their own any more: it's part of whoever they became's)
    val now = LocalHanded.current[name] ?: name
    return this.clickable(remember { MutableInteractionSource() }, indication = null) { open(now) }
}

@Composable
fun Avatar(name: String, size: Dp = 40.dp, ring: Boolean = false) {
    val c = personColorOf(name)
    val initials = remember(name) { initialsOf(name) }
    val ghost = name in LocalGhosts.current
    Box(Modifier.personLink(name).size(size)) {
        Box(
            Modifier
                .fillMaxSize()
                .then(if (ring) Modifier.border(2.dp, Card, CircleShape) else Modifier)
                .clip(CircleShape)
                .background(Card).background(c.copy(alpha = if (ghost) 0.10f else 0.22f))
                .then(if (ghost) Modifier.dashedRing(c) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            // sized by the circle, not by the phone's text size, so they never outgrow it
            // (smaller in a stack, where the next picture covers an edge)
            Text(initials, color = nameColor(name), fontWeight = FontWeight.Bold, fontSize = with(LocalDensity.current) { (size * if (ring) 0.33f else 0.4f).toSp() }, fontFamily = Display, maxLines = 1)
        }
    }
}

private fun Modifier.dashedRing(c: Color) = this.drawBehind {
    val w = 1.5.dp.toPx()
    drawCircle(
        c, radius = size.minDimension / 2 - w / 2,
        style = androidx.compose.ui.graphics.drawscope.Stroke(w, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))),
    )
}

/** Overlapping avatars for group cards. */
@Composable
fun AvatarStack(names: List<String>, size: Dp = 30.dp, max: Int = 4) {
    // overlapped by the row itself, so what follows sits right after the last one
    Row(horizontalArrangement = Arrangement.spacedBy((-10).dp)) {
        names.take(max).forEach { n -> Avatar(n, size, ring = true) }
    }
}

/**
 * Whose phones have an item: everyone else in the group as a small disc, filled in with a letter
 * once their phone has it, an empty ring until then. With more people than there's room for, the
 * number of them. Nothing at all in a group nobody else is in.
 */
@Composable
fun WhoHasIt(has: List<String>, notYet: List<String>, modifier: Modifier = Modifier) {
    val all = has.size + notYet.size
    if (all == 0) return
    val said = when {
        notYet.isEmpty() -> "Everyone has this"
        has.isEmpty() -> "Nobody else has this yet"
        else -> "${has.joinToString()} ${if (has.size == 1) "has" else "have"} this. Not yet: ${notYet.joinToString()}"
    }
    val ring = Faint
    Row(
        modifier.clearAndSetSemantics { contentDescription = said },
        horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (all <= 4) {
            has.forEach { n ->
                Box(Modifier.size(15.dp).clip(CircleShape).background(Card).background(personColorOf(n).copy(alpha = 0.28f)), contentAlignment = Alignment.Center) {
                    // sized by the disc, as in [Avatar]
                    Text(initialsOf(n).take(1), color = nameColor(n), fontWeight = FontWeight.Bold, fontSize = with(LocalDensity.current) { 8.5.dp.toSp() }, lineHeight = with(LocalDensity.current) { 10.dp.toSp() }, fontFamily = Display, maxLines = 1)
                }
            }
            notYet.forEach { _ -> Box(Modifier.size(15.dp).border(1.2.dp, ring, CircleShape)) }
        } else {
            Text(if (notYet.isEmpty()) "all $all" else "${has.size} of $all", style = MaterialTheme.typography.labelSmall, color = if (notYet.isEmpty()) Brand else Faint, maxLines = 1)
        }
    }
}

/**
 * Someone's name, opening their ledger. [inRow]: it sits in a row that does something itself
 * when tapped. Small things answer taps a finger's width around them, so there the name would
 * take the taps meant for the row (the title just above it, say): only the name itself counts.
 */
@Composable
fun Name(name: String, style: TextStyle = MaterialTheme.typography.bodyMedium, me: String? = null, midSentence: Boolean = false, inRow: Boolean = false) {
    if (inRow) {
        val usual = LocalViewConfiguration.current
        val exact = remember(usual) { object : ViewConfiguration by usual { override val minimumTouchTargetSize = DpSize.Zero } }
        CompositionLocalProvider(LocalViewConfiguration provides exact) { Name(name, style, me, midSentence) }
        return
    }
    Text(
        if (name == me) (if (midSentence) "you" else "You") else name,
        style = style,
        color = nameColor(name),
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.personLink(name),
    )
}

// ---------- money ----------

/**
 * Amounts on this screen are in its group's currency, [code] (null: not known yet). Set again each
 * time the screen is back in front, as a back swipe that's let go may have shown another group's.
 */
@Composable
fun MoneyIn(code: String?) {
    if (code == null) return
    remember(code) { code.also { Money.active = it } }
    LifecycleResumeEffect(code) {
        Money.active = code
        onPauseOrDispose {}
    }
}

/**
 * Counts up/down to [paise] when it changes. The in-between frames are display only;
 * once settled it shows the exact integer value.
 */
@Composable
fun AnimatedRupees(paise: Long, style: TextStyle, color: Color = Color.Unspecified, signed: Boolean = false, roll: Boolean = true, code: String = Money.active) {
    // (kept while it's scrolled out of sight, so coming back doesn't count it up again)
    var told by rememberSaveable { mutableLongStateOf(0L) }
    val anim = remember { Animatable(told.toFloat()) }
    LaunchedEffect(paise) {
        val from = told
        told = paise
        if (roll && from != paise) anim.animateTo(paise.toFloat(), tween(700, easing = FastOutSlowInEasing))
    }
    // (one frame before the count starts, it's still the old figure)
    val shown = if (roll && (anim.isRunning || told != paise)) anim.value.toLong() else paise
    val text = when {
        signed && shown > 0 -> "+" + rupees(shown, code)
        signed && shown < 0 -> "−" + rupeesAbs(shown, code)
        else -> rupeesAbs(shown, code)
    }
    // one line always: big totals shrink to fit, as small as it takes, and are never cut short
    // where the figure left would read as a different amount
    androidx.compose.foundation.text.BasicText(
        text,
        style = style.copy(color = if (color == Color.Unspecified) style.color.takeOrElse { Ink } else color),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
    )
}

// ---------- building blocks ----------

/** The corner every flat sheet of paper in the app has. */
val PanelCorner = 18.dp

/** A flat sheet on the page: told apart by its paper, with no shadow or outline. */
@Composable
fun Panel(modifier: Modifier = Modifier, pad: Dp = 18.dp, gold: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    // gold = a settlement: brushed gold instead of the plain card
    if (gold) {
        Column(modifier.fillMaxWidth().goldTexture(RoundedCornerShape(PanelCorner)).padding(pad), content = content)
        return
    }
    Surface(modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(PanelCorner), color = Card) {
        Column(Modifier.padding(pad), content = content)
    }
}

/** A quiet label above a group of rows. */
@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = Muted, modifier = modifier.padding(top = 8.dp))
}

@Composable
fun Pill(text: String, bg: Color, fg: Color, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 10.dp, vertical = 3.dp),
        color = fg,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
    )
}

/** The primary call-to-action. [color] null = the theme's brand. */
@Composable
fun BigButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    color: Color? = null,
    onClick: () -> Unit,
) {
    val bg = if (enabled) (color ?: BrandFill) else Line
    val fg = if (color == null) OnBrand else if (Palette.dark) Page else Color.White
    Box(
        modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .bouncyClick(enabled = enabled && !busy, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) CircularProgressIndicator(color = fg, strokeWidth = 3.dp, modifier = Modifier.size(24.dp))
        else FitText(text, MaterialTheme.typography.labelLarge, if (enabled) fg else Muted, Modifier.padding(horizontal = 12.dp), center = true)
    }
}

/** A quieter outlined button. */
@Composable
fun GhostButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(RoundedCornerShape(18.dp))
            .border(1.5.dp, Line, RoundedCornerShape(18.dp))
            .bouncyClick(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { FitText(text, MaterialTheme.typography.labelLarge, Ink, Modifier.padding(horizontal = 12.dp), center = true) }
}

/** "1 item", "1,195 items". */
internal fun count(n: Int, one: String, many: String = one + "s") = "${grouped(n)} ${if (n == 1) one else many}"

// (the app is in English and writes amounts in its digits whatever the phone's language: these match)
internal fun grouped(n: Int): String = String.format(Locale.US, "%,d", n)

/** An entry's number in its group: "#07". */
internal fun serialNo(n: Int): String = String.format(Locale.US, "#%02d", n)

/** Scales the text inside [content] (the chat bubble and list row size settings). */
@Composable
fun TextScale(k: Float, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides androidx.compose.ui.unit.Density(d.density, d.fontScale * k), content = content)
}

/** A compact pill button for actions inside a card (never wraps; sized to its label). */
@Composable
fun SmallAction(text: String, color: Color, filled: Boolean = true, ink: Color? = null, onClick: () -> Unit) {
    Box(
        Modifier
            .height(38.dp)
            .clip(RoundedCornerShape(50))
            .background(if (filled) color else Color.Transparent)
            .border(1.5.dp, color, RoundedCornerShape(50))
            .bouncyClick(onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = ink ?: if (!filled) color else if (Palette.dark) Page else Color.White, maxLines = 1, softWrap = false)
    }
}

/** Icon on a tinted rounded square with a label under it. */
@Composable
fun RowScope.ActionTile(label: String, icon: @Composable () -> Unit, tint: Color? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val bg = tint ?: BrandTint
    Column(
        Modifier
            .weight(1f)
            .clip(RoundedCornerShape(18.dp))
            .bouncyClick(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(54.dp).clip(RoundedCornerShape(18.dp)).background(bg), contentAlignment = Alignment.Center) { icon() }
        Text(label, style = LocalTileLabel.current ?: MaterialTheme.typography.labelMedium, color = Ink, maxLines = 1, softWrap = false)
    }
}

/** The label style every tile in an [ActionRow] shares, so they shrink together. */
val LocalTileLabel = staticCompositionLocalOf<TextStyle?> { null }

/**
 * A row of [ActionTile]s whose labels all use one size: the largest that lets the longest
 * label fit its tile. Labels never wrap or get cut, and never end up mismatched.
 */
@Composable
fun ActionRow(labels: List<String>, content: @Composable RowScope.() -> Unit) {
    val measurer = rememberTextMeasurer()
    val base = MaterialTheme.typography.labelMedium
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val gap = 6.dp
        val tile = (maxWidth - gap * (labels.size - 1)) / labels.size - 6.dp
        val widest = labels.maxOfOrNull { measurer.measure(it, base, maxLines = 1, softWrap = false).size.width } ?: 0
        val room = with(density) { tile.toPx() }
        val scale = if (widest > room) room / widest else 1f
        val style = base.copy(fontSize = (base.fontSize.value * scale).coerceAtLeast(9f).sp)
        CompositionLocalProvider(LocalTileLabel provides style) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap), content = content)
        }
    }
}

/** A small round "i" that opens an explanation. */
@Composable
fun InfoDot(onClick: () -> Unit) {
    Box(
        Modifier.size(22.dp).clip(CircleShape).border(1.5.dp, Faint, CircleShape).bouncyClick(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text("i", style = MaterialTheme.typography.labelSmall, color = Muted, fontFamily = Display, fontWeight = FontWeight.Bold) }
}

/** Single-line text that shrinks (down to 7sp) instead of wrapping or clipping. */
@Composable
fun FitText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, end: Boolean = false, center: Boolean = false) {
    androidx.compose.foundation.text.BasicText(
        text,
        modifier,
        style = style.copy(
            color = color,
            textAlign = when {
                center -> androidx.compose.ui.text.style.TextAlign.Center
                end -> androidx.compose.ui.text.style.TextAlign.End
                else -> androidx.compose.ui.text.style.TextAlign.Start
            },
        ),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
    )
}

/**
 * An amount at the end of a row: always one line, never wider than [max], shrinking past that,
 * so a very large one can't squeeze the words beside it into a column of letters.
 */
@Composable
fun FitAmount(text: String, style: TextStyle, color: Color, max: Dp, modifier: Modifier = Modifier) {
    Box(modifier.widthIn(max = max)) { FitText(text, style, color, end = true) }
}

/** Sign-aware colour for a balance from the viewer's side. */
@Composable
@ReadOnlyComposable
fun balanceColor(net: Long): Color = when {
    net > 0 -> Owed
    net < 0 -> Owes
    else -> Muted
}

fun absL(x: Long) = abs(x)

/** One line that scrolls sideways (marquee) only when it doesn't fit, instead of cutting off. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SlideText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    Text(
        text, style = style, color = color, maxLines = 1, softWrap = false,
        modifier = modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1200, repeatDelayMillis = 2000, velocity = 40.dp),
    )
}

/** A push pin (Material's shape; the core icon set doesn't have one). */
val PinIcon: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder("Pin", 24.dp, 24.dp, 24f, 24f).addPath(
        androidx.compose.ui.graphics.vector.addPathNodes(
            "M16,9V4h1c0.55,0 1,-0.45 1,-1s-0.45,-1 -1,-1H7C6.45,2 6,2.45 6,3s0.45,1 1,1h1v5c0,1.66 -1.34,3 -3,3v2h5.97v7l1,1l1,-1v-7H19v-2C17.34,12 16,10.66 16,9z",
        ),
        fill = androidx.compose.ui.graphics.SolidColor(Color.Black),
    ).build()
}
