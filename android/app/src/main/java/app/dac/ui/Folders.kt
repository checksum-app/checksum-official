package app.dac.ui

import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import uniffi.dac.GroupSummary
import kotlin.math.abs
import kotlin.math.exp

// =======================================================================================
// Groups as index folders: solid tabbed folders standing one behind another, each showing its
// name and what you owe or are owed. Scrolling riffles them: they part where you're looking,
// lean with the speed of your finger and settle when you stop, a tick under your finger as each
// one passes. Folders still to come rise out of the stack; ones gone by file away at the top.
// =======================================================================================

val FolderTab = 27.dp
/** How much of a folder the next one covers: its tab's height and the sheet's rounded corner. */
private val Tuck = FolderTab + 18.dp

/**
 * Tabs are cut the way a drawer of files is: all one width, each stepped the same distance
 * along from the one in front, from the left edge to the right, then round again. The steps
 * are shorter than a tab, so down the stack they run as one clean diagonal.
 */
const val TabStops = 4
private const val TabPart = 0.37f
private fun tabStart(slot: Int, slots: Int) = (1f - TabPart) * slot / (slots - 1)

/** A folder: a sheet with a tab standing up on its top edge, its sides curving into the sheet. */
class FolderShape(private val slot: Int, private val slots: Int = TabStops, private val tab: Dp = FolderTab, private val corner: Dp = 16.dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = Outline.Generic(path(size, density))

    fun path(size: Size, density: Density): Path = with(density) {
        val w = size.width
        val h = size.height
        val t = tab.toPx()
        val r = corner.toPx()
        val curve = 22.dp.toPx()
        val at = w * tabStart(slot, slots)
        val end = if (slot == slots - 1) w else at + w * TabPart
        Path().apply {
            if (slot == 0) {
                moveTo(0f, r)
                arcTo(Rect(0f, 0f, r * 2, r * 2), 180f, 90f, false)
            } else {
                moveTo(0f, t + r)
                arcTo(Rect(0f, t, r * 2, t + r * 2), 180f, 90f, false)
                lineTo(at - curve * 0.4f, t)
                cubicTo(at + curve * 0.15f, t, at + curve * 0.05f, 0f, at + curve * 0.6f, 0f)
            }
            if (slot == slots - 1) {
                lineTo(w - r, 0f)
                arcTo(Rect(w - r * 2, 0f, w, r * 2), 270f, 90f, false)
            } else {
                lineTo(end - curve * 0.6f, 0f)
                cubicTo(end - curve * 0.05f, 0f, end - curve * 0.15f, t, end + curve * 0.4f, t)
                lineTo(w - r, t)
                arcTo(Rect(w - r * 2, t, w, t + r * 2), 270f, 90f, false)
            }
            lineTo(w, h - r)
            arcTo(Rect(w - r * 2, h - r * 2, w, h), 0f, 90f, false)
            lineTo(r, h)
            arcTo(Rect(0f, h - r * 2, r * 2, h), 90f, 90f, false)
            close()
        }
    }

    override fun equals(other: Any?) = other is FolderShape && other.slot == slot && other.slots == slots && other.tab == tab && other.corner == corner
    override fun hashCode() = slot * 31 + slots
}

/**
 * How hard the folders are being riffled: 0 at rest, towards 1 (or -1, going back) the faster
 * the list moves. It has weight: it lags the finger, and swings past rest once before settling.
 */
@Stable
class Riffle {
    internal var open by mutableFloatStateOf(0f)
}

@Composable
fun rememberRiffle(list: LazyListState, isFolder: (Any?) -> Boolean): Riffle {
    val ctx = LocalContext.current
    val still = remember { runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false) }
    val haptics = rememberHaptics()
    val r = remember { Riffle() }
    LaunchedEffect(list) {
        if (still) return@LaunchedEffect
        while (true) {
            snapshotFlow { list.isScrollInProgress }.first { it }
            var speed = 0f
            var last = withFrameNanos { it }
            var mark = list.layoutInfo.visibleItemsInfo.let { v -> v.getOrNull(v.size / 2) }?.let { it.key to it.offset }
            var passing: Any? = null
            var ticked = 0L
            while (list.isScrollInProgress || abs(r.open) > 0.003f || abs(speed) > 0.02f) {
                val now = withFrameNanos { it }
                val dt = ((now - last) / 1e9f).coerceIn(0.001f, 0.04f)
                last = now
                val info = list.layoutInfo
                val seen = info.visibleItemsInfo
                val moved = mark?.let { (k, at) -> seen.firstOrNull { it.key == k }?.let { at - it.offset } } ?: 0
                mark = seen.getOrNull(seen.size / 2)?.let { it.key to it.offset }
                val pace = moved / dt / info.viewportSize.height.coerceAtLeast(1)          // screens a second
                val aim = (pace / 2.2f).coerceIn(-1f, 1f)
                // a spring chasing the pace
                speed += ((aim - r.open) * 170f - speed * 15f) * dt
                r.open += speed * dt
                // a tick as each folder goes by the middle
                val mid = info.viewportStartOffset + info.viewportSize.height / 2
                val here = seen.lastOrNull { it.offset <= mid && isFolder(it.key) }?.key
                if (here != passing) {
                    if (passing != null && here != null && abs(pace) > 0.15f && now - ticked > 55_000_000L) { haptics.tick(); ticked = now }
                    passing = here
                }
            }
            r.open = 0f
        }
    }
    return r
}

/** One folder's place in the riffle, read from where it is in the list as it's drawn. */
fun Modifier.riffled(list: LazyListState, key: Any, riffle: Riffle): Modifier = graphicsLayer {
    val info = list.layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return@graphicsLayer
    val h = info.viewportSize.height.toFloat()
    if (h <= 0f) return@graphicsLayer
    val y = item.offset - info.viewportStartOffset.toFloat()
    val open = riffle.open
    // parted around the middle: those above lift away, those below drop back
    val u = (y + item.size / 2f - h * 0.5f) / (h * 0.20f)
    val near = exp(-u * u)
    val side = (u / (0.35f + abs(u)))
    val part = side * exp(-u * u * 0.18f) * abs(open) * 20.dp.toPx()
    // still to come: lying back below the bottom edge, rising as they enter
    val zone = 150.dp.toPx()
    val below = ((y + item.size * 0.6f - (h - zone)) / zone).coerceIn(0f, 1f)
    // gone by: slower than the rest at the top, so they file away under the next
    val above = ((zone * 0.75f - y) / (zone * 1.4f)).coerceIn(0f, 1f)
    cameraDistance = 16f * density
    transformOrigin = TransformOrigin(0.5f, 1f)
    rotationX = open * 26f * (0.25f + 0.75f * near) - below * below * 16f + above * 10f
    translationY = part + below * below * 18.dp.toPx() + above * above * 46.dp.toPx()
    val s = 1f + 0.018f * abs(open) * near - 0.05f * above - 0.025f * below
    scaleX = s
    scaleY = s
}

/** The folder as drawn: the shade it throws on the one behind, its card stock, and the light along its top edge. */
private fun Modifier.folder(shape: FolderShape, fill: Color, light: Color, dark: Boolean): Modifier = this
    .drawWithCache {
        val path = shape.path(size, this)
        onDrawBehind { contactShadow(path, if (dark) 2f else 1f) }
    }
    .clip(shape)
    .background(fill)
    .drawWithCache {
        val path = shape.path(size, this)
        onDrawBehind { grain(); edgeLight(path, light) }
    }

/** A folder lying in a stack: the next one covers its lower edge, so it takes that much less room. */
fun Modifier.tucked(): Modifier = layout { m, c ->
    val p = m.measure(c)
    layout(p.width, (p.height - Tuck.roundToPx()).coerceAtLeast(0)) { p.place(0, 0) }
}

/** The bare folder, with something on its tab and something on its front. */
@Composable
fun Folder(
    slot: Int, fill: Color, ink: Color, modifier: Modifier = Modifier, press: Modifier = Modifier,
    tab: @Composable RowScope.() -> Unit, front: @Composable ColumnScope.() -> Unit,
) {
    val shape = remember(slot) { FolderShape(slot) }
    val dark = Palette.dark
    // pale card stock catches more light than deep
    val light = Color.White.copy(alpha = if (dark) 0.24f else if (luminance(ink) > 0.5f) 0.42f else 0.95f)
    Column(modifier.fillMaxWidth().folder(shape, fill, light, dark).then(press)) {
        Row(Modifier.fillMaxWidth().height(FolderTab)) {
            if (slot > 0) Spacer(Modifier.weight(tabStart(slot, TabStops)))
            Row(Modifier.weight(TabPart).height(FolderTab).padding(start = if (slot == 0) 16.dp else 20.dp, end = if (slot == TabStops - 1) 14.dp else 18.dp, top = 3.dp), verticalAlignment = Alignment.CenterVertically) { tab() }
            if (slot < TabStops - 1) Spacer(Modifier.weight(1f - TabPart - tabStart(slot, TabStops)))
        }
        front()
    }
}

/** A group's colours under the person's choice: its own (the same on everyone's phone), or the theme's. */
@Composable
fun folderLook(id: String, name: String): GroupLook {
    val p = Palette
    return remember(id, name, p) {
        val own = groupLook(id, name)
        if (p.folders == Folders.Own) own else themeFolder(p.cover, Math.floorMod(id.fold(17) { h, c -> h * 31 + c.code }, 8)).let { (a, b) -> GroupLook(a, b, own.glyph) }
    }
}

/** A folder's solid colour: the group's, a little deeper at night. */
@Composable
fun GroupLook.solid(): Color = if (Palette.dark) lerp(top, bottom, 0.34f) else top

/**
 * A group's folder. Its name and where you stand, and nothing else: the tab says how many are
 * in it, or what needs you. A settled group's folder is pale paper in the same colour, so the
 * open ones stand out. Holding it ([peek]) opens it a little: the last thing that happened, who's in it, how
 * much is paid back, and pin and archive.
 */
@Composable
fun GroupFolder(
    g: GroupSummary, glance: Glance?, i: Int, peek: Boolean,
    onPeek: () -> Unit, onPin: (() -> Unit)?, onArchive: (() -> Unit)?, modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    val p = Palette
    val look = folderLook(g.id, g.name)
    val haptics = rememberHaptics()
    val open = isOpen(g, glance)
    val settled = remember(p, look) { lerp(p.card, look.top, if (p.dark) 0.30f else 0.24f) }
    val fill = if (open) look.solid() else settled
    val ink = if (open) Color.White else p.ink
    val soft = if (open) Color.White.copy(alpha = 0.82f) else remember(p, settled) { readable(p.muted, listOf(settled), 4.5f) }
    val actions = listOfNotNull(
        onPin?.let { (if (g.pinned) "Unpin" else "Pin") to it },
        onArchive?.let { (if (g.archived) "Restore" else "Archive") to it },
    )
    Folder(
        Math.floorMod(i, TabStops), fill, ink, modifier,
        // the whole folder, tab and all (it doesn't shrink on press, which would pull it out of the stack)
        press = Modifier.combinedClickable(onLongClick = { haptics.swipeThreshold(); onPeek() }, onLongClickLabel = "Peek") { haptics.tap(); onClick() }.semantics { customActions = actions.map { (l, run) -> CustomAccessibilityAction(l) { run(); true } } },
        tab = {
            if (g.pinned) Icon(PinIcon, "Pinned", tint = ink, modifier = Modifier.padding(end = 5.dp).size(13.dp))
            else Icon(look.glyph ?: Glyphs.Folder, null, tint = ink, modifier = Modifier.padding(end = 5.dp).size(13.dp))
            FitText(
                when {
                    g.removed -> "Removed"
                    g.nameTaken != null -> "Name taken"
                    !g.isMember -> "Joining"
                    g.conflicts > 0u -> "${g.conflicts} to review"
                    g.pendingJoins > 0u -> "${g.pendingJoins} waiting"
                    g.members == 1u -> "Just you"
                    else -> "${g.members} people"
                },
                MaterialTheme.typography.labelSmall, ink,
            )
        },
    ) {
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SlideText(g.name, MaterialTheme.typography.titleLarge, ink) }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.widthIn(max = 150.dp), horizontalAlignment = Alignment.End) {
                    if (open && g.myNet == 0L) {
                        FitText("Even", MaterialTheme.typography.titleLarge, ink, end = true)
                        FitText("still to pay and collect", MaterialTheme.typography.labelSmall, soft, end = true)
                    } else if (open) {
                        FitText(rupeesAbs(g.myNet, g.currency), MaterialTheme.typography.titleLarge, ink, end = true)
                        Text(if (g.myNet > 0) "you get" else "you owe", style = MaterialTheme.typography.labelSmall, color = soft, maxLines = 1)
                    } else Text("Settled", style = MaterialTheme.typography.labelLarge, color = soft, maxLines = 1)
                }
            }
            AnimatedVisibility(
                peek,
                enter = expandVertically(spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
                exit = shrinkVertically(spring(stiffness = Spring.StiffnessMedium)) + fadeOut(),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(latestLine(glance?.latest, g.myName, g.currency), style = MaterialTheme.typography.bodyMedium, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (g.people.isNotEmpty()) {
                            AvatarStack(g.people, 28.dp, max = 5)
                            Spacer(Modifier.width(10.dp))
                        }
                        Text(
                            listOfNotNull(
                                glance?.settled?.let { f -> if (f >= 1f) "All paid back" else "${(f * 100).toInt()}% paid back" },
                                if (g.lastSyncMs > 0) "synced ${ago(g.lastSyncMs)}" else if (glance?.hasPhones == true) "not synced yet" else null,
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium, color = soft, maxLines = 2,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        (listOf("Open" to onClick) + actions).forEach { (label, run) ->
                            Box(
                                Modifier.height(38.dp).clip(RoundedCornerShape(50)).border(1.5.dp, ink.copy(alpha = 0.45f), RoundedCornerShape(50)).bouncyClick(onClick = run).padding(horizontal = 16.dp),
                                contentAlignment = Alignment.Center,
                            ) { Text(label, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1, softWrap = false) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(Tuck))
        }
    }
}

