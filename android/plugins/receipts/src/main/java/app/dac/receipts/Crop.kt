package app.dac.receipts

import androidx.compose.foundation.systemGestureExclusion
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.dac.plugin.LocalPluginColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** The part of a page to read, as fractions of the page after [turns] quarter turns clockwise. */
internal data class Crop(val l: Float = 0f, val t: Float = 0f, val r: Float = 1f, val b: Float = 1f, val turns: Int = 0) {
    val whole get() = l <= 0.001f && t <= 0.001f && r >= 0.999f && b >= 0.999f
    /** The same part of the page once it's turned a further quarter clockwise. */
    fun turned() = Crop(1f - b, l, 1f - t, r, (turns + 1) % 4)
}

/** Smallest crop, as a fraction of the page's side. */
internal const val MinSide = 0.08f

internal enum class Grab { TL, TR, BL, BR, L, T, R, B, MOVE, NONE }

/**
 * The page cut to [crop]: a new JPEG beside it, or the page itself when nothing was cut or
 * turned (or it couldn't be decoded).
 */
internal suspend fun applyCrop(path: String, crop: Crop): String = withContext(Dispatchers.IO) {
    if (crop.whole && crop.turns == 0) return@withContext path
    runCatching {
        val raw = BitmapFactory.decodeFile(path) ?: return@runCatching path
        val turned = if (crop.turns == 0) raw
        else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(90f * crop.turns) }, true).also { raw.recycle() }
        val x = (crop.l * turned.width).roundToInt().coerceIn(0, turned.width - 1)
        val y = (crop.t * turned.height).roundToInt().coerceIn(0, turned.height - 1)
        val w = ((crop.r - crop.l) * turned.width).roundToInt().coerceIn(1, turned.width - x)
        val h = ((crop.b - crop.t) * turned.height).roundToInt().coerceIn(1, turned.height - y)
        val cut = if (x == 0 && y == 0 && w == turned.width && h == turned.height) turned else Bitmap.createBitmap(turned, x, y, w, h)
        val out = File(path.removeSuffix(".jpg") + "-cut.jpg")
        out.outputStream().use { cut.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        if (cut !== turned) cut.recycle()
        turned.recycle()
        File(path).delete()
        out.path
    }.getOrDefault(path)
}

/** A page small enough to show and turn quickly (its longest side at most [max] px). */
private fun preview(path: String, max: Int = 1600): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= max) sample *= 2
    return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
}

private fun turn(b: Bitmap, turns: Int): Bitmap =
    if (turns % 4 == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(90f * turns) }, true)

/**
 * Crop the pages before they're read: drag the corners or edges to fit the bill (or drag the
 * frame to move it), turn the page a quarter at a time, or take the whole photo. One page at a
 * time; [onDone] gets a [Crop] per page, [onCancel] means the scan is dropped.
 */
@Composable
internal fun CropPages(pages: List<String>, onDone: (List<Crop>) -> Unit, onCancel: () -> Unit) {
    val c = LocalPluginColors.current
    val crops = remember(pages) { mutableStateListOf<Crop>().apply { repeat(pages.size) { add(Crop()) } } }
    var page by remember(pages) { mutableIntStateOf(0) }
    var source by remember { mutableStateOf<Bitmap?>(null) }
    var shown by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(pages, page) {
        shown = null
        source = null
        source = withContext(Dispatchers.IO) { runCatching { preview(pages[page]) }.getOrNull() }
        // can't show it: read it as it is, and go on to the next page
        if (source == null) { if (page < pages.lastIndex) page++ else onDone(crops.toList()) }
    }
    val turns = crops.getOrNull(page)?.turns ?: 0
    LaunchedEffect(source, turns) {
        val s = source ?: return@LaunchedEffect
        shown = withContext(Dispatchers.Default) { turn(s, turns).asImageBitmap() }
    }
    val last = page == pages.lastIndex
    // the brand's navy on every theme: a photo reads best on dark
    val backdrop = Color(0xFF0B1426)

    Dialog(
        onDismissRequest = { if (page > 0) page-- else onCancel() },
        // (to the edges of the glass, with what's on it kept clear of the bars and the camera)
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false),
    ) {
        Column(Modifier.fillMaxSize().background(backdrop).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).clickable { onCancel() },
                    contentAlignment = Alignment.Center,
                ) { Icon(CloseIcon, "Cancel scan", tint = Color.White, modifier = Modifier.size(22.dp)) }
                Spacer(Modifier.width(4.dp))
                Column(Modifier.weight(1f)) {
                    Text("Crop the bill", style = MaterialTheme.typography.titleMedium, color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Fit the frame to the bill. Leave out the table and anything around it.",
                        style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.65f),
                    )
                }
                if (pages.size > 1) Text(
                    "${page + 1} of ${pages.size}", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.1f)).padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                val img = shown
                if (img == null) CircularProgressIndicator(color = c.brand, strokeWidth = 3.dp, modifier = Modifier.size(36.dp))
                else CropFrame(img, crops[page], c.brand) { crops[page] = it }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, bottom = 16.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ToolButton(RotateIcon, "Rotate") { crops[page] = crops[page].turned() }
                ToolButton(ExpandIcon, "Whole photo", enabled = !crops[page].whole) { crops[page] = Crop(turns = crops[page].turns) }
                Spacer(Modifier.weight(1f))
                Text(
                    if (last) "Read bill" else "Next page",
                    style = MaterialTheme.typography.labelLarge, color = c.onBrand, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(c.brandFill)
                        .clickable {
                            // (not before the page is on screen: a quick second tap on "Next page" would
                            // go past one nobody had seen)
                            if (shown != null) { if (last) onDone(crops.toList()) else { shown = null; page++ } }
                        }
                        .padding(horizontal = 22.dp, vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val tint = Color.White.copy(alpha = if (enabled) 0.92f else 0.35f)
    Column(
        Modifier.clip(RoundedCornerShape(14.dp)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = tint)
    }
}

/** The page, fitted to the space, with the frame over it: outside the frame is dimmed. */
@Composable
private fun CropFrame(img: ImageBitmap, crop: Crop, accent: Color, onChange: (Crop) -> Unit) {
    val now by rememberUpdatedState(crop)
    val change by rememberUpdatedState(onChange)
    val density = LocalDensity.current
    val reach = with(density) { 30.dp.toPx() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val bw = constraints.maxWidth.toFloat()
        val bh = constraints.maxHeight.toFloat()
        val scale = minOf(bw / img.width, bh / img.height)
        val dw = img.width * scale
        val dh = img.height * scale
        val ox = (bw - dw) / 2
        val oy = (bh - dh) / 2
        var grab by remember { mutableStateOf(Grab.NONE) }
        Canvas(
            Modifier.fillMaxSize().pointerInput(dw, dh, ox, oy) {
                detectDragGestures(
                    onDragStart = { p -> grab = grabAt(p, now, ox, oy, dw, dh, reach) },
                    onDragEnd = { grab = Grab.NONE },
                    onDragCancel = { grab = Grab.NONE },
                ) { e, d ->
                    if (grab == Grab.NONE) return@detectDragGestures
                    e.consume()
                    change(moved(now, grab, d.x / dw, d.y / dh))
                }
            },
        ) {
            drawImage(
                img, srcOffset = IntOffset.Zero, srcSize = IntSize(img.width, img.height),
                dstOffset = IntOffset(ox.roundToInt(), oy.roundToInt()), dstSize = IntSize(dw.roundToInt(), dh.roundToInt()),
            )
            val l = ox + crop.l * dw; val t = oy + crop.t * dh
            val r = ox + crop.r * dw; val b = oy + crop.b * dh
            val dim = Color.Black.copy(alpha = 0.55f)
            drawRect(dim, Offset(ox, oy), Size(dw, t - oy))
            drawRect(dim, Offset(ox, b), Size(dw, oy + dh - b))
            drawRect(dim, Offset(ox, t), Size(l - ox, b - t))
            drawRect(dim, Offset(r, t), Size(ox + dw - r, b - t))
            // thirds, faint, while the frame is being moved
            if (grab != Grab.NONE) for (k in 1..2) {
                val x = l + (r - l) * k / 3; val y = t + (b - t) * k / 3
                drawLine(Color.White.copy(alpha = 0.35f), Offset(x, t), Offset(x, b), 1.dp.toPx())
                drawLine(Color.White.copy(alpha = 0.35f), Offset(l, y), Offset(r, y), 1.dp.toPx())
            }
            drawRect(Color.White.copy(alpha = 0.9f), Offset(l, t), Size(r - l, b - t), style = Stroke(1.5.dp.toPx()))
            // corner brackets and edge bars, in the brand's green
            val arm = minOf(22.dp.toPx(), (r - l) / 3, (b - t) / 3)
            val w = 4.dp.toPx()
            fun bracket(x: Float, y: Float, sx: Float, sy: Float) {
                drawLine(accent, Offset(x, y), Offset(x + sx * arm, y), w, StrokeCap.Round)
                drawLine(accent, Offset(x, y), Offset(x, y + sy * arm), w, StrokeCap.Round)
            }
            bracket(l, t, 1f, 1f); bracket(r, t, -1f, 1f); bracket(l, b, 1f, -1f); bracket(r, b, -1f, -1f)
            val bar = minOf(14.dp.toPx(), (r - l) / 6, (b - t) / 6)
            val cx = (l + r) / 2; val cy = (t + b) / 2
            drawLine(accent, Offset(cx - bar, t), Offset(cx + bar, t), w, StrokeCap.Round)
            drawLine(accent, Offset(cx - bar, b), Offset(cx + bar, b), w, StrokeCap.Round)
            drawLine(accent, Offset(l, cy - bar), Offset(l, cy + bar), w, StrokeCap.Round)
            drawLine(accent, Offset(r, cy - bar), Offset(r, cy + bar), w, StrokeCap.Round)
        }
        // The side handles lie where a swipe inwards means "back" to the phone, which threw the scan
        // away: those spots are the frame's. (Android grants 200 dp of each edge, so just the handles.)
        val spot = with(density) { 64.dp.toPx() }
        for (x in listOf(crop.l, crop.r)) for (y in listOf(crop.t, (crop.t + crop.b) / 2, crop.b)) {
            Box(
                Modifier.offset { IntOffset((ox + x * dw - spot / 2).roundToInt(), (oy + y * dh - spot / 2).roundToInt()) }
                    .size(64.dp).systemGestureExclusion(),
            )
        }
    }
}

/** What a touch at [p] takes hold of: the nearest corner, else an edge, else the frame itself. */
private fun grabAt(p: Offset, c: Crop, ox: Float, oy: Float, dw: Float, dh: Float, reach: Float): Grab {
    val l = ox + c.l * dw; val t = oy + c.t * dh
    val r = ox + c.r * dw; val b = oy + c.b * dh
    val corners = listOf(Grab.TL to Offset(l, t), Grab.TR to Offset(r, t), Grab.BL to Offset(l, b), Grab.BR to Offset(r, b))
    corners.map { (g, o) -> g to hypot(p.x - o.x, p.y - o.y) }.filter { it.second <= reach * 1.3f }.minByOrNull { it.second }?.let { return it.first }
    val withinX = p.x in (l - reach)..(r + reach)
    val withinY = p.y in (t - reach)..(b + reach)
    val edges = listOfNotNull(
        (Grab.L to abs(p.x - l)).takeIf { withinY },
        (Grab.R to abs(p.x - r)).takeIf { withinY },
        (Grab.T to abs(p.y - t)).takeIf { withinX },
        (Grab.B to abs(p.y - b)).takeIf { withinX },
    ).filter { it.second <= reach }
    edges.minByOrNull { it.second }?.let { return it.first }
    return if (p.x in l..r && p.y in t..b) Grab.MOVE else Grab.NONE
}

/**
 * [c] with the part held by [g] moved by (dx, dy), as fractions of the page; never smaller than
 * [MinSide]. (A crop already that small can come out of a turn a hair smaller still, by rounding:
 * its sides then stay put, instead of having nowhere to go.)
 */
internal fun moved(c: Crop, g: Grab, dx: Float, dy: Float): Crop {
    if (g == Grab.MOVE) {
        val mx = dx.coerceIn(minOf(0f, -c.l), maxOf(0f, 1f - c.r))
        val my = dy.coerceIn(minOf(0f, -c.t), maxOf(0f, 1f - c.b))
        return c.copy(l = c.l + mx, r = c.r + mx, t = c.t + my, b = c.b + my)
    }
    var (l, t, r, b) = listOf(c.l, c.t, c.r, c.b)
    if (g == Grab.TL || g == Grab.BL || g == Grab.L) l = (l + dx).coerceIn(0f, maxOf(0f, r - MinSide))
    if (g == Grab.TR || g == Grab.BR || g == Grab.R) r = (r + dx).coerceIn(minOf(1f, l + MinSide), 1f)
    if (g == Grab.TL || g == Grab.TR || g == Grab.T) t = (t + dy).coerceIn(0f, maxOf(0f, b - MinSide))
    if (g == Grab.BL || g == Grab.BR || g == Grab.B) b = (b + dy).coerceIn(minOf(1f, t + MinSide), 1f)
    return c.copy(l = l, t = t, r = r, b = b)
}

private fun icon(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    .addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()

/** Material's "rotate right". */
private val RotateIcon: ImageVector by lazy {
    icon("Rotate", "M15.55,5.55L11,1v3.07C7.06,4.56 4,7.92 4,12s3.05,7.44 7,7.93v-2.02c-2.84,-0.48 -5,-2.94 -5,-5.91s2.16,-5.43 5,-5.91V10l4.55,-4.45zM19.93,11c-0.17,-1.39 -0.72,-2.73 -1.62,-3.89l-1.42,1.42c0.54,0.75 0.88,1.6 1.02,2.47h2.02zM13,17.9v2.02c1.39,-0.17 2.74,-0.71 3.9,-1.61l-1.44,-1.44c-0.75,0.54 -1.59,0.89 -2.46,1.03zM16.89,15.48l1.42,1.41c0.9,-1.16 1.45,-2.5 1.62,-3.89h-2.02c-0.14,0.87 -0.48,1.72 -1.02,2.48z")
}

/** Material's "fullscreen": four corners, for taking the whole photo. */
private val ExpandIcon: ImageVector by lazy {
    icon("Whole", "M7,14H5v5h5v-2H7v-3zm-2,-4h2V7h3V5H5v5zm12,7h-3v2h5v-5h-2v3zM14,5v2h3v3h2V5h-5z")
}

/** Material's "close". */
private val CloseIcon: ImageVector by lazy {
    icon("Close", "M19,6.41L17.59,5 12,10.59 6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 12,13.41 17.59,19 19,17.59 13.41,12z")
}
