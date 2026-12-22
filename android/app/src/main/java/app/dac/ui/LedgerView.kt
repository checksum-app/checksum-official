package app.dac.ui

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.dac.ActivityKind
import uniffi.dac.GroupDetail
import uniffi.dac.LedgerLine
import uniffi.dac.PairBalance
import uniffi.dac.PairLine
import uniffi.dac.PersonLedger

/**
 * One person's ledger. For "me" it has Pay / Remind / Record actions; for anyone else
 * it's read-only. Every number can be opened to show the items it's made of.
 * [after]: what goes under the sum and above the debts.
 */
@Composable
fun LedgerView(
    l: PersonLedger,
    groupName: String,
    openItem: (String) -> Unit,
    pay: ((from: String, to: String, amount: Long?) -> Unit)? = null,
    after: (@Composable () -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val receive = receiveLabel()
    val you = l.isMe
    val subj = if (you) "You" else l.name
    var explain by remember { mutableStateOf<Pair<String, String>?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (l.iOwe.isEmpty() && l.owedToMe.isEmpty()) {
            Panel {
                Text(if (you) "You're all square" else "${l.name} is all square", style = MaterialTheme.typography.headlineSmall)
                Text("No one owes ${if (you) "you" else l.name}, and ${if (you) "you owe" else "${l.name} owes"} no one in this group.", color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Panel {
            // one explanation for the whole sum, so each line has room for its label and amount
            Row(verticalAlignment = Alignment.CenterVertically) {
                FitText("How it adds up", MaterialTheme.typography.headlineSmall, Ink, Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(8.dp))
                InfoDot {
                    explain = "How it adds up" to
                        "+ Paid for bills: the full bills $subj paid at the counter, including other people's part. Counts in ${if (you) "your" else "their"} favour.\n\n" +
                        "− ${if (you) "Your" else "Their"} share: ${if (you) "your" else "their"} own slice of each expense, no matter who paid.\n\n" +
                        "+ Paid back: money $subj sent someone to clear a debt (UPI, cash...).\n\n" +
                        "− Got paid back: money others sent ${if (you) "you" else l.name} to settle up; once repaid it's no longer owed."
                }
            }
            Text("Tap a line to see the items behind it.", style = MaterialTheme.typography.bodySmall, color = Muted)
            Spacer(Modifier.height(8.dp))
            CalcRow("+", "Paid for bills", l.paid, l.paidItems, openItem)
            CalcRow("−", if (you) "Your share" else "Their share", l.share, l.shareItems, openItem)
            CalcRow("+", "Paid back", l.sent, l.sentItems, openItem)
            CalcRow("−", "Got paid back", l.received, l.receivedItems, openItem)
            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Line)
            Row(verticalAlignment = Alignment.CenterVertically) {
                FitText(
                    when {
                        l.net > 0 -> if (you) "You are owed" else "${l.name} is owed"
                        l.net < 0 -> if (you) "You owe" else "${l.name} owes"
                        else -> "Balance"
                    },
                    MaterialTheme.typography.titleMedium, Ink, Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Box(Modifier.widthIn(max = 170.dp)) { AnimatedRupees(l.net, MaterialTheme.typography.headlineSmall, balanceColor(l.net)) }
            }
        }
        after?.invoke()
        if (l.iOwe.isNotEmpty()) {
            Section("${if (you) "You owe" else "${l.name} owes"}", l.iOwe.sumOf { it.amount }, Owes) {
                l.iOwe.forEach { p ->
                    PairCard(p, l, Owes, openItem, actions = if (you && pay != null) {
                        { SmallAction("Pay", Owes) { pay(l.name, p.name, p.amount) } }
                    } else null)
                }
            }
        }
        if (l.owedToMe.isNotEmpty()) {
            Section("${if (you) "Owed to you" else "Owed to ${l.name}"}", l.owedToMe.sumOf { it.amount }, Owed) {
                l.owedToMe.forEach { p ->
                    PairCard(p, l, Owed, openItem, actions = if (you && pay != null) {
                        {
                            SmallAction("Remind", Owed) { remind(ctx, p.name, p.amount, groupName) }
                            if (receive != null) SmallAction(receive, Brand) { pay(p.name, l.name, p.amount) }
                            SmallAction(OnTheirBehalf, Brand, filled = false) { pay(p.name, l.name, p.amount) }
                        }
                    } else null)
                }
            }
        }
    }

    explain?.let { (title, body) ->
        DacDialog(
            onDismissRequest = { explain = null },
            containerColor = Card,
            title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
            text = { Text(body, style = MaterialTheme.typography.bodyLarge) },
            confirmButton = { TextButton(onClick = { explain = null }) { Text("Got it", color = Brand, fontWeight = FontWeight.Bold) } },
        )
    }
}

/**
 * What's open between you and [name], and the way to settle it: at the top of their page, so
 * "Pay Bala" on the home screen leads somewhere you can pay them. [owe]: you owe them.
 */
@Composable
fun BetweenYou(name: String, amount: Long, owe: Boolean, me: String, groupName: String, pay: (String, String, Long?) -> Unit) {
    val ctx = LocalContext.current
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FitText(if (owe) "You owe $name" else "$name owes you", MaterialTheme.typography.titleLarge, Ink, Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            FitAmount(rupees(amount), MaterialTheme.typography.titleLarge, if (owe) Owes else Owed, max = 170.dp)
        }
        Spacer(Modifier.height(12.dp))
        if (owe) BigButton("Pay") { pay(me, name, amount) }
        else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Remind") { remind(ctx, name, amount, groupName) }
            receiveLabel()?.let { GhostButton(it) { pay(name, me, amount) } }
            GhostButton(OnTheirBehalf) { pay(name, me, amount) }
        }
    }
}

/** Said wherever the payment written down is someone else's: "Record payment" was taken for one's own. */
private const val OnTheirBehalf = "Record on their behalf"

/** A payment plugin's button for being paid ("Show QR code"), when one is on that has it for this group. */
@Composable
private fun receiveLabel(): String? {
    val plugins = (LocalContext.current.applicationContext as app.dac.DacApp).plugins
    val on by plugins.on.collectAsState()
    return plugins.paymentActions(on).firstNotNullOfOrNull { it.receiveLabel(Money.active) }
}

private fun remind(ctx: android.content.Context, name: String, amount: Long, groupName: String) =
    shareText(ctx, "Hi $name, a quick reminder: you owe me ${rupees(amount)} in \"$groupName\" (Checksum).", "Remind $name")

@Composable
private fun Section(title: String, total: Long, color: Color, content: @Composable () -> Unit) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FitText(title, MaterialTheme.typography.headlineSmall, Ink, Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Box(Modifier.widthIn(max = 170.dp)) { AnimatedRupees(total, MaterialTheme.typography.headlineSmall, color) }
        }
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

/** A direct balance with one person; opens to the items it's made of. */
@Composable
private fun PairCard(p: PairBalance, l: PersonLedger, color: Color, openItem: (String) -> Unit, actions: (@Composable () -> Unit)?) {
    var open by rememberSaveable(p.name) { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "chev")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(CardAlt)) {
        Row(Modifier.fillMaxWidth().bouncyClick(haptic = true) { open = !open }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(p.name, 44.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Name(p.name, MaterialTheme.typography.titleSmall, inRow = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(count(p.lines.size, "item"), style = MaterialTheme.typography.labelSmall, color = Muted, maxLines = 1)
                    Icon(Icons.Default.KeyboardArrowDown, null, tint = Muted, modifier = Modifier.rotate(turn))
                }
            }
            Spacer(Modifier.width(8.dp))
            Box(Modifier.widthIn(max = 150.dp)) { FitText(rupees(p.amount), MaterialTheme.typography.titleLarge.copy(fontFamily = Display), color, end = true) }
        }
        // actions get their own line, so the name and amount never get squeezed (and go onto a
        // second when the phone's text is set large: the last one was cut off)
        if (actions != null) {
            androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) { actions() }
        }
        AnimatedVisibility(open, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                Pages(p.lines) { line -> PairLineRow(line, l, p.name, openItem) }
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Line)
                Row {
                    Text("Net", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    Text(rupees(p.amount), style = MaterialTheme.typography.labelLarge, color = color)
                }
            }
        }
    }
}

/** How many rows of a long list show at first, and how many more each press brings. */
private const val FirstPage = 30
private const val NextPage = 100

/**
 * The newest of [items] and a way to the rest. They sit inside one card, so all of them are made
 * at once: a flat's year of a thousand or more froze the app for seconds when it was opened.
 */
@Composable
private fun <T> Pages(items: List<T>, row: @Composable (T) -> Unit) {
    var shown by rememberSaveable { mutableIntStateOf(FirstPage) }
    items.take(shown).forEach { row(it) }
    val left = items.size - shown
    if (left > 0) Text(
        if (left <= NextPage) "Show the last ${grouped(left)}" else "Show $NextPage more of ${grouped(left)}",
        style = MaterialTheme.typography.labelLarge, color = Brand, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).bouncyClick { shown += NextPage }.padding(horizontal = 4.dp, vertical = 10.dp),
    )
}

/** One item's effect between this person and [other], in plain words. */
@Composable
private fun PairLineRow(line: PairLine, l: PersonLedger, other: String, openItem: (String) -> Unit) {
    val me = if (l.isMe) "you" else l.name
    val mine = if (l.isMe) "your" else "${l.name}'s"
    val item = line.note ?: if (line.kind == ActivityKind.PAYMENT) "payment" else "an expense"
    val text = when {
        line.kind == ActivityKind.PAYMENT && line.amount > 0 -> "${me.replaceFirstChar { it.uppercase() }} paid $other back"
        line.kind == ActivityKind.PAYMENT -> "$other paid $me back"
        line.amount > 0 -> "$other's share of $item"
        else -> "${mine.replaceFirstChar { it.uppercase() }} share of $item, $other paid"
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).bouncyClick { openItem(line.obj) }.padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(happened(line.date, line.timeMs), style = MaterialTheme.typography.bodySmall, color = Faint)
        }
        Text(
            (if (line.amount > 0) "+" else "−") + rupeesAbs(line.amount),
            style = MaterialTheme.typography.labelLarge,
            color = if (line.amount > 0) Owed else Owes,
        )
    }
}

/** A line of the calculation that opens to its items, with an explanation. */
@Composable
private fun CalcRow(sign: String, label: String, amount: Long, items: List<LedgerLine>, openItem: (String) -> Unit) {
    var open by rememberSaveable(label) { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "chev")
    Column {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).bouncyClick(enabled = items.isNotEmpty()) { open = !open }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(sign, style = MaterialTheme.typography.titleMedium, color = Muted, modifier = Modifier.width(20.dp))
            // One line always: long labels shrink rather than wrap.
            FitText(label, MaterialTheme.typography.bodyMedium, Ink, Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Box(Modifier.widthIn(max = 130.dp)) { FitText(rupees(amount), MaterialTheme.typography.titleSmall, Ink, end = true) }
            Box(Modifier.width(22.dp), contentAlignment = Alignment.CenterEnd) {
                if (items.isNotEmpty()) Icon(Icons.Default.KeyboardArrowDown, null, tint = Muted, modifier = Modifier.size(18.dp).rotate(turn))
            }
        }
        AnimatedVisibility(open, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(Modifier.padding(start = 22.dp, bottom = 6.dp).clip(RoundedCornerShape(14.dp)).background(CardAlt).padding(10.dp)) {
                Pages(items) { it ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).bouncyClick { openItem(it.obj) }.padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                (it.note ?: if (it.kind == ActivityKind.PAYMENT) "Payment" else "Expense") + (it.withName?.let { w -> " · $w" } ?: ""),
                                style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                happened(it.date, it.timeMs) + if (it.kind == ActivityKind.EXPENSE && it.amount != it.total) " · of ${rupees(it.total)}" else "",
                                style = MaterialTheme.typography.bodySmall, color = Faint, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(rupees(it.amount), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

/**
 * The You tab: my ledger (or, with "simplify debts" on, the fewest payments that involve
 * me), quick links to anyone's ledger, and my statement as a PDF.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun YouTab(
    d: uniffi.dac.GroupDetail,
    simplified: Boolean,
    openItem: (String) -> Unit,
    openMember: (String) -> Unit,
    pay: (String, String, Long?) -> Unit,
) {
    val ctx = LocalContext.current
    val me = d.summary.myName
    val receive = receiveLabel()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val others = d.members.map { it.name }.filter { it != me }
        LedgerView(d.me, d.summary.name, openItem, pay.takeIf { !simplified }) {
            // my own payment comes before the buttons that record other people's
            if (d.summary.isMember && !d.summary.removed && others.isNotEmpty()) BigButton("Record a payment you made") { pay(me, others.singleOrNull() ?: "", null) }
            if (simplified) {
                Panel {
                    FitText("Simplified payments", MaterialTheme.typography.headlineSmall, Ink)
                    Text("The fewest payments that settle the whole group. Turn off in ⋮ → Advanced.", style = MaterialTheme.typography.bodySmall, color = Muted)
                    Spacer(Modifier.height(10.dp))
                    val mine = d.suggestions.filter { it.from == me || it.to == me }
                    if (mine.isEmpty()) Text("Nothing for you to pay or receive.", color = Muted)
                    mine.forEach { s ->
                        val iPay = s.from == me
                        val other = if (iPay) s.to else s.from
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CardAlt).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Avatar(other, 40.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Name(other, MaterialTheme.typography.titleSmall)
                                    Text(if (iPay) "you pay them" else "pays you", style = MaterialTheme.typography.labelSmall, color = Muted, maxLines = 1)
                                }
                                Spacer(Modifier.width(8.dp))
                                Box(Modifier.widthIn(max = 140.dp)) { FitText(rupees(s.amount), MaterialTheme.typography.titleLarge.copy(fontFamily = Display), if (iPay) Owes else Owed, end = true) }
                            }
                            androidx.compose.foundation.layout.FlowRow(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (!iPay && receive != null) SmallAction(receive, Brand) { pay(other, me, s.amount) }
                                if (iPay) SmallAction("Pay", Owes) { pay(me, other, s.amount) }
                                else SmallAction(OnTheirBehalf, Owed, filled = false) { pay(other, me, s.amount) }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
        Panel {
            Text("Anyone's ledger", style = MaterialTheme.typography.titleMedium)
            Text("Who they owe, who owes them, and the items behind it.", style = MaterialTheme.typography.bodySmall, color = Muted)
            Spacer(Modifier.height(10.dp))
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                d.members.forEach { m -> PersonChip(m.name, if (m.isMe) "You" else m.name, false) { openMember(m.name) } }
            }
        }
        StatementButton("Share my statement (PDF)", d.me, d)
    }
}

/** Makes [l]'s statement and opens the share sheet. Made in the background: a long one takes a while. */
@Composable
fun StatementButton(label: String, l: PersonLedger, d: GroupDetail) {
    val ctx = LocalContext.current
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var making by remember { mutableStateOf(false) }
    GhostButton(if (making) "Making the statement…" else label) {
        if (making) return@GhostButton
        making = true
        scope.launch {
            val made = withContext(Dispatchers.IO) { runCatching { writeStatement(ctx, l, d.summary.name, d.summary.currency) } }
            making = false
            made.mapCatching { shareStatement(ctx, it, l, d.summary.name) }
                .onFailure { haptics.reject(); snack.showSnackbar("Couldn't make the statement. Is the phone's storage full?") }
        }
    }
}
