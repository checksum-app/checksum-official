package app.dac.ui

import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.border
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import uniffi.dac.Activity
import uniffi.dac.ActivityKind
import java.time.LocalDate
import java.time.ZoneId

/**
 * When an entry was written, under the day it's listed on: that's the time of its last change, so
 * an old bill whose price was put right today says "edited", not that it was added today.
 */
fun whenWritten(a: Activity): String {
    if (a.broughtMs != null && !a.edited) return "brought over"   // (listed on its day: there's no time to show)
    val did = if (a.voided) "deleted" else if (a.edited) "edited" else "added"
    return (a.date?.let { "dated ${shortDay(it)} · $did " } ?: "") + clockTime(a.timeMs)
}

/** A heavy bar through the middle of the content: "this no longer counts". */
fun Modifier.struck(on: Boolean): Modifier = if (!on) this else composed {
    val c = Muted
    drawWithContent {
        drawContent()
        val y = size.height / 2
        drawLine(c, Offset(0f, y), Offset(size.width, y), 2.5.dp.toPx(), StrokeCap.Round)
    }
}

/**
 * Activity as a timeline: day headers, then entries hanging off one vertical rule with a
 * dot per entry. Deliberately unlike the group cards on the home screen, so it's always
 * obvious which screen you're on. [days]: see [timelineDays].
 */
fun LazyListScope.timelineItems(days: Map<LocalDate, List<List<Activity>>>, serial: Map<String, Int>, me: String, sheet: Modifier = Modifier, openItem: (String) -> Unit) {
    days.forEach { (day, rows) ->
        item(key = "day-$day") {
            Row(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null).then(sheet).fillMaxWidth().padding(top = 10.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(dayName(day, "EEEE, d MMM"), style = MaterialTheme.typography.labelLarge, color = Ink)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f).height(1.dp).background(Line))
                Spacer(Modifier.width(10.dp))
                val spent = rows.sumOf { r -> r.filter { it.kind == ActivityKind.EXPENSE && !it.voided && !it.conflicted }.sumOf { it.total } }
                if (spent > 0) Text(rupees(spent), style = SmallPrint, color = Muted, maxLines = 1)
            }
        }
        // (a run is known by whoever was added first, so one more joins the line that's there)
        items(rows, key = { entryKey(it.last()) }) { r ->
            val a = r[0]
            Box(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null).then(sheet)) {
                if (a.kind.isSystem()) SystemLine(r, me)
                else TimelineRow(a, serial[a.obj] ?: 0, me, last = r === rows.last()) { openItem(a.obj) }
            }
        }
    }
}

/** [shown] by the day each was last touched, in the order they come. Each day's rows: see [together]. */
fun timelineDays(shown: List<Activity>): Map<LocalDate, List<List<Activity>>> {
    val zone = ZoneId.systemDefault()
    return shown.groupBy { localDay(it.timeMs, zone) }.mapValues { (_, l) -> together(l) }
}

/**
 * Every entry on its own, except people without the app added one after another by the same person:
 * those are one row. Bringing a group over adds everyone in it at once, and a line each filled the
 * screen with nothing about money on it.
 */
fun together(list: List<Activity>): List<List<Activity>> {
    val rows = ArrayList<MutableList<Activity>>(list.size)
    list.forEach { a ->
        val run = rows.lastOrNull()
        if (run != null && a.kind == ActivityKind.GHOST && run[0].kind == a.kind && run[0].author == a.author) run.add(a)
        else rows.add(mutableListOf(a))
    }
    return rows
}

/**
 * An entry's key in the list. Its id comes from whichever phone made it, so it's kept apart from
 * the screen's own keys: one that matched would stop the group opening at all.
 */
fun entryKey(a: Activity): String = "entry ${a.obj}"

/** Who a row (see [together]) is about, by name: the same order in the list and the chat. */
fun namesIn(run: List<Activity>): List<String> = run.map { it.owedBy.firstOrNull()?.name ?: "Someone" }.sortedWith(String.CASE_INSENSITIVE_ORDER)

@Composable
private fun SystemLine(run: List<Activity>, me: String) {
    val a = run[0]
    val who = namesIn(run)[0]
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(8.dp).clip(CircleShape).background(Faint)) }
        Spacer(Modifier.width(12.dp))
        Name(who, MaterialTheme.typography.bodySmall, me)
        // the claim ("is you now:") stays put; only the explanation after it scrolls
        val text = systemText(run, LocalHanded.current, me)
        val cut = text.indexOf(": ")
        if (cut >= 0) {
            Text(text.substring(0, cut + 1) + " ", style = MaterialTheme.typography.bodySmall, color = Faint, maxLines = 1, softWrap = false)
            SlideText(text.substring(cut + 2) + " · ${clockTime(a.timeMs)}", MaterialTheme.typography.bodySmall, Faint, Modifier.weight(1f))
        } else {
            SlideText(text + " · ${clockTime(a.timeMs)}", MaterialTheme.typography.bodySmall, Faint, Modifier.weight(1f))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimelineRow(a: Activity, sno: Int, me: String, last: Boolean, onClick: () -> Unit) {
    val size by (LocalContext.current.applicationContext as app.dac.DacApp).listSize.collectAsState()
    TextScale(listOf(0.9f, 1f, 1.12f)[size]) { TimelineRowBody(a, sno, me, last, listOf(5, 10, 15)[size].dp, onClick) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimelineRowBody(a: Activity, sno: Int, me: String, last: Boolean, vpad: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    val isPay = a.kind == ActivityKind.PAYMENT
    val payer = a.paidBy.firstOrNull()?.name ?: ""
    val receiver = a.owedBy.firstOrNull()?.name ?: ""
    val dot = if (isPay) Gold else personColorOf(payer)
    val rule = Line
    val dim = a.voided
    // Settlements alone are brushed gold, and the card spans the whole row: rail, coin and all.
    // It bleeds 8dp into the list's side padding so the coin has room on the rail, and the
    // rail line runs on behind it so the timeline reads unbroken.
    val goldCard = isPay && !dim
    val bleed = 8.dp
    Row(
        Modifier
            .then(
                if (goldCard) Modifier
                    .layout { m, c ->
                        val b = bleed.roundToPx()
                        val w = c.maxWidth + 2 * b
                        val placeable = m.measure(c.copy(minWidth = w, maxWidth = w))
                        layout(c.maxWidth, placeable.height) { placeable.place(-b, 0) }
                    }
                    .drawBehind {
                        val x = (bleed + 15.dp).toPx()
                        drawLine(rule, Offset(x, 0f), Offset(x, if (last) size.height / 2 else size.height), 2.dp.toPx())
                    }
                    .padding(vertical = 4.dp)
                else Modifier,
            )
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(16.dp))
            .then(if (goldCard) Modifier.goldTexture(RoundedCornerShape(16.dp)) else Modifier)
            .bouncyClick(onClick = onClick)
            .then(if (goldCard) Modifier.padding(horizontal = bleed) else Modifier)
            .alpha(if (dim) 0.45f else 1f),
    ) {
        val cat = categoryOf(a.note)
        val badge: @Composable () -> Unit = {
            Box(
                Modifier.size(28.dp).clip(CircleShape)
                    .background(
                        when {
                            dim -> SolidColor(CardAlt)
                            // on the pale gold card: a solid, deeper gold coin
                            isPay -> SolidColor(Gold)
                            else -> SolidColor(lerp(Card, dot, if (LocalPalette.current.dark) 0.30f else 0.18f))
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (isPay) Glyphs.Exchange else cat.glyph,
                    if (isPay) "Settlement" else cat.label,
                    tint = when {
                        dim -> Faint
                        isPay -> Color.White
                        else -> if (LocalPalette.current.dark) dot else lerp(dot, Color.Black, 0.25f)
                    },
                    modifier = Modifier.size(15.dp),
                )
            }
        }
        // The rule, with a badge on it: what kind of spend it was, in the payer's colour.
        // On a settlement the rule turns gold as it crosses the card, and the coin sits on it.
        val railInk = if (goldCard) Gold.copy(alpha = 0.5f) else rule
        val contentPad = if (goldCard) vpad * 0.8f else vpad
        Box(
            Modifier.width(30.dp).fillMaxHeight().drawWithContent {
                drawLine(railInk, Offset(size.width / 2, 0f), Offset(size.width / 2, if (last) size.height / 2 else size.height), 2.dp.toPx())
                drawContent()
            },
            contentAlignment = Alignment.TopCenter,
        ) {
            Box(Modifier.padding(top = if (goldCard) contentPad + 2.dp else 10.dp)) { badge() }
        }
        Spacer(Modifier.width(12.dp))
        Row(
            Modifier
                .weight(1f)
                .padding(vertical = contentPad),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (isPay) "Settlement" else (a.note ?: "Expense"),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isPay && !dim) GoldInk else Ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).struck(dim),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(serialNo(sno), style = SmallPrint, color = Faint)
                }
                // What doesn't fit beside "X paid" moves down whole: an amount never breaks up.
                FlowRow {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f, fill = false)) { Name(payer, MaterialTheme.typography.bodySmall, me, inRow = true) }
                        if (a.paidBy.size > 1) Text(" +${a.paidBy.size - 1}", style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1, softWrap = false)
                        Text(" paid ", style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1, softWrap = false)
                    }
                    if (isPay) Name(receiver, MaterialTheme.typography.bodySmall, me, midSentence = true, inRow = true)
                    else FitText(rupees(a.total), MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold), Ink)
                }
                Text(
                    whenWritten(a) + (if (a.items.isNotEmpty()) " · ${a.items.size} ${if (a.items.size == 1) "subitem" else "subitems"}" else if (!isPay && a.owedBy.size > 1) " · split ${a.owedBy.size} ways" else "") + (if (isPay) a.note?.let { " · $it" } ?: "" else ""),
                    style = MaterialTheme.typography.labelSmall, color = Faint, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val flags = listOfNotNull(
                    Triple("Conflict", OwesTint, Owes).takeIf { a.conflicted },
                    Triple("Possible duplicate", WarnTint, Warn).takeIf { a.flaggedDuplicate },
                    Triple("Deleted", CardAlt, Muted).takeIf { a.voided },
                    Triple("Edited", CardAlt, Muted).takeIf { a.edited && !a.voided },
                    Triple("By ${a.author}'s assistant", BrandTint, Brand).takeIf { a.byAgent },
                ) + a.handed.map { g ->
                    val to = LocalHanded.current[g] ?: "someone"
                    Triple("$g's part is ${if (to == me) "yours" else "$to's"} now", CardAlt, Muted)
                }
                if (flags.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { flags.forEach { (t, bg, fg) -> Pill(t, bg, fg) } }
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                val (label, amount, color) = when {
                    a.voided || a.conflicted -> Triple("not counted", null, Faint)
                    isPay && payer == me -> Triple("you paid", a.total, GoldInk)
                    isPay && receiver == me -> Triple("you got", a.total, GoldInk)
                    isPay -> Triple("settled", a.total, GoldInk)
                    a.myDelta > 0 -> Triple("you lent", a.myDelta, Owed)
                    a.myDelta < 0 -> Triple("you owe", -a.myDelta, Owes)
                    (a.paidBy + a.owedBy).any { it.name == me } -> Triple("evens out", null, Faint)
                    else -> Triple("not involved", null, Faint)
                }
                Text(label, style = MaterialTheme.typography.labelSmall, color = if (color == GoldInk) Muted else color, maxLines = 1)
                if (amount != null) FitAmount(rupees(amount), MaterialTheme.typography.titleMedium.copy(fontFamily = Display), color, max = 150.dp, Modifier.struck(dim))
                WhoHasIt(a.hasIt, a.notYet, Modifier.padding(top = 5.dp))
            }
        }
    }
}

/** What a join/removal/ghost event says after the person's name: the first one's, if several were added together. */
fun systemText(run: List<Activity>, handed: Map<String, String> = emptyMap(), me: String = ""): String {
    val a = run[0]
    val names = namesIn(run)
    val who = names[0]
    val by = if (a.author == me) "you" else a.author
    if (run.size > 1) {
        val rest = names.drop(1)
        val and = when (rest.size) {
            1 -> " and ${rest[0]}"
            2 -> ", ${rest[0]} and ${rest[1]}"
            else -> ", ${rest[0]} and ${count(rest.size - 1, "other")}"
        }
        return "$and were added by $by (no app)"
    }
    return when (a.kind) {
        // joined under their ghost's name: they were here all along
        ActivityKind.MEMBER -> when {
            handed[who] != who -> " joined"
            who == me -> " joined with the app: the items kept for you are yours now"
            else -> " joined with the app: the items kept for them are theirs now"
        }
        ActivityKind.REMOVED -> "${if (who == me) " were" else " was"} removed by $by"
        ActivityKind.GHOST -> " was added by $by (no app)"
        ActivityKind.ASSIGNED -> {
            val to = a.paidBy.firstOrNull()?.name ?: "someone"
            if (to == me) " is you now: anything between you and $who cancels out"
            else " is $to now: everything $who paid or owes is $to's"
        }
        else -> ""
    }
}
