package app.dac.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

// =======================================================================================
// Shape and room: the balance card keeps a bank card's proportions wherever it lies, and a
// screen with room to spare (a phone on its side, an unfolded one, a tablet) puts the card
// and its actions beside the list instead of stretching them across it.
// =======================================================================================

/** A bank card's width over its height (85.6 by 54 mm). */
const val CardRatio = 1.586f
private val CardMax = 400.dp

/**
 * A balance card's size: as wide as there's room for, up to [CardMax], and a bank card's
 * height for that width. Very large text may make it taller, never shorter.
 */
fun Modifier.bankCard(): Modifier = widthIn(max = CardMax).fillMaxWidth().layout { m, c ->
    val h = (c.maxWidth / CardRatio).roundToInt().coerceIn(c.minHeight, c.maxHeight)
    val p = m.measure(c.copy(minHeight = h))
    layout(p.width, p.height) { p.place(0, 0) }
}

/** Room for two panes side by side. */
@Composable
fun isWide(): Boolean = LocalConfiguration.current.screenWidthDp >= 600

/** Too little height to keep anything pinned above what scrolls. */
@Composable
fun isShort(): Boolean = LocalConfiguration.current.screenHeightDp < 560

private val edges @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

/** The left pane of a wide screen, in the cover's colour out to the edge of the glass. */
@Composable
fun SidePane(color: Color, content: @Composable ColumnScope.() -> Unit) {
    val w: Dp = (LocalConfiguration.current.screenWidthDp * 0.44f).coerceIn(290f, 432f).dp
    Column(
        Modifier.fillMaxHeight().background(color).windowInsetsPadding(edges.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)).width(w),
        horizontalAlignment = Alignment.CenterHorizontally, content = content,
    )
}

/** Keeps the right pane clear of a camera or buttons on that side. */
@Composable
fun Modifier.endEdge(): Modifier = windowInsetsPadding(edges.only(WindowInsetsSides.End))

/**
 * A page that says something, then asks: one under the other, at a comfortable width. On a phone
 * held sideways they go side by side: there the words alone fill the height, and nothing would
 * show that there's anything below them to tap.
 */
@Composable
fun SayThenAsk(side: Dp, gap: Dp, say: @Composable ColumnScope.() -> Unit, ask: @Composable ColumnScope.() -> Unit) {
    val rows = Arrangement.spacedBy(gap)
    if (isWide() && isShort()) {
        Row(Modifier.fillMaxSize().padding(horizontal = side), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = rows, content = say)
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = rows, content = ask)
        }
    } else {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = side), verticalArrangement = rows) { say(); ask() }
    }
}

/** A screen that is one column: on a wide one it stays a comfortable width, in the middle. */
@Composable
fun OneColumn(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Page).windowInsetsPadding(edges.only(WindowInsetsSides.Horizontal)), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = 640.dp).fillMaxSize()) { content() }
    }
}
