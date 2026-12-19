package app.dac.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dac.R

/**
 * Every colour the app uses, worked out from the person's [Look] by [paletteOf]. Screens read
 * these through the token getters below (Ink, Card, Brand, ...), so a new look is one
 * CompositionLocal.
 *
 * Owed/owes keep their own hues whatever the theme is, moved only as far as they need to read
 * on its paper. The chart pair follows the accent and is held to what the dataviz palette
 * validator asks for (lightness, contrast, telling the two apart when colour blind): see
 * LookTest. People colours are its validated 8-hue categorical set.
 */
class DacPalette(
    val dark: Boolean,
    val page: Color,
    val card: Color,
    val cardAlt: Color,
    val line: Color,
    val ink: Color,
    val muted: Color,
    val faint: Color,
    /** The accent as text and icons: readable on every paper. */
    val brand: Color,
    /** The accent as picked: buttons, switches, the selected one. [onBrand] goes on it. */
    val brandFill: Color,
    val brandDeep: Color,
    val brandTint: Color,
    val onBrand: Color,
    /** The theme colour: the solid block a screen opens with. */
    val cover: Color,
    val onCover: Color,
    /** The solid action bar under a balance card. */
    val bar: Color,
    val onBar: Color,
    val owed: Color,
    val owedTint: Color,
    val owes: Color,
    val owesTint: Color,
    val gold: Color,
    /** Gold to write in: a payment's words and amount, on its own tint. */
    val goldInk: Color,
    val goldTint: Color,
    val goldBright: Color,
    val warn: Color,
    val warnTint: Color,
    val chartA: Color,
    val chartB: Color,
    val people: List<Color>,
    /** Soft tile colours for icons and stat cards, so screens aren't one hue. */
    val accents: List<Pair<Color, Color>>,
    /** The balance card's finish. */
    val skin: Skin,
    val folders: Folders,
    val groupCard: GroupCard,
)

internal val peopleLight = listOf(0xFF2A78D6, 0xFFEB6834, 0xFF1BAF7A, 0xFFEDA100, 0xFFE87BA4, 0xFF008300, 0xFF6250D6, 0xFFE34948).map { Color(it) }
internal val peopleDark = listOf(0xFF3987E5, 0xFFD95926, 0xFF199E70, 0xFFC98500, 0xFFD55181, 0xFF008300, 0xFF9085E9, 0xFFE66767).map { Color(it) }

// tile background to icon colour
internal val accentsLight = listOf(
    Color(0xFFE7EEFF) to Color(0xFF2F5BD3),
    Color(0xFFFFF0DA) to Color(0xFFB4690E),
    Color(0xFFE2F6EE) to Color(0xFF0F7A55),
    Color(0xFFF7E6FA) to Color(0xFF9333B8),
    Color(0xFFFFE6E8) to Color(0xFFC0303F),
    Color(0xFFE5F4F9) to Color(0xFF0E6F8F),
)
internal val accentsDark = listOf(
    Color(0xFF1C2747) to Color(0xFF8FB0FF),
    Color(0xFF3A2A12) to Color(0xFFF2B65A),
    Color(0xFF12332A) to Color(0xFF5FD3A6),
    Color(0xFF32183A) to Color(0xFFD69CF0),
    Color(0xFF3A1A20) to Color(0xFFFF8A96),
    Color(0xFF10303A) to Color(0xFF6CCDE6),
)

// ---- type: one family for everything, from the balance down to the smallest label ----

/** A typeface the person can pick. One family throughout, so headings, figures and small print match. */
class Face(val id: String, val label: String, val blurb: String, val family: FontFamily, val displayWeight: Int = 700, val tight: Float = 1f)

private fun family(res: Int, opsz: Boolean = false) = FontFamily(
    (400..800 step 100).map { w ->
        val axes = if (opsz) arrayOf<FontVariation.Setting>(FontVariation.weight(w), FontVariation.Setting("opsz", 20f)) else arrayOf<FontVariation.Setting>(FontVariation.weight(w))
        Font(res, FontWeight(w), variationSettings = FontVariation.Settings(*axes))
    },
)

val Faces = listOf(
    Face("jakarta", "Plus Jakarta Sans", "The one in our logo", Jakarta, 700, 0.8f),
    Face("inter", "Inter", "Neutral and very clear", family(R.font.inter, opsz = true), 700, 1f),
    Face("geist", "Geist", "Even and precise", family(R.font.geist), 600, 1f),
    Face("plex", "IBM Plex Sans", "Crisp, a little engineered", family(R.font.plex), 600, 0.6f),
    Face("phone", "Your phone's font", "Same as the rest of your phone", FontFamily.Default, 700, 0.6f),
)

private fun typography(f: Face): Typography {
    // figures all one width, so amounts line up and don't jitter as they count
    fun t(size: Int, w: Int, line: Int, track: Float = 0f) =
        TextStyle(fontFamily = f.family, fontWeight = FontWeight(w), fontSize = size.sp, lineHeight = line.sp, letterSpacing = (track * f.tight).sp, fontFeatureSettings = "tnum")
    val d = f.displayWeight
    return Typography(
        displayLarge = t(52, d, 58, -1.5f),
        displayMedium = t(42, d, 48, -1.2f),
        displaySmall = t(36, d, 42, -0.9f),
        headlineLarge = t(30, d, 36, -0.7f),
        headlineMedium = t(27, d, 33, -0.6f),
        headlineSmall = t(23, d, 29, -0.45f),
        titleLarge = t(20, d, 26, -0.3f),
        titleMedium = t(17, 600, 23, -0.15f),
        titleSmall = t(15, 600, 21, -0.1f),
        bodyLarge = t(17, 400, 25),
        bodyMedium = t(15, 400, 22),
        bodySmall = t(13, 400, 18),
        labelLarge = t(15, 600, 20),
        labelMedium = t(13, 600, 18),
        labelSmall = t(12, 500, 16),
    )
}

val LocalPalette = staticCompositionLocalOf { paletteOf(Looks.first().look, false) }
val LocalFace = staticCompositionLocalOf { Faces.first() }

/** Group-scoped person slots (creator 0, then join order) so colours never shuffle. */
val LocalPeople = staticCompositionLocalOf<Map<String, Int>> { emptyMap() }

// Token getters: the names the screens use.
val Palette: DacPalette @Composable @ReadOnlyComposable get() = LocalPalette.current
val Display: FontFamily @Composable @ReadOnlyComposable get() = LocalFace.current.family
val Body: FontFamily @Composable @ReadOnlyComposable get() = LocalFace.current.family
val Page: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.page
val Card: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.card
val CardAlt: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.cardAlt
val Line: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.line
val Ink: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.ink
val Muted: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.muted
val Faint: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.faint
val Brand: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.brand
/** The accent as picked, for fills; [OnBrand] goes on it. */
val BrandFill: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.brandFill
val BrandDeep: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.brandDeep
val BrandTint: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.brandTint
val OnBrand: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.onBrand
val Owed: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.owed
val OwedTint: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.owedTint
val Owes: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.owes
val OwesTint: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.owesTint
val Gold: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.gold
val GoldInk: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.goldInk
val GoldTint: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.goldTint
val Warn: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.warn
val WarnTint: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.warnTint
val ChartA: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.chartA
val ChartB: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.chartB

/** Accent tile colours: (background, icon) by index, cycling. */
@Composable
@ReadOnlyComposable
fun accent(i: Int): Pair<Color, Color> = LocalPalette.current.accents.let { it[Math.floorMod(i, it.size)] }

/** The palette for a look; "Auto" follows the phone's light or dark. */
@Composable
fun rememberPalette(look: Look): DacPalette {
    val night = isSystemInDarkTheme()
    return remember(look, night) { paletteOf(look, night) }
}

/** The face for a saved id. Ones from older versions ("fresh", "editorial", ...) are gone: they get the standard one. */
fun faceFor(id: String): Face = Faces.firstOrNull { it.id == id } ?: Faces.first()

@Composable
fun DacTheme(palette: DacPalette, face: Face, content: @Composable () -> Unit) {
    val p = palette
    val scheme = if (p.dark) {
        darkColorScheme(
            primary = p.brandFill, onPrimary = p.onBrand, primaryContainer = p.brandTint, onPrimaryContainer = p.brandDeep,
            secondary = p.owed, background = p.page, onBackground = p.ink, surface = p.page, onSurface = p.ink,
            onSurfaceVariant = p.muted, surfaceContainerLowest = p.card, surfaceContainerLow = p.card, surfaceContainer = p.card,
            surfaceContainerHigh = p.cardAlt, surfaceContainerHighest = p.line, outline = p.line, outlineVariant = p.line,
            error = p.owes, errorContainer = p.owesTint,
        )
    } else {
        lightColorScheme(
            primary = p.brandFill, onPrimary = p.onBrand, primaryContainer = p.brandTint, onPrimaryContainer = p.brandDeep,
            secondary = p.owed, background = p.page, onBackground = p.ink, surface = p.page, onSurface = p.ink,
            onSurfaceVariant = p.muted, surfaceContainerLowest = p.card, surfaceContainerLow = p.card, surfaceContainer = p.card,
            surfaceContainerHigh = p.cardAlt, surfaceContainerHighest = p.line, outline = p.line, outlineVariant = p.line,
            error = p.owes, errorContainer = p.owesTint,
        )
    }
    CompositionLocalProvider(LocalPalette provides p, LocalFace provides face) {
        MaterialTheme(
            colorScheme = scheme,
            typography = remember(face) { typography(face) },
            shapes = Shapes(extraSmall = RoundedCornerShape(14.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(PanelCorner)),
            content = content,
        )
    }
}
