package app.dac.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import uniffi.dac.Activity
import uniffi.dac.ActivityKind
import uniffi.dac.formatAmount
import uniffi.dac.parseAmount

enum class KindFilter(val label: String) { ALL("All"), EXPENSES("Expenses"), SETTLEMENTS("Settlements") }

/**
 * Which activity to show. Payers/receivers: empty = anyone. For an expense the
 * "receivers" are the people it was split between; for a payment, who got the money.
 * Amount bounds are integer paise on the item's total.
 */
data class ActivityFilter(
    val query: String = "",
    val kind: KindFilter = KindFilter.ALL,
    val payers: Set<String> = emptySet(),
    val receivers: Set<String> = emptySet(),
    val min: Long? = null,
    val max: Long? = null,
) : java.io.Serializable {
    val active get() = this != ActivityFilter()

    fun matches(a: Activity): Boolean {
        if (a.kind.isSystem()) return !active
        if (kind == KindFilter.EXPENSES && a.kind != ActivityKind.EXPENSE) return false
        if (kind == KindFilter.SETTLEMENTS && a.kind != ActivityKind.PAYMENT) return false
        if (payers.isNotEmpty() && a.paidBy.none { it.name in payers }) return false
        if (receivers.isNotEmpty() && a.owedBy.none { it.name in receivers }) return false
        if (min != null && a.total < min) return false
        if (max != null && a.total > max) return false
        if (query.isNotBlank()) {
            val q = query.trim().lowercase()
            val hay = listOfNotNull(a.note, if (a.kind == ActivityKind.PAYMENT) "settlement payment" else "expense") +
                a.paidBy.map { it.name } + a.owedBy.map { it.name } + a.items.map { it.label }
            if (hay.none { it.lowercase().contains(q) }) return false
        }
        return true
    }

    /** Short labels for the active criteria, for chips above the list. */
    fun describe(me: String): List<String> = buildList {
        if (query.isNotBlank()) add("“${query.trim()}”")
        if (kind != KindFilter.ALL) add(kind.label)
        val who = { s: Set<String> -> s.joinToString { if (it == me) "you" else it } }
        if (payers.isNotEmpty() || receivers.isNotEmpty()) {
            add("${if (payers.isEmpty()) "anyone" else who(payers)} → ${if (receivers.isEmpty()) "anyone" else who(receivers)}")
        }
        when {
            min != null && max != null && min == max -> add("= ${rupees(min)}")
            min != null && max != null -> add("${rupees(min)}–${rupees(max)}")
            min != null -> add("≥ ${rupees(min)}")
            max != null -> add("≤ ${rupees(max)}")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FilterSheet(
    current: ActivityFilter,
    people: List<String>,
    me: String,
    activity: List<Activity>,
    onApply: (ActivityFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    val haptics = rememberHaptics()
    var f by remember { mutableStateOf(current) }
    val items = activity.filter { !it.kind.isSystem() }
    val top = (items.maxOfOrNull { it.total } ?: 100_00L).coerceAtLeast(100L)
    var exact by remember { mutableStateOf(f.min != null && f.min == f.max) }
    var exactText by remember { mutableStateOf(if (exact) formatAmount(f.min!!).replace(",", "") else "") }
    val count = items.count { f.matches(it) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = Card) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Filter activity", style = MaterialTheme.typography.headlineSmall)

            OutlinedTextField(
                f.query, { f = f.copy(query = it) },
                placeholder = { Text("Search items or names") },
                singleLine = true, colors = dacFieldColors(), modifier = Modifier.fillMaxWidth(),
            )

            Eyebrow("Quick")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Paid by me", f.payers == setOf(me)) { haptics.tick(); f = f.copy(payers = if (f.payers == setOf(me)) emptySet() else setOf(me)) }
                Chip("Paid to / for me", f.receivers == setOf(me)) { haptics.tick(); f = f.copy(receivers = if (f.receivers == setOf(me)) emptySet() else setOf(me)) }
                Chip("Settlements", f.kind == KindFilter.SETTLEMENTS) { haptics.tick(); f = f.copy(kind = if (f.kind == KindFilter.SETTLEMENTS) KindFilter.ALL else KindFilter.SETTLEMENTS) }
                Chip("Over ${rupeesShort(100_000L)}", f.min == 100_000L && f.max == null) { haptics.tick(); exact = false; f = f.copy(min = if (f.min == 100_000L) null else 100_000L, max = null) }
            }

            Eyebrow("Type")
            Tabs(f.kind.ordinal, KindFilter.entries.map { it.label }) { haptics.tick(); f = f.copy(kind = KindFilter.entries[it]) }

            Eyebrow("Money flow")
            Text(
                "Pick who paid on the left and who received (or shared the bill) on the right. Leave a side empty for anyone.",
                style = MaterialTheme.typography.bodySmall, color = Muted,
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Paid by", style = MaterialTheme.typography.labelLarge, color = Muted)
                    people.forEach { n ->
                        PersonChip(n, if (n == me) "You" else n, n in f.payers) {
                            haptics.tick(); f = f.copy(payers = f.payers.toggle(n))
                        }
                    }
                }
                FlowArrow(Modifier.width(54.dp).height((people.size * 48 + 20).dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.End) {
                    Text("Received by", style = MaterialTheme.typography.labelLarge, color = Muted)
                    people.forEach { n ->
                        PersonChip(n, if (n == me) "You" else n, n in f.receivers) {
                            haptics.tick(); f = f.copy(receivers = f.receivers.toggle(n))
                        }
                    }
                }
            }

            Eyebrow("Amount")
            Tabs(if (exact) 1 else 0, listOf("Range", "Exact")) {
                haptics.tick()
                exact = it == 1
                f = f.copy(min = null, max = null)
                exactText = ""
            }
            if (exact) {
                OutlinedTextField(
                    exactText,
                    { t -> exactText = t; val p = parseAmount(t); f = f.copy(min = p, max = p) },
                    prefix = { Text(currencyOf(Money.active).symbol.trim() + " ") }, placeholder = { Text("e.g. 1200") }, singleLine = true,
                    colors = dacFieldColors(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                // shown from the exact amounts: the slider's own numbers are rounded, and a top of
                // ₹1,23,45,67,890 read as ₹1,23,45,67,905.28
                val lo = (f.min ?: 0L).coerceIn(0L, top)
                val hi = (f.max ?: top).coerceIn(0L, top)
                Row(Modifier.fillMaxWidth()) {
                    Text(rupees(lo), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text(rupees(hi), style = MaterialTheme.typography.titleSmall)
                }
                RangeSlider(
                    value = lo.toFloat()..hi.toFloat(),
                    onValueChange = { r ->
                        // Snap to whole rupees; the ends mean "no bound".
                        // (a thumb at the far end is no bound: rounding it down to whole
                        // rupees would drop the priciest entry, ₹123.45 capped at ₹123)
                        val a = ((r.start / 100).toLong() * 100).coerceAtMost(top)
                        val b = ((r.endInclusive / 100).toLong() * 100).coerceAtMost(top)
                        f = f.copy(min = a.takeIf { it > 0 }, max = b.takeIf { r.endInclusive < top.toFloat() })
                    },
                    onValueChangeFinished = { haptics.tick() },
                    valueRange = 0f..top.toFloat(),
                    // (its ends lie where a swipe inwards means "back" to the phone, which closed the sheet)
                    modifier = Modifier.notBack(),
                    colors = SliderDefaults.colors(thumbColor = Brand, activeTrackColor = Brand, inactiveTrackColor = Line),
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GhostButton("Clear", Modifier.weight(1f)) { haptics.tick(); f = ActivityFilter(); exact = false; exactText = "" }
                BigButton("Show $count", Modifier.weight(1.4f)) { haptics.confirm(); onApply(f) }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

private fun Set<String>.toggle(n: String) = if (n in this) this - n else this + n

@Composable
private fun Chip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = if (on) OnBrand else Ink,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (on) BrandFill else CardAlt)
            .border(1.dp, if (on) Brand else Line, RoundedCornerShape(50))
            .bouncyClick(haptic = false, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/** A dashed track with dots flowing payer → receiver. */
@Composable
private fun FlowArrow(modifier: Modifier) {
    val brand = Brand
    val line = Line
    val t by rememberInfiniteTransition(label = "flow").animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart), label = "t")
    Canvas(modifier.fillMaxHeight()) {
        val y = size.height / 2
        drawLine(line, Offset(4f, y), Offset(size.width - 4f, y), 3.dp.toPx(), StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(10f, 10f)))
        for (k in 0..2) {
            val p = (t + k / 3f) % 1f
            drawCircle(brand.copy(alpha = 1f - p * 0.6f), 4.dp.toPx(), Offset(4f + p * (size.width - 8f), y))
        }
        val tip = Offset(size.width - 2f, y)
        drawLine(brand, tip, Offset(tip.x - 9.dp.toPx(), y - 7.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
        drawLine(brand, tip, Offset(tip.x - 9.dp.toPx(), y + 7.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
    }
}
