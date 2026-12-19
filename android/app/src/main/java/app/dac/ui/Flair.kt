package app.dac.ui

import app.dac.SoundManager.Sfx
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import app.dac.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// =======================================================================================
// Glyphs: a small line-icon set drawn for Checksum (Material's core icons have no planes,
// food or receipts). 24-unit grid, round caps and joins, tinted like any Icon.
// =======================================================================================

object Glyphs {
    private fun glyph(name: String, vararg strokes: String, fill: String? = null): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        fill?.let { b.addPath(PathParser().parsePathString(it).toNodes(), fill = SolidColor(Color.Black)) }
        strokes.forEach {
            b.addPath(
                PathParser().parsePathString(it).toNodes(),
                stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }
        return b.build()
    }

    val Plane = glyph(
        "plane",
        fill = "M12 2 C13 2 13.5 3 13.5 4 V9 L21 13.5 V15.5 L13.5 13 V18 L16 20 V21.5 L12 20.5 L8 21.5 V20 L10.5 18 V13 L3 15.5 V13.5 L10.5 9 V4 C10.5 3 11 2 12 2 Z",
    )
    val Home = glyph("home", "M3.5 11 L12 3.5 L20.5 11", "M5.5 9.5 V20.5 H18.5 V9.5", "M10 20.5 V15 H14 V20.5")
    val Food = glyph(
        "food",
        "M7 3 V21", "M5 3 V8 C5 9.4 5.9 10 7 10 C8.1 10 9 9.4 9 8 V3",
        "M17 21 V3 C15.2 4.6 14.5 8 14.5 12 H17",
    )
    val Cart = glyph("cart", "M3 4 H5.5 L7.6 15 H18 L20 7.5 H6.3", "M9 19.2 A1.3 1.3 0 1 0 9 19.21", "M17 19.2 A1.3 1.3 0 1 0 17 19.21")
    val Car = glyph("car", "M4 16 V12.5 L6.2 7.5 H17.8 L20 12.5 V16 Z", "M4 12.5 H20", "M7.5 16 V18.5", "M16.5 16 V18.5")
    val Ticket = glyph(
        "ticket",
        "M4 7 H20 V10 C18.9 10 18 10.9 18 12 C18 13.1 18.9 14 20 14 V17 H4 V14 C5.1 14 6 13.1 6 12 C6 10.9 5.1 10 4 10 Z",
        "M13.5 7.5 V9", "M13.5 11.3 V12.7", "M13.5 15 V16.5",
    )
    val Bolt = glyph("bolt", fill = "M13.5 2 L4.5 13.5 H11 L10 22 L19.5 9.5 H13 Z")
    val Bag = glyph("bag", "M5 8 H19 L18 20.5 H6 Z", "M9 10.5 V6.5 C9 4.8 10.3 3.5 12 3.5 C13.7 3.5 15 4.8 15 6.5 V10.5")
    val Cup = glyph(
        "cup",
        "M4.5 9 H15.5 V14 C15.5 17.3 13 19.5 10 19.5 C7 19.5 4.5 17.3 4.5 14 Z",
        "M15.5 10.5 H17.5 C18.6 10.5 19.5 11.4 19.5 12.5 C19.5 13.6 18.6 14.5 17.5 14.5 H15.5",
        "M8 3.5 V6", "M12 3.5 V6",
    )
    val Bed = glyph("bed", "M3 19 V6", "M3 14.5 H21 V19", "M21 14.5 V12 C21 10.9 20.1 10 19 10 H11 V14.5", "M7 12 A1.6 1.6 0 1 0 7 12.01")
    val Briefcase = glyph(
        "briefcase",
        "M3.5 8 H20.5 V19.5 H3.5 Z", "M9 8 V6 C9 5.4 9.4 5 10 5 H14 C14.6 5 15 5.4 15 6 V8", "M3.5 13 H20.5",
    )
    val Gift = glyph(
        "gift",
        "M4.5 11 H19.5 V20.5 H4.5 Z", "M3.5 7.5 H20.5 V11 H3.5 Z", "M12 7.5 V20.5",
        "M12 7.5 C10.5 4 7.2 4.6 7.8 6.6 C8.2 7.6 12 7.5 12 7.5 C12 7.5 15.8 7.6 16.2 6.6 C16.8 4.6 13.5 4 12 7.5",
    )
    val Folder = glyph("folder", "M3.5 18.5 V6.5 C3.5 5.7 4.2 5 5 5 H9.5 L11.5 7.5 H19 C19.8 7.5 20.5 8.2 20.5 9 V18.5 C20.5 19.1 20.1 19.5 19.5 19.5 H4.5 C3.9 19.5 3.5 19.1 3.5 18.5 Z")
    val Receipt = glyph(
        "receipt",
        "M6 3 H18 V21 L16 19.6 L14 21 L12 19.6 L10 21 L8 19.6 L6 21 Z", "M9 8 H15", "M9 11.5 H15", "M9 15 H13",
    )
    val Exchange = glyph("exchange", "M4 8 H17", "M13.5 4.5 L17 8 L13.5 11.5", "M20 16 H7", "M10.5 12.5 L7 16 L10.5 19.5")
    val Check = glyph("check", "M5 12.5 L10 17.5 L19 7")
    /** The four on a folder: settle, people, send, invite. */
    val Settle = glyph("settle", "M12 21 A9 9 0 1 0 12 3 A9 9 0 1 0 12 21 Z", "M8 12.4 L10.9 15.2 L16 9.4")
    val People = glyph(
        "people",
        "M9 11.5 A3.6 3.6 0 1 0 9 4.3 A3.6 3.6 0 1 0 9 11.5 Z", "M2.8 19.5 C2.8 16.4 5.4 14.6 9 14.6 C12.6 14.6 15.2 16.4 15.2 19.5",
        "M15.6 4.7 C17.2 5 18.3 6.3 18.3 7.9 C18.3 9.5 17.2 10.8 15.6 11.1", "M17.9 15 C19.9 15.6 21.2 17.2 21.2 19.5",
    )
    val Send = glyph("send", "M20.8 3.4 L14.2 20.6 L10.6 13.5 L3.4 9.8 Z", "M20.8 3.4 L10.6 13.5")
    val Invite = glyph(
        "invite",
        "M9.5 11.5 A3.6 3.6 0 1 0 9.5 4.3 A3.6 3.6 0 1 0 9.5 11.5 Z", "M3.2 19.5 C3.2 16.4 5.9 14.6 9.5 14.6 C11 14.6 12.4 14.9 13.5 15.6",
        "M18.2 14 V20", "M15.2 17 H21.2",
    )
    val Info = glyph("info", "M12 21 A9 9 0 1 0 12 3 A9 9 0 1 0 12 21 Z", "M12 11 V16.5", "M12 7.6 V7.7")
    val Warn = glyph("warn", "M12 3.5 L21.5 20 H2.5 Z", "M12 10 V14", "M12 17 V17.1")
}

// =======================================================================================
// Expense categories, read from the item's note. Nothing new is stored or synced: every
// phone reads the same note, so every phone shows the same icon.
// =======================================================================================

enum class Category(val label: String, val glyph: ImageVector, val accent: Int, val words: List<String>) {
    Flight("Flights", Glyphs.Plane, 5, listOf("flight", "airport", "airline", "plane", "indigo", "vistara", "boarding")),
    Stay("Stay", Glyphs.Bed, 3, listOf("hotel", "airbnb", "hostel", "stay", "resort", "oyo", "room", "homestay", "lodge")),
    Travel("Travel", Glyphs.Car, 0, listOf("uber", "ola", "cab", "taxi", "fuel", "petrol", "diesel", "auto", "autorickshaw", "metro", "bus", "train", "toll", "parking", "rapido", "car", "bike", "scooty", "scooter", "activa", "rickshaw", "ferry")),
    Drinks("Coffee & drinks", Glyphs.Cup, 1, listOf("coffee", "chai", "tea", "cafe", "café", "cafeteria", "starbucks", "drinks", "beer", "bar", "pub", "juice", "shake")),
    Food("Food", Glyphs.Food, 1, listOf("dinner", "lunch", "breakfast", "food", "restaurant", "pizza", "burger", "biryani", "swiggy", "zomato", "meal", "snack", "dosa", "brunch", "dessert", "ice cream", "maggi", "momos")),
    Groceries("Groceries", Glyphs.Cart, 2, listOf("grocery", "groceries", "blinkit", "zepto", "bigbasket", "instamart", "vegetables", "fruits", "milk", "supermarket", "dmart", "kirana")),
    Home("Home & rent", Glyphs.Home, 2, listOf("rent", "maid", "house", "flat", "deposit", "furniture", "repair", "cleaning", "society", "maintenance", "household")),
    Bills("Bills", Glyphs.Bolt, 4, listOf("electricity", "wifi", "wi fi", "internet", "bill", "recharge", "gas", "water", "power", "broadband", "phone", "mobile")),
    Fun("Fun", Glyphs.Ticket, 3, listOf("movie", "cinema", "ticket", "concert", "show", "party", "game", "club", "event", "netflix", "spotify", "bowling")),
    Gifts("Gifts", Glyphs.Gift, 4, listOf("gift", "gifting", "birthday", "present", "wedding", "anniversary")),
    Shopping("Shopping", Glyphs.Bag, 4, listOf("shopping", "clothes", "amazon", "flipkart", "myntra", "shoes", "mall", "ajio")),
    Work("Work", Glyphs.Briefcase, 0, listOf("office", "work", "project", "client", "stationery", "printing")),
    Other("Expense", Glyphs.Receipt, 5, emptyList());
}

private val NotWord = Regex("[^\\p{L}\\p{N}]+")

/** Text as its words with one space around each, to look whole words up in. */
private fun wordsOf(text: String) = " " + text.lowercase().replace(NotWord, " ").trim() + " "

/** Whether [w] is one of the words in [text] (from [wordsOf]), alone or as a plural. "car" isn't in "card game". */
private fun said(text: String, w: String): Boolean =
    text.contains(" $w ") || text.contains(" ${w}s ") || text.contains(" ${w}es ") || w.endsWith('y') && text.contains(" ${w.dropLast(1)}ies ")

/** The category a note reads as, by its words; anything unrecognised is a plain receipt. */
fun categoryOf(note: String?): Category {
    val n = wordsOf(note ?: "")
    if (n.isBlank()) return Category.Other
    return Category.entries.firstOrNull { c -> c.words.any { w -> said(n, w) } } ?: Category.Other
}

// =======================================================================================
// Group looks: each group gets its own colour pair and, where its name says what kind of
// group it is, an icon. Both come from the group's id and name, which every phone shares,
// so a group looks the same on everyone's phone without storing or syncing anything.
// =======================================================================================

class GroupLook(val top: Color, val bottom: Color, val glyph: ImageVector?)

/** Deep pairs that keep white text readable at both ends. The first is the brand's. */
private val GroupPairs = listOf(
    Color(0xFF00875A) to Color(0xFF0D2149), // emerald, navy
    Color(0xFF4338CA) to Color(0xFF1E1B4B), // indigo
    Color(0xFF0F766E) to Color(0xFF083344), // teal
    Color(0xFFC2410C) to Color(0xFF431407), // rust
    Color(0xFFBE185D) to Color(0xFF4A044E), // rose
    Color(0xFF1D4ED8) to Color(0xFF0B1B3F), // ocean
    Color(0xFF7E22CE) to Color(0xFF2E1065), // plum
    Color(0xFF4D7C0F) to Color(0xFF1A2E05), // olive
)

private val Places = listOf(
    "goa", "manali", "ladakh", "leh", "kerala", "shimla", "rishikesh", "jaipur", "udaipur", "coorg", "ooty", "pondicherry",
    "kashmir", "bali", "dubai", "thailand", "europe", "paris", "london", "kasol", "munnar", "gokarna", "spiti", "andaman",
    "sikkim", "darjeeling", "mussoorie", "nainital", "hampi", "varanasi", "singapore", "vietnam", "japan",
)

private fun groupGlyph(name: String): ImageVector? {
    val n = wordsOf(name)
    fun has(vararg w: String) = w.any { said(n, it) }
    return when {
        has("trip", "travel", "vacation", "tour", "holiday", "flight", "getaway", "roadtrip", "trek", "trekking", "hike", "hiking", "camp", "camping", "travelling", "touring") || Places.any { said(n, it) } -> Glyphs.Plane
        has("flat", "flatmate", "home", "house", "household", "housemate", "pg", "roommate", "roomies", "hostel", "apartment", "rent", "villa") -> Glyphs.Home
        has("food", "dinner", "lunch", "foodie", "restaurant", "brunch", "breakfast") -> Glyphs.Food
        has("office", "team", "work", "project", "startup", "colleagues") -> Glyphs.Briefcase
        has("party", "birthday", "wedding", "fest", "festival", "event", "celebration", "bachelor", "bachelorette") -> Glyphs.Gift
        has("coffee", "chai", "drinks") -> Glyphs.Cup
        else -> null
    }
}

fun groupLook(id: String, name: String): GroupLook {
    val slot = Math.floorMod(id.fold(17) { h, c -> h * 31 + c.code }, GroupPairs.size)
    val (a, b) = GroupPairs[slot]
    return GroupLook(a, b, groupGlyph(name))
}

// =======================================================================================
// Mesh hero: a gradient with soft colour blobs drifting slowly underneath, a fine pair of
// rings in the corner (the brand's ring motif) and a light gradient edge.
// =======================================================================================

fun Modifier.meshHero(top: Color, bottom: Color, shape: Shape, edge: Color? = null, rings: Boolean = true): Modifier = composed {
    val t by rememberDrift(18_000, every = 2)
    val glowA = lerp(top, Color.White, 0.28f)
    val glowB = lerp(top, Brandmark.Mint, 0.35f)
    val deep = lerp(bottom, Color.Black, 0.25f)
    this
        .shadow(18.dp, shape, ambientColor = top.copy(alpha = 0.35f), spotColor = top.copy(alpha = 0.45f))
        .clip(shape)
        .drawBehind {
            val w = size.width
            val h = size.height
            val a = t * 2f * PI.toFloat()
            drawRect(Brush.linearGradient(listOf(top, bottom), start = Offset.Zero, end = Offset(w, h)))
            fun blob(c: Color, alpha: Float, cx: Float, cy: Float, r: Float) =
                drawCircle(Brush.radialGradient(listOf(c.copy(alpha = alpha), c.copy(alpha = 0f)), center = Offset(cx, cy), radius = r), r, Offset(cx, cy))
            blob(glowA, 0.55f, w * (0.16f + 0.06f * cos(a)), h * (0.12f + 0.10f * sin(a)), w * 0.62f)
            blob(glowB, 0.38f, w * (0.92f + 0.05f * sin(a * 2)), h * (0.30f + 0.12f * cos(a)), w * 0.48f)
            blob(deep, 0.55f, w * (0.70f + 0.08f * cos(a + 1f)), h * (1.05f + 0.06f * sin(a + 2f)), w * 0.70f)
            blob(glowA, 0.18f, w * (0.40f + 0.10f * sin(a + 0.5f)), h * (0.80f + 0.08f * cos(a * 2)), w * 0.40f)
            // the brand's ring motif, faint, in the top-right corner (not on the foil cards, where the light sits there)
            if (rings) {
                val rc = Offset(w * 0.98f, h * 0.02f)
                drawCircle(Color.White.copy(alpha = 0.10f), w * 0.30f, rc, style = Stroke(1.2.dp.toPx()))
                drawCircle(Color.White.copy(alpha = 0.06f), w * 0.42f, rc, style = Stroke(1.dp.toPx()))
            }
        }
        .border(
            1.dp,
            SolidColor(edge ?: Color.White.copy(alpha = 0.10f)),
            shape,
        )
}

/** A frosted tile for sitting on a mesh hero: translucent fill, light gradient edge. */
fun Modifier.glassTile(ink: Color, shape: Shape = RoundedCornerShape(PanelCorner)): Modifier = this
    .clip(shape)
    .background(Brush.linearGradient(listOf(ink.copy(alpha = 0.16f), ink.copy(alpha = 0.07f))))
    .border(1.dp, Brush.linearGradient(listOf(ink.copy(alpha = 0.30f), ink.copy(alpha = 0.06f))), shape)

// =======================================================================================
// Settlement ring: how much of the group's money has already been paid back.
// =======================================================================================

/**
 * Fraction of the group's debt already settled: payments made, over payments made plus
 * what is still owed. Null when nothing has been spent yet (no ring to show). It's only ever 1
 * when nothing is left: a rupee out of lakhs would otherwise round up to "all settled".
 */
fun settledFraction(paid: Long, outstanding: Long): Float? =
    if (paid + outstanding <= 0L) null
    else if (outstanding <= 0L) 1f
    else (paid.toDouble() / (paid + outstanding)).toFloat().coerceAtMost(0.99f)

@Composable
fun SettleRing(fraction: Float, ink: Color, accent: Color, size: Dp = 64.dp) {
    val sweep = remember { Animatable(0f) }
    LaunchedEffect(fraction) { sweep.animateTo(fraction, tween(1100, easing = FastOutSlowInEasing)) }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 6.dp.toPx()
            val inset = stroke / 2
            val arc = Size(this.size.width - stroke, this.size.height - stroke)
            drawArc(ink.copy(alpha = 0.16f), -90f, 360f, false, Offset(inset, inset), arc, style = Stroke(stroke))
            drawArc(
                Brush.sweepGradient(listOf(accent.copy(alpha = 0.75f), accent, Color.White.copy(alpha = 0.95f), accent.copy(alpha = 0.75f))),
                -90f, 360f * sweep.value, false, Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (fraction >= 0.999f) Icon(Glyphs.Check, "All settled", tint = ink, modifier = Modifier.size(22.dp))
            else Text("${(sweep.value * 100).toInt()}%", style = MaterialTheme.typography.labelLarge, color = ink, fontWeight = FontWeight.ExtraBold, maxLines = 1)
        }
    }
}

// =======================================================================================
// Toasts: the app's snackbars, with an icon that says what kind of message it is.
// =======================================================================================

private enum class Tone { Good, Bad, Neutral }

private fun toneOf(msg: String): Tone {
    val m = msg.lowercase()
    return when {
        listOf("couldn't", "can't", "isn't", "failed", "error", "not allowed", "wrong", "invalid", "no camera", "denied").any { m.contains(it) } -> Tone.Bad
        listOf("added", "saved", "deleted", "archived", "synced", "copied", "imported", "restored", "updated", "joined", "removed", "sent", "received", "done", "brought", "handed", "settled", "unarchived").any { m.contains(it) } -> Tone.Good
        else -> Tone.Neutral
    }
}

/** Drop-in for SnackbarHost, with the app's own toast. */
@Composable
fun DacSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { data -> DacToast(data) }
}

@Composable
private fun DacToast(data: SnackbarData) {
    val p = Palette
    val tone = toneOf(data.visuals.message)
    val bg = p.bar
    val fg = p.onBar
    val (glyph, accent) = when (tone) {
        Tone.Good -> Glyphs.Check to Brandmark.Mint
        Tone.Bad -> Glyphs.Warn to Color(0xFFFF9AA5)
        Tone.Neutral -> Glyphs.Info to fg
    }
    val pop = remember { Animatable(0.9f) }
    LaunchedEffect(Unit) { pop.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 500f)) }
    Row(
        Modifier
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .graphicsLayer { scaleX = pop.value; scaleY = pop.value }
            .shadow(16.dp, RoundedCornerShape(PanelCorner), ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.3f))
            .clip(RoundedCornerShape(PanelCorner))
            .background(bg)
            .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp)
            .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            Icon(glyph, null, tint = accent, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(data.visuals.message, style = MaterialTheme.typography.bodyMedium, color = fg, modifier = Modifier.weight(1f))
        data.visuals.actionLabel?.let { label ->
            Spacer(Modifier.width(8.dp))
            Text(
                label, style = MaterialTheme.typography.labelLarge, color = accent,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).bouncyClick { data.performAction() }.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

// =======================================================================================
// Dialogs: the app's own, in place of the stock AlertDialog. Same parameters, so every
// dialog in the app switches over without changing what it says or does.
// =======================================================================================

@Composable
fun DacDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    @Suppress("UNUSED_PARAMETER") containerColor: Color = Color.Unspecified,
    properties: DialogProperties = DialogProperties(),
) {
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 420f)) }
    Dialog(onDismissRequest = onDismissRequest, properties = DialogProperties(dismissOnBackPress = properties.dismissOnBackPress, dismissOnClickOutside = properties.dismissOnClickOutside, usePlatformDefaultWidth = false)) {
        Box(
            modifier
                .padding(horizontal = 22.dp, vertical = 24.dp)
                .widthIn(max = 520.dp)
                .graphicsLayer {
                    val e = enter.value
                    alpha = e.coerceIn(0f, 1f)
                    val s = 0.9f + 0.1f * e
                    scaleX = s
                    scaleY = s
                    translationY = (1f - e) * 24.dp.toPx()
                }
                .shadow(30.dp, RoundedCornerShape(30.dp), ambientColor = Color.Black.copy(alpha = 0.3f), spotColor = Color.Black.copy(alpha = 0.35f))
                .clip(RoundedCornerShape(30.dp))
                .background(Card)
                .border(1.dp, Line, RoundedCornerShape(30.dp)),
        ) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 26.dp, bottom = 16.dp)) {
                icon?.let {
                    Box(Modifier.size(46.dp).clip(RoundedCornerShape(16.dp)).background(BrandTint), contentAlignment = Alignment.Center) { it() }
                    Spacer(Modifier.height(14.dp))
                }
                title?.let {
                    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Ink) {
                        androidx.compose.material3.ProvideTextStyle(MaterialTheme.typography.headlineSmall) { it() }
                    }
                    Spacer(Modifier.height(10.dp))
                }
                text?.let {
                    // The body scrolls; title and buttons stay put. weight(fill = false) lets a short
                    // body hug its content while a tall one (the invite, on a small phone or with large
                    // text) gets whatever height is left instead of being clipped.
                    val scroll = rememberScrollState()
                    Box(Modifier.weight(1f, fill = false)) {
                        Box(Modifier.verticalScroll(scroll)) {
                            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Muted) {
                                androidx.compose.material3.ProvideTextStyle(MaterialTheme.typography.bodyMedium) { it() }
                            }
                        }
                        // a soft fade where the body is cut, so it reads as "there's more below"
                        val card = Card
                        if (scroll.canScrollForward) Box(
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(28.dp)
                                .background(Brush.verticalGradient(listOf(card.copy(alpha = 0f), card))),
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    dismissButton?.let { it(); Spacer(Modifier.width(8.dp)) }
                    confirmButton()
                }
            }
        }
    }
}

// =======================================================================================
// Loading skeletons: the shape of the screen, shimmering, instead of a blank page.
// =======================================================================================

fun Modifier.shimmer(): Modifier = composed {
    val base = CardAlt
    val hi = if (Palette.dark) Line else Color.White
    val x by rememberInfiniteTransition(label = "sk").animateFloat(-1f, 2f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "x")
    drawWithContent {
        drawRect(base)
        val w = size.width
        drawRect(Brush.linearGradient(listOf(Color.Transparent, hi.copy(alpha = 0.75f), Color.Transparent), start = Offset(x * w - w * 0.4f, 0f), end = Offset(x * w, size.height)))
    }
}

@Composable
fun SkeletonBlock(width: Dp? = null, height: Dp, round: Dp = 12.dp) {
    Box((if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()).height(height).clip(RoundedCornerShape(round)).shimmer())
}

/** A group screen while it loads: hero, action tiles and a few rows. */
@Composable
fun GroupSkeleton() {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.align(Alignment.CenterHorizontally).bankCard().clip(RoundedCornerShape(28.dp)).shimmer())
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(4) { Box(Modifier.weight(1f)) { SkeletonBlock(height = 54.dp, round = 18.dp) } }
        }
        SkeletonBlock(width = 140.dp, height = 26.dp)
        repeat(5) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SkeletonBlock(width = 36.dp, height = 36.dp, round = 18.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SkeletonBlock(height = 14.dp)
                    SkeletonBlock(width = 120.dp, height = 12.dp)
                }
                Spacer(Modifier.width(16.dp))
                SkeletonBlock(width = 64.dp, height = 18.dp)
            }
        }
    }
}

// =======================================================================================
// Illustrations: small 3D props (money, coins, receipts) bundled with the app, arranged in
// little floating scenes for the home hero and the empty screens.
// =======================================================================================

enum class Scene { Wallet, Receipt, Notes, Handshake }

/** One prop: its centre (x, y) and size as fractions of the scene's side, a tilt, a float phase. */
private class Prop(val res: Int, val x: Float, val y: Float, val size: Float, val tilt: Float, val phase: Float)

private fun propsFor(scene: Scene): List<Prop> = when (scene) {
    Scene.Wallet -> listOf(
        Prop(R.drawable.art_banknote, 0.68f, 0.38f, 0.50f, 14f, 0.45f),
        Prop(R.drawable.art_moneybag, 0.40f, 0.50f, 0.66f, -6f, 0f),
        Prop(R.drawable.art_coin, 0.76f, 0.74f, 0.30f, 10f, 0.25f),
    )
    Scene.Receipt -> listOf(
        Prop(R.drawable.art_receipt, 0.44f, 0.46f, 0.72f, -8f, 0f),
        Prop(R.drawable.art_coin, 0.76f, 0.74f, 0.30f, 12f, 0.3f),
    )
    Scene.Notes -> listOf(Prop(R.drawable.art_memo, 0.5f, 0.47f, 0.76f, -4f, 0f))
    Scene.Handshake -> listOf(
        Prop(R.drawable.art_handshake, 0.5f, 0.45f, 0.70f, 0f, 0f),
        Prop(R.drawable.art_coin, 0.18f, 0.74f, 0.24f, -12f, 0.4f),
        Prop(R.drawable.art_coin, 0.84f, 0.70f, 0.20f, 14f, 0.7f),
    )
}

/** The props on the home hero: a receipt, a banknote and a coin, tumbling gently. */
private val HeroProps = listOf(
    Prop(R.drawable.art_receipt, 0.30f, 0.40f, 0.52f, -16f, 0.6f),
    Prop(R.drawable.art_banknote, 0.62f, 0.42f, 0.62f, 11f, 0f),
    Prop(R.drawable.art_coin, 0.36f, 0.76f, 0.38f, -9f, 0.3f),
)

@Composable
private fun Props(props: List<Prop>, modifier: Modifier, shadow: Boolean) {
    val t by rememberDrift(4_200)
    val dark = Palette.dark
    BoxWithConstraints(modifier) {
        val side = min(maxWidth.value, maxHeight.value)
        if (shadow) Canvas(Modifier.matchParentSize()) {
            drawOval(
                Brush.radialGradient(listOf(Color.Black.copy(alpha = if (dark) 0.45f else 0.14f), Color.Transparent)),
                topLeft = Offset(size.width * 0.2f, size.height * 0.86f), size = Size(size.width * 0.6f, size.height * 0.09f),
            )
        }
        props.forEach { p ->
            val s = side * p.size
            Image(
                painterResource(p.res),
                contentDescription = null,
                modifier = Modifier
                    .offset((side * p.x - s / 2).dp, (side * p.y - s / 2).dp)
                    .size(s.dp)
                    .graphicsLayer {
                        val a = (t + p.phase) * 2f * PI.toFloat()
                        translationY = sin(a) * 4.dp.toPx()
                        rotationZ = p.tilt + sin(a + 1f) * 2.5f
                    },
            )
        }
    }
}

/** A floating scene of props for an empty screen. */
@Composable
fun Illustration(scene: Scene, modifier: Modifier = Modifier.size(170.dp)) = Props(propsFor(scene), modifier, shadow = true)

/** The cluster of props that sits on the home hero's corner. */
@Composable
fun HeroArt(modifier: Modifier = Modifier) = Props(HeroProps, modifier, shadow = false)

/** An empty screen: illustration, a heading and one line, optionally an action. */
@Composable
fun EmptyState(scene: Scene, title: String, body: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = 18.dp, horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Illustration(scene, Modifier.size(150.dp))
        Spacer(Modifier.height(10.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, color = Ink, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Muted, textAlign = TextAlign.Center)
        action?.let { Spacer(Modifier.height(16.dp)); it() }
    }
}

// =======================================================================================
// Success: a full-screen moment after something is saved, like a payment app's receipt.
// The screen floods emerald from where the Save button was, a white disc springs in and
// the tick strikes through it, rings and confetti burst, the amount counts up. Then it
// all collapses back into the disc and is gone. A tap dismisses it early.
// =======================================================================================

/**
 * What was saved: the headline, the amount (minor units) and one line of detail, and the
 * sound it lands with (an expense "saved", a payment "settled").
 */
class Celebration(
    val title: String,
    val amount: Long? = null,
    val currency: String = Money.active,
    val detail: String? = null,
    val sound: Sfx = Sfx.Saved,
)

/** Plays the success screen. Provided at the app root. */
val LocalCelebrate = staticCompositionLocalOf<(Celebration) -> Unit> { {} }

class CelebrateState {
    var current by mutableStateOf<Celebration?>(null)
    var serial by mutableIntStateOf(0)
    fun show(c: Celebration) {
        current = c
        serial++
    }
}

private val ConfettiGold = Color(0xFFFFC83D)
private val FloodTop = Color(0xFF00A86B)
private val FloodBottom = Color(0xFF00744A)

private class Bit(val angle: Float, val speed: Float, val color: Color, val round: Boolean, val spin: Float, val size: Float)

@Composable
fun BoxScope.CelebrateOverlay(state: CelebrateState) {
    val c = state.current ?: return
    val serial = state.serial
    val flood = remember(serial) { Animatable(0f) }
    val disc = remember(serial) { Animatable(0f) }
    val tick = remember(serial) { Animatable(0f) }
    val burst = remember(serial) { Animatable(0f) }
    val words = remember(serial) { Animatable(0f) }
    val count = remember(serial) { Animatable(0f) }
    val out = remember(serial) { Animatable(0f) }
    val haptics = rememberHaptics()
    val sounds = rememberSounds()
    val scope = rememberCoroutineScope()
    val bits = remember(serial) {
        val rnd = kotlin.random.Random(serial)
        val palette = listOf(Color.White, Brandmark.MintPale, ConfettiGold, Brandmark.Navy, Brandmark.MintSoft)
        List(22) { i ->
            Bit(
                angle = (i / 22f) * 2f * PI.toFloat() + rnd.nextFloat() * 0.5f,
                speed = 0.6f + rnd.nextFloat() * 0.8f,
                color = palette[i % palette.size],
                round = rnd.nextBoolean(),
                spin = (rnd.nextFloat() - 0.5f) * 720f,
                size = 0.7f + rnd.nextFloat() * 0.7f,
            )
        }
    }
    val time = remember(serial) { clockTime(System.currentTimeMillis()) }

    LaunchedEffect(serial) {
        launch { flood.animateTo(1f, tween(460, easing = CubicBezierEasing(0.3f, 0f, 0f, 1f))) }
        delay(170)
        launch { disc.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = 420f)) }
        delay(190)
        tick.animateTo(1f, tween(280, easing = CubicBezierEasing(0.65f, 0f, 0.25f, 1f)))
        // felt and heard on the same frame the tick completes
        haptics.confirm()
        sounds?.play(c.sound)
        launch { burst.animateTo(1f, tween(1000, easing = LinearEasing)) }
        launch { words.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 320f)) }
        launch { count.animateTo(1f, tween(700, easing = FastOutSlowInEasing)) }
        delay(1450)
        out.animateTo(1f, tween(420, easing = CubicBezierEasing(0.55f, 0f, 0.8f, 0.2f)))
        state.current = null
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                if (out.value == 0f && tick.value >= 1f) scope.launch {
                    out.animateTo(1f, tween(300, easing = CubicBezierEasing(0.55f, 0f, 0.8f, 0.2f)))
                    if (state.serial == serial) state.current = null
                }
            },
    ) {
        // turned sideways the words go beside the disc: under it they'd run off the bottom
        val wide = maxWidth > maxHeight
        val discCenterX = if (wide) maxWidth * 0.28f else maxWidth / 2
        val discCenterY = if (wide) maxHeight / 2 else maxHeight * 0.36f
        val discR = 58.dp
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val dc = Offset(discCenterX.toPx(), discCenterY.toPx())
            val r0 = discR.toPx()
            val o = out.value

            // the flood: grows from the Save button, collapses into the disc on the way out
            val origin = if (o > 0f) dc else Offset(w / 2f, h * 0.93f)
            val reach = farthest(origin, w, h)
            val fr = if (o > 0f) reach * (1f - o) else reach * flood.value
            if (fr > 0f) {
                drawCircle(Brush.verticalGradient(listOf(FloodTop, FloodBottom), 0f, h), fr, origin)
                drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.20f), Color.Transparent), dc, w * 0.75f), fr, origin)
            }
            if (o >= 1f) return@Canvas

            val ds = disc.value * (1f - CubicBezierEasing(0.6f, -0.4f, 0.8f, 0.2f).transform(o))
            // rings and confetti from the disc
            val b = burst.value
            if (b > 0f && b < 1f) {
                for (k in 0..1) {
                    val bb = ((b - k * 0.12f) / 0.7f).coerceIn(0f, 1f)
                    if (bb > 0f && bb < 1f) drawCircle(
                        Color.White.copy(alpha = 0.55f * (1f - bb)), r0 * (1f + 1.9f * FastOutSlowInEasing.transform(bb)), dc,
                        style = Stroke((5f - 4f * bb).dp.toPx()),
                    )
                }
                bits.forEach { bit ->
                    val d = r0 * (1.1f + 2.6f * bit.speed * (1f - (1f - b) * (1f - b)))
                    val p = Offset(dc.x + cos(bit.angle) * d, dc.y + sin(bit.angle) * d + b * b * 60.dp.toPx())
                    val a = (1f - b * b).coerceIn(0f, 1f) * (1f - o)
                    val s = 5.dp.toPx() * bit.size
                    rotate(bit.spin * b, p) {
                        if (bit.round) drawCircle(bit.color, s * 0.6f, p, alpha = a)
                        else drawRoundRect(bit.color, Offset(p.x - s, p.y - s * 0.4f), Size(s * 2f, s * 0.8f), CornerRadius(s * 0.3f), alpha = a)
                    }
                }
            }
            if (ds > 0f) {
                // the disc, with a soft shadow, then the tick struck through it
                drawCircle(Color.Black.copy(alpha = 0.16f), r0 * ds, dc + Offset(0f, 6.dp.toPx() * ds))
                drawCircle(Color.White, r0 * ds, dc)
                if (tick.value > 0f) {
                    val tr = r0 * ds
                    val path = Path().apply {
                        moveTo(dc.x - tr * 0.42f, dc.y + tr * 0.02f)
                        lineTo(dc.x - tr * 0.12f, dc.y + tr * 0.32f)
                        lineTo(dc.x + tr * 0.44f, dc.y - tr * 0.30f)
                    }
                    val m = PathMeasure().apply { setPath(path, false) }
                    val part = Path()
                    m.getSegment(0f, m.length * tick.value, part, true)
                    drawPath(part, FloodTop, style = Stroke(tr * 0.17f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }

        // the words: amount, what happened, the detail and the time
        val align = if (wide) TextAlign.Start else TextAlign.Center
        Column(
            Modifier
                .align(if (wide) Alignment.CenterStart else Alignment.TopCenter)
                .then(if (wide) Modifier.padding(start = discCenterX + discR + 40.dp, end = 28.dp) else Modifier.padding(top = discCenterY + discR + 30.dp, start = 28.dp, end = 28.dp))
                .graphicsLayer {
                    val v = words.value
                    alpha = (v * (1f - out.value * 2f)).coerceIn(0f, 1f)
                    translationY = (1f - v) * 28.dp.toPx() - out.value * 12.dp.toPx()
                },
            horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally,
        ) {
            c.amount?.let { a ->
                val shown = if (count.value >= 1f) a else (a * count.value).toLong()
                // sized once, for the full amount, so a large one fits and the count-up never jumps
                val big = MaterialTheme.typography.displayMedium.copy(fontFamily = Jakarta, fontWeight = FontWeight.ExtraBold)
                val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                BoxWithConstraints {
                    val room = constraints.maxWidth
                    val k = remember(a, c.currency, room) {
                        val full = measurer.measure(rupees(a, c.currency), big, maxLines = 1, softWrap = false).size.width
                        if (full > room) room * 0.97f / full else 1f
                    }
                    Text(rupees(shown, c.currency), style = big.copy(fontSize = big.fontSize * k), color = Color.White, maxLines = 1, softWrap = false)
                }
                Spacer(Modifier.height(6.dp))
            }
            Text(c.title, style = MaterialTheme.typography.titleLarge, color = Color.White, textAlign = align)
            c.detail?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = 0.82f), textAlign = align, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(18.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.16f))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text("Saved on this phone · $time", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.9f))
            }
        }
    }
}

private fun farthest(c: Offset, w: Float, h: Float): Float =
    maxOf(hypot(c.x, c.y), hypot(w - c.x, c.y), hypot(c.x, h - c.y), hypot(w - c.x, h - c.y))

// =======================================================================================
// Cards: soft layered shadows on light themes (dark themes separate by surface tone).
// =======================================================================================

fun Modifier.softShadow(shape: Shape, dark: Boolean, tint: Color): Modifier =
    if (dark) this else this.shadow(10.dp, shape, ambientColor = tint.copy(alpha = 0.10f), spotColor = tint.copy(alpha = 0.16f))
