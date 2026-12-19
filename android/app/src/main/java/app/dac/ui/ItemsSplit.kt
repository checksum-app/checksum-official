package app.dac.ui

import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.layout
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.clickable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.toMutableStateList
import app.dac.plugin.DraftLine
import app.dac.plugin.ExpenseDraft
import app.dac.plugin.cut
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import uniffi.dac.Share
import uniffi.dac.SubItem
import uniffi.dac.formatAmount
import uniffi.dac.parseAmount
import uniffi.dac.splitAmount

/** Longest sub-item name the ledger takes (ITEM_LABEL_MAX in the protocol). */
const val ItemLabelMax = 80

/** The largest amount an expense can carry, in paise (MAX_AMOUNT in the protocol). */
const val MaxAmount = 1_000_000_000_000L

/** Most subitems one expense can have (ITEMS_MAX in the protocol). */
const val ItemsMax = 100

/**
 * One sub-item being written: a name, a price (as typed on the pad), and who had it.
 * [price] is always what was typed, before tax; tax is worked out on top (see [itemsOf]) and
 * the card shows the price with it. [flash] is the tax just added, floated up beside the price
 * for a moment, and [holding] keeps the card on its old figure until that has played.
 */
class ItemDraft(val id: Int) {
    var label by mutableStateOf("")
    var price by mutableStateOf("")
    val who = mutableStateMapOf<String, Boolean>()
    var flash by mutableStateOf<Long?>(null)
    var holding by mutableStateOf(false)
    /** Filled in by a plugin (a receipt scan) that wasn't sure of it: shown for checking until edited. */
    var doubt by mutableStateOf(false)
    /**
     * The split this subitem was saved with, while neither its price nor its people change.
     * It isn't always equal: someone handed a person without the app has that person's part too.
     */
    var saved by mutableStateOf<List<Share>?>(null)
    val paise: Long? get() = parseAmount(price)?.takeIf { it > 0 }
    fun people(names: List<String>) = names.filter { who[it] == true }
}

/** A subitem's split at [price] among [who]: as it was saved if it's the same one, else equal. */
fun ItemDraft.split(price: Long, who: List<String>): List<Share> =
    saved?.takeIf { s -> s.sumOf { it.amount } == price && s.map { it.name }.toSet() == who.toSet() }
        ?: splitAmount(price, who, who.map { 1L })

// ---- a half-filled expense, as plain text ----
// Android can close the app whenever something else is in front (the camera, a call) and hands
// back only what the screen gave it to keep. Text rather than the objects themselves, so it
// still reads if the app was updated in between.

/** [drafts] as text: the people once, then each subitem, pointing at them by number. */
internal fun packDrafts(drafts: List<ItemDraft>): List<String> {
    val names = drafts.flatMap { d -> d.who.keys + d.saved.orEmpty().map { it.name } }.distinct()
    val at = names.withIndex().associate { (i, n) -> n to i }
    return listOf("${names.size}") + names + drafts.flatMap { d ->
        listOf(
            "${d.id}", d.label, d.price, if (d.doubt) "?" else "",
            d.who.filterValues { it }.keys.joinToString(" ") { "${at[it]}" },
            d.saved?.joinToString(" ") { "${at[it.name]}:${it.amount}" } ?: "-",
        )
    }
}

internal fun unpackDrafts(text: List<String>): List<ItemDraft> {
    val n = text.firstOrNull()?.toIntOrNull() ?: return emptyList()
    val names = text.subList(1, 1 + n)
    return text.drop(1 + n).chunked(6).map { t ->
        ItemDraft(t[0].toInt()).apply {
            label = t[1]
            price = t[2]
            doubt = t[3].isNotEmpty()
            t[4].split(" ").filter { it.isNotEmpty() }.forEach { who[names[it.toInt()]] = true }
            saved = if (t[5] == "-") null else t[5].split(" ").filter { it.isNotEmpty() }.map { s -> s.split(":").let { Share(names[it[0].toInt()], it[1].toLong()) } }
        }
    }
}

/** What a scan filled in, as text. */
internal fun packScan(d: ExpenseDraft): List<String> {
    fun opt(s: Any?) = if (s == null) "" else "=$s"
    return listOf(opt(d.title), opt(d.date), opt(d.currency), "${d.tax}", "${d.discount}", opt(d.total), "${d.confidence}", d.engine, "${d.unread}") +
        "${d.lines.size}" + d.lines.flatMap { listOf(it.label, "${it.amount}", "${it.quantity}", "${it.confidence}") } +
        "${d.notes.size}" + d.notes + d.images
}

internal fun unpackScan(text: List<String>): ExpenseDraft {
    val t = text.iterator()
    fun opt() = t.next().let { if (it.isEmpty()) null else it.drop(1) }
    return ExpenseDraft(
        title = opt(), date = opt(), currency = opt(), tax = t.next().toLong(), discount = t.next().toLong(), total = opt()?.toLong(),
        confidence = t.next().toFloat(), engine = t.next(), unread = t.next().toLong(),
        lines = List(t.next().toInt()) { DraftLine(t.next(), t.next().toLong(), t.next().toInt(), t.next().toFloat()) },
        notes = List(t.next().toInt()) { t.next() },
        images = t.asSequence().toList(),
    )
}

/** Keeps the subitems being written, and what a scan filled in, across the app being closed. */
internal val DraftsSaver = listSaver<SnapshotStateList<ItemDraft>, String>({ packDrafts(it) }, { unpackDrafts(it).toMutableStateList() })
internal val ScanSaver = listSaver<MutableState<ExpenseDraft?>, String>({ s -> s.value?.let(::packScan).orEmpty() }, { mutableStateOf(unpackScan(it)) })

/** Keeps a figure per person across the app being closed. */
internal fun <V : Any> perPersonSaver(back: (String) -> V) = listSaver<SnapshotStateMap<String, V>, String>(
    { m -> m.flatMap { (k, v) -> listOf(k, "$v") } },
    { l -> mutableStateMapOf<String, V>().apply { l.chunked(2).forEach { (k, v) -> put(k, back(v)) } } },
)

/** Paise as the pad's plain text ("1200.50", no grouping). */
fun plainAmount(paise: Long) = formatAmount(paise).replace(",", "")

/** A draft's name, or "Item 2" if it has none: every sub-item needs a label. */
fun ItemDraft.labelOr(index: Int) = tidyLabel(label).ifEmpty { "Subitem ${index + 1}" }

private val labelJoiners = setOf("and", "with", "of", "in", "on", "the", "for", "or", "to", "n", "a")
private val labelCaps = setOf("kfc", "mrp", "gst", "cgst", "sgst", "igst", "bbq", "xl", "xxl", "ac", "tv", "usb", "led", "evm", "mfy", "hd", "pu", "pvc", "dj", "ii", "iii", "iv", "nh")
private val labelWords2 = setOf("of", "in", "on", "to", "do", "da", "de", "la", "al", "up", "no", "an", "as", "at", "by", "go", "is", "it", "me", "my", "or", "so", "we")
private val labelSize = Regex("""^(\d+(?:[.,]\d+)?)(ml|l|ltr|g|gm|gms|kg|kgs|pcs|pc|cm|mm|oz)$""", RegexOption.IGNORE_CASE)
/** Capitals placed on purpose: "McSpicy", "iPhone", "eBay". */
private val ownCaps = Regex("""^\p{Lu}?\p{Ll}+(?:\p{Lu}\p{Ll}+)+$""")
/** A word and what's around it, its letters being any alphabet's ("éclair" is all one word). */
private val aWord = Regex("""^([^\p{L}\p{M}\p{N}]*)([\p{L}\p{M}\p{N}'.&]*?)([^\p{L}\p{M}\p{N}]*)$""")

/**
 * One way of writing every subitem, typed or scanned: each word capitalised ("masala DOSA" and
 * "MASALA dosa" are both "Masala Dosa"), little joining words lowercase, short abbreviations
 * ("XL", "BBQ") and names with their own capitals ("McSpicy") kept, sizes lowercase ("500ml").
 */
fun tidyLabel(text: String): String {
    var first = true
    return text.trim().split(Regex("\\s+")).joinToString(" ") { token ->
        val out = token.split('-').joinToString("-") { tidyLabelWord(it, first) }
        if (token.any { it.isLetterOrDigit() }) first = false
        out
    }
}

private fun tidyLabelWord(piece: String, first: Boolean): String {
    val m = aWord.find(piece) ?: return piece
    val (pre, core, post) = m.destructured
    if (core.isEmpty()) return piece
    labelSize.find(core)?.let { u ->
        val unit = u.groupValues[2].lowercase().let { if (it == "l") "L" else it }
        return pre + u.groupValues[1] + unit + post
    }
    val letters = core.filter { it.isLetter() }
    if (letters.isEmpty() || core.any { it.isDigit() }) return piece
    // ("McDonald's": the apostrophe isn't part of the pattern)
    if (ownCaps.matches(letters)) return piece
    val lower = core.lowercase()
    val allUpper = letters.all { it.isUpperCase() }
    val word = when {
        !first && lower in labelJoiners -> lower
        allUpper && lower in labelCaps -> core
        allUpper && letters.length <= 2 && lower !in labelWords2 -> core
        allUpper && letters.length == 3 && letters.none { it.lowercaseChar() in "aeiouy" } -> core
        else -> lower.replaceFirstChar { it.titlecase() }
    }
    return pre + word + post
}

/**
 * The drafts as sub-items, each split equally among its people, or why they can't be yet.
 * [taxParts] is each draft's share of the tax (by id), added on top of its price.
 */
fun itemsOf(drafts: List<ItemDraft>, names: List<String>, taxParts: Map<Int, Long> = emptyMap()): Pair<List<SubItem>?, String?> {
    if (drafts.isEmpty()) return null to "Add a subitem"
    if (drafts.size > ItemsMax) return null to "An expense can have up to $ItemsMax subitems"
    val out = mutableListOf<SubItem>()
    drafts.forEachIndexed { i, d ->
        val label = d.labelOr(i)
        val price = (d.paise ?: return null to "Set a price for $label") + (taxParts[d.id] ?: 0L)
        val who = d.people(names)
        if (who.isEmpty()) return null to "Pick who had $label"
        out += SubItem(label, d.split(price, who))
    }
    if (out.sumOf { s -> s.owedBy.sumOf { it.amount } } > MaxAmount) return null to "That's more than an expense can be"
    return out to null
}

/** What each person owes across all the items, in name order (as the ledger encodes it). */
fun mergeItems(items: List<SubItem>): List<Share> =
    items.flatMap { it.owedBy }.groupBy { it.name }.map { (n, s) -> Share(n, s.sumOf { it.amount }) }.sortedBy { it.name }

/**
 * The Items split: a card per sub-item (name, price on the pad, who had it), "Add item",
 * and the tax line. [padFor] is the pad's current target ("item:<id>", "tax", ...).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ItemsEditor(
    drafts: List<ItemDraft>,
    names: List<String>,
    me: String,
    padFor: String?,
    tax: Long?,
    taxPct: Boolean,
    subtotal: Long,
    taxTotal: Long,
    taxParts: Map<Int, Long>,
    onTaxUnit: (Boolean) -> Unit,
    onClearTax: () -> Unit,
    onPad: (String) -> Unit,
    onFieldFocus: () -> Unit,
    onAdd: () -> Unit,
    onRemove: (ItemDraft) -> Unit,
) {
    val haptics = rememberHaptics()
    var explain by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Each subitem is split only among the people who had it.",
                style = MaterialTheme.typography.labelSmall, color = Muted, modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            InfoDot { haptics.tap(); explain = true }
        }
        drafts.forEachIndexed { i, d ->
            androidx.compose.runtime.key(d.id) {
                val shown = remember { MutableTransitionState(false).apply { targetState = true } }
                AnimatedVisibility(
                    shown,
                    enter = expandVertically(spring(dampingRatio = 0.85f, stiffness = 420f)) + fadeIn() + scaleIn(initialScale = 0.96f),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    ItemCard(
                        d, i, names, me,
                        taxShare = taxParts[d.id] ?: 0L,
                        editing = padFor == "item:${d.id}",
                        canRemove = drafts.size > 1,
                        onPad = { onPad("item:${d.id}") },
                        onFieldFocus = onFieldFocus,
                        onRemove = { haptics.tap(); onRemove(d) },
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).border(1.5.dp, Line, RoundedCornerShape(16.dp))
                .bouncyClick(haptic = false) { onAdd() }.padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Add, null, tint = Brand, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Add subitem", style = MaterialTheme.typography.labelLarge, color = Brand)
        }
        // Tax isn't a line of its own: it's spread over the subitems, in proportion to their prices.
        // Optional, as an amount or a rate. One setting, applied once on top of the prices:
        // setting it again replaces it, and the x takes it off.
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CardAlt).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Account for tax", style = MaterialTheme.typography.bodyMedium, color = Ink)
                val hint = when {
                    tax == null -> "Optional · spread over the subitems by price"
                    subtotal <= 0 -> "Applies once the subitems have prices"
                    taxPct -> "+" + rupees(taxTotal) + " on " + rupees(subtotal)
                    else -> "+" + rupees(taxTotal) + " · by price"
                }
                AnimatedContent(hint, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "taxHint") {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = if (tax != null && subtotal > 0) Owed else Faint, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
            UnitToggle(taxPct) { haptics.tick(); onTaxUnit(it) }
            Spacer(Modifier.width(6.dp))
            PriceChip(tax, editing = padFor == "tax", empty = "Add", text = tax?.let { if (taxPct) percentText(it) else rupees(it) }) { onPad("tax") }
            if (tax != null) {
                Icon(
                    Icons.Default.Close, "Remove tax", tint = Faint,
                    modifier = Modifier.padding(start = 2.dp).clip(CircleShape).bouncyClick(haptic = false, onClick = onClearTax).padding(6.dp).size(16.dp),
                )
            }
        }
    }
    if (explain) DacDialog(
        onDismissRequest = { explain = false },
        title = { Text("Subitems") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Use subitems when one bill has parts that different people shared. The expense keeps one name (\"Dinner\", \"Groceries\", \"Trip fuel\") and one total.")
                Text("Give each subitem a price and pick who had it. It's split equally among them, and each person owes the sum of their subitems.")
                Text("Tax is optional. Enter it as an amount or a % and it's added to each subitem in proportion to its price, so nobody pays tax on what they didn't have.")
                Text("Everyone in the group sees the subitems, and they can be edited later like any expense.")
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { explain = false }) { Text("Got it", color = Brand, fontWeight = FontWeight.Bold) } },
    )
}

/** Tax in paise for a rate typed on the pad (in hundredths of a percent: "18" is 1800), rounded half up. */
fun taxOf(subtotal: Long, rate: Long): Long = (subtotal * rate + 5_000) / 10_000

/** A rate as typed: "18%", "2.5%". */
fun percentText(rate: Long): String = plainAmount(rate).trimEnd('0').trimEnd('.') + "%"

/** ₹ | %: how the tax is entered. */
@Composable
private fun UnitToggle(pct: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(12.dp)).background(Card).border(1.dp, Line, RoundedCornerShape(12.dp)).padding(3.dp)) {
        listOf(false to currencyOf(Money.active).symbol.trim(), true to "%").forEach { (v, t) ->
            val on = v == pct
            Box(
                Modifier.clip(RoundedCornerShape(9.dp)).background(if (on) BrandTint else androidx.compose.ui.graphics.Color.Transparent)
                    .bouncyClick(haptic = false) { if (!on) onChange(v) }.padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) { Text(t, style = MaterialTheme.typography.labelLarge, color = if (on) Brand else Muted, fontWeight = FontWeight.Bold) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ItemCard(
    d: ItemDraft,
    index: Int,
    names: List<String>,
    me: String,
    taxShare: Long,
    editing: Boolean,
    canRemove: Boolean,
    onPad: () -> Unit,
    onFieldFocus: () -> Unit,
    onRemove: () -> Unit,
) {
    val haptics = rememberHaptics()
    val who = d.people(names)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(PanelCorner)).background(CardAlt)
            .border(if (d.doubt) 1.5.dp else 1.dp, if (editing) Brand.copy(alpha = 0.6f) else if (d.doubt) Warn else Line, RoundedCornerShape(PanelCorner))
            .padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(24.dp).clip(CircleShape).background(BrandTint), contentAlignment = Alignment.Center) {
                Text("${index + 1}", style = MaterialTheme.typography.labelMedium, color = Brand, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(10.dp))
            // a name too long for the card glides across it now and then; tapping it edits it
            var focused by remember { mutableStateOf(false) }
            val focus = remember { FocusRequester() }
            val keyboard = LocalSoftwareKeyboardController.current
            // typing: the field itself. Keyboard put away (still focused or not): the name slides
            val sliding = d.label.isNotEmpty() && !(focused && WindowInsets.isImeVisible)
            Box(Modifier.weight(1f).padding(vertical = 8.dp)) {
                BasicTextField(
                    d.label, { d.label = it.cut(ItemLabelMax) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.titleSmall.copy(color = Ink),
                    cursorBrush = SolidColor(Brand),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).alpha(if (sliding) 0f else 1f)
                        .onFocusChanged {
                            // leaving the field: the name settles into the house style
                            if (focused && !it.isFocused) d.label = tidyLabel(d.label).cut(ItemLabelMax)
                            focused = it.isFocused; if (it.isFocused) onFieldFocus()
                        },
                    decorationBox = { inner ->
                        Box {
                            if (d.label.isEmpty()) Text("Subitem ${index + 1}", style = MaterialTheme.typography.titleSmall, color = Faint)
                            inner()
                        }
                    },
                )
                if (sliding) SlideText(
                    d.label, MaterialTheme.typography.titleSmall, Ink,
                    Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null) {
                        focus.requestFocus(); keyboard?.show()
                    },
                )
            }
            Spacer(Modifier.width(8.dp))
            // the tax just added floats up beside the price, then folds into it
            Box(contentAlignment = Alignment.CenterStart) {
                // with tax: the price it comes to. While typing it, the price as typed (the pad
                // says "before tax"), so the chip and the pad always agree.
                var shownTax by remember { mutableStateOf(taxShare) }
                LaunchedEffect(taxShare, d.holding) { if (!d.holding) shownTax = taxShare }
                PriceChip(d.paise?.let { if (editing) it else it + shownTax }, editing, empty = "Price", onClick = onPad)
                var last by remember { mutableStateOf(0L) }
                d.flash?.let { last = it }
                // takes no space: floats just left of the price, so the card never jumps
                androidx.compose.animation.AnimatedVisibility(
                    d.flash != null,
                    enter = slideInHorizontally(spring(dampingRatio = 0.6f, stiffness = 520f)) { it } + fadeIn(tween(160)) + scaleIn(initialScale = 0.7f),
                    exit = slideOutHorizontally(tween(420)) { it / 2 } + fadeOut(tween(380)),
                    modifier = Modifier.layout { m, _ ->
                        val p = m.measure(Constraints())
                        layout(0, 0) { p.place(-p.width - 6.dp.roundToPx(), -p.height / 2) }
                    },
                ) {
                    Text(
                        "+" + rupees(last),
                        style = MaterialTheme.typography.labelLarge, color = Owed, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(OwedTint).padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            if (canRemove) {
                Icon(
                    Icons.Default.Close, "Remove subitem", tint = Faint,
                    modifier = Modifier.padding(start = 2.dp).clip(CircleShape).bouncyClick(haptic = false, onClick = onRemove).padding(6.dp).size(18.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            names.forEach { n ->
                PersonChip(n, if (n == me) "You" else n, d.who[n] == true) { haptics.tick(); d.saved = null; d.who[n] = d.who[n] != true }
            }
        }
        // just what each person pays for it, tax included
        val full = d.paise?.plus(taxShare)
        AnimatedContent(
            when {
                who.isEmpty() -> "Pick who had it"
                who.size == 1 -> "All ${if (who[0] == me) "yours" else "${who[0]}'s"}"
                full == null -> "Split ${who.size} ways"
                // (equal shares are never more than a paisa apart)
                d.split(full, who).let { s -> s.maxOf { it.amount } - s.minOf { it.amount } > 1 } -> "Shared unequally, as it was saved"
                full % who.size == 0L -> "${rupees(full / who.size)} each"
                else -> "About ${rupees(full / who.size)} each"
            },
            transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut()) },
            label = "each",
        ) { Text(it, style = MaterialTheme.typography.labelSmall, color = if (who.isEmpty()) Owes else Muted, modifier = Modifier.padding(top = 8.dp, start = 2.dp)) }
    }
}

/** A price you tap to type on the pad; the amount rolls when it changes. */
@Composable
private fun PriceChip(value: Long?, editing: Boolean, empty: String, text: String? = null, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (value != null) BrandTint else Card)
            .border(if (editing) 2.dp else 1.dp, if (editing) Brand else Line, RoundedCornerShape(14.dp))
            .bouncyClick(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        AnimatedContent(
            value,
            transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut()) },
            label = "price",
        ) { v -> FitAmount(text ?: v?.let { rupees(it) } ?: empty, MaterialTheme.typography.titleSmall, if (v != null) Brand else Muted, max = 110.dp) }
    }
}

/** Who's in a person chip row by default: everyone (shared dishes are the usual case). */
fun ItemDraft.withEveryone(names: List<String>) = apply { names.forEach { who[it] = true } }
