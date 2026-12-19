package app.dac.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The maths behind the price pad: a flat expression of numbers and + − × ÷, evaluated with
 * the usual precedence in exact decimals, rounded to 2 places (money is integer minor units
 * further down; this only produces the text the amount parser reads).
 */
object Calc {
    const val OPS = "+−×÷"
    private const val MAX_LEN = 32

    fun hasOp(expr: String) = expr.drop(1).any { it in OPS }

    /** Every number in [e] has at most one point and two decimals (money). */
    private fun numbersOk(e: String) =
        e.split(*OPS.toCharArray()).all { n -> n.count { it == '.' } <= 1 && n.substringAfter('.', "").length <= 2 }

    /** Readable as written: numbers as above, not too long, no operator first or next to another. */
    private fun wellFormed(e: String) =
        e.length <= MAX_LEN && numbersOk(e) && (e.isEmpty() || e[0] !in OPS) && e.zipWithNext().none { (x, y) -> x in OPS && y in OPS }

    /**
     * One key, typed at the caret [at] (0..length): the new expression and caret. A key that
     * would leave something unreadable does nothing. Delete is gentler (removing an operator
     * can leave "5++2" for a moment while you fix it) but never merges two decimal numbers.
     */
    fun edit(expr: String, at: Int, k: String): Pair<String, Int> {
        val c = at.coerceIn(0, expr.length)
        val left = expr.substring(0, c)
        val right = expr.substring(c)
        val keep = expr to c
        if (k == "AC") return "" to 0
        if (k == "⌫") {
            if (c == 0) return keep
            val e = left.dropLast(1) + right
            return if (numbersOk(e)) e to c - 1 else keep
        }
        val out: Pair<String, Int> = when (k) {
            in OPS.map(Char::toString) -> when {
                left.isEmpty() -> keep                                                    // nothing to operate on yet
                left.last() in OPS || left.last() == '.' -> (left.dropLast(1) + k + right) to c   // swap it in
                right.firstOrNull()?.let { it in OPS } == true -> (left + k + right.drop(1)) to c + 1
                else -> (left + k + right) to c + 1
            }
            else -> {
                // the number the caret is in, split at the caret
                val segL = left.takeLastWhile { it !in OPS }
                val segR = right.takeWhile { it !in OPS }
                val before = left.dropLast(segL.length)
                val after = right.drop(segR.length)
                var seg: String
                var at2: Int
                if (k == ".") {
                    if ('.' in segL || '.' in segR) return keep
                    val ins = if (segL.isEmpty()) "0." else "."
                    seg = segL + ins + segR
                    at2 = segL.length + ins.length
                } else {
                    seg = segL + k + segR
                    at2 = segL.length + k.length
                }
                // no leading zeros ("05" -> "5"), but "0.5" stays
                while (seg.length > 1 && seg[0] == '0' && seg[1] != '.') { seg = seg.drop(1); if (at2 > 0) at2-- }
                (before + seg + after) to before.length + at2
            }
        }
        // (a line a delete left unreadable, "+5", takes keys elsewhere in it all the same: refusing
        // them, because the line still isn't readable, made the pad look dead)
        val fixing = !wellFormed(expr) && out.first.length <= MAX_LEN && numbersOk(out.first)
        return if (wellFormed(out.first) || fixing) out else keep
    }

    /** The value, or null if it can't be one (÷0, below zero, empty). Trailing operators are ignored. */
    fun eval(expr: String): BigDecimal? {
        val e = expr.trimEnd { it in OPS || it == '.' }
        if (e.isEmpty()) return null
        val nums = mutableListOf<BigDecimal>()
        val ops = mutableListOf<Char>()
        var cur = StringBuilder()
        for ((i, c) in e.withIndex()) {
            if (c in OPS && i > 0 && cur.isNotEmpty()) {
                nums += cur.toString().toBigDecimalOrNull() ?: return null
                ops += c
                cur = StringBuilder()
            } else cur.append(c)
        }
        nums += cur.toString().toBigDecimalOrNull() ?: return null
        // × and ÷ first, then + and −, left to right
        val n2 = mutableListOf(nums[0])
        val o2 = mutableListOf<Char>()
        for ((i, op) in ops.withIndex()) {
            val b = nums[i + 1]
            when (op) {
                '×' -> n2[n2.lastIndex] = n2.last().multiply(b)
                '÷' -> {
                    if (b.signum() == 0) return null
                    n2[n2.lastIndex] = n2.last().divide(b, 10, RoundingMode.HALF_UP)
                }
                else -> { o2 += op; n2 += b }
            }
        }
        var acc = n2[0]
        for ((i, op) in o2.withIndex()) acc = if (op == '+') acc.add(n2[i + 1]) else acc.subtract(n2[i + 1])
        val r = acc.setScale(2, RoundingMode.HALF_UP)
        return if (r.signum() < 0) null else r
    }

    /** "210.50" / "210" for a value; what the amount parser takes. */
    fun plain(v: BigDecimal): String = v.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }.toPlainString()
}

/**
 * The price pad: an expression display whose digits roll in, a live "= result" line, and a
 * springy keypad. Keys type at a caret you can tap or drag anywhere in the line, so a typo
 * is fixed where it is. [onValue] gets the evaluated amount text ("" while it isn't a valid,
 * positive amount) after every key; [onDone] closes the pad, which can always be done: the
 * hide button, a swipe down, or Back, as with the keyboard.
 */
@Composable
fun CalculatorPad(title: String, initial: String, onValue: (String) -> Unit, onDone: () -> Unit, unit: String? = null) {
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var expr by remember { mutableStateOf(initial) }
    var caret by remember { mutableIntStateOf(initial.length) }
    // an identity per character, so an edit in the middle animates only what changed
    var ids by remember { mutableStateOf(List(initial.length) { it.toLong() }) }
    var nextId by remember { mutableLongStateOf(initial.length.toLong()) }
    var gen by remember { mutableIntStateOf(0) }            // bumps on "=": the whole line flies up
    val shake = remember { Animatable(0f) }
    val value = Calc.eval(expr)
    val pending = Calc.hasOp(expr)

    fun set(e: String, c: Int) {
        val old = expr
        var p = 0
        while (p < old.length && p < e.length && old[p] == e[p]) p++
        var q = 0
        while (q < old.length - p && q < e.length - p && old[old.length - 1 - q] == e[e.length - 1 - q]) q++
        val midOld = old.length - p - q
        val midNew = e.length - p - q
        // same length in the middle: the same characters changing (an operator swapped) roll over
        val mid = if (midOld == midNew) ids.subList(p, p + midOld).toList() else List(midNew) { nextId++ }
        ids = ids.take(p) + mid + ids.takeLast(q)
        expr = e
        caret = c.coerceIn(0, e.length)
    }

    fun key(k: String) {
        if (k == "=") {
            if (!pending) { haptics.confirm(); onDone(); return }
            val v = value
            if (v == null || v.signum() == 0) {
                haptics.reject()
                scope.launch {
                    for (x in listOf(18f, -14f, 10f, -6f, 0f)) shake.animateTo(x, spring(dampingRatio = 0.3f, stiffness = 2200f))
                }
                return
            }
            haptics.confirm()
            val r = Calc.plain(v)
            set(r, r.length); gen++
        } else {
            haptics.tick()
            val (e, c) = Calc.edit(expr, caret, k)
            set(e, c)
        }
        onValue(Calc.eval(expr)?.takeIf { it.signum() > 0 }?.let(Calc::plain) ?: "")
    }

    // like the keyboard: Back, the hide button, or a swipe down puts it away, whatever's typed
    BackHandler { onDone() }
    val drag = remember { Animatable(0f) }
    var padH by remember { mutableIntStateOf(1) }
    Column(
        Modifier
            .fillMaxWidth()
            .onSizeChanged { padH = it.height }
            .offset { IntOffset(0, drag.value.roundToInt()) }
            .draggable(
                rememberDraggableState { d -> scope.launch { drag.snapTo((drag.value + d).coerceAtLeast(0f)) } },
                Orientation.Vertical,
                onDragStopped = { v ->
                    if (drag.value > padH * 0.22f || v > 1800f) { haptics.tap(); onDone() }
                    else drag.animateTo(0f, spring(dampingRatio = 0.75f, stiffness = 600f))
                },
            )
            .shadow(24.dp, RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp), ambientColor = Brand, spotColor = Brand)
            .clip(RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp))
            .background(Card)
            .navigationBarsPadding()
            .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 12.dp),
    ) {
        Box(Modifier.align(Alignment.CenterHorizontally).size(width = 40.dp, height = 4.dp).clip(RoundedCornerShape(50)).background(Line))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = Muted, modifier = Modifier.weight(1f).padding(horizontal = 6.dp), maxLines = 1)
            Icon(
                Icons.Default.KeyboardArrowDown, "Hide", tint = Muted,
                modifier = Modifier.clip(CircleShape).bouncyClick { onDone() }.padding(6.dp).size(24.dp),
            )
        }
        val display: @Composable () -> Unit = {
            Column {
                // expression, digits rolling in; "=" swaps the line for its result
                Box(Modifier.fillMaxWidth().height(64.dp).offset { IntOffset(shake.value.roundToInt(), 0) }, contentAlignment = Alignment.CenterEnd) {
                    // (each line carries what it showed: the one flying up on "=" keeps its expression
                    // while the result comes in, rather than both showing the result)
                    AnimatedContent(
                        CalcLine(gen, expr, ids, caret),
                        transitionSpec = {
                            (slideInVertically(spring(dampingRatio = 0.7f, stiffness = 500f)) { it } + fadeIn()) togetherWith
                                (slideOutVertically(tween(220)) { -it } + fadeOut(tween(180)))
                        },
                        contentKey = { it.gen },
                        label = "line",
                    ) { line -> RollingExpression(line.expr, line.ids, line.caret) { i -> if (i != caret) { haptics.tick(); caret = i } } }
                }
                // live result while there's an operator in play
                Box(Modifier.fillMaxWidth().height(26.dp), contentAlignment = Alignment.CenterEnd) {
                    AnimatedContent(
                        if (pending) value?.let { if (unit != null) "= " + Calc.plain(it) + unit else "= " + currencyOf(Money.active).symbol.trim() + " " + Calc.plain(it) } ?: "…" else "",
                        transitionSpec = { (slideInVertically { it / 2 } + fadeIn()) togetherWith (slideOutVertically { -it / 2 } + fadeOut()) },
                        label = "result",
                    ) { Text(it, style = MaterialTheme.typography.titleMedium, color = if (it == "…") Faint else Brand, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 6.dp)) }
                }
            }
        }
        // a phone on its side has no room for five rows of full keys under the line: there the
        // line goes beside shorter ones, and some of the form still shows above
        val short = LocalConfiguration.current.screenHeightDp < 560
        val keyH = if (short) 36.dp else KeyH
        val keys: @Composable () -> Unit = {
            // every key is the same width, worked out once, so the columns line up exactly
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val gap = if (short) 6.dp else 8.dp
                val w = (maxWidth - gap * 3) / 4
                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        PadKey("AC", w, keyH, PadStyle.Soft) { key("AC") }
                        PadKey("÷", w, keyH, PadStyle.Op) { key("÷") }
                        PadKey("×", w, keyH, PadStyle.Op) { key("×") }
                        PadKey("⌫", w, keyH, PadStyle.Soft, onLong = { key("AC") }) { key("⌫") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                            for (r in listOf(listOf("7", "8", "9"), listOf("4", "5", "6"), listOf("1", "2", "3"), listOf("00", "0", "."))) {
                                Row(horizontalArrangement = Arrangement.spacedBy(gap)) { r.forEach { k -> PadKey(k, w, keyH) { key(k) } } }
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                            PadKey("−", w, keyH, PadStyle.Op) { key("−") }
                            PadKey("+", w, keyH, PadStyle.Op) { key("+") }
                            // "=" while there's sum to do, a tick once it's a plain amount
                            PadKey(if (pending) "=" else "✓", w, keyH * 2 + gap, PadStyle.Go) { key("=") }
                        }
                    }
                }
            }
        }
        if (short) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.weight(1f)) { display() }
            Box(Modifier.weight(1.2f)) { keys() }
        } else {
            display()
            Spacer(Modifier.height(10.dp))
            keys()
        }
    }
}

private val KeyH = 54.dp

private enum class PadStyle { Digit, Op, Soft, Go }

/** A key that sinks and lights up while pressed, then springs back. */
@Composable
private fun PadKey(label: String, width: Dp, height: Dp, style: PadStyle = PadStyle.Digit, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val low = height < 44.dp
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 900f), label = "key")
    val base = when (style) {
        PadStyle.Digit -> CardAlt
        PadStyle.Op -> BrandTint
        PadStyle.Soft -> Page
        PadStyle.Go -> BrandFill
    }
    val bg by animateColorAsState(if (pressed) lerp(base, Brand, 0.35f) else base, tween(90), label = "keybg")
    val fg = when (style) {
        PadStyle.Go -> OnBrand
        PadStyle.Op -> Brand
        PadStyle.Soft -> Muted
        PadStyle.Digit -> Ink
    }
    Box(
        Modifier
            .size(width, height)
            .scale(scale)
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .border(1.dp, if (style == PadStyle.Digit) Line else Color.Transparent, RoundedCornerShape(18.dp))
            .combinedClickable(interactionSource = src, indication = null, onLongClick = onLong, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (label == "✓") Icon(Icons.Default.Check, "Done", tint = fg, modifier = Modifier.size(28.dp))
        // operators in the system face: the display fonts draw + − × ÷ = too small
        else if (label in "+−×÷=") Text(label, fontSize = if (low) 22.sp else 30.sp, fontWeight = FontWeight.Medium, color = fg, maxLines = 1)
        else Text(label, style = (if (low) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall).copy(fontFamily = Display), color = fg, maxLines = 1)
    }
}

/** One line of the calculator as shown: [gen] counts the "=" presses that replaced it. */
private data class CalcLine(val gen: Int, val expr: String, val ids: List<Long>, val caret: Int)

/**
 * The expression, one character at a time: each new digit pops up from below, and a changed
 * character (an operator swapped) rolls over. Shrinks as it grows, then scrolls. A caret
 * shows where the next key goes: tap a character to move it there, or drag along the line.
 */
@Composable
fun RollingExpression(expr: String, ids: List<Long>, caret: Int, onCaret: (Int) -> Unit) {
    val size by animateFloatAsState(
        when {
            expr.length <= 8 -> 44f
            expr.length <= 12 -> 36f
            expr.length <= 16 -> 30f
            else -> 24f
        },
        spring(stiffness = 400f), label = "size",
    )
    val scroll = rememberScrollState()
    val centres = remember { mutableStateMapOf<Long, Float>() }   // each character's centre, window x
    var boxLeft by remember { mutableFloatStateOf(0f) }
    var boxWidth by remember { mutableFloatStateOf(0f) }
    val latestIds by rememberUpdatedState(ids)
    val latestOnCaret by rememberUpdatedState(onCaret)
    SideEffect { centres.keys.retainAll(ids.toSet()) }
    // the caret goes before the first character whose middle is right of the finger
    fun indexAt(x: Float) = latestIds.count { (centres[it] ?: Float.MAX_VALUE) < x }

    // keep the caret in view as it moves along a long line
    LaunchedEffect(caret, expr) {
        if (caret >= expr.length) { scroll.animateScrollTo(scroll.maxValue); return@LaunchedEffect }
        val x = centres[ids.getOrNull(caret) ?: return@LaunchedEffect] ?: return@LaunchedEffect
        val pad = 48f
        val d = when {
            x < boxLeft + pad -> x - (boxLeft + pad)
            x > boxLeft + boxWidth - pad -> x - (boxLeft + boxWidth - pad)
            else -> 0f
        }
        if (d != 0f) scroll.animateScrollBy(d)
    }
    // the caret blinks, but stays lit while it moves
    val lit = remember { Animatable(1f) }
    LaunchedEffect(caret, expr) {
        lit.snapTo(1f)
        while (true) { delay(530); lit.snapTo(0f); delay(530); lit.snapTo(1f) }
    }
    val style = MaterialTheme.typography.displaySmall.copy(fontFamily = Display, fontSize = size.sp)
    val caretH = with(LocalDensity.current) { (size * 1.05f).sp.toDp() }

    Box(
        Modifier
            .fillMaxSize()
            .notBack()
            .onGloballyPositioned { boxLeft = it.positionInWindow().x; boxWidth = it.size.width.toFloat() }
            .pointerInput(Unit) { detectTapGestures { o -> latestOnCaret(indexAt(boxLeft + o.x)) } }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    latestOnCaret(indexAt(boxLeft + change.position.x))
                }
            },
        contentAlignment = Alignment.CenterEnd,
    ) {
        Row(Modifier.horizontalScroll(scroll, enabled = false), verticalAlignment = Alignment.CenterVertically) {
            @Composable
            fun Caret() {
                // takes no width, so moving it never nudges the digits
                Box(Modifier.width(0.dp).height(caretH), contentAlignment = Alignment.Center) {
                    Box(Modifier.requiredWidth(2.5.dp).fillMaxHeight().graphicsLayer { alpha = lit.value }.clip(RoundedCornerShape(50)).background(BrandFill))
                }
            }
            if (expr.isEmpty()) {
                Caret()
                Text("0", style = style, color = Faint)
            }
            expr.forEachIndexed { i, c ->
                if (i == caret) Caret()
                val id = ids.getOrElse(i) { -1L - i }
                key(id) {
                    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
                    AnimatedVisibility(
                        shown,
                        enter = slideInVertically(spring(dampingRatio = 0.55f, stiffness = 700f)) { it / 2 } + fadeIn(tween(120)) + scaleIn(initialScale = 0.6f),
                        modifier = Modifier.onGloballyPositioned { centres[id] = it.boundsInWindow().center.x },
                    ) {
                        AnimatedContent(
                            c,
                            transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut()) },
                            label = "char",
                        ) { ch ->
                            Text(
                                ch.toString(),
                                style = style,
                                color = if (ch in Calc.OPS) Brand else Ink,
                                modifier = Modifier.padding(horizontal = if (ch in Calc.OPS) 4.dp else 0.dp),
                            )
                        }
                    }
                }
            }
            if (expr.isNotEmpty() && caret >= expr.length) Caret()
        }
    }
}

/**
 * The big price card at the top of an expense: tap it to open the pad. Glows while the
 * pad is editing it; springs when the amount changes.
 */
@Composable
fun AmountHero(total: Long?, editing: Boolean, onTap: () -> Unit, label: String = "Price", tooMuch: Boolean = false, content: @Composable ColumnScope.() -> Unit = {}) {
    val p = Palette
    val glow by animateFloatAsState(if (editing) 1f else 0f, tween(260), label = "glow")
    Column(
        Modifier
            .fillMaxWidth()
            .shadow((14 * glow).dp, RoundedCornerShape(PanelCorner), ambientColor = Brand, spotColor = Brand)
            .clip(RoundedCornerShape(PanelCorner))
            .background(p.cover)
            .border((2 * glow).dp, p.onCover.copy(alpha = 0.6f * glow), RoundedCornerShape(PanelCorner))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onTap)
            .padding(horizontal = 22.dp, vertical = 20.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = p.onCover.copy(alpha = 0.8f))
        Spacer(Modifier.height(4.dp))
        // still: the price is read and typed into, so it shouldn't move under the eye
        if (total == null && tooMuch) {
            // (said here, not shown as 0: the card is what's in view while it's typed)
            FitText("Too large", MaterialTheme.typography.displayMedium.copy(fontFamily = Display), p.onCover)
            FitText("The most one entry can be is ${rupees(MaxAmount)}", MaterialTheme.typography.labelMedium, p.onCover.copy(alpha = 0.8f))
        } else if (total == null) {
            Text(
                currencyOf(Money.active).symbol.trim() + " 0",
                style = MaterialTheme.typography.displayMedium.copy(fontFamily = Display), color = p.onCover.copy(alpha = 0.5f),
            )
        } else {
            AnimatedRupees(total, MaterialTheme.typography.displayMedium, p.onCover, roll = false)
        }
        content()
    }
}

