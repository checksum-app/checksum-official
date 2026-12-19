package app.dac.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

// =======================================================================================
// Inside a folder: the group's card and its few actions lie on the folder itself, and under
// them the sheets it holds, each with an index tab standing up from it. The sheet you're on is
// in front, its tab running into the paper; the others stand behind, a little lower the further
// back they are. Scrolled, the tabs stay at the top, so another sheet is always one tap away.
// =======================================================================================

private val TabHigh = 50.dp
/** How far each tab runs under its neighbour. */
private val TabLap = 9.dp

/** The folder's own colour down to the tabs (the item [key]), in card stock, and the paper's grain under everything. */
fun Modifier.folderInside(list: LazyListState, key: Any, color: Color): Modifier = drawBehind {
    val info = list.layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.key == key }
    // (before anything's laid out, and while the tabs are still below the screen, it's all folder)
    val bottom = if (item == null) size.height else (item.offset - info.viewportStartOffset + item.size).toFloat()
    if (bottom > 0f) drawRect(color, Offset.Zero, Size(size.width, bottom))
    grain(drift = bottom)
}

/** Wider than the list's side padding lets it be, by [by] on each side: out to the edge of the glass. */
fun Modifier.bleed(by: Dp): Modifier = layout { m, c ->
    val b = by.roundToPx()
    val w = c.maxWidth + 2 * b
    val p = m.measure(c.copy(minWidth = w, maxWidth = w))
    layout(c.maxWidth, p.height) { p.place(-b, 0) }
}

/** One tab: rounded at the top, its feet sweeping out into the sheet it stands on. */
private fun DrawScope.tabPath(x: Float, w: Float, top: Float): Path {
    val r = 11.dp.toPx()
    val foot = 9.dp.toPx()
    val h = size.height
    return Path().apply {
        moveTo(x - foot, h)
        quadraticTo(x, h, x, h - foot)
        lineTo(x, top + r)
        arcTo(Rect(x, top, x + r * 2, top + r * 2), 180f, 90f, false)
        lineTo(x + w - r, top)
        arcTo(Rect(x + w - r * 2, top, x + w, top + r * 2), 270f, 90f, false)
        lineTo(x + w, h - foot)
        quadraticTo(x + w, h, x + w + foot, h)
        close()
    }
}

/**
 * The index tabs. [selected]: which of [labels] is in front; -1, none of them (a sheet without a
 * tab is). They sit on [folder] and the front one is the [sheet]'s own paper.
 */
@Composable
fun IndexTabs(labels: List<String>, selected: Int, folder: Color, sheet: Color, onTab: (Int) -> Unit, modifier: Modifier = Modifier) {
    val dark = Palette.dark
    val ink = Ink
    val haptics = rememberHaptics()
    val fronts = labels.indices.map { i -> animateFloatAsState(if (i == selected) 1f else 0f, spring(dampingRatio = 0.68f, stiffness = 520f), label = "front") }
    val backs = labels.indices.map { i ->
        animateFloatAsState(if (selected < 0) 1f else (abs(i - selected) - 1).coerceAtLeast(0).toFloat(), spring(dampingRatio = 0.8f, stiffness = 420f), label = "back")
    }
    val behind = remember(folder, dark) { lerp(folder, Color.Black, if (dark) 0.34f else 0.26f) }
    val further = remember(folder, dark) { lerp(folder, Color.Black, if (dark) 0.48f else 0.40f) }
    val measurer = rememberTextMeasurer()
    val base = MaterialTheme.typography.titleSmall
    BoxWithConstraints(
        modifier.fillMaxWidth().height(TabHigh).clipToBounds().drawBehind {
            // (what scrolls goes under them, never through)
            drawRect(folder)
            grain()
            val side = 10.dp.toPx()
            val lap = TabLap.toPx()
            val w = (size.width - side * 2 + lap * (labels.size - 1)) / labels.size
            fun one(i: Int) {
                val f = fronts[i].value.coerceIn(-0.2f, 1.2f)
                val b = backs[i].value
                val path = tabPath(side + (w - lap) * i, w, (5f + 2.2f * b - 4f * f).dp.toPx())
                contactShadow(path, if (dark) 2f else 1.3f)
                drawPath(path, lerp(lerp(behind, further, (b / 2f).coerceIn(0f, 1f)), sheet, f.coerceIn(0f, 1f)))
                edgeLight(path, Color.White.copy(alpha = if (dark) 0.16f + 0.06f * f.coerceIn(0f, 1f) else 0.24f + 0.6f * f.coerceIn(0f, 1f)), reach = 26.dp)
            }
            // furthest back first, the one in front last, its paper carrying on below
            labels.indices.sortedWith(compareBy({ fronts[it].value }, { -backs[it].value })).forEach(::one)
        }.selectableGroup(),
    ) {
        val density = LocalDensity.current
        val side = 10.dp
        val w = (maxWidth - side * 2 + TabLap * (labels.size - 1)) / labels.size
        val room = with(density) { (w - TabLap - 12.dp).toPx() }
        val widest = labels.maxOf { measurer.measure(it, base.copy(fontWeight = FontWeight.Bold), maxLines = 1, softWrap = false).size.width }
        val style = if (widest > room) base.copy(fontSize = (base.fontSize.value * room / widest).coerceAtLeast(9f).sp) else base
        Row(Modifier.fillMaxWidth().padding(horizontal = side + TabLap / 2)) {
            labels.forEachIndexed { i, l ->
                Box(
                    Modifier.weight(1f).fillMaxHeight()
                        .clickable(remember { MutableInteractionSource() }, null) { if (i != selected) haptics.tick(); onTab(i) }
                        .semantics { role = Role.Tab; this.selected = i == selected },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        l, style = style, maxLines = 1, softWrap = false, fontWeight = if (i == selected) FontWeight.Bold else FontWeight.SemiBold,
                        color = lerp(Color.White.copy(alpha = 0.86f), ink, fronts[i].value.coerceIn(0f, 1f)),
                        modifier = Modifier.graphicsLayer { translationY = (3.5f - 2f * fronts[i].value).dp.toPx() },
                    )
                }
            }
        }
    }
}

/** A sheet coming to the front: it slides in from the side its tab is on. */
@Stable
class SheetTurn internal constructor(internal val way: Float) {
    /** 0: at its side still, and not to be seen; 1: in place. */
    internal val t = Animatable(if (way == 0f) 1f else 0f)
}

@Composable
fun rememberSheetTurn(tab: Int): SheetTurn {
    val was = remember { intArrayOf(tab) }
    // (made together with the new sheet, at its side from the very first frame: put there a moment
    // later, the sheet had already been seen in place, and blinked out before it slid in)
    val turn = remember(tab) { SheetTurn(way = (tab - was[0]).coerceIn(-1, 1).toFloat()) }
    LaunchedEffect(turn) {
        was[0] = tab
        turn.t.animateTo(1f, spring(dampingRatio = 0.82f, stiffness = 360f))
    }
    return turn
}

fun Modifier.turned(turn: SheetTurn): Modifier = graphicsLayer {
    translationX = turn.way * 52.dp.toPx() * (1f - turn.t.value)
    alpha = (turn.t.value * 1.5f).coerceIn(0f, 1f)
}

/** A folder's few main actions, straight on its card: an icon over its label, no bar around them. */
@Composable
fun FolderActions(actions: List<BarAction>, ink: Color) {
    val measurer = rememberTextMeasurer()
    val base = MaterialTheme.typography.labelLarge
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = with(LocalDensity.current) { (maxWidth / actions.size - 8.dp).toPx() }
        val widest = actions.maxOf { measurer.measure(it.label, base, maxLines = 1, softWrap = false).size.width }
        val style = if (widest > room) base.copy(fontSize = (base.fontSize.value * room / widest).coerceAtLeast(9f).sp) else base
        Row(Modifier.fillMaxWidth()) {
            actions.forEach { a ->
                Column(
                    Modifier.weight(1f).heightIn(min = 64.dp).bouncyClick(onClick = a.run).semantics { selected = a.on }.padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Icon(a.icon, null, tint = ink, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.height(5.dp))
                    Text(a.label, style = style, color = ink, maxLines = 1, softWrap = false)
                    // which of them the sheet in front belongs to, when it has no tab of its own
                    Box(Modifier.padding(top = 3.dp).size(width = 18.dp, height = 2.5.dp).drawBehind { if (a.on) drawRoundRect(ink, cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height)) })
                }
            }
        }
    }
}
