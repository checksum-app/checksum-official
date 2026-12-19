package app.dac.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign

private val TileWidth = 76.dp

/**
 * People to pick one of, in a row that scrolls sideways. It opens on whoever is [picked]: in a
 * bigger group they were often past its edge, and it looked as if nobody was.
 */
@Composable
fun PeopleRow(names: List<String>, picked: String, tile: @Composable (String) -> Unit) {
    if (names.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 4.dp
        val (wide, step) = with(LocalDensity.current) { TileWidth.roundToPx() to TileWidth.roundToPx() + gap.roundToPx() }
        val view = constraints.maxWidth
        val at = names.indexOf(picked)
        val middle = (at * step - (view - wide) / 2).coerceAtLeast(0)
        val scroll = rememberScrollState(middle)
        // picked while half past the edge: all of them comes into view
        LaunchedEffect(picked, view) {
            if (at >= 0 && (at * step < scroll.value || at * step + wide > scroll.value + view)) scroll.animateScrollTo(middle)
        }
        Row(Modifier.horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(gap)) { names.forEach { tile(it) } }
    }
}

/**
 * A person you can pick: a big avatar with a coloured ring and a tick that pops in. With
 * [dimWhenOff] an unpicked tile shrinks and fades (toggle lists); otherwise it's a plain
 * single choice (who paid). [sub] is a line under the name (their share), rolling on change.
 */
@Composable
fun PersonTile(name: String, label: String, selected: Boolean, ring: Color, sub: String? = null, dimWhenOff: Boolean = false, onClick: () -> Unit) {
    val springy = spring<Float>(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 600f)
    val scale by animateFloatAsState(if (selected || !dimWhenOff) 1f else 0.88f, springy, label = "tile")
    val alpha by animateFloatAsState(if (selected || !dimWhenOff) 1f else 0.42f, label = "fade")
    val ringW by animateDpAsState(if (selected) 3.dp else 0.dp, spring(stiffness = 700f), label = "ring")
    val ringC by animateColorAsState(if (selected) ring else Color.Transparent, label = "ringc")
    Column(
        Modifier
            .width(TileWidth)
            .clip(RoundedCornerShape(18.dp))
            .bouncyClick(haptic = false, onClick = onClick)
            .padding(vertical = 6.dp)
            .graphicsLayer { this.alpha = alpha },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(60.dp).scale(scale)) {
            Box(Modifier.size(60.dp).border(ringW, ringC, CircleShape).padding(5.dp), contentAlignment = Alignment.Center) {
                // a choice, not a link: tapping the avatar picks the tile
                CompositionLocalProvider(LocalOpenMember provides null) { Avatar(name, 50.dp) }
            }
            androidx.compose.animation.AnimatedVisibility(
                selected,
                enter = scaleIn(spring(dampingRatio = 0.4f, stiffness = 700f)) + fadeIn(),
                exit = scaleOut() + fadeOut(),
                modifier = Modifier.align(Alignment.BottomEnd),
            ) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(ring).border(2.dp, Card, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(13.dp))
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        // clear of the tile's round corners, which took a bite out of a long name's last letter
        val clear = Modifier.padding(horizontal = 4.dp)
        FitText(label, MaterialTheme.typography.labelMedium.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium), if (selected) Ink else Muted, clear)
        if (sub != null) {
            AnimatedContent(
                sub,
                transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut()) },
                label = "sub",
            ) { FitText(it, MaterialTheme.typography.labelSmall, if (selected) Brand else Faint, clear) }
        }
    }
}

/**
 * Who carries how much of the bill, as one bar: a segment per person in their colour, each
 * sliding to its new width when the split changes, with a hairline of surface between them.
 */
@Composable
fun SplitBar(names: List<String>, amounts: Map<String, Long>, total: Long?) {
    val colors = names.map { personColorOf(it) }
    val fracs = names.map { n ->
        key(n) {
            val f = if (total != null && total > 0) (amounts[n] ?: 0L).toFloat() / total else 0f
            animateFloatAsState(f, spring(dampingRatio = 0.75f, stiffness = 260f), label = "seg").value
        }
    }
    val track = CardAlt
    Canvas(Modifier.fillMaxWidth().height(16.dp).clip(RoundedCornerShape(50)).background(track)) {
        val gap = 2.dp.toPx()
        var x = 0f
        fracs.forEachIndexed { i, f ->
            val w = f * size.width
            if (w > 1f) {
                drawRoundRect(colors[i], Offset(x, 0f), Size((w - gap).coerceAtLeast(1f), size.height), CornerRadius(3.dp.toPx()))
                x += w
            }
        }
    }
}

/** − n + with the number rolling up or down. */
@Composable
fun Stepper(count: Long, onChange: (Long) -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(CardAlt).border(1.dp, Line, RoundedCornerShape(50)).padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepButton(plus = false, enabled = count > 0) { onChange((count - 1).coerceAtLeast(0)) }
        // A fixed slot the size of the buttons, the number centred in it both ways: the display
        // font's extra line spacing is trimmed so the digit sits on the buttons' midline.
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
            AnimatedContent(
                count,
                transitionSpec = {
                    val up = targetState > initialState
                    (slideInVertically { if (up) it else -it } + fadeIn()) togetherWith (slideOutVertically { if (up) -it else it } + fadeOut())
                },
                label = "count",
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    it.toString(),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = Display,
                        textAlign = TextAlign.Center,
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
                    ),
                    color = if (it > 0) Ink else Faint,
                    maxLines = 1,
                )
            }
        }
        StepButton(plus = true, enabled = count < 99) { onChange(count + 1) }
    }
}

/** − or +, drawn as bars so they sit at the exact centre of the circle in every font. */
@Composable
private fun StepButton(plus: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val ink = if (enabled) Brand else Faint
    Box(
        Modifier.size(34.dp).clip(CircleShape).background(if (enabled) BrandTint else Color.Transparent)
            .bouncyClick(enabled = enabled, haptic = false, onClick = onClick)
            .semantics { contentDescription = if (plus) "One more share" else "One less share" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(12.dp)) {
            val w = 2.dp.toPx()
            val r = CornerRadius(w / 2, w / 2)
            drawRoundRect(ink, Offset(0f, (size.height - w) / 2), Size(size.width, w), r)
            if (plus) drawRoundRect(ink, Offset((size.width - w) / 2, 0f), Size(w, size.height), r)
        }
    }
}

/**
 * For exact amounts: how much of the price is handed out yet. Fills as people get amounts,
 * turns the owed colour when it adds up exactly and the owes colour when it's over.
 */
@Composable
fun RemainingMeter(total: Long?, assigned: Long) {
    val t = total ?: 0L
    val frac by animateFloatAsState(if (t > 0) (assigned.toFloat() / t).coerceIn(0f, 1f) else 0f, spring(dampingRatio = 0.8f, stiffness = 300f), label = "meter")
    val color by animateColorAsState(
        when {
            t == 0L -> Faint
            assigned == t -> Owed
            assigned > t -> Owes
            else -> Brand
        },
        label = "meterc",
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(50)).background(CardAlt)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(frac).clip(RoundedCornerShape(50)).background(color))
        }
        val msg = when {
            total == null -> "Enter the price first"
            assigned == t -> "Adds up exactly"
            assigned > t -> "Over by ${rupeesAbs(assigned - t)}"
            else -> "${rupeesAbs(t - assigned)} left to assign"
        }
        AnimatedContent(msg, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "meterm") {
            Text(it, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
        }
    }
}
