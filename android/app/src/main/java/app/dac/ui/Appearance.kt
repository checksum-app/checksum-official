package app.dac.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dac.DacApp

// =======================================================================================
// Appearance: a ready-made look to start from, then the theme colour, accent, card and font,
// each on its own, over a small live picture of home. Any colour can be picked; what has to
// be read is kept readable by [paletteOf].
// =======================================================================================

private val Covers = listOf(
    0xFF0D2149, 0xFF1D3FD1, 0xFF0B6E99, 0xFF0F766E, 0xFF12402F, 0xFF4A6B1E,
    0xFFF4B81C, 0xFFE8772E, 0xFFDF5039, 0xFFB3202C, 0xFF9D2B7A, 0xFFF2A9BC,
    0xFF6B35C4, 0xFF3B34A8, 0xFF7A5238, 0xFFC9B79C, 0xFF5E6673, 0xFF17181A,
).map { Color(it) }

private val Accents = listOf(
    0xFF00875A, 0xFF0D2149, 0xFF1D3FD1, 0xFF0E8FB3, 0xFF6B35C4, 0xFF9D2B7A,
    0xFFE0457B, 0xFFDF5039, 0xFFE8772E, 0xFFF4B81C, 0xFF6E8F2E, 0xFF232B24,
).map { Color(it) }

/** The way in, at the top of Settings: the look as it is now. */
@Composable
fun AppearanceRow(onClick: () -> Unit) {
    val p = Palette
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(PanelCorner)).background(p.cover).bouncyClick(haptic = false, onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Appearance", style = MaterialTheme.typography.titleLarge, color = p.onCover)
            Text("Theme, accent, card and font", style = MaterialTheme.typography.bodySmall, color = p.onCover.copy(alpha = 0.85f))
        }
        Spacer(Modifier.width(12.dp))
        FinishSwatch(p.skin, Modifier.size(width = 58.dp, height = 38.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceSheet(close: () -> Unit) {
    val app = LocalContext.current.applicationContext as DacApp
    val haptics = rememberHaptics()
    // what's being chosen here; while a finger is on the colour field only the picture follows
    // it, and the app itself changes when the finger lifts
    var look by remember { mutableStateOf(app.look.value) }
    val face by app.fonts.collectAsState()
    var part by rememberSaveable { mutableIntStateOf(0) }
    fun settle() { if (look != app.look.value) app.setLook(look) }
    fun pick(l: Look) { look = l; haptics.tick(); settle() }
    DisposableEffect(Unit) { onDispose { settle() } }   // (closed with a finger still on the field)

    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Page) {
        // a phone on its side has no height to pin the preview above the choices: it all scrolls
        val short = isShort()
        val scroll = if (short) rememberScrollState() else key(part) { rememberScrollState() }   // each tab opens at its top
        Column(Modifier.then(if (short) Modifier.verticalScroll(scroll) else Modifier).navigationBarsPadding()) {
            Box(Modifier.padding(horizontal = 20.dp)) { LookPreview(look) }
            Spacer(Modifier.height(14.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(Looks, key = { it.id }) { r ->
                    look.wearing(r).let { l -> ReadyLook(r.label, l, l == look) { pick(l) } }
                }
            }
            Spacer(Modifier.height(14.dp))
            Box(Modifier.padding(horizontal = 20.dp)) { Tabs(part, listOf("Theme", "Accent", "Card", "Font")) { haptics.tick(); settle(); part = it } }
            Column(
                (if (short) Modifier else Modifier.weight(1f, fill = false).verticalScroll(scroll)).padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (part) {
                    0 -> {
                        ColourChoice(Covers, look.cover, { look = look.copy(cover = it) }, ::settle) { pick(look.copy(cover = it)) }
                        Eyebrow("Brightness")
                        Tabs(look.mode.ordinal, Brightness.entries.map { it.label }) { pick(look.copy(mode = Brightness.entries[it])) }
                        Eyebrow("Paper")
                        Tabs(look.paper.ordinal, Paper.entries.map { it.label }) { pick(look.copy(paper = Paper.entries[it])) }
                        Eyebrow("Group folders")
                        Tabs(look.folders.ordinal, Folders.entries.map { it.label }) { pick(look.copy(folders = Folders.entries[it])) }
                    }
                    1 -> ColourChoice(Accents, look.accent, { look = look.copy(accent = it) }, ::settle) { pick(look.copy(accent = it)) }
                    2 -> CardChoice(look, { look = it }, ::settle, ::pick)
                    else -> Faces.forEach { f -> FaceRow(f, f.id == face) { haptics.tick(); app.setFonts(f.id) } }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

// ---- the preview -----------------------------------------------------------------------

/** Home, small, in [look]: the card lying on the cover, the bar, the accent and two folders. */
@Composable
private fun LookPreview(look: Look) {
    val night = isSystemInDarkTheme()
    val p = remember(look, night) { paletteOf(look, night) }
    CompositionLocalProvider(LocalPalette provides p) {
        Box(Modifier.fillMaxWidth().height(206.dp).clip(RoundedCornerShape(PanelCorner)).background(p.page).semantics { contentDescription = "Preview" }) {
            Box(Modifier.fillMaxWidth().height(78.dp).background(p.cover))
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                val holo = rememberHolo()
                val skin = p.skin
                Box(Modifier.width(182.dp).aspectRatio(CardRatio).holoTilt(holo).holoSpark(holo, dark = luminance(p.cover) < 0.35f)) {
                    Column(Modifier.fillMaxSize().cardSkin(holo, skin).padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
                        Text("You get back", style = MaterialTheme.typography.labelMedium, color = skin.ink.copy(alpha = 0.85f), maxLines = 1)
                        Box(Modifier.engraved(holo, skin.lights, skin.shade)) { FitText("₹1,824.50", MaterialTheme.typography.headlineMedium, skin.ink) }
                    }
                }
                Column(Modifier.weight(1f).padding(top = 74.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth().height(38.dp).clip(RoundedCornerShape(12.dp)).background(p.brandFill),
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                    ) { Text("Settle up", style = MaterialTheme.typography.labelLarge, color = p.onBrand, maxLines = 1) }
                }
            }
            // (they run off the bottom of the picture)
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 142.dp).wrapContentHeight(Alignment.Top, unbounded = true)) {
                // (ids picked for two colours that differ)
                listOf("f" to "Goa trip", "d" to "Flat 4B").forEachIndexed { i, (id, name) ->
                    val fill = folderLook(id, name).solid()
                    Box(Modifier.offset(y = (-42 * i).dp)) {
                        Folder(i, fill, Color.White, tab = { Text(name, style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1) }) { Spacer(Modifier.height(48.dp)) }
                    }
                }
            }
        }
    }
}

/** A finish as a little card: its metal or foil, without the moving light. */
@Composable
private fun FinishSwatch(skin: Skin, modifier: Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(8.dp)).background(
            if (skin.metal) Brush.linearGradient(0f to skin.ramp[2], 0.38f to skin.ramp[4], 0.55f to skin.ramp[3], 1f to skin.ramp[1])
            else Brush.linearGradient(listOf(skin.top, skin.bottom)),
        ).border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(8.dp)),
    )
}

@Composable
private fun ReadyLook(label: String, look: Look, on: Boolean, onClick: () -> Unit) {
    val p = rememberPalette(look)   // (as it would be: light or dark as the app is now)
    Column(Modifier.width(76.dp).semantics { selected = on }.bouncyClick(haptic = false, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(width = 76.dp, height = 72.dp).border(2.5.dp, if (on) Brand else Color.Transparent, RoundedCornerShape(18.dp)).padding(5.dp).clip(RoundedCornerShape(13.dp)).background(p.page)) {
            Box(Modifier.fillMaxWidth().height(34.dp).background(p.cover))
            FinishSwatch(p.skin, Modifier.align(Alignment.Center).size(width = 44.dp, height = 27.dp))
            Box(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(10.dp).clip(CircleShape).background(p.brandFill))
        }
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = if (on) Ink else Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---- choosing --------------------------------------------------------------------------

/** Swatches, and a field to mix any other colour in. [onDrag] while mixing, [onSettle] when the finger lifts. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColourChoice(swatches: List<Color>, now: Color, onDrag: (Color) -> Unit, onSettle: () -> Unit, onPick: (Color) -> Unit) {
    val own = swatches.none { it == now }
    var mixing by rememberSaveable { mutableStateOf(own) }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(10.dp), maxItemsInEachRow = 6) {
        swatches.forEach { c -> Swatch(c, c == now) { mixing = false; onPick(c) } }
    }
    OwnColour(mixing, if (own) now else null) { mixing = !mixing }
    AnimatedVisibility(mixing) { Mixer(now, onDrag, onSettle) }
}

@Composable
private fun Swatch(c: Color, on: Boolean, onClick: () -> Unit) {
    val ring by animateDpAsState(if (on) 5.dp else 0.dp, label = "ring")
    Box(
        Modifier.size(46.dp).semantics { contentDescription = "#${hex(c)}"; selected = on }.clip(CircleShape)
            .border(2.5.dp, if (on) Brand else Color.Transparent, CircleShape).padding(ring).clip(CircleShape).background(c)
            .border(1.dp, Ink.copy(alpha = 0.10f), CircleShape).bouncyClick(haptic = false, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { if (on) Icon(Glyphs.Check, null, tint = inkOn(c, Color.White, Color.Black), modifier = Modifier.size(18.dp)) }
}

/** The row that opens the mixer; shows the colour in use when it's one of your own. */
@Composable
private fun OwnColour(open: Boolean, now: Color?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Card).bouncyClick(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(26.dp).clip(CircleShape).background(if (now != null) Brush.linearGradient(listOf(now, now)) else Brush.sweepGradient(Wheel)))
        Spacer(Modifier.width(12.dp))
        Text("Your own colour", style = MaterialTheme.typography.titleSmall, color = Ink, modifier = Modifier.weight(1f))
        Text(if (open) "Hide" else "Mix", style = MaterialTheme.typography.labelLarge, color = Brand)
    }
}

private val Wheel = listOf(0f, 60f, 120f, 180f, 240f, 300f, 360f).map { Color(android.graphics.Color.HSVToColor(floatArrayOf(it % 360f, 0.85f, 0.95f))) }

/** A finger on a field, from the moment it lands: the sheet under it doesn't move. */
private suspend fun PointerInputScope.follow(onMove: (Offset) -> Unit, onEnd: () -> Unit) = awaitEachGesture {
    val down = awaitFirstDown()
    down.consume()
    onMove(down.position)
    while (true) {
        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
        c.consume()
        if (!c.pressed) break
        onMove(c.position)
    }
    onEnd()
}

/** Strength and brightness in the field, hue on the strip below, or the colour's code typed in. */
@Composable
private fun Mixer(color: Color, onDrag: (Color) -> Unit, onSettle: () -> Unit) {
    val start = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(color.toArgb(), it) } }
    var hue by remember { mutableFloatStateOf(start[0]) }
    var sat by remember { mutableFloatStateOf(start[1]) }
    var value by remember { mutableFloatStateOf(start[2]) }
    var code by remember { mutableStateOf(hex(color)) }
    // the colour as last told from here; any other has been chosen elsewhere, and is taken up
    var told by remember { mutableStateOf(color) }
    fun take(c: Color) {
        val h = FloatArray(3).also { android.graphics.Color.colorToHSV(c.toArgb(), it) }
        told = c; hue = h[0]; sat = h[1]; value = h[2]
    }
    if (color != told) { take(color); code = hex(color) }
    val drag by rememberUpdatedState(onDrag)
    val settle by rememberUpdatedState(onSettle)
    fun mixed() = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value)))
    fun tell() { mixed().let { told = it; code = hex(it); drag(it) } }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Canvas(
            Modifier.fillMaxWidth().height(150.dp).notBack().clip(RoundedCornerShape(14.dp)).semantics { contentDescription = "Strength and brightness" }
                .pointerInput(Unit) {
                    follow({ at -> sat = (at.x / size.width).coerceIn(0f, 1f); value = 1f - (at.y / size.height).coerceIn(0f, 1f); tell() }) { settle() }
                },
        ) {
            drawRect(Brush.horizontalGradient(listOf(Color.White, Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, 1f, 1f))))))
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
            knob(Offset(sat * size.width, (1f - value) * size.height), mixed())
        }
        Canvas(
            Modifier.fillMaxWidth().height(30.dp).notBack().clip(RoundedCornerShape(50)).semantics { contentDescription = "Hue" }
                .pointerInput(Unit) { follow({ at -> hue = (at.x / size.width).coerceIn(0f, 0.9999f) * 360f; tell() }) { settle() } },
        ) {
            drawRect(Brush.horizontalGradient((0..6).map { Color(android.graphics.Color.HSVToColor(floatArrayOf((it * 60f) % 360f, 1f, 1f))) }))
            knob(Offset((hue / 360f * size.width).coerceIn(size.height / 2, size.width - size.height / 2), size.height / 2), Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, 1f, 1f))))
        }
        OutlinedTextField(
            code,
            { t ->
                code = t.filter { it.isLetterOrDigit() }.take(6).uppercase()
                colorOf(code)?.takeIf { code.length == 6 }?.let { c ->
                    take(c); drag(c); settle()
                }
            },
            prefix = { Text("#", color = Muted) }, label = { Text("Colour code") }, singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done), colors = dacFieldColors(),
            textStyle = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.knob(at: Offset, fill: Color) {
    val r = 11.dp.toPx()
    drawCircle(Color.Black.copy(alpha = 0.25f), r + 1.5.dp.toPx(), at)
    drawCircle(fill, r, at)
    drawCircle(Color.White, r, at, style = Stroke(3.dp.toPx()))
}

/** The balance card: metal or foil, which one, and what's engraved on it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardChoice(look: Look, onTry: (Look) -> Unit, onSettle: () -> Unit, onPick: (Look) -> Unit) {
    val metal = look.card.metal
    val own = look.card.id == "custom"
    var mixing by rememberSaveable { mutableStateOf(own) }
    Tabs(if (metal) 0 else 1, listOf("Metal", "Foil")) { i ->
        val toMetal = i == 0
        if (toMetal != metal) onPick(look.copy(card = if (own) customFinish(look.card.color, toMetal) else (if (toMetal) Metals else Foils).first()))
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(10.dp), maxItemsInEachRow = 4) {
        (if (metal) Metals else Foils).forEach { f ->
            val on = look.card.id == f.id
            val skin = remember(f) { skinOf(f, Engraving.Plain) }
            Column(
                Modifier.width(76.dp).semantics { selected = on }.bouncyClick(haptic = false) { mixing = false; onPick(look.copy(card = f)) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                FinishSwatch(skin, Modifier.border(2.5.dp, if (on) Brand else Color.Transparent, RoundedCornerShape(13.dp)).padding(5.dp).size(width = 66.dp, height = 42.dp))
                Spacer(Modifier.height(2.dp))
                Text(f.label, style = MaterialTheme.typography.labelSmall, color = if (on) Ink else Muted, maxLines = 1)
            }
        }
    }
    OwnColour(mixing, if (own) look.card.color else null) { mixing = !mixing }
    AnimatedVisibility(mixing) { Mixer(look.card.color, { onTry(look.copy(card = customFinish(it, metal))) }, onSettle) }
    if (metal) {
        Eyebrow("Engraving")
        Tabs(look.engraving.ordinal, Engraving.entries.map { it.label }) { onPick(look.copy(engraving = Engraving.entries[it])) }
    }
    Eyebrow("Inside a group")
    Tabs(look.groupCard.ordinal, GroupCard.entries.map { it.label }) { onPick(look.copy(groupCard = GroupCard.entries[it])) }
    AnimatedVisibility(look.groupCard == GroupCard.Balance) { BalanceScale() }
}

/** What the card in a group turns through, from owing it all, past settled, to being owed it all. */
@Composable
private fun BalanceScale() {
    val stops = remember { listOf("You owe" to (-1L to 1f), "Part paid" to (-1L to 0.4f), "Settled" to (0L to 0f), "Part in" to (1L to 0.45f), "Owed" to (1L to 1f)) }
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        stops.forEach { (label, at) ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                val skin = remember(label) { balanceTint(at.first, at.second).let { (a, b) -> foilSkin(a, b) } }
                FinishSwatch(skin, Modifier.fillMaxWidth().aspectRatio(CardRatio))
                Spacer(Modifier.height(4.dp))
                FitText(label, MaterialTheme.typography.labelSmall, Muted)
            }
        }
    }
}

@Composable
private fun FaceRow(f: Face, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(PanelCorner)).background(Card)
            .border(2.dp, if (on) Brand else Color.Transparent, RoundedCornerShape(PanelCorner)).bouncyClick(haptic = false, onClick = onClick).padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(f.label, style = MaterialTheme.typography.titleMedium.copy(fontFamily = f.family), color = Ink, maxLines = 1)
            Text(f.blurb, style = MaterialTheme.typography.bodySmall.copy(fontFamily = f.family), color = Muted, maxLines = 1)
        }
        Text("₹1,240", style = MaterialTheme.typography.headlineSmall.copy(fontFamily = f.family, fontWeight = FontWeight(f.displayWeight)), color = Ink, maxLines = 1)
    }
}
