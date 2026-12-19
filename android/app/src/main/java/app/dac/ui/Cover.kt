package app.dac.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// =======================================================================================
// The cover: the solid block of colour home and every group open with, the balance card lying
// half on it. Home's is the theme colour; a group's is its folder's, so opening a folder and
// being inside it look like one thing. Under the card, one solid bar of actions.
// =======================================================================================

/**
 * Draws the cover behind a list: from the top down to [reach] of the way through the item
 * [key], moving with it as the list scrolls.
 */
fun Modifier.cover(list: LazyListState, key: Any, color: Color, reach: Float = 0.62f): Modifier = drawBehind {
    val info = list.layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return@drawBehind
    val bottom = item.offset - info.viewportStartOffset + item.size * reach
    if (bottom > 0f) drawRect(color, Offset.Zero, Size(size.width, bottom))
}

/**
 * Whether the status bar's icons are pale, asked for by whichever screen is on top (its cover
 * runs under them). With nobody asking, they follow the theme.
 */
@Stable
class StatusIcons {
    internal val asks = mutableStateListOf<Pair<Any, Boolean>>()
    val pale: Boolean? get() = asks.lastOrNull()?.second
}

val LocalStatusIcons = staticCompositionLocalOf { StatusIcons() }

/** While this is on screen, the status bar's icons match lettering in [ink]. */
@Composable
fun StatusIconsLike(ink: Color) {
    val host = LocalStatusIcons.current
    val pale = luminance(ink) > 0.4f
    DisposableEffect(host, pale) {
        val ask = Any() to pale
        host.asks += ask
        onDispose { host.asks.removeAll { it.first === ask.first } }
    }
}

/** One action on a [SolidBar]. [live]: something is going on there, shown by a ping in place of its icon. */
class BarAction(val label: String, val icon: ImageVector, val live: Boolean = false, val on: Boolean = false, val shorter: String? = null, val run: () -> Unit)

/**
 * A screen's few main actions in one solid bar, divided by hairlines. [stacked]: each icon
 * over its label, for four or more. The labels share one size, the largest that fits them all.
 */
@Composable
fun SolidBar(actions: List<BarAction>, stacked: Boolean = false) {
    val p = Palette
    val measurer = rememberTextMeasurer()
    val base = if (stacked) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val room = with(density) { (maxWidth / actions.size - (if (stacked) 10.dp else 46.dp)).toPx() }
        fun wide(s: String) = measurer.measure(s, base, maxLines = 1, softWrap = false).size.width
        // a long label ("Sync · 2 nearby") steps down to its short form before everything shrinks
        val labels = actions.map { a -> if (a.shorter != null && wide(a.label) > room) a.shorter else a.label }
        val widest = labels.maxOf { wide(it) }
        val style = if (widest > room) base.copy(fontSize = (base.fontSize.value * room / widest).coerceAtLeast(9f).sp) else base
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(RoundedCornerShape(PanelCorner)).background(p.bar),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actions.forEachIndexed { i, a ->
                if (i > 0) Box(Modifier.width(1.dp).height(22.dp).background(p.onBar.copy(alpha = 0.18f)))
                BarButton(a, labels[i], style, stacked, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun BarButton(a: BarAction, label: String, style: TextStyle, stacked: Boolean, modifier: Modifier) {
    val ink = Palette.onBar
    val mark: @Composable () -> Unit = {
        // (the dot takes an icon's room, so its label stays in line with the others)
        Box(Modifier.size(if (stacked) 22.dp else 18.dp), contentAlignment = Alignment.Center) {
            if (a.live) PingDot(Brandmark.Mint) else Icon(a.icon, null, tint = ink, modifier = Modifier.fillMaxSize())
        }
    }
    val area = modifier.fillMaxHeight().heightIn(min = if (stacked) 68.dp else 56.dp).background(if (a.on) ink.copy(alpha = 0.14f) else Color.Transparent).bouncyClick(onClick = a.run)
    if (stacked) Column(area.padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        mark()
        Spacer(Modifier.height(5.dp))
        Text(label, style = style, color = ink, maxLines = 1, softWrap = false)
    } else Row(area, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        mark()
        Spacer(Modifier.width(7.dp))
        Text(label, style = style, color = ink, maxLines = 1, softWrap = false)
    }
}
