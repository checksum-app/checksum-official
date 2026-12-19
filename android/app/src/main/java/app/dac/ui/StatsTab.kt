package app.dac.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import uniffi.dac.ActivityKind
import uniffi.dac.GroupDetail
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** Numbers and charts for the whole group. All sums are integer paise from counted items. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatsTab(d: GroupDetail, openItem: (String) -> Unit, openMember: (String) -> Unit) {
    val counted = d.activity.filter { !it.voided && !it.conflicted }
    val expenses = counted.filter { it.kind == ActivityKind.EXPENSE }
    val payments = counted.filter { it.kind == ActivityKind.PAYMENT }
    val total = expenses.sumOf { it.total }
    val people = d.members.map { it.name }
    val paid = people.associateWith { n -> expenses.sumOf { e -> e.paidBy.filter { it.name == n }.sumOf { it.amount } } }
    val paidCount = people.associateWith { n -> expenses.count { e -> e.paidBy.any { it.name == n } } }
    val used = people.associateWith { n -> expenses.sumOf { e -> e.owedBy.filter { it.name == n }.sumOf { it.amount } } }
    val hi = expenses.maxByOrNull { it.total }
    val lo = expenses.minByOrNull { it.total }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Eyebrow("Summary")
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile("Group spend", rupees(total), Modifier.weight(1f))
            StatTile("Expenses", grouped(expenses.size), Modifier.weight(1f), sub = if (expenses.isNotEmpty()) "avg ${rupees(total / expenses.size)}" else null)
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile("Settlements", grouped(payments.size), Modifier.weight(1f), sub = if (payments.isNotEmpty()) rupees(payments.sumOf { it.total }) + " paid back" else null, gold = true)
            StatTile("Your share", rupees(d.me.share), Modifier.weight(1f), sub = if (total > 0) "${pct(d.me.share, total)} of all spend" else null)
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile("Highest", hi?.let { rupees(it.total) } ?: "—", Modifier.weight(1f).bouncyClick(enabled = hi != null) { hi?.let { openItem(it.obj) } }, sub = hi?.note)
            StatTile("Smallest", lo?.let { rupees(it.total) } ?: "—", Modifier.weight(1f).bouncyClick(enabled = lo != null) { lo?.let { openItem(it.obj) } }, sub = lo?.note)
        }

        if (expenses.isNotEmpty()) {
            Donut(people, paid, used, d.summary.myName, openMember)
            SpendingMap(expenses, people, openItem)

            Panel {
                Text("By person", style = MaterialTheme.typography.headlineSmall)
                Text("Tap someone to open their ledger, with exact amounts.", style = MaterialTheme.typography.bodySmall, color = Muted)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                    Spacer(Modifier.weight(1.25f))
                    listOf("Paid", "Avg", "Share").forEach {
                        Text(it, Modifier.weight(1f).padding(start = 6.dp), style = MaterialTheme.typography.labelSmall, color = Muted, textAlign = TextAlign.End)
                    }
                }
                people.sortedByDescending { paid[it] ?: 0 }.forEach { n ->
                    HorizontalDivider(color = Line)
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).bouncyClick { openMember(n) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1.25f), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(n, 28.dp)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Name(n, MaterialTheme.typography.bodyMedium, d.summary.myName)
                                Text("${paidCount[n] ?: 0} paid", style = MaterialTheme.typography.labelSmall, color = Faint)
                            }
                        }
                        val c = paidCount[n] ?: 0
                        // short figures (₹32,400, ₹12.4L) right-aligned so digits line up; the ledger has the exact ones
                        listOf(rupeesShort(paid[n] ?: 0), if (c > 0) rupeesShort((paid[n] ?: 0) / c) else "—", rupeesShort(used[n] ?: 0)).forEach { v ->
                            FitText(v, MaterialTheme.typography.labelMedium, Ink, Modifier.weight(1f).padding(start = 6.dp), end = true)
                        }
                    }
                }
            }

            Panel {
                Text("Spending over time", style = MaterialTheme.typography.headlineSmall)
                val spend = spendBuckets(expenses.map { happenedMs(it.date, it.createdMs) to it.total }, System.currentTimeMillis())
                Text("Group spend per ${spend.unit}${if (spend.cut) " (the latest ${spend.bars.size})" else ""}. Tap a bar.", style = MaterialTheme.typography.bodySmall, color = Muted)
                Spacer(Modifier.height(12.dp))
                SpendBars(spend.bars)
            }

            Panel {
                Text("Who paid vs. their share", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    LegendDot(ChartA, "Paid")
                    LegendDot(ChartB, "Their share")
                }
                Spacer(Modifier.height(10.dp))
                val max = (paid.values + used.values).maxOrNull()?.coerceAtLeast(1) ?: 1
                people.sortedByDescending { paid[it] ?: 0 }.forEach { n -> PaidShareRow(n, paid[n] ?: 0, used[n] ?: 0, max) }
            }
        }

        Panel {
            Text("Balances", style = MaterialTheme.typography.headlineSmall)
            Text("Right of the line: is owed. Left: owes.", style = MaterialTheme.typography.bodySmall, color = Muted)
            Spacer(Modifier.height(10.dp))
            val max = d.members.maxOfOrNull { absL(it.net) }?.coerceAtLeast(1) ?: 1
            d.members.sortedByDescending { it.net }.forEach { m -> BalanceRow(m.name, m.net, max, m.isMe) }
        }

        if (d.suggestions.isNotEmpty()) {
            Panel {
                Text("Fewest payments to settle", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(8.dp))
                d.suggestions.forEach { s ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(s.from, 32.dp)
                        Text("  →  ", color = Faint)
                        Avatar(s.to, 32.dp)
                        Spacer(Modifier.width(12.dp))
                        // who pays whom on one line, the exact amount under it: long names and crore-sized
                        // amounts each get the full width instead of squeezing each other to "R… pays y…"
                        Column(Modifier.weight(1f)) {
                            val me = d.summary.myName
                            val fromC = nameColor(s.from); val toC = nameColor(s.to); val muted = Muted
                            Text(
                                buildAnnotatedString {
                                    withStyle(SpanStyle(color = fromC, fontWeight = FontWeight.Bold)) { append(if (s.from == me) "You" else s.from) }
                                    withStyle(SpanStyle(color = muted)) { append(if (s.from == me) " pay " else " pays ") }
                                    withStyle(SpanStyle(color = toC, fontWeight = FontWeight.Bold)) { append(if (s.to == me) "you" else s.to) }
                                },
                                style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                            FitText(rupees(s.amount), MaterialTheme.typography.titleSmall, Ink)
                        }
                    }
                }
            }
        }
    }
}

/** The Voronoi spending map: one cell per expense, area = amount, colour = who paid. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpendingMap(expenses: List<uniffi.dac.Activity>, people: List<String>, openItem: (String) -> Unit) {
    val other = Muted
    // Biggest 39 items, the rest folded into one "Other" cell so labels stay readable.
    val sorted = expenses.sortedByDescending { it.total }
    val shown = sorted.take(39)
    val rest = sorted.drop(39)
    val items = shown.map { e ->
        val payer = e.paidBy.maxByOrNull { it.amount }?.name ?: ""
        VItem(e.obj, e.note ?: "Expense", e.total, personColorOf(payer))
    } + if (rest.isEmpty()) emptyList() else listOf(VItem("other", "${rest.size} more", rest.sumOf { it.total }, other))
    var selected by remember(expenses) { mutableStateOf<String?>(null) }
    val sel = expenses.firstOrNull { it.obj == selected }

    Panel {
        Text("Spending map", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Each tile is an expense; its area is its amount. Colour shows who paid. Tap a tile, tap again to clear.",
            style = MaterialTheme.typography.bodySmall, color = Muted,
        )
        Spacer(Modifier.height(12.dp))
        VoronoiMap(items, 300.dp, selected) { selected = it }
        Spacer(Modifier.height(10.dp))
        if (sel != null) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardAlt).bouncyClick { openItem(sel.obj) }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(personColorOf(sel.paidBy.maxByOrNull { it.amount }?.name ?: "")))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(sel.note ?: "Expense", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${sel.paidBy.joinToString { it.name }} paid · ${happened(sel.date, sel.createdMs)}", style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(10.dp))
                FitText(rupees(sel.total), MaterialTheme.typography.titleMedium, Ink, Modifier.widthIn(max = 140.dp), end = true)
                IconButton(onClick = { selected = null }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Close, "Clear selection", tint = Muted, modifier = Modifier.size(18.dp))
                }
            }
        } else if (selected == "other" && rest.isNotEmpty()) {
            // the tile that stands for everything too small to draw
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardAlt).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(other))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("${rest.size} smaller ${if (rest.size == 1) "expense" else "expenses"}", style = MaterialTheme.typography.titleSmall)
                    Text("${rupees(rest.first().total)} or less each", style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1)
                }
                Spacer(Modifier.width(10.dp))
                FitText(rupees(rest.sumOf { it.total }), MaterialTheme.typography.titleMedium, Ink, Modifier.widthIn(max = 140.dp), end = true)
                IconButton(onClick = { selected = null }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Close, "Clear selection", tint = Muted, modifier = Modifier.size(18.dp))
                }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                people.filter { p -> expenses.any { e -> e.paidBy.any { it.name == p } } }.forEach { LegendDot(personColorOf(it), "$it paid") }
                if (rest.isNotEmpty()) LegendDot(other, "Smaller items")
            }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier, sub: String? = null, gold: Boolean = false) {
    Column(
        modifier.fillMaxHeight().clip(RoundedCornerShape(PanelCorner)).background(if (gold) GoldTint else Card).then(if (gold) Modifier.goldShimmer() else Modifier).padding(16.dp),
    ) {
        // label and value shrink to fit the tile; the note underneath slides if it's long
        FitText(label, MaterialTheme.typography.labelMedium, if (gold) GoldInk else Muted)
        FitText(value, MaterialTheme.typography.headlineSmall, Ink)
        if (sub != null) SlideText(sub, MaterialTheme.typography.bodySmall, if (gold) Ink.copy(alpha = 0.8f) else Faint)
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = Ink)
    }
}

/** The spending chart's bars: a label and a sum each, one per [unit]; [cut]: there's more before them. */
class Spend(val unit: String, val bars: List<Pair<String, Long>>, val cut: Boolean)

/**
 * 14 daily bars when everything fits in them, else 12 weekly ones, else the latest 12 months.
 * They end today, or on the last day anything was spent when that's over two weeks ago: last
 * year's trip is drawn over its own days, not as an empty chart of this month. Days are counted
 * on the calendar, not in 24-hour steps, so a clock change doesn't shift the bars.
 */
fun spendBuckets(points: List<Pair<Long, Long>>, now: Long): Spend {
    fun midnight(ms: Long, change: Calendar.() -> Unit) = Calendar.getInstance().apply {
        timeInMillis = ms
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        change()
    }
    val last = points.maxOfOrNull { it.first } ?: now
    val over = last < midnight(now) { add(Calendar.DAY_OF_YEAR, -13) }.timeInMillis
    val end = if (over) last else now
    val start = { daysBack: Int -> midnight(end) { add(Calendar.DAY_OF_YEAR, -daysBack) }.timeInMillis }
    val month = { back: Int -> midnight(end) { set(Calendar.DAY_OF_MONTH, 1); add(Calendar.MONTH, -back) }.timeInMillis }
    val first = points.minOfOrNull { it.first } ?: now
    val unit = if (first >= start(13)) "day" else if (first >= start(11 * 7 + 6)) "week" else "month"
    val thisYear = midnight(end) {}.get(Calendar.YEAR) == midnight(now) {}.get(Calendar.YEAR)
    val fmt = SimpleDateFormat(
        when {
            unit == "month" -> "MMM yyyy"
            unit == "day" && !over -> "EEE d"
            thisYear -> "d MMM"
            else -> "d MMM yyyy"
        },
        Locale.getDefault(),
    )
    val starts = when (unit) {
        "day" -> (13 downTo 0).map(start)
        "week" -> (11 downTo 0).map { start(it * 7 + 6) }
        else -> (11 downTo 0).map(month)
    }
    val bars = starts.mapIndexed { i, s ->
        // (the last bar takes in anything a fast clock put after now)
        val end = starts.getOrNull(i + 1) ?: Long.MAX_VALUE
        fmt.format(s) to points.filter { it.first >= s && it.first < end }.sumOf { it.second }
    }
    return Spend(unit, bars, cut = first < starts.first())
}

@Composable
private fun SpendBars(bars: List<Pair<String, Long>>) {
    val haptics = rememberHaptics()
    val a = ChartA
    val line = Line
    val dark = Palette.dark
    var sel by remember(bars) { mutableIntStateOf(bars.indexOfLast { it.second > 0 }.coerceAtLeast(0)) }
    val grow = remember { Animatable(0f) }
    val seen = rememberSeen()
    LaunchedEffect(seen.value) { if (seen.value) grow.animateTo(1f, tween(800, easing = FastOutSlowInEasing)) }
    val max = bars.maxOf { it.second }.coerceAtLeast(1)
    Row(verticalAlignment = Alignment.Bottom) {
        Text(bars[sel].first, style = MaterialTheme.typography.labelLarge, color = Muted)
        Spacer(Modifier.width(12.dp))
        FitText(rupees(bars[sel].second), MaterialTheme.typography.titleLarge, Ink, Modifier.weight(1f), end = true)
    }
    Spacer(Modifier.height(8.dp))
    Canvas(
        Modifier.fillMaxWidth().height(150.dp).onSeen(seen).pointerInput(bars) {
            detectTapGestures { o ->
                val i = (o.x / (size.width / bars.size)).toInt().coerceIn(0, bars.size - 1)
                if (i != sel) haptics.tick()
                sel = i
            }
        },
    ) {
        val slot = size.width / bars.size
        val barW = (slot * 0.62f).coerceIn(4.dp.toPx(), 26.dp.toPx())
        val top = 6.dp.toPx()
        val baseY = size.height - 1.dp.toPx()
        bars.forEachIndexed { i, (_, v) ->
            val x = i * slot + (slot - barW) / 2
            if (v == 0L) {
                drawRoundRect(line, Offset(x, baseY - 3.dp.toPx()), Size(barW, 3.dp.toPx()), CornerRadius(2.dp.toPx()))
            } else {
                val h = ((baseY - top) * v / max * grow.value).coerceAtLeast(3.dp.toPx())
                if (i == sel) {
                    // the chosen bar glows in the theme colour and is lit from the top
                    glowPath(Path().apply { addRect(Rect(x, baseY - h, x + barW, baseY)) }, a, 12.dp.toPx(), if (dark) 0.55f else 0.25f)
                    topRoundedBar(Brush.verticalGradient(listOf(lerp(a, Color.White, 0.18f), a), baseY - h, baseY), x, baseY - h, barW, h)
                } else topRoundedBar(SolidColor(a.copy(alpha = 0.38f)), x, baseY - h, barW, h)
            }
        }
        drawLine(line, Offset(0f, baseY), Offset(size.width, baseY), 1.dp.toPx())
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Text(bars.first().first, style = MaterialTheme.typography.labelSmall, color = Faint, modifier = Modifier.weight(1f))
        Text(bars.last().first, style = MaterialTheme.typography.labelSmall, color = Faint)
    }
}

/** A bar with 4dp rounded top corners and a square foot on the baseline. */
private fun DrawScope.topRoundedBar(brush: Brush, x: Float, y: Float, w: Float, h: Float) {
    val r = 4.dp.toPx().coerceAtMost(h / 2)
    drawPath(Path().apply { addRoundRect(RoundRect(Rect(x, y, x + w, y + h), topLeft = CornerRadius(r), topRight = CornerRadius(r))) }, brush)
}

@Composable
private fun PaidShareRow(name: String, paid: Long, share: Long, max: Long) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(name, 26.dp)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) { Name(name, MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.width(8.dp))
            val diff = paid - share
            Text(
                when {
                    diff > 0 -> "covered ${rupeesShort(diff)} extra"
                    diff < 0 -> "${rupeesShort(-diff)} short"
                    else -> "even"
                },
                style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1,
            )
        }
        Spacer(Modifier.height(4.dp))
        HBar(paid.toFloat() / max, ChartA, rupeesShort(paid))
        Spacer(Modifier.height(3.dp))
        HBar(share.toFloat() / max, ChartB, rupeesShort(share))
    }
}

@Composable
private fun HBar(fraction: Float, color: Color, label: String) {
    val seen = rememberSeen()
    val f by animateFloatAsState(if (seen.value) fraction else 0f, tween(800, easing = FastOutSlowInEasing), label = "bar")
    Row(Modifier.onSeen(seen), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Box(
                Modifier.fillMaxWidth(f.coerceIn(0.01f, 1f)).height(10.dp).clip(RoundedCornerShape(topEnd = 5.dp, bottomEnd = 5.dp))
                    .background(Brush.horizontalGradient(listOf(color.copy(alpha = 0.7f), color))),
            )
        }
        FitText(label, MaterialTheme.typography.labelSmall, Ink, Modifier.width(84.dp).padding(start = 8.dp), end = true)
    }
}

/** Diverging bar: owes to the left of a centre line, is owed to the right. */
@Composable
private fun BalanceRow(name: String, net: Long, max: Long, isMe: Boolean) {
    val seen = rememberSeen()
    val f by animateFloatAsState(if (seen.value) absL(net).toFloat() / max else 0f, tween(800, easing = FastOutSlowInEasing), label = "bal")
    Column(Modifier.padding(vertical = 5.dp).onSeen(seen)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f, fill = false)) { Name(name, MaterialTheme.typography.bodyMedium) }
                if (isMe) Text(" (you)", style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1)
            }
            Spacer(Modifier.width(8.dp))
            Text(
                when {
                    net > 0 -> "is owed ${rupees(net)}"
                    net < 0 -> "owes ${rupeesAbs(net)}"
                    else -> "even"
                },
                style = MaterialTheme.typography.labelMedium, color = Ink, fontWeight = FontWeight.SemiBold, maxLines = 1,
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth().height(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (net < 0) Box(Modifier.fillMaxWidth(f.coerceIn(0.02f, 1f)).height(12.dp).clip(RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp)).background(Owes))
            }
            Box(Modifier.width(2.dp).height(18.dp).background(Faint))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (net > 0) Box(Modifier.fillMaxWidth(f.coerceIn(0.02f, 1f)).height(12.dp).clip(RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp)).background(Owed))
            }
        }
    }
}

private val RingStroke = 20.dp
private val RingGap = 4.dp
/** The ring's own radius, and how many degrees of it a slice's two round ends and the gap after it take up. */
private fun Density.ringRadius(side: Float) = side / 2f - RingStroke.toPx() / 2f - 6.dp.toPx()
private fun Density.ringCap(side: Float) = Math.toDegrees(((RingStroke + RingGap).toPx() / ringRadius(side)).toDouble()).toFloat()
/** The most of the ring that goes to keeping slivers in sight, in degrees. */
private const val RingSpare = 144f

/**
 * Where each slice begins and how far it goes, in degrees from [start], on its way from [from] to
 * [to] (shares of the whole) at [t]. A sliver gets [least] so that it stays in sight; that eases
 * in and out with the slice, and the bigger ones give up the room. The more people there are the
 * less each sliver gets: at [least] apiece, a group of eighteen came out as eighteen equal slices
 * whoever had paid. Together they go round once, never over each other.
 */
internal fun ringSpans(from: List<Float>, to: List<Float>, t: Float, least: Float, start: Float): List<Pair<Float, Float>> {
    val raw = from.indices.map { k -> 360f * (from[k] + (to[k] - from[k]) * t) }
    val all = raw.sum()
    val there = from.indices.map { k ->
        when {
            from[k] > 0f && to[k] > 0f -> 1f
            to[k] > 0f -> t
            from[k] > 0f -> 1f - t
            else -> 0f
        }
    }
    // as the ring first fills, it's making room for everyone who will be there
    val people = when {
        from.none { it > 0f } -> to.count { it > 0f }.toFloat()
        to.none { it > 0f } -> from.count { it > 0f }.toFloat()
        else -> there.sum()
    }
    val sliver = if (people > 0f) minOf(least, RingSpare / people) else 0f
    val low = there.map { it * sliver }.let { l -> l.sum().let { s -> if (s > all) l.map { it * all / s } else l } }
    // whoever comes out under the least gets it, and the rest share what's left; once more while
    // that puts another one under
    val held = BooleanArray(raw.size)
    var each = 1f
    do {
        val rest = raw.indices.filter { !held[it] }
        val sum = rest.sumOf { raw[it].toDouble() }.toFloat()
        each = if (sum > 0f) (all - raw.indices.filter { held[it] }.sumOf { low[it].toDouble() }.toFloat()) / sum else 0f
        val under = rest.filter { raw[it] * each < low[it] }
        under.forEach { held[it] = true }
    } while (under.isNotEmpty())
    var a = start
    return raw.indices.map { k ->
        val w = if (held[k]) low[k] else raw[k] * each
        (a to w).also { a += w }
    }
}

/** Which of [spans] is at [deg]; null for none. */
internal fun sliceAt(spans: List<Pair<Float, Float>>, deg: Float): Int? =
    spans.indices.firstOrNull { k -> spans[k].let { (a, w) -> w > 0f && ((deg - a) % 360f + 360f) % 360f < w } }

/**
 * Donut: who paid (or whose share it was), by person.
 *
 * Segments are rounded bars with one even gap between them, measured in pixels so it's
 * the same everywhere on the ring; one too narrow for round ends is a slim upright pill, and
 * a sliver too small to see is kept at a visible minimum rather than vanishing. The ring
 * sweeps in when it first scrolls into view and morphs
 * between Paid and Share instead of restarting. Tap a segment to focus it: the centre
 * shows that person and the rest dim; tap it again or the centre to go back to the total.
 */
@Composable
private fun Donut(people: List<String>, paid: Map<String, Long>, used: Map<String, Long>, me: String, openMember: (String) -> Unit) {
    val haptics = rememberHaptics()
    val dark = Palette.dark
    val brand = Brand
    val track = Line
    var byShare by remember { mutableStateOf(false) }
    val source = if (byShare) used else paid
    val total = people.sumOf { (source[it] ?: 0L).coerceAtLeast(0L) }
    // one order round the ring for both views, so switching morphs each person in place
    val order = remember(people, paid) { people.sortedByDescending { paid[it] ?: 0L } }
    val target = order.map { if (total > 0) (source[it] ?: 0L).coerceAtLeast(0L).toFloat() / total else 0f }
    val colors = order.map { personColorOf(it) }

    val seen = rememberSeen()
    var from by remember(order) { mutableStateOf(List(order.size) { 0f }) }
    var to by remember(order) { mutableStateOf(List(order.size) { 0f }) }
    val t = remember(order) { Animatable(1f) }
    val turn = remember { Animatable(0f) }
    // ([order] too: two people swapping places can leave the same sizes in the same spots, and the
    // ring, started over for the new order, would stay empty)
    LaunchedEffect(order, target, seen.value) {
        if (!seen.value) return@LaunchedEffect
        val at = from.indices.map { k -> from[k] + (to[k] - from[k]) * t.value }
        from = at; to = target
        t.snapTo(0f)
        t.animateTo(1f, tween(if (at.all { it == 0f }) 1100 else 650, easing = FastOutSlowInEasing))
    }
    LaunchedEffect(seen.value) { if (seen.value) turn.animateTo(1f, tween(1100, easing = FastOutSlowInEasing)) }
    // worked out when asked, not kept: the tap handler outlives the view it started in, and went on
    // finding people by their slice of what was paid after switching to whose share it was
    fun now(): List<Float> = from.indices.map { k -> from[k] + (to[k] - from[k]) * t.value }

    var focus by remember { mutableStateOf<String?>(null) }
    val focused by rememberUpdatedState(focus)
    if (focus != null && (source[focus!!] ?: 0L) <= 0L) focus = null      // their slice is gone in this view
    val focusAnim by animateFloatAsState(if (focus != null) 1f else 0f, tween(260), label = "focus")
    var lastFocus by remember { mutableStateOf<String?>(null) }
    if (focus != null) lastFocus = focus

    Panel {
        Text(if (byShare) "Whose share it was" else "Who paid", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(10.dp))
        Tabs(if (byShare) 1 else 0, listOf("Paid", "Share")) { haptics.tick(); byShare = it == 1 }
        Spacer(Modifier.height(18.dp))
        val ring = 176.dp
        val chart: @Composable () -> Unit = {
            Box(Modifier.size(ring).onSeen(seen), contentAlignment = Alignment.Center) {
                // the slices as they are now, for drawing and for tapping: worked out apart, a tap on
                // a small one found its neighbour, whose place it had been given room in
                fun Density.spans(side: Float) = ringSpans(from, to, t.value, least = ringCap(side) + 2f, start = -90f - 70f * (1f - turn.value))
                Canvas(
                    Modifier.fillMaxSize().pointerInput(order) {
                        detectTapGestures { pt ->
                            val c = Offset(size.width / 2f, size.height / 2f)
                            val d = (pt - c).getDistance()
                            val outer = size.width / 2f
                            val hit = if (d < outer * 0.5f) null else {
                                val deg = Math.toDegrees(kotlin.math.atan2((pt.y - c.y).toDouble(), (pt.x - c.x).toDouble())).toFloat()
                                sliceAt(spans(minOf(size.width, size.height).toFloat()), deg)?.let { order[it] }
                            }
                            val next = hit?.takeIf { it != focused }
                            if (next != focused) haptics.tick()
                            focus = next
                        }
                    },
                ) {
                    val stroke = RingStroke.toPx()
                    val lift = 6.dp.toPx() * focusAnim
                    val r = ringRadius(size.minDimension)
                    val c = center
                    // the theme's light pooled behind the ring
                    drawCircle(
                        Brush.radialGradient(listOf(brand.copy(alpha = if (dark) 0.16f else 0.08f), Color.Transparent), c, r + stroke),
                        r + stroke, c,
                    )
                    drawCircle(track.copy(alpha = if (dark) 0.55f else 0.8f), r, c, style = Stroke(stroke))
                    // round caps reach past an arc's ends by half the stroke: leave room for both, plus the gap
                    val capDeg = ringCap(size.minDimension)
                    val gapDeg = capDeg * (RingGap / (RingStroke + RingGap))
                    val sp = spans(size.minDimension)
                    val live = now().count { it > 0f }
                    order.indices.forEach { k ->
                        val (a, w) = sp[k]
                        if (w <= 0f) return@forEach
                        val isFocus = lastFocus == order[k]
                        val dim = if (isFocus) 0f else focusAnim
                        val sw = stroke + if (isFocus) lift else 0f
                        val col = colors[k]
                        val ink = col.copy(alpha = 1f - 0.68f * dim)
                        val glow = (if (dark) 0.6f else 0.28f) * (1f - dim) * (if (isFocus) 1.4f else 1f)
                        // too narrow for round ends: an upright pill as wide as its room, which fills
                        // out into a dot and then an arc as the slice grows
                        val wide = Math.toRadians((w - minOf(gapDeg, w * 0.3f)).toDouble()).toFloat() * r
                        if (live > 1 && wide < stroke) {
                            val mid = Math.toRadians((a + w / 2f).toDouble())
                            val out = Offset(kotlin.math.cos(mid).toFloat(), kotlin.math.sin(mid).toFloat())
                            val pill = wide * sw / stroke
                            val half = (sw - pill) / 2f
                            glowLine(col, c + out * (r - half), c + out * (r + half), pill, 14.dp.toPx(), glow)
                            drawLine(ink, c + out * (r - half), c + out * (r + half), pill, StrokeCap.Round)
                            return@forEach
                        }
                        val (start, sweep) = if (live == 1) a to w.coerceAtMost(359.9f) else (a + capDeg / 2f) to (w - capDeg).coerceAtLeast(0.01f)
                        val cap = if (live == 1 && w >= 359.9f) StrokeCap.Butt else StrokeCap.Round
                        glowArc(col, start, sweep, c, r, sw, 14.dp.toPx(), glow)
                        drawArc(ink, start, sweep, false, Offset(c.x - r, c.y - r), Size(r * 2, r * 2), style = Stroke(sw, cap = cap))
                        // a thin sheen along the outer edge: catches the light, reads as depth (not on dots)
                        if (sweep > 14f) drawArc(
                            Color.White.copy(alpha = (if (dark) 0.16f else 0.22f) * (1f - dim)), start, sweep, false,
                            Offset(c.x - r - sw * 0.28f, c.y - r - sw * 0.28f), Size((r + sw * 0.28f) * 2, (r + sw * 0.28f) * 2),
                            style = Stroke(1.5.dp.toPx(), cap = cap),
                        )
                    }
                }
                // centre: the total, or the focused person; always truly centred, shrinking to fit
                val f = lastFocus
                val shownPerson = f != null && focusAnim > 0.5f
                Column(
                    Modifier.width(ring * 0.52f).graphicsLayer { alpha = if (shownPerson) (focusAnim - 0.5f) * 2f else 1f - focusAnim * 2f },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (shownPerson) {
                        val v = source[f] ?: 0L
                        FitText(if (f == me) "You" else f!!, MaterialTheme.typography.labelMedium, Muted, Modifier.fillMaxWidth(), center = true)
                        FitText(rupees(v), MaterialTheme.typography.titleMedium, Ink, Modifier.fillMaxWidth(), center = true)
                        FitText(pct(v, total), MaterialTheme.typography.labelSmall, personColorOf(f), Modifier.fillMaxWidth(), center = true)
                    } else {
                        FitText("Total", MaterialTheme.typography.labelSmall, Muted, Modifier.fillMaxWidth(), center = true)
                        FitText(rupees(total), MaterialTheme.typography.titleMedium, Ink, Modifier.fillMaxWidth(), center = true)
                        FitText(order.count { (source[it] ?: 0L) > 0 }.let { if (it == 1) "1 person" else "$it people" }, MaterialTheme.typography.labelSmall, Faint, Modifier.fillMaxWidth(), center = true)
                    }
                }
            }
        }
        val legend: @Composable (Modifier) -> Unit = {
            Column(it, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                order.filter { n -> (source[n] ?: 0L) > 0 }.sortedByDescending { n -> source[n] }.forEach { n ->
                    val v = source[n] ?: 0L
                    val on = focus == n
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(if (on) personColorOf(n).copy(alpha = 0.14f) else Color.Transparent)
                            .bouncyClick { openMember(n) }.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(personColorOf(n)))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (n == me) "You" else n, style = MaterialTheme.typography.labelLarge, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            FitText(rupees(v), MaterialTheme.typography.labelSmall, Muted)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(pct(v, total), style = MaterialTheme.typography.labelMedium, color = Ink, maxLines = 1)
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth < 360.dp) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    chart()
                    legend(Modifier.fillMaxWidth())
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    chart()
                    Spacer(Modifier.width(12.dp))
                    legend(Modifier.weight(1f))
                }
            }
        }
        Text(
            "Tap a slice to focus it. Tap a name for their ledger.",
            style = MaterialTheme.typography.bodySmall, color = Faint, modifier = Modifier.padding(top = 10.dp),
        )
    }
}

/** A share as a whole percent; never "0%" for something that's there. */
private fun pct(v: Long, total: Long): String = when {
    total <= 0 || v <= 0 -> "0%"
    v * 100 < total -> "<1%"
    v < total && (v * 100 + total / 2) / total >= 100 -> ">99%"
    else -> "${(v * 100 + total / 2) / total}%"
}
