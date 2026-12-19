package app.dac.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

// =======================================================================================
// A person's look: their theme colour, accent, paper, balance card and folders, each chosen
// on its own. The whole palette is worked out from those, so any colour can be picked: what
// is picked is used as it is where it's a surface (the cover, buttons), and moved in
// lightness only where it has to be read (accent text, money colours, charts).
// =======================================================================================

// ---- colour arithmetic, in OKLCH (lightness, chroma, hue), where equal steps look equal ----

internal class Lch(val l: Float, val c: Float, val h: Float)

private fun toLin(c: Float) = if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
private fun toSrgb(c: Float) = if (c <= 0.0031308f) 12.92f * c else 1.055f * c.pow(1f / 2.4f) - 0.055f

private fun labOf(r: Float, g: Float, b: Float): FloatArray {
    val l = cbrt(0.41222147f * r + 0.53633254f * g + 0.051445995f * b)
    val m = cbrt(0.2119035f * r + 0.6806995f * g + 0.10739696f * b)
    val s = cbrt(0.08830246f * r + 0.28171884f * g + 0.6299787f * b)
    return floatArrayOf(
        0.21045426f * l + 0.7936178f * m - 0.004072047f * s,
        1.9779985f * l - 2.4285922f * m + 0.4505937f * s,
        0.025904037f * l + 0.78277177f * m - 0.80867577f * s,
    )
}

internal fun Color.lch(): Lch {
    val (l, a, b) = labOf(toLin(red), toLin(green), toLin(blue))
    return Lch(l, hypot(a, b), ((atan2(b, a) * 180f / PI.toFloat()) + 360f) % 360f)
}

/** The colour at this lightness, chroma and hue; chroma gives way until the screen can show it. */
internal fun lch(l: Float, c: Float, h: Float): Color {
    val ll = l.coerceIn(0f, 1f)
    fun at(chroma: Float): FloatArray {
        val a = chroma * cos(h * PI.toFloat() / 180f)
        val b = chroma * sin(h * PI.toFloat() / 180f)
        val x = (ll + 0.39633778f * a + 0.21580376f * b).pow3()
        val y = (ll - 0.105561346f * a - 0.06385417f * b).pow3()
        val z = (ll - 0.08948418f * a - 1.2914855f * b).pow3()
        return floatArrayOf(
            4.0767417f * x - 3.3077116f * y + 0.23096994f * z,
            -1.268438f * x + 2.6097574f * y - 0.34131938f * z,
            -0.0041960863f * x - 0.7034186f * y + 1.7076147f * z,
        )
    }
    fun FloatArray.fits() = all { it in -0.002f..1.002f }
    var lo = 0f
    var hi = c.coerceAtLeast(0f)
    var rgb = at(hi)
    if (!rgb.fits()) {
        repeat(14) { val mid = (lo + hi) / 2; if (at(mid).fits()) lo = mid else hi = mid }
        rgb = at(lo)
    }
    return Color(toSrgb(rgb[0].coerceIn(0f, 1f)), toSrgb(rgb[1].coerceIn(0f, 1f)), toSrgb(rgb[2].coerceIn(0f, 1f)))
}

private fun Float.pow3() = this * this * this

internal fun luminance(c: Color) = 0.2126f * toLin(c.red) + 0.7152f * toLin(c.green) + 0.0722f * toLin(c.blue)

/** WCAG contrast, 1 to 21. */
internal fun contrast(a: Color, b: Color): Float {
    val x = luminance(a)
    val y = luminance(b)
    return (max(x, y) + 0.05f) / (min(x, y) + 0.05f)
}

/** [c] moved in lightness only, as little as it takes to stand out from every one of [on] by [min]. */
internal fun readable(c: Color, on: List<Color>, min: Float, darker: Boolean = on.map { luminance(it) }.average() > 0.18): Color {
    fun ok(x: Color) = on.all { contrast(x, it) >= min }
    if (ok(c)) return c
    val k = c.lch()
    var l = k.l
    while (if (darker) l > 0f else l < 1f) {
        l += if (darker) -0.01f else 0.01f
        val x = lch(l, k.c, k.h)
        if (ok(x)) return x
    }
    return if (darker) Color.Black else Color.White
}

// what people with the two common kinds of colour blindness see (Machado et al. 2009, linear RGB)
private val Protan = floatArrayOf(0.152286f, 1.052583f, -0.204868f, 0.114503f, 0.786281f, 0.099216f, -0.003882f, -0.048116f, 1.051998f)
private val Deutan = floatArrayOf(0.367322f, 0.860646f, -0.227968f, 0.280085f, 0.672501f, 0.047413f, -0.01182f, 0.04294f, 0.968881f)

private fun labSeen(c: Color, m: FloatArray?): FloatArray {
    val r = toLin(c.red); val g = toLin(c.green); val b = toLin(c.blue)
    if (m == null) return labOf(r, g, b)
    return labOf(
        (m[0] * r + m[1] * g + m[2] * b).coerceIn(0f, 1f),
        (m[3] * r + m[4] * g + m[5] * b).coerceIn(0f, 1f),
        (m[6] * r + m[7] * g + m[8] * b).coerceIn(0f, 1f),
    )
}

private fun apart(a: Color, b: Color, m: FloatArray?): Float {
    val x = labSeen(a, m)
    val y = labSeen(b, m)
    return 100f * kotlin.math.sqrt((x[0] - y[0]).pow(2) + (x[1] - y[1]).pow(2) + (x[2] - y[2]).pow(2))
}

/** How far apart two colours look to the eyes that tell them apart least. */
internal fun apartToAll(a: Color, b: Color): Float = min(apart(a, b, Protan), apart(a, b, Deutan))

/** How far apart they look with full colour vision. */
internal fun apartPlain(a: Color, b: Color): Float = apart(a, b, null)

// ---- the choices -----------------------------------------------------------------------

/** Follow the phone, or stay light or dark. */
enum class Brightness(val label: String) { Auto("Auto"), Light("Light"), Dark("Dark") }

/** What the app is printed on. [hue] null: the theme colour's own. */
enum class Paper(val label: String, internal val hue: Float?) {
    White("White", 100f), Cream("Cream", 90f), Stone("Stone", 250f), Tinted("Tinted", null)
}

/** The engraving on a metal card. */
enum class Engraving(val label: String) { Rings("Rings"), Scales("Scales"), Waves("Waves"), Plain("Plain") }

enum class Folders(val label: String) { Own("Their own"), Theme("Match theme") }

/** The card inside a group, always smooth foil: coloured by where you stand there, or in the group's own colours. */
enum class GroupCard(val label: String) { Balance("Shows balance"), Own("Group's colour") }

/**
 * The balance card's finish: solid [metal] with an engraving, or printed foil running from
 * [color] into [deep].
 */
@Immutable
data class Finish(val id: String, val label: String, val metal: Boolean, val color: Color, val deep: Color? = null)

val Metals = listOf(
    Finish("gold", "Gold", true, Color(0xFFCFA64D)),
    Finish("silver", "Silver", true, Color(0xFFB9BEC6)),
    Finish("rose", "Rose gold", true, Color(0xFFD59A86)),
    Finish("copper", "Copper", true, Color(0xFFC0764A)),
    Finish("graphite", "Graphite", true, Color(0xFF43474E)),
    Finish("cobalt", "Cobalt", true, Color(0xFF4A6FB5)),
    Finish("jade", "Jade", true, Color(0xFF3F8F73)),
    Finish("garnet", "Garnet", true, Color(0xFF93313D)),
)

val Foils = listOf(
    Finish("emerald", "Emerald", false, Color(0xFF00875A), Color(0xFF0D2149)),
    Finish("indigo", "Indigo", false, Color(0xFF4A41C7), Color(0xFF1C1852)),
    Finish("lagoon", "Lagoon", false, Color(0xFF0E93B4), Color(0xFF0B3A5C)),
    Finish("magenta", "Magenta", false, Color(0xFFC93F86), Color(0xFF4F1550)),
    Finish("moss", "Moss", false, Color(0xFF6E8F2E), Color(0xFF1F2E0C)),
    Finish("ember", "Ember", false, Color(0xFFD9482F), Color(0xFF4A1024)),
    Finish("ink", "Ink", false, Color(0xFF3A3F4B), Color(0xFF0C0D11)),
    Finish("violet", "Violet", false, Color(0xFF7A3FD0), Color(0xFF26104E)),
)

fun customFinish(color: Color, metal: Boolean) = Finish("custom", "Custom", metal, color)

@Immutable
data class Look(
    /** The theme colour: the block behind the header, and the tint of everything else. */
    val cover: Color,
    val accent: Color,
    val paper: Paper = Paper.White,
    val mode: Brightness = Brightness.Auto,
    val card: Finish = Metals.first(),
    val engraving: Engraving = Engraving.Rings,
    val folders: Folders = Folders.Own,
    val groupCard: GroupCard = GroupCard.Balance,
) {
    /**
     * Everything a ready-made look brings: its colours, paper and card. What isn't a matter of
     * colour stays as this person set it: light or dark, their folders, the card in a group.
     */
    fun wearing(r: Ready): Look = r.look.copy(mode = mode, folders = folders, groupCard = groupCard)

    fun save(): String = listOf(
        "cover" to hex(cover), "accent" to hex(accent), "paper" to paper.name, "mode" to mode.name,
        "card" to if (card.id == "custom") "${if (card.metal) "metal" else "foil"}:${hex(card.color)}" else card.id,
        "engraving" to engraving.name, "folders" to folders.name, "groupcard" to groupCard.name,
    ).joinToString(";") { (k, v) -> "$k=$v" }

    companion object {
        /** A saved look; anything missing or unreadable keeps the standard one's value. */
        fun read(s: String): Look {
            val m = s.split(";").mapNotNull { p -> p.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            val d = Looks.first().look
            val card = m["card"]?.let { v ->
                val own = v.substringAfter(":", "")
                if (own.isNotEmpty()) colorOf(own)?.let { customFinish(it, v.startsWith("metal")) } else (Metals + Foils).firstOrNull { it.id == v }
            }
            return Look(
                cover = m["cover"]?.let(::colorOf) ?: d.cover,
                accent = m["accent"]?.let(::colorOf) ?: d.accent,
                paper = Paper.entries.firstOrNull { it.name == m["paper"] } ?: d.paper,
                mode = Brightness.entries.firstOrNull { it.name == m["mode"] } ?: d.mode,
                card = card ?: d.card,
                engraving = Engraving.entries.firstOrNull { it.name == m["engraving"] } ?: d.engraving,
                folders = Folders.entries.firstOrNull { it.name == m["folders"] } ?: d.folders,
                groupCard = GroupCard.entries.firstOrNull { it.name == m["groupcard"] } ?: d.groupCard,
            )
        }
    }
}

fun hex(c: Color): String = "%06X".format(c.toArgb() and 0xFFFFFF)

/** "DF5039", "#df5039" or "#f53"; null when it isn't a colour. */
fun colorOf(s: String): Color? {
    val t = s.trim().removePrefix("#").let { if (it.length == 3) it.map { c -> "$c$c" }.joinToString("") else it }
    if (t.length != 6 || t.any { it.digitToIntOrNull(16) == null }) return null
    return Color(0xFF000000 or t.toLong(16))
}

/** A look made for you: everything at once, to start from. */
class Ready(val id: String, val label: String, val look: Look)

private fun finish(id: String) = (Metals + Foils).first { it.id == id }

val Looks = listOf(
    Ready("checksum", "Checksum", Look(Color(0xFF0D2149), Color(0xFF00875A), Paper.White, card = finish("emerald"))),
    Ready("vermilion", "Vermilion", Look(Color(0xFFDF5039), Color(0xFF232B24), Paper.Cream, card = finish("gold"), engraving = Engraving.Scales)),
    Ready("cobalt", "Cobalt", Look(Color(0xFF1D3FD1), Color(0xFFE4572E), Paper.White, card = finish("silver"), engraving = Engraving.Waves)),
    Ready("marigold", "Marigold", Look(Color(0xFFF4B81C), Color(0xFF1E2A3A), Paper.White, card = finish("graphite"), engraving = Engraving.Scales)),
    Ready("racing", "Racing green", Look(Color(0xFF12402F), Color(0xFFB5532A), Paper.Cream, card = finish("copper"))),
    Ready("petal", "Petal", Look(Color(0xFFF2A9BC), Color(0xFF8B1E4B), Paper.Tinted, card = finish("rose"), engraving = Engraving.Scales)),
    Ready("mono", "Mono", Look(Color(0xFF17181A), Color(0xFF17181A), Paper.White, card = finish("silver"), engraving = Engraving.Plain)),
    Ready("onyx", "Onyx & Gold", Look(Color(0xFF1B1916), Color(0xFFD4AF37), Paper.Cream, Brightness.Dark, finish("gold"))),
    Ready("ivory", "Ivory", Look(Color(0xFF3B34A8), Color(0xFF3B34A8), Paper.Cream, card = finish("indigo"))),
    Ready("lagoon", "Lagoon", Look(Color(0xFF0B6E99), Color(0xFF0B6E99), Paper.Tinted, card = finish("lagoon"))),
    Ready("blossom", "Blossom", Look(Color(0xFF9D2B7A), Color(0xFF9D2B7A), Paper.Tinted, card = finish("magenta"))),
    Ready("sage", "Sage", Look(Color(0xFF4A6B1E), Color(0xFF4A6B1E), Paper.Tinted, card = finish("moss"))),
    Ready("midnight", "Midnight", Look(Color(0xFF3A33A0), Color(0xFF9D97FF), Paper.Stone, Brightness.Dark, finish("indigo"))),
    Ready("deepsea", "Deep Sea", Look(Color(0xFF0B4A60), Color(0xFF4CC9E6), Paper.Tinted, Brightness.Dark, finish("lagoon"))),
)

/** The look for a theme id saved by an older version ("system", "checksum_night", "onyx", ...). */
fun lookForTheme(id: String?): Look = when (id) {
    "checksum_night" -> Looks.first().look.copy(mode = Brightness.Dark)
    "checksum" -> Looks.first().look.copy(mode = Brightness.Light)
    "ivory", "lagoon", "blossom", "sage" -> Looks.first { it.id == id }.look.copy(mode = Brightness.Light)   // they were light only
    else -> Looks.firstOrNull { it.id == id }?.look ?: Looks.first().look
}

// ---- the card ---------------------------------------------------------------------------

/** Everything the balance card is drawn with, worked out from its finish. */
@Immutable
class Skin(
    val metal: Boolean,
    /** The metal from shadow to glint, six steps. */
    val ramp: List<Color>,
    /** The foil's gradient. */
    val top: Color,
    val bottom: Color,
    /** The figures, cut into the card. */
    val ink: Color,
    /** The figures' lit edges. */
    val lights: List<Color>,
    val shade: Color,
    /** The card's side, seen under it. */
    val edge: Color,
    val engraving: Engraving,
)

// the gold the first metal card was drawn in; every other metal takes its steps from it
private val GoldRamp = listOf(Color(0.20f, 0.12f, 0.03f), Color(0.45f, 0.30f, 0.08f), Color(0.72f, 0.53f, 0.20f), Color(0.89f, 0.72f, 0.36f), Color(0.98f, 0.87f, 0.55f), Color(1f, 0.97f, 0.84f))

private fun rampOf(f: Finish): List<Color> {
    if (f.id == "gold") return GoldRamp
    val k = f.color.lch()
    val mid = GoldRamp[2].lch().l * 0.5f + GoldRamp[3].lch().l * 0.5f
    val by = k.l - mid
    // how far each step follows the colour's own lightness, and how much of its colour it keeps
    val follow = floatArrayOf(0.45f, 0.8f, 1f, 0.95f, 0.7f, 0.2f)
    val keep = floatArrayOf(0.6f, 0.9f, 1f, 0.95f, 0.6f, 0.15f)
    var last = 0f
    return GoldRamp.mapIndexed { i, g ->
        last = (g.lch().l + by * follow[i]).coerceIn(0.06f, 0.985f).coerceAtLeast(last)   // a very pale metal still runs from shadow to glint
        lch(last, k.c * keep[i], k.h)
    }
}

/** How much of a balance is still open: all of it (1) down to none (0), given what you've paid and been paid there. */
fun openPart(net: Long, moved: Long): Float {
    val left = kotlin.math.abs(net.toDouble())
    return if (left == 0.0) 0f else (left / (left + max(moved, 0L))).toFloat()
}

// a group's card by balance, from all of it open to settled: the groups' own deep pairs, so
// each stop is as rich as a folder's. Both ways end on the same blue.
private val OwingStops = listOf(
    0f to (Color(0xFFC01F3A) to Color(0xFF3D0A2E)),    // garnet
    0.35f to (Color(0xFFBE185D) to Color(0xFF4A044E)), // rose
    0.62f to (Color(0xFF7E22CE) to Color(0xFF2E1065)), // plum
    0.84f to (Color(0xFF4338CA) to Color(0xFF1E1B4B)), // indigo
    1f to (Color(0xFF1D4ED8) to Color(0xFF0B1B3F)),    // ocean
)
private val OwedStops = listOf(
    0f to (Color(0xFF00875A) to Color(0xFF0D2149)),    // emerald
    0.5f to (Color(0xFF0F766E) to Color(0xFF083344)),  // teal
    1f to (Color(0xFF1D4ED8) to Color(0xFF0B1B3F)),    // ocean
)

/**
 * The two colours a group's card runs between. Owing starts red and turns through rose and
 * plum to blue as it's paid; being owed starts green and turns through teal to the same blue
 * as it comes in. Settled is that blue.
 */
fun balanceTint(net: Long, open: Float): Pair<Color, Color> {
    val stops = if (net < 0) OwingStops else OwedStops
    val at = if (net == 0L) 1f else 1f - open.coerceIn(0f, 1f)
    val i = stops.indexOfLast { it.first <= at }.coerceAtMost(stops.size - 2)
    val (from, a) = stops[i]
    val (to, b) = stops[i + 1]
    val t = (at - from) / (to - from)
    return lerp(a.first, b.first, t) to lerp(a.second, b.second, t)
}

/** A group's card between two colours: smooth foil, whatever finish home's card has. */
fun foilSkin(top: Color, bottom: Color): Skin = skinOf(Finish("group", "", false, top, bottom), Engraving.Plain)

fun skinOf(f: Finish, engraving: Engraving): Skin {
    val k = f.color.lch()
    if (!f.metal) {
        // (deep enough for pale figures, whatever was picked)
        val top = readable(f.color, listOf(Color.White), 3.2f)
        val bottom = f.deep ?: top.lch().let { lch((it.l * 0.48f).coerceIn(0.14f, 0.30f), it.c * 0.75f, it.h + 12f) }
        val lights = listOf(lerp(top, Color.White, 0.65f), lerp(top, Color.White, 0.8f), lch(0.86f, 0.08f, top.lch().h + 30f), Color(0xFFFFF6E8))
        return Skin(false, emptyList(), top, bottom, Color.White, lights, Color.Black.copy(alpha = 0.35f), bottom, engraving)
    }
    val ramp = rampOf(f)
    val ground = listOf(ramp[2], lerp(ramp[2], ramp[3], 0.5f))
    val dark = lch(0.30f, min(k.c, 0.07f), k.h)
    val pale = lch(0.97f, min(k.c, 0.03f), k.h)
    // dark figures wherever black would read on the metal's deeper step; else pale ones
    val ink = contrast(Color.Black, ground[0]).let { most -> if (most >= 3.9f) readable(dark, ground, min(4.5f, most * 0.96f), darker = true) else readable(pale, ground, 4.5f, darker = false) }
    return Skin(
        true, ramp, ramp[2], ramp[1], ink, listOf(ramp[4], ramp[5], ramp[3], Color.White),
        lerp(ramp[0], Color.Black, 0.3f).copy(alpha = 0.45f), lerp(ramp[1], ramp[2], 0.2f), engraving,
    )
}

// ---- the palette ------------------------------------------------------------------------

/** Pale or dark lettering for a solid colour; pale wherever it's clear enough for large type. */
internal fun inkOn(c: Color, pale: Color, dark: Color): Color =
    if (contrast(pale, c) >= 3f || contrast(pale, c) >= contrast(dark, c)) pale else dark

private val SecondSeries = listOf(0xFFD97706, 0xFF2A78D6, 0xFF6250D6, 0xFF1BAF7A, 0xFFC2410C).map { Color(it) }
private val SecondSeriesDark = listOf(0xFFC9801A, 0xFF4F86D6, 0xFF8577E6, 0xFF1AA374, 0xFFD95926).map { Color(it) }

/** The first chart colour leads with the accent, inside the lightness a chart needs on this paper. */
private fun chartOf(accent: Color, dark: Boolean, card: Color): Color {
    val k = accent.lch()
    // a grey accent has no hue to lead with: the brand's green stands in
    val c = if (k.c < 0.05f) 0.13f else max(k.c, 0.115f)
    val h = if (k.c < 0.05f) 160f else k.h
    val band = if (dark) 0.50f..0.66f else 0.45f..0.62f
    var l = k.l.coerceIn(band)
    var out = lch(l, c, h)
    while (contrast(out, card) < 3f && (if (dark) l < band.endInclusive else l > band.start)) { l += if (dark) 0.01f else -0.01f; out = lch(l, c, h) }
    return out
}

fun paletteOf(look: Look, systemDark: Boolean): DacPalette {
    val dark = when (look.mode) { Brightness.Auto -> systemDark; Brightness.Light -> false; Brightness.Dark -> true }
    val ck = look.cover.lch()
    // how much of the theme colour the neutrals carry: none for a grey one
    val tint = (ck.c / 0.12f).coerceIn(0f, 1f)
    val hue = ck.h
    val paperHue = look.paper.hue ?: hue

    val page: Color
    val card: Color
    val alt: Color
    val line: Color
    if (!dark) {
        when (look.paper) {
            Paper.White -> { page = Color(0xFFF6F6F3); card = Color.White; alt = Color(0xFFF1F1ED); line = Color(0xFFE2E2DC) }
            Paper.Cream -> { page = Color(0xFFF5EBD2); card = Color(0xFFFDF7E8); alt = Color(0xFFF6ECD5); line = Color(0xFFE4D6B5) }
            Paper.Stone -> { page = Color(0xFFE9ECEF); card = Color(0xFFFBFCFD); alt = Color(0xFFEFF2F4); line = Color(0xFFD5DADF) }
            Paper.Tinted -> { page = lch(0.945f, 0.024f * tint, hue); card = lch(0.988f, 0.007f * tint, hue); alt = lch(0.960f, 0.018f * tint, hue); line = lch(0.885f, 0.028f * tint, hue) }
        }
    } else {
        val c = when (look.paper) { Paper.White -> 0.002f; Paper.Cream -> 0.007f; Paper.Stone -> 0.012f; Paper.Tinted -> 0.022f * tint }
        page = lch(0.160f, c, paperHue); card = lch(0.215f, c * 1.15f, paperHue); alt = lch(0.252f, c * 1.2f, paperHue); line = lch(0.325f, c * 1.25f, paperHue)
    }
    val ink = if (dark) lch(0.955f, 0.008f, paperHue) else lch(0.225f, 0.045f * tint, hue)
    val grounds = listOf(page, card, alt)
    val muted = readable(if (dark) lch(0.74f, 0.012f, paperHue) else lch(0.48f, 0.022f * tint, hue), grounds, 4.5f)
    val faint = readable(if (dark) lch(0.56f, 0.012f, paperHue) else lch(0.64f, 0.018f * tint, hue), listOf(card), 3f)

    // the accent: as picked on buttons, as near to it as reads for text
    val fill = readable(look.accent, listOf(card, page), if (dark) 2.4f else 1.25f)
    val brandTint = lerp(card, fill, if (dark) 0.22f else 0.13f)
    val brand = readable(fill, grounds + brandTint, 4.5f)
    val brandDeep = brand.lch().let { if (dark) lch(it.l + 0.08f, it.c * 0.8f, it.h) else lch(it.l - 0.10f, it.c, it.h) }
    val pale = lch(0.985f, 0.012f, paperHue)
    val deepInk = lch(0.20f, 0.03f * tint, hue)

    // the cover, a little deeper at night, and never lost in the page
    val cover = if (!dark) look.cover else lch(ck.l.coerceIn(0.27f, 0.52f), ck.c, hue)
    val bar = if (dark) lch(0.30f, min(ck.c, 0.03f), hue) else look.accent.lch().let { a -> if (a.l <= 0.40f) look.accent else lch(0.27f, min(ck.c, 0.05f), hue) }

    fun money(light: Long, night: Long) = readable(Color(if (dark) night else light), listOf(page, card), if (dark) 4f else 4.5f)
    val owed = money(0xFF00857A, 0xFF1FB5A2)
    val owes = money(0xFFD0293F, 0xFFF0606F)
    val warn = money(0xFFA8590A, 0xFFE5A54B)
    val goldTint = lerp(card, Color(0xFFE0AE3C), if (dark) 0.20f else 0.24f)
    val gold = readable(Color(if (dark) 0xFFE0B456 else 0xFFA8761A), listOf(card), 3f)
    fun wash(c: Color) = lerp(card, c, if (dark) 0.18f else 0.11f)

    val chartA = chartOf(look.accent, dark, card)
    val chartB = (if (dark) SecondSeriesDark else SecondSeries).filter { contrast(it, card) >= 2.4f }.maxBy { min(apartToAll(chartA, it) * 1.6f, apartPlain(chartA, it)) }

    return DacPalette(
        dark = dark, page = page, card = card, cardAlt = alt, line = line, ink = ink, muted = muted, faint = faint,
        brand = brand, brandFill = fill, brandDeep = brandDeep, brandTint = brandTint, onBrand = solidInk(fill, pale, deepInk),
        cover = cover, onCover = inkOn(cover, pale, deepInk), bar = bar, onBar = inkOn(bar, pale, deepInk),
        owed = owed, owedTint = wash(owed), owes = owes, owesTint = wash(owes),
        gold = gold, goldInk = readable(gold, listOf(card, goldTint), 4.5f), goldTint = goldTint, goldBright = if (dark) Color(0xFFFFDE8A) else Color(0xFFFFE9A8),
        warn = warn, warnTint = wash(warn),
        chartA = chartA, chartB = chartB,
        people = if (dark) peopleDark else peopleLight, accents = (if (dark) accentsDark else accentsLight).map { (_, c) -> lerp(card, c, if (dark) 0.20f else 0.13f).let { tile -> tile to readable(c, listOf(tile, card), 3.5f) } },
        skin = skinOf(look.card, look.engraving), folders = look.folders, groupCard = look.groupCard,
    )
}

/** Lettering on a button: whichever of the two is clearer, so small labels stay readable. */
private fun solidInk(c: Color, pale: Color, dark: Color): Color = when {
    contrast(pale, c) >= 4.5f -> pale
    contrast(Color.White, c) >= 4.5f -> Color.White
    contrast(dark, c) >= 4.5f -> dark
    contrast(Color.White, c) >= contrast(Color.Black, c) -> Color.White
    else -> Color.Black
}

/** A group's folder in the theme's own colours: steps of one hue, all deep enough for pale lettering. */
internal fun themeFolder(cover: Color, slot: Int): Pair<Color, Color> {
    val k = cover.lch()
    val steps = floatArrayOf(0.50f, 0.36f, 0.43f, 0.55f, 0.31f, 0.47f, 0.39f, 0.53f)
    val l = steps[Math.floorMod(slot, steps.size)]
    val c = min(k.c, 0.17f)
    val top = readable(lch(l, c, k.h), listOf(Color.White), 4.5f)
    return top to lch(l * 0.5f, c * 0.8f, k.h + 8f)
}
