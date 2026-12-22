package app.dac.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import uniffi.dac.Activity
import uniffi.dac.ActivityKind
import java.time.LocalDate
import java.time.ZoneId

/**
 * Whose message an expense or payment is: whoever paid it. Not whoever typed it in, or a solo
 * group, a group brought over from another app and everything kept for people without the app
 * would be one person talking to themselves. Several payers: mine if I'm one of them, otherwise
 * whoever paid most. [handed]: people without the app who turned out to be someone, as that someone.
 */
fun speakerOf(a: Activity, me: String, handed: Map<String, String> = emptyMap()): String {
    val paid = a.paidBy.map { (handed[it.name] ?: it.name) to it.amount }
    return if (paid.any { it.first == me }) me else paid.maxByOrNull { it.second }?.first ?: a.createdBy
}

/** What a chat is made of, top to bottom. */
sealed interface ChatRow

/** A message, and whether it's the [first] and the [last] of several in a row [by] the same person. */
class Said(val a: Activity, val by: String, val first: Boolean, val last: Boolean) : ChatRow

/** Someone joining, or added, or removed: a line across the middle. [run]: see [together]. */
class Happened(val run: List<Activity>) : ChatRow

/** A day beginning, above its first message. */
class NewDay(val day: LocalDate, val over: String) : ChatRow

/**
 * The group as a conversation: every expense and settlement is a message from whoever paid.
 * Mine on the right, everyone else's on the left, oldest at the top, with day separators, the
 * way a group chat reads: several in a row from one person say who it is once. [rows]: see [chatRows].
 */
fun LazyListScope.chatItems(rows: List<ChatRow>, serial: Map<String, Int>, me: String, handed: Map<String, String>, sheet: Modifier, openItem: (String) -> Unit) {
    items(rows, key = { r -> when (r) { is Said -> entryKey(r.a); is Happened -> entryKey(r.run[0]); is NewDay -> "day-${r.over}" } }) { r ->
        Box(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null).then(sheet)) {
            when (r) {
                is NewDay -> DayPill(dayName(r.day, "EEE, d MMM"))
                is Happened -> SystemPill(namesIn(r.run)[0].let { if (it == me) "You" else it } + systemText(r.run, handed, me))
                is Said -> Bubble(r, serial[r.a.obj] ?: 0, me) { openItem(r.a.obj) }
            }
        }
    }
}

/** The messages, oldest first, with each new day above its first one. */
fun chatRows(shown: List<Activity>, me: String, handed: Map<String, String>): List<ChatRow> {
    val zone = ZoneId.systemDefault()
    return buildList {
        shown.sortedBy { it.createdMs }.groupBy { localDay(it.createdMs, zone) }.forEach { (day, all) ->
            add(NewDay(day, over = all[0].obj))
            val rows = together(all)
            val by = rows.map { r -> if (r[0].kind.isSystem()) null else speakerOf(r[0], me, handed) }
            rows.forEachIndexed { i, r ->
                val who = by[i]
                add(if (who == null) Happened(r) else Said(r[0], who, first = who != by.getOrNull(i - 1), last = who != by.getOrNull(i + 1)))
            }
        }
    }
}

@Composable
private fun DayPill(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.clip(RoundedCornerShape(50)).background(CardAlt).border(1.dp, Line, RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 4.dp))
    }
}

@Composable
private fun SystemPill(text: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        // (two lines of much the same length, not one and a word)
        Text(text, style = MaterialTheme.typography.labelSmall.copy(lineBreak = LineBreak.Heading), color = Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.clip(RoundedCornerShape(50)).background(BrandTint).padding(horizontal = 12.dp, vertical = 4.dp))
    }
}

@Composable
private fun Bubble(m: Said, sno: Int, me: String, onClick: () -> Unit) {
    val size by (LocalContext.current.applicationContext as app.dac.DacApp).chatSize.collectAsState()
    TextScale(listOf(0.88f, 1f, 1.15f)[size]) { BubbleBody(m, sno, me, listOf(250, 300, 340)[size].dp, onClick) }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun BubbleBody(m: Said, sno: Int, me: String, maxW: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    val a = m.a
    val mine = m.by == me
    val isPay = a.kind == ActivityKind.PAYMENT
    val receiver = a.owedBy.firstOrNull()?.name ?: ""
    // A tail corner on the speaker's side, on the last of a run, like a chat app.
    val tail = if (m.last) 6.dp else 22.dp
    val shape = if (mine) RoundedCornerShape(22.dp, 22.dp, tail, 22.dp) else RoundedCornerShape(22.dp, 22.dp, 22.dp, tail)
    // gold is for money that moved: a deleted payment is only paper again
    val ink = if (isPay && !a.voided) GoldInk else if (a.voided) Muted else Ink
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start, verticalAlignment = Alignment.Bottom) {
        if (!mine) {
            if (m.last) Avatar(m.by, 34.dp) else Spacer(Modifier.width(34.dp))
            Spacer(Modifier.width(8.dp))
        }
        Column(
            Modifier
                .widthIn(max = maxW)
                .shadow(2.dp, shape)
                .then(
                    if (isPay && !a.voided) Modifier.goldTexture(shape)        // settlements alone are brushed gold
                    else Modifier.clip(shape).background(if (mine) BrandTint else Card).border(1.dp, Line, shape),
                )
                .bouncyClick(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (!mine && m.first) Text(m.by, style = MaterialTheme.typography.labelMedium, color = nameColor(m.by), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (isPay) "Settlement" else (a.note ?: "Expense"),
                    style = MaterialTheme.typography.titleSmall,
                    color = ink,
                    textDecoration = if (a.voided) TextDecoration.LineThrough else null,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(8.dp))
                Text(serialNo(sno), style = SmallPrint, color = Faint)
            }
            FitText(rupees(a.total), MaterialTheme.typography.headlineSmall, ink)
            Text(
                // (the name is on the message already)
                (if (mine) "You paid" else "Paid") + when {
                    isPay -> " ${if (receiver == me) "you" else receiver}" + (a.note?.let { " · $it" } ?: "")
                    else -> (if (a.paidBy.size > 1) " with ${a.paidBy.size - 1} other${if (a.paidBy.size > 2) "s" else ""}" else "") + when {
                        a.items.isNotEmpty() -> " · ${a.items.size} ${if (a.items.size == 1) "subitem" else "subitems"}"
                        a.owedBy.size > 1 -> " · split ${a.owedBy.size} ways"
                        else -> ""
                    }
                } + if (a.createdBy != me && a.createdBy != m.by) " · added by ${a.createdBy}" else "",
                style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 2,
            )
            val chip = when {
                a.voided -> "deleted" to Faint
                a.conflicted -> "conflict: open to fix" to Owes
                isPay -> null
                a.myDelta > 0 -> "you lent ${rupees(a.myDelta)}" to Owed
                a.myDelta < 0 -> "you borrowed ${rupeesAbs(a.myDelta)}" to Owes
                else -> null
            }
            // side by side when there's room; otherwise the time goes under, whole
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = if (chip == null) Arrangement.End else Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (chip != null) FitText(chip.first, MaterialTheme.typography.labelMedium, chip.second, Modifier.padding(end = 12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (a.broughtMs != null) (if (a.edited && !a.voided) "edited" else "brought over")
                        else (a.date?.let { "dated ${shortDay(it)} · " } ?: "") + clockTime(a.createdMs) + if (a.edited && !a.voided) " · edited" else "",
                        style = MaterialTheme.typography.labelSmall, color = Faint, maxLines = 1,
                    )
                    WhoHasIt(a.hasIt, a.notYet, Modifier.padding(start = 6.dp))
                }
            }
        }
        if (mine) Spacer(Modifier.size(4.dp))
    }
}
