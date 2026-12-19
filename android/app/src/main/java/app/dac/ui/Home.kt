package app.dac.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uniffi.dac.Activity
import uniffi.dac.ActivityKind
import uniffi.dac.GroupDetail
import uniffi.dac.GroupSummary
import uniffi.dac.Ledger
import uniffi.dac.SyncStatus
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

// =======================================================================================
// What the home screen says about each group beyond its balance: the last thing that
// happened, how much has been paid back, and who you'd settle with next.
// =======================================================================================

class Glance(
    /** The newest expense or payment that still counts. */
    val latest: Activity?,
    /** Share of the group's debt already paid back; null when there has been none. */
    val settled: Float?,
    /** Someone else in the group has the app, so being synced (or not) means something. */
    val hasPhones: Boolean,
    /** Who I'd pay, and who'd pay me, as the group itself shows it (simplified or not). */
    val owe: List<Pair<String, Long>>,
    val owed: List<Pair<String, Long>>,
    /** How much has been paid between me and each person so far, either way. */
    val paid: Map<String, Long> = emptyMap(),
) {
    /** You owe someone here, or someone owes you. Both at once can leave your balance at zero. */
    val open get() = owe.isNotEmpty() || owed.isNotEmpty()
}

/** Is anything left to pay or collect in [g]? A balance of zero alone doesn't say so. */
fun isOpen(g: GroupSummary, k: Glance?) = g.myNet != 0L || k?.open == true

/** What you're still to pay and to collect in [g], person by person. Collect minus pay is always your balance. */
fun sidesOf(g: GroupSummary, k: Glance?): Pair<Long, Long> =
    if (k != null && k.owed.sumOf { it.second } - k.owe.sumOf { it.second } == g.myNet) k.owe.sumOf { it.second } to k.owed.sumOf { it.second }
    else maxOf(-g.myNet, 0L) to maxOf(g.myNet, 0L)

fun glanceOf(d: GroupDetail, simplified: Boolean): Glance {
    val me = d.summary.myName
    val money = d.activity.filter { (it.kind == ActivityKind.EXPENSE || it.kind == ActivityKind.PAYMENT) && !it.voided && !it.conflicted }
    val outstanding = d.members.filter { it.net > 0 }.sumOf { it.net }
    val now = d.ghosts.mapNotNull { g -> g.assignedTo?.let { g.name to it } }.toMap()   // (someone handed over, as who they are today)
    val paid = HashMap<String, Long>()
    money.filter { it.kind == ActivityKind.PAYMENT }.forEach { p ->
        val from = p.paidBy.firstOrNull()?.name?.let { now[it] ?: it } ?: return@forEach
        val to = p.owedBy.firstOrNull()?.name?.let { now[it] ?: it } ?: return@forEach
        if (from == me && to != me) paid.merge(to, p.total, Long::plus) else if (to == me && from != me) paid.merge(from, p.total, Long::plus)
    }
    return Glance(
        latest = money.maxByOrNull { it.timeMs },
        settled = settledFraction(money.filter { it.kind == ActivityKind.PAYMENT }.sumOf { it.total }, outstanding),
        hasPhones = d.peers.any { it.status != SyncStatus.ME },
        owe = if (simplified) d.suggestions.filter { it.from == me }.map { it.to to it.amount } else d.me.iOwe.map { it.name to it.amount },
        owed = if (simplified) d.suggestions.filter { it.to == me }.map { it.from to it.amount } else d.me.owedToMe.map { it.name to it.amount },
        paid = paid,
    )
}

/** "Dinner · ₹6,840.00", "Vik paid you ₹2,000.00", or that nothing has happened yet. */
fun latestLine(a: Activity?, me: String, currency: String): String {
    if (a == null) return "No expenses yet"
    val sum = rupees(a.total, currency)
    if (a.kind != ActivityKind.PAYMENT) return "${a.note?.replace('\n', ' ') ?: "Expense"} · $sum"
    val from = a.paidBy.firstOrNull()?.name ?: ""
    val to = a.owedBy.firstOrNull()?.name ?: ""
    return "${if (from == me) "You" else from} paid ${if (to == me) "you" else to} $sum"
}

/** One thing to do next: settle with someone ([person] set), or look at a group ([ask] set). */
class Move(val gid: String, val group: String, val currency: String, val person: String?, val net: Long, val ask: String?) {
    val key get() = "$gid/${person ?: ask}"
}

/**
 * Of the lines on the slip, the ones a payment has just settled: nothing is left between you
 * there, and more has been paid between you than when the line was printed. (A line can also go
 * because an expense was changed or deleted: that isn't "paid".)
 */
fun paidOff(lines: List<Move>, had: Map<String, Glance>, now: Map<String, Glance>): List<Move> = lines.filter { m ->
    val person = m.person ?: return@filter false
    val k = now[m.gid] ?: return@filter false
    k.owe.none { it.first == person } && k.owed.none { it.first == person } && (k.paid[person] ?: 0L) > (had[m.gid]?.paid?.get(person) ?: 0L)
}

/** The slip as it's shown. A line that's been paid is stamped first, and only then leaves. */
@Stable
class Slip(first: List<Move>, private var seen: Map<String, Glance>) {
    var lines by mutableStateOf(first)
        private set
    /** Keys of the lines being stamped, and of the ones on their way out. */
    var stamped by mutableStateOf(emptySet<String>())
        private set
    var leaving by mutableStateOf(emptySet<String>())
        private set

    suspend fun follow(next: List<Move>, glances: Map<String, Glance>) {
        val paid = paidOff(lines.take(SlipRows + 1), seen, glances)
        seen = glances
        if (paid.isNotEmpty()) {
            // what's new everywhere else, with the paid lines still where they were
            val held = next.toMutableList()
            paid.forEach { m -> held.add(lines.indexOf(m).coerceAtMost(held.size), m) }
            lines = held
            val keys = paid.map { it.key }.toSet()
            delay(480)              // (coming back here slides in first)
            stamped = keys
            delay(1150)
            leaving = keys
            delay(420)
        }
        lines = next
        stamped = emptySet()
        leaving = emptySet()
    }
}

/**
 * What to do next across groups: things waiting on you first, then what you owe, then what
 * you're owed, the largest first and your own currency before the others.
 */
fun movesOf(groups: List<GroupSummary>, glances: Map<String, Glance>, currency: String): List<Move> {
    val asks = groups.flatMap { g ->
        listOfNotNull(
            if (g.pendingJoins > 0u) Move(g.id, g.name, g.currency, null, 0, "${g.pendingJoins} waiting to join") else null,
            if (g.conflicts > 0u) Move(g.id, g.name, g.currency, null, 0, "${g.conflicts} to review") else null,
        )
    }
    val money = groups.flatMap { g ->
        val k = glances[g.id] ?: return@flatMap emptyList()
        k.owe.map { (n, a) -> Move(g.id, g.name, g.currency, n, -a, null) } + k.owed.map { (n, a) -> Move(g.id, g.name, g.currency, n, a, null) }
    }
    return (asks + money.sortedWith(compareBy<Move> { it.net > 0 }.thenBy { it.currency != currency }.thenByDescending { abs(it.net) })).take(8)
}

/** Everything the home screen shows, read together so it arrives in one piece. */
class HomeData(val groups: List<GroupSummary>, val glances: Map<String, Glance>)

/**
 * A group's summary changes whenever anything in the group does, so it says when to look again.
 * When it last synced is left out: that moves every few seconds beside another phone.
 */
private val glanceCache = ConcurrentHashMap<String, Triple<GroupSummary, Boolean, Glance>>()

fun readHome(l: Ledger, simplified: (String) -> Boolean): HomeData {
    val groups = l.groups()
    val glances = HashMap<String, Glance>()
    for (summary in groups) {
        val g = summary.copy(lastSyncMs = 0, lastSyncWith = null)
        val simple = simplified(g.id)
        val had = glanceCache[g.id]
        glances[g.id] = if (had != null && had.first == g && had.second == simple) had.third
        else {
            val made = runCatching { glanceOf(l.detail(g.id), simple) }.getOrNull() ?: continue
            glanceCache[g.id] = Triple(g, simple, made)
            made
        }
    }
    return HomeData(groups, glances)
}

// =======================================================================================
// The pieces
// =======================================================================================

/** A section's title, with a quiet word on the right. */
@Composable
fun SectionHead(title: String, meta: String? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 14.dp), verticalAlignment = Alignment.Bottom) {
        Text(title, style = MaterialTheme.typography.headlineMedium, color = Ink, maxLines = 1, modifier = Modifier.weight(1f))
        if (meta != null) Text(meta, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1, modifier = Modifier.padding(bottom = 4.dp))
    }
}

/** A dot with a ring going out from it: something is live. */
@Composable
fun PingDot(color: Color) {
    val t by rememberDrift(1_800)
    Box(
        Modifier.size(18.dp).drawBehind {
            drawCircle(color.copy(alpha = 0.45f * (1f - t)), size.minDimension / 2 * (0.4f + 0.6f * t))
            drawCircle(color, 4.dp.toPx())
        },
    )
}

/** Paper torn off along its bottom edge. */
object TornPaper : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = with(density) { 6.dp.toPx() }
        val deep = with(density) { 5.dp.toPx() }
        val n = (size.width / with(density) { 11.dp.toPx() }).roundToInt().coerceAtLeast(1)
        val step = size.width / n
        return Outline.Generic(
            Path().apply {
                moveTo(0f, r)
                quadraticTo(0f, 0f, r, 0f)
                lineTo(size.width - r, 0f)
                quadraticTo(size.width, 0f, size.width, r)
                lineTo(size.width, size.height - deep)
                for (i in 0 until n) {
                    val x = size.width - i * step
                    lineTo(x - step / 2, size.height)
                    lineTo(x - step, size.height - deep)
                }
                close()
            },
        )
    }
}

internal const val SlipRows = 3

/**
 * The next things to do, printed on a slip torn off a till roll: who to pay or collect from,
 * where, and how much. The first three; the rest are a tap away.
 */
@Composable
fun NextSlip(slip: Slip, openMember: (String, String) -> Unit, open: (String) -> Unit) {
    var all by rememberSaveable { mutableStateOf(false) }
    val moves = slip.lines
    // (as one leaves, the next takes its place in the same moment)
    val staying = moves.filter { it.key !in slip.leaving }
    val most = if (all || staying.size <= SlipRows + 1) staying.size else SlipRows
    val shown = staying.take(most).map { it.key }
    val rule = lerp(Line, Muted, 0.35f)
    val dark = Palette.dark
    val lit = Color.White.copy(alpha = if (dark) 0.16f else 0.9f)
    Column(
        Modifier.fillMaxWidth().drawWithCache {
            val path = (TornPaper.createOutline(size, layoutDirection, this) as Outline.Generic).path
            onDrawBehind { translate(0f, 1.5.dp.toPx()) { contactShadow(path, if (dark) 1.4f else 0.6f) } }
        }.clip(TornPaper).background(Card).drawWithCache {
            val path = (TornPaper.createOutline(size, layoutDirection, this) as Outline.Generic).path
            onDrawBehind { grain(); edgeLight(path, lit, reach = 24.dp) }
        }.padding(top = 10.dp, bottom = 7.dp),
    ) {
        PrintLine("TO SETTLE", "AMOUNT", Modifier.padding(bottom = 7.dp))
        moves.forEach { m ->
            key(m.key) {
                AnimatedVisibility(
                    m.key in shown,
                    enter = expandVertically(spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
                    exit = shrinkVertically(tween(320, easing = FastOutSlowInEasing)) + fadeOut(tween(180)),
                ) {
                    Column {
                        Dashes(rule)
                        SlipRow(m, stamped = m.key in slip.stamped) { if (m.person != null) openMember(m.gid, m.person) else open(m.gid) }
                    }
                }
            }
        }
        Dashes(rule)
        if (staying.size > SlipRows + 1) Row(
            Modifier.fillMaxWidth().bouncyClick { all = !all }.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (all) "SHOW LESS" else "${staying.size - most} MORE", style = SmallPrint.copy(fontWeight = FontWeight.SemiBold), color = Brand, modifier = Modifier.weight(1f))
            Text(if (all) "\u2212" else "+", style = printed(16), color = Brand)
        }
        PrintLine(if (staying.size == 1) "1 LINE" else "${staying.size} LINES", PhoneClock.today.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())).uppercase(), Modifier.padding(top = if (staying.size > SlipRows + 1) 0.dp else 9.dp, bottom = 9.dp))
    }
}

/** A line of small print, with something at each end. */
@Composable
private fun PrintLine(left: String, right: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        Text(left, style = SmallPrint, color = Muted, maxLines = 1, modifier = Modifier.weight(1f))
        Text(right, style = SmallPrint, color = Muted, maxLines = 1)
    }
}

@Composable
private fun Dashes(color: Color) = Box(
    Modifier.fillMaxWidth().height(1.dp).padding(horizontal = 18.dp).drawBehind {
        drawLine(color, Offset(0f, 0f), Offset(size.width, 0f), 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())))
    },
)

@Composable
private fun SlipRow(m: Move, stamped: Boolean, onClick: () -> Unit) {
    // the slip takes the knock as the stamp comes down on it
    val knock = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val figure by animateFloatAsState(if (stamped) 0.3f else 1f, tween(260, delayMillis = if (stamped) 120 else 0), label = "figure")
    Box(Modifier.fillMaxWidth().graphicsLayer { translationY = 3.dp.toPx() * knock.value }) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).bouncyClick(enabled = !stamped, onClick = onClick).padding(horizontal = 18.dp, vertical = 9.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(Modifier.weight(1f)) {
                // what the line is and where, in small print; who it's with is what you read
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = if (m.person == null) Warn else Ink, fontWeight = FontWeight.SemiBold)) { append(if (m.person == null) "LOOK AT" else if (m.net < 0) "PAY" else "COLLECT") }
                        append("  " + m.group)
                    },
                    style = SmallPrint, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(m.person ?: m.ask.orEmpty(), style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(12.dp))
            if (m.person != null) FitAmount(rupeesAbs(m.net, m.currency), printed(17), balanceColor(m.net), max = 170.dp, Modifier.graphicsLayer { alpha = figure })
            else Text("OPEN", style = SmallPrint.copy(fontWeight = FontWeight.SemiBold), color = Warn, modifier = Modifier.padding(bottom = 3.dp))
        }
        if (stamped) InkStamp("PAID", Owed, Modifier.align(Alignment.CenterEnd).padding(end = 34.dp)) {
            scope.launch { knock.snapTo(1f); knock.animateTo(0f, spring(dampingRatio = 0.35f, stiffness = 700f)) }
        }
    }
}
