package app.dac.receipts

import kotlin.math.abs

/*
 * Working a bill out from its sums.
 *
 * The words on a bill say what each line probably is, but every till has words of its own: where
 * most print "Grand Total", one pizza chain prints "UN-PAID  648.64". The arithmetic is the same
 * on all of them. What was bought comes to the subtotal, the tax brings that to the total, and a
 * line worth as much as everything above it isn't one more thing bought.
 *
 * So each priced row is tried as each thing it could be, starting from what its words say, and
 * every way down the bill is scored: going against the words costs something, and a printed sum
 * that comes out right is worth more ([Say]). The cheapest way down is the bill. Only the best few
 * hundred part-readings are kept at each row, so it takes a phone no time to speak of.
 */

/** What a priced row is by its words. [ASIDE] and [LOOSE] are rows the words pass over. */
enum class What { ITEM, ADDED, SUM, PAID, CHANGE, ASIDE, LOOSE }

/**
 * A priced row, in the order printed. [hint]: its words have something of a sum's about them, though none the reader knows. [thing]: they name something bought.
 * [outside]: it stands where the bill keeps no list of things bought (above the heading of its columns).
 */
data class Entry(val what: What, val row: Int, val amount: Long, val label: Int = 0, val item: ReadItem? = null, val adj: Adjustment? = null, val sum: PrintedSum? = null, val hint: Boolean = false, val thing: Boolean = false, val outside: Boolean = false)

/**
 * Money off that no line of the bill says: its subtotal is [amount] less than what's above it.
 * [percent] when it's a round percentage of that; [free] when it's what one of the lines cost.
 * [sure] when nothing else explains it as well (a price misread would hardly come to just that).
 */
data class Offer(val amount: Long, val percent: Int? = null, val free: String? = null, val sure: Boolean = false)

/**
 * What a step down the bill says about the reading, and what that costs: how unlikely it is, over
 * a step that says nothing. Fitted to some 5,000 bills whose totals are known.
 */
internal enum class Say(val cost: Float) {
    // something bought: unlike the other lines; worth all those above it
    ODD(0.5f), ALL(0f),
    // ...from outside the list of things bought: as much as leaving out one inside it
    OUTSIDE(3.4f),
    // ...and so left out, which says nothing against the reading
    LEFT_OUTSIDE(0f),
    // ...at the row's other amount; with its point lost; not counted at all; really money off
    ALT(1.9f), POINT(3.3f), OUT(3.4f), OUT_ODD(2.8f), ITEM_OFF(3f),
    // ...really a sum: no name to it; unlike the other lines; only one line above it; otherwise; its words hint at it; they name something bought; it gives a quantity or a rate
    BARE_SUM(0.3f), ODD_SUM(0.6f), ONE_SUM(3.6f), ITEM_SUM(1f), HINT(-1f), THING(2.4f), COUNTED(2.7f),
    // tax in the prices already; the same when the bill says so; some of it left out; other lines left out; turned round; really a sum
    TAXED(0.4f), TAX_SAID(0.3f), TAX_PART(2f), OFF_OUT(1.6f), ROUND_OUT(0.6f), TIP_OUT(0.8f), CHARGE_OUT(2.8f), CHARGE_OFF(2.3f), ROUND_TURNED(0.5f), ADDED_SUM(0.4f),
    // a printed sum comes out right: of one line; of two; of more; but for some paise; but for the rounding of big numbers; said again, or by a line with no label the reader knows
    ONE(-0.5f), TWO(-1.2f), MORE(-2.4f), PAISE(2.7f), ROUGH(1.5f), AGAIN(-1.6f), AGAIN_ODD(-1.2f), ALT_SUM(0.7f), SECTION(-1f), TAX_UNDER(-1.6f),
    // ...it doesn't: an offer no line says; money missing; one digit of one price, or of the sum; lines not read (some, or most of the bill)
    OFFER(0.2f), LESS(4f), DIGIT(3.7f), MISREAD(3.1f), SHORT(3.1f), SHORT_FAR(4.9f),
    // ...passed over, by its label, when it's less than what's above it or more; the last one printed; a charge under a sum's label; the change under one
    SUM_OUT0(0.9f), SUM_OUT1(2.9f), SUM_OUT2(4.1f), SUM_OVER0(1.2f), SUM_OVER1(2.3f), SUM_OVER2(4.4f), LAST_OUT(1.3f), SUM_ADDED(4f), CHANGE_SUM(-0.9f),
    // that's the bill: by the label of the sum; with none the reader knows; with its figure not read
    CLOSE0(3.3f), CLOSE1(0f), CLOSE2(0.4f), CLOSE_ODD(0f), UNREAD(1.1f),
    // what was paid comes to it; the same when a total above said so; what was paid less the change doesn't
    PAID_SUM(0.7f), PAID_AFTER(2.2f), OWED_OUT(2f),
    // rows the words passed over, taken after all
    ASIDE_ITEM(1.6f), ASIDE_SUM(1.1f),
    // after the total: the same again; more, or less, by label, and that a better one; paid; bought; charged; money off; the rest
    AFTER_SAME(-0.8f), AFTER_MORE0(1f), AFTER_MORE1(1.8f), AFTER_MORE2(4.3f), AFTER_LESS0(0.6f), AFTER_LESS1(1.5f), AFTER_LESS2(1.3f), AFTER_BETTER(0.7f), AFTER_PAID(-2.4f), AFTER_ITEM(1.4f), AFTER_CHARGE(1.2f), AFTER_OFF(0.3f), AFTER_ELSE(1.3f),
    // at the end: no printed total was reached; more was added after the last one
    UNPRINTED(6f), OPEN(5.7f),
}

/** The costs, by [Say]. */
internal val costs = FloatArray(Say.entries.size) { Say.entries[it].cost }

/** All a step says: up to eight of [Say], a byte each. */
@JvmInline internal value class Says(private val packed: Long) {
    operator fun plus(s: Say?) = if (s == null) this else Says(packed shl 8 or (s.ordinal + 1L))
    operator fun contains(s: Say): Boolean = list().any { it == s }
    fun list(): List<Say> = generateSequence(packed) { it ushr 8 }.takeWhile { it != 0L }.map { Say.entries[(it and 255).toInt() - 1] }.toList()
    val cost: Float get() {
        var c = 0f; var x = packed
        while (x != 0L) { c += costs[(x and 255).toInt() - 1]; x = x ushr 8 }
        return c
    }
}
private val nothing = Says(0L)
private fun say(vararg s: Say?) = s.fold(nothing) { a, b -> a + b }

/** What a row was taken for on one way down the bill. */
internal enum class Took { START, ITEM, ALT, POINT, LEFT, ADDED, FLIPPED, SUM, MISREAD, AFTER }

private const val NONE = Long.MIN_VALUE

/**
 * One way down the bill, so far. [sum]: what it comes to. [last]: the latest printed sum it
 * agreed with, and [said] that one's label. [since]: how much was added after that (up to 3, for
 * how much an agreement says). [tax]: not seen (0), added (1), or in the prices already (2).
 * [base]: where the section began. [due]: after the total, what's left to pay of it, and whether
 * it's less for money [off].
 */
internal class Way(
    val cost: Float, val sum: Long, val last: Long = NONE, val said: Int = 0, val since: Int = 0, val closed: Boolean = false, val due: Long = 0, val off: Boolean = false, val tax: Int = 0, val base: Long = 0,
    val goods: Long = 0, val count: Int = 0, val offer: Offer? = null, val short: Boolean = false, val proofs: Int = 0,
    val prev: Way? = null, val entry: Entry? = null, val took: Took = Took.START, val says: Says = nothing,
) {
    fun then(entry: Entry, took: Took, says: Says, sum: Long = this.sum, last: Long = this.last, said: Int = this.said, since: Int = this.since, closed: Boolean = this.closed, due: Long = this.due, off: Boolean = this.off, tax: Int = this.tax,
             base: Long = this.base, goods: Long = this.goods, count: Int = this.count, offer: Offer? = this.offer, short: Boolean = this.short, proofs: Int = this.proofs) =
        Way(cost + says.cost, sum, last, said, since, closed, due, off, tax, base, goods, count, offer, short, proofs, this, entry, took, says)

    /** What the bill comes to this way, and whether it's a figure printed on it. */
    val printed: Boolean get() = since == 0 && last != NONE
    val total: Long get() = if (printed) last else sum
    fun steps(): List<Way> = generateSequence(this) { it.prev }.toList().asReversed().drop(1)
    /** Two ways at the same place: only the cheaper is worth following. */
    val place: Place get() = Place(sum, last, base, due, offer?.amount ?: 0L, since or (tax shl 2) or (said shl 4) or (minOf(count, 3) shl 6) or (if (closed) 256 else 0) or (if (short) 512 else 0) or (if (off) 1024 else 0))
}

internal data class Place(val sum: Long, val last: Long, val base: Long, val due: Long, val offer: Long, val rest: Int)

/** A bill worked out: the receipt with every row in its place, and how well its sums bear that out. */
internal class Worked(val raw: RawReceipt, val total: Long, val printed: Boolean, val cost: Float, val proofs: Int, val way: Way)

private const val KEEP = 400

private fun near(a: Long, b: Long) = abs(a - b) <= 100
private fun exact(a: Long, b: Long) = abs(a - b) <= 2
/** Rounded the way bills in big numbers are, to the nearest hundred or five ("680,339" to "680,500"). */
private fun rough(a: Long, b: Long) = b >= 1_000_000 && b % 5000 == 0L && abs(a - b) * 1000 <= b

private val offers = listOf(5, 10, 12, 15, 18, 20, 25, 30, 33, 35, 40, 45, 50, 55, 60, 65, 70, 75, 80)

/** The offer that takes [w] down to the printed [v], if it could be one. */
private fun offerAt(w: Way, v: Long): Offer? {
    val gap = w.sum - v
    if (gap <= 100 || v * 5 < w.sum) return null
    // (an offer is on what was bought, or on all of it with what's been added)
    val percent = offers.firstOrNull { p -> listOf(w.goods, w.sum).any { base -> base > 0 && abs(gap - (base * p + 50) / 100) <= 1 } }
    val bought = w.steps().filter { it.took == Took.ITEM }.mapNotNull { it.entry?.item }
    // the cheaper of two free
    val free = if (percent == null && bought.size >= 2) bought.singleOrNull { it.amount == gap && it.name.count { c -> c.isLetter() } >= 3 }?.name else null
    // a misread digit in one price could come to it too, unless there are paise in it
    val clear = bought.isNotEmpty() && bought.all { it.confidence >= 0.9f }
    return Offer(gap, percent, free, sure = clear && (percent != null || free != null) && (gap % 100 != 0L || bought.none { it.amount > gap && oneDigitApart(it.amount, it.amount - gap) }))
}

/** The ways on from [w] with the row [e]. [under]: the tax printed under it. [lone]: unlike the other items, it gives no quantity or rate. [final]: no sum is printed after it. */
private fun next(w: Way, e: Entry, raw: RawReceipt, owed: Set<Long>, under: Long, lone: Boolean, final: Boolean): List<Way> {
    val v = e.amount
    val out = ArrayList<Way>(8)
    val more = minOf(3, w.since + 1)

    /** For a bill of [bill], [v] under a sum's label is what came back ("Charge Due  34.10"), or what was handed over ("Total paid  50.00"). */
    fun change(v: Long, bill: Long) = raw.paid.any { p -> p > v && near(p - v, bill) } || raw.change.any { c -> c in 1 until v && near(v - c, bill) }

    // nothing added, nothing said ("Discount 0.00")
    if (v == 0L && e.what == What.ADDED) { out += w.then(e, Took.LEFT, nothing); return out }
    fun byLabel(label: Int, vararg s: Say) = s[label]

    if (w.closed) {
        // the bill is settled; what's printed after it is a recap, how it was paid, or a kind word
        // (what's left to pay, when that's because some was paid: "Total 1,109 / RazorPay 853 / Due 256")
        val part = w.due != w.total && near(v, w.due)
        fun paid(v: Long) = if (v in 1 until w.due) w.due - v else w.due
        out += when (e.what) {
            What.SUM -> w.then(e, Took.AFTER, when {
                v == 0L -> nothing
                near(v, w.total) || part && !w.off -> say(Say.AFTER_SAME)
                change(v, w.total) -> say(Say.CHANGE_SUM)
                else -> say(if (v > w.total) byLabel(e.label, Say.AFTER_MORE0, Say.AFTER_MORE1, Say.AFTER_MORE2) else byLabel(e.label, Say.AFTER_LESS0, Say.AFTER_LESS1, Say.AFTER_LESS2), if (e.label > w.said) Say.AFTER_BETTER else null)
            })
            // (with money off after the total, what was paid bears out either)
            What.PAID -> if (near(v, w.total) || part) w.then(e, Took.AFTER, if (part && w.off) nothing else say(Say.AFTER_PAID)) else w.then(e, Took.AFTER, nothing, due = paid(v))
            What.CHANGE -> w.then(e, Took.AFTER, when {
                owed.any { near(it, w.total) || !w.off && near(it, w.due) } -> say(Say.AFTER_PAID)
                owed.isEmpty() || owed.any { near(it, w.due) } -> nothing
                else -> say(Say.OWED_OUT)
            })
            What.ITEM -> w.then(e, Took.AFTER, say(Say.AFTER_ITEM), due = paid(v))
            What.ADDED -> when (e.adj!!.kind) {
                Kind.DISCOUNT -> w.then(e, Took.AFTER, say(Say.AFTER_OFF), due = paid(-v), off = true)
                Kind.CHARGE -> w.then(e, Took.AFTER, say(Say.AFTER_CHARGE))
                else -> w.then(e, Took.AFTER, say(Say.AFTER_ELSE))
            }
            else -> w.then(e, Took.AFTER, nothing)
        }
        return out
    }

    // (a label the reader doesn't know, or none)
    val odd = e.what != What.SUM && e.what != What.PAID && e.what != What.CHANGE
    /** The row prints [value] as what the bill comes to: here, and (by its label) for good. */
    fun sum(says: Says, value: Long, label: Int, offer: Offer? = w.offer, short: Boolean = w.short, tax: Int = w.tax, proofs: Int = w.proofs) {
        out += w.then(e, Took.SUM, says, sum = value, last = value, said = label, since = 0, tax = tax, base = value, offer = offer, short = short, proofs = proofs)
        if (value > 0) out += w.then(e, Took.SUM, says + (if (odd) Say.CLOSE_ODD else byLabel(label, Say.CLOSE0, Say.CLOSE1, Say.CLOSE2)), sum = value, last = value, said = label, since = 0, closed = true, due = value, tax = tax, base = value, offer = offer, short = short, proofs = proofs)
    }
    /** ...and that's what everything above it adds up to. */
    fun agrees(says: Says, value: Long, label: Int) {
        if (w.sum == 0L || value == 0L || value < 0 != w.sum < 0) return
        // the same sum said again (a line of the same price as the one above it isn't, by itself)
        if (w.since == 0 && w.last != NONE) {
            if (if (odd) exact(w.sum, value) else near(w.sum, value)) sum(says + (if (odd) Say.AGAIN_ODD else Say.AGAIN), value, label)
            return
        }
        val rounded = !near(w.sum, value)
        if (rounded && !rough(w.sum, value)) return
        // two things or more adding up to a printed figure is hardly chance; one is no sum at all
        val many = if (w.last != NONE) w.since + 1 else w.since
        sum(says + (if (many < 2) Say.ONE else if (many == 2) Say.TWO else Say.MORE) + (if (rounded) Say.ROUGH else if (exact(w.sum, value)) null else Say.PAISE), value, label, proofs = w.proofs + if (many >= 2) 1 else 0)
    }
    /** ...and it's less than what's above it: an offer the bill doesn't say; or either way, a price with a digit misread, or the sum itself. */
    fun apart(says: Says, value: Long, label: Int) {
        if (w.short || w.offer != null || value <= 100 || w.sum <= 0 || near(w.sum, value) || w.since == 0) return
        val o = offerAt(w, value)
        // (money off needs a reason: a round percentage, or one thing free. A gap nothing explains is
        // more likely a misread price than a discount the bill forgot to print, so it's said, not taken off)
        if (o != null && (o.percent != null || o.free != null)) sum(says + Say.OFFER, value, label, offer = o)
        val gap = w.sum - value
        if (generateSequence(w) { it.prev }.any { it.took == Took.ITEM && oneDigitApart(it.entry!!.amount, it.entry.amount - gap) }) sum(says + Say.DIGIT, value, label, short = true)
        if (!odd && w.since >= 2 && oneDigitApart(w.sum, value)) {
            out += w.then(e, Took.MISREAD, says + Say.MISREAD, last = w.sum, said = label, since = 0, base = w.sum, short = true)
            out += w.then(e, Took.MISREAD, says + Say.MISREAD + byLabel(label, Say.CLOSE0, Say.CLOSE1, Say.CLOSE2), last = w.sum, said = label, since = 0, base = w.sum, short = true, closed = true, due = w.sum)
        }
    }

    when (e.what) {
        What.ITEM -> {
            val it = e.item!!
            val named = it.name != "Item" && it.name.count { c -> c.isLetter() } >= 3
            val sure = named && it.confidence >= 0.7f
            val far = if (e.outside) Say.OUTSIDE else null
            out += w.then(e, Took.ITEM, say(if (lone) Say.ODD else null, if (w.since >= 2 && w.last == NONE && near(v, w.sum)) Say.ALL else null, far), sum = w.sum + v, since = more, goods = w.goods + v, count = w.count + 1)
            it.alt?.let { a -> out += w.then(e, Took.ALT, say(Say.ALT, far), sum = w.sum + a, since = more, goods = w.goods + a, count = w.count + 1) }
            if (v >= 10_000 && v % 100 == 0L) out += w.then(e, Took.POINT, say(Say.POINT, far), sum = w.sum + v / 100, since = more, goods = w.goods + v / 100, count = w.count + 1)
            out += w.then(e, Took.LEFT, say(if (e.outside) Say.LEFT_OUTSIDE else if (sure && !lone) Say.OUT else Say.OUT_ODD))
            if (w.count >= 1) {
                val s = say(if (!named) Say.BARE_SUM else if (lone) Say.ODD_SUM else if (w.count == 1 && w.since == 1) Say.ONE_SUM else Say.ITEM_SUM, if (e.hint) Say.HINT else null, if (e.thing) Say.THING else null, if (it.counted) Say.COUNTED else null)
                agrees(s, v, 0)
                apart(s, v, 0)
            }
            if (w.last != NONE && it.quantity == 1) out += w.then(e, Took.FLIPPED, say(Say.ITEM_OFF), sum = w.sum - v, since = more)
        }
        What.ADDED -> {
            val a = e.adj!!
            when (a.kind) {
                Kind.TAX -> when (w.tax) {
                    0, 1 -> {
                        out += w.then(e, Took.ADDED, nothing, sum = w.sum + v, since = more, tax = 1)
                        out += if (w.tax == 0) w.then(e, Took.LEFT, say(if (raw.taxIncluded) Say.TAX_SAID else Say.TAXED), tax = 2) else w.then(e, Took.LEFT, say(Say.TAX_PART))
                    }
                    else -> out += w.then(e, Took.LEFT, nothing)
                }
                else -> {
                    out += w.then(e, Took.ADDED, nothing, sum = w.sum + v, since = more)
                    out += w.then(e, Took.LEFT, say(when (a.kind) { Kind.DISCOUNT -> Say.OFF_OUT; Kind.ROUND -> Say.ROUND_OUT; Kind.TIP -> Say.TIP_OUT; else -> Say.CHARGE_OUT }))
                    when (a.kind) {
                        Kind.CHARGE -> out += w.then(e, Took.FLIPPED, say(Say.CHARGE_OFF), sum = w.sum - v, since = more)
                        Kind.ROUND -> out += w.then(e, Took.FLIPPED, say(Say.ROUND_TURNED), sum = w.sum - v, since = more)
                        else -> {}
                    }
                }
            }
            // ("AmoCt Inl off Al axes  749.00", read as a tax: the total under a smudged label)
            if (w.since >= 1 && v > 0) agrees(say(Say.ADDED_SUM, if (e.hint) Say.HINT else null), v, 0)
        }
        What.SUM -> {
            // a total whose figure wasn't read ("TOTAL  27b,000"): what it's under comes to it
            if (v == 0L) {
                out += w.then(e, Took.LEFT, nothing)
                if (e.label >= 1 && w.sum > 0) out += w.then(e, Took.LEFT, say(Say.UNREAD), closed = true, due = w.sum)
                return out
            }
            agrees(nothing, v, e.label)
            e.sum?.alt?.let { agrees(say(Say.ALT_SUM), it, e.label) }
            // what this section came to ("Bar total 300" under food at 500), not the bill so far; the next
            // section may begin here, or the same one be summed again ("Total 6% supplies, inc. GST")
            if (w.base != 0L && w.since > 0 && near(w.sum - w.base, v)) {
                out += w.then(e, Took.LEFT, say(Say.SECTION), base = w.sum, since = 1)
                out += w.then(e, Took.LEFT, say(Say.SECTION), since = 1)
            }
            // the tax it includes is printed under it
            if (under > 0 && w.tax != 1 && near(w.sum + under, v)) sum(say(Say.TAX_UNDER), v, e.label, tax = 2, proofs = w.proofs + 1)
            apart(nothing, v, e.label)
            // lines not read, or a charge the bill doesn't itemise
            if (v > w.sum + 100 && !w.short) sum(say(if (v > 3 * w.sum) Say.SHORT_FAR else Say.SHORT), v, e.label, short = true)
            // a tax or a charge whose label slipped a row ("SUBTTL 12,900" under a subtotal of 215,000)
            if (v > 0 && v * 3 <= w.sum) out += w.then(e, Took.ADDED, say(Say.SUM_ADDED), sum = w.sum + v, since = more)
            // (one that says an earlier one again says nothing new)
            val before = generateSequence(w) { it.prev }.any { it.entry?.what == What.SUM && it.entry.amount == v }
            out += w.then(e, Took.LEFT, when {
                before -> nothing
                change(v, w.sum) -> say(Say.CHANGE_SUM)
                else -> say(if (v > w.sum) byLabel(e.label, Say.SUM_OVER0, Say.SUM_OVER1, Say.SUM_OVER2) else byLabel(e.label, Say.SUM_OUT0, Say.SUM_OUT1, Say.SUM_OUT2), if (final) Say.LAST_OUT else null)
            })
        }
        What.PAID, What.CHANGE -> {
            // what was paid; or handed over, less the change: what the bill came to, printed or not
            val t = if (e.what == What.PAID) v else owed.firstOrNull { near(it, w.sum) } ?: owed.singleOrNull()
            if (t != null) {
                val says = say(if (w.last != NONE && w.said >= 1) Say.PAID_AFTER else Say.PAID_SUM)
                if (near(t, w.sum)) agrees(if (w.since == 0) say(Say.PAID_SUM) else says, t, 2)
                // (with the change counted out, it's a total as good as any)
                else if (e.what == What.CHANGE && t > w.sum && !w.short) sum(says + (if (t > 3 * w.sum) Say.SHORT_FAR else Say.SHORT), t, 2, short = true)
            }
            out += w.then(e, Took.LEFT, if (e.what == What.CHANGE && owed.isNotEmpty() && owed.none { near(it, w.sum) }) say(Say.OWED_OUT) else nothing)
        }
        What.ASIDE -> {
            out += w.then(e, Took.LEFT, nothing)
            if (w.last == NONE) out += w.then(e, Took.ITEM, say(Say.ASIDE_ITEM), sum = w.sum + v, since = more, goods = w.goods + v, count = w.count + 1)
            if (w.count >= 1) agrees(say(Say.ASIDE_SUM), v, 0)
        }
        What.LOOSE -> {
            out += w.then(e, Took.LEFT, nothing)
            if (w.since >= 1) agrees(nothing, v, 0)
        }
    }
    return out
}

/** Every way the bill could come out, the cheapest for each total, best first. */
internal fun solve(raw: RawReceipt): List<Worked> {
    val es = raw.entries
    if (es.isEmpty() || es.size > 250 || es.none { it.what == What.ITEM || it.what == What.ASIDE }) return emptyList()
    // what was handed over, less what came back
    val owed = raw.paid.flatMap { p -> raw.change.filter { it in 0 until p }.map { p - it } }.toSet()
    // a row unlike the others: most lines give a quantity or a rate and it has none, so it may be no item at all
    val items = es.filter { it.what == What.ITEM }
    val plain = items.filter { it.item!!.let { i -> !i.counted } }
    val lone = if (items.size >= 2 && plain.size * 2 <= items.size) plain.toSet() else emptySet()
    val lastSum = es.indexOfLast { it.what == What.SUM && it.amount != 0L }
    var ways = listOf(Way(0f, 0))
    es.forEachIndexed { i, e ->
        // tax printed under this sum, before the next one
        val under = if (e.what == What.SUM) es.drop(i + 1).takeWhile { it.what != What.SUM }.filter { it.what == What.ADDED && it.adj!!.kind == Kind.TAX }.sumOf { it.amount } else 0L
        val best = HashMap<Place, Way>()
        for (w in ways) for (n in next(w, e, raw, owed, under, e in lone, i == lastSum)) {
            val at = n.place
            val was = best[at]
            if (was == null || n.cost < was.cost) best[at] = n
        }
        ways = if (best.size <= KEEP) best.values.toList() else best.values.sortedBy { it.cost }.take(KEEP)
    }
    val ends = ways.map { w -> w to w.cost + (if (w.closed || w.printed) 0f else costs[(if (w.last != NONE) Say.OPEN else Say.UNPRINTED).ordinal]) }
    return ends.groupBy { (w, _) -> w.total / 50 to w.printed }.map { (_, g) -> g.minBy { it.second } }.sortedBy { it.second }
        .map { (w, c) -> Worked(placed(raw, w), w.total, w.printed, c, w.proofs, w) }
}

/** [raw] with each row in the place [w] gives it. */
private fun placed(raw: RawReceipt, w: Way): RawReceipt {
    val items = mutableListOf<ReadItem>(); val adj = mutableListOf<Adjustment>(); val sums = mutableListOf<PrintedSum>(); val left = mutableListOf<ReadItem>()
    val mended = mutableListOf<Mended>()
    fun mend(it: ReadItem, amount: Long, sure: Float) = it.copy(amount = amount, alt = null, confidence = minOf(it.confidence, sure)).also { _ -> mended += Mended(it.name, it.amount, amount) }
    val steps = w.steps()
    // (what was handed over less the change, when the reading says it isn't the bill, and no sum the bill prints is it either:
    // "Balance due 17.00 / Cash 20.00 / Change 3.00" settles what was left)
    val owedOut = if (steps.none { Say.OWED_OUT in it.says }) null
        else raw.paid.flatMap { p -> raw.change.filter { it in 0 until p }.map { p - it } }.filter { o -> raw.entries.none { it.what == What.SUM && near(it.amount, o) } }.minByOrNull { abs(it - w.total) }
    val lastSum = steps.indexOfLast { it.took == Took.SUM }
    steps.forEachIndexed { k, s ->
        val e = s.entry!!
        when (s.took) {
            Took.ITEM -> items += e.item!!.copy(after = sums.size)
            Took.ALT -> items += mend(e.item!!, e.item.alt!!, 0.5f).copy(after = sums.size)
            Took.POINT -> items += mend(e.item!!, e.amount / 100, 0.4f).copy(after = sums.size)
            Took.ADDED -> adj += (e.adj ?: Adjustment(Kind.CHARGE, e.amount, row = e.row)).copy(after = sums.size)
            Took.FLIPPED -> adj += (if (e.adj?.kind == Kind.ROUND) e.adj.copy(amount = -e.amount) else Adjustment(Kind.DISCOUNT, -e.amount, row = e.row)).copy(after = sums.size)
            Took.SUM -> {
                if (s.offer != null && s.prev!!.offer == null) adj += Adjustment(Kind.DISCOUNT, -s.offer.amount, sums.size, e.row)
                // (one price with a digit misread: which, when only one could be)
                else if (Say.DIGIT in s.says) {
                    val gap = s.prev!!.sum - s.sum
                    items.indices.filter { oneDigitApart(items[it].amount, items[it].amount - gap) }.singleOrNull()?.let { i -> items[i] = mend(items[i], items[i].amount - gap, 0.4f) }
                }
                // (rounded to the nearest hundred or five)
                else if (Say.ROUGH in s.says) adj += Adjustment(Kind.ROUND, s.sum - s.prev!!.sum, sums.size, e.row)
                // a figure the bill prints twice is one sum
                if (s.sum != sums.lastOrNull()?.amount || s.prev!!.since > 0) sums += PrintedSum(s.sum, if (k == lastSum) maxOf(e.label, 1) else e.label, row = e.row)
                else if (k == lastSum) sums[sums.size - 1] = sums.last().copy(label = maxOf(e.label, 1))
            }
            // (tax the prices have in them already still gets said; so does what's printed after the total;
            // and a tip written under it is on top of it)
            Took.LEFT -> if (e.what == What.ITEM) left += e.item!! else if (e.adj?.kind == Kind.TAX && s.tax == 2 || e.adj?.kind == Kind.TIP && k > lastSum) adj += e.adj!!.copy(after = sums.size)
            // the total misread by a digit: kept as it was read, for [settle] to say so
            Took.MISREAD -> sums += PrintedSum(e.amount, maxOf(e.label, 1), row = e.row)
            Took.AFTER -> if (e.adj != null) adj += e.adj.copy(after = sums.size)
            Took.START -> {}
        }
    }
    return raw.copy(
        items = items, adjustments = adj, sums = sums, subtotals = sums.filter { it.label == 0 }.map { it.amount }, totals = sums.filter { it.label >= 1 }.map { it.amount to (it.label == 2) },
        taxes = emptyList(), charges = emptyList(), discounts = emptyList(), roundOff = 0, aside = emptyList(), entries = emptyList(), offer = w.offer, left = left, mended = mended, owedOut = owedOut,
    )
}

/** What a [Say] means, in plain words. */
private fun plainly(s: Say): String = when (s) {
    Say.ODD -> "unlike the other items, it gives no quantity or rate"
    Say.ALL -> "it's worth all the lines above it"
    Say.OUTSIDE, Say.LEFT_OUTSIDE -> "it stands outside the list of things bought"
    Say.ALT -> "its other reading (quantity times rate) is used"
    Say.POINT -> "its decimal point was lost"
    Say.OUT, Say.OUT_ODD -> "leaving out a line that looks bought"
    Say.ONE, Say.TWO, Say.MORE -> "the lines above it add up to it"
    Say.PAISE, Say.ROUGH -> "the lines above come to it but for rounding"
    Say.OFFER -> "a round-percentage discount no line prints"
    Say.LESS -> "a discount no line prints, and no round percentage"
    Say.DIGIT -> "one price has a digit misread"
    Say.MISREAD -> "the sum has a digit misread"
    Say.SHORT, Say.SHORT_FAR -> "some lines weren't read"
    Say.AGAIN, Say.AGAIN_ODD -> "the same sum printed again"
    Say.TAXED, Say.TAX_SAID -> "the tax is in the prices already"
    Say.PAID_SUM, Say.PAID_AFTER, Say.AFTER_PAID -> "what was paid comes to it"
    Say.CLOSE0, Say.CLOSE1, Say.CLOSE2, Say.CLOSE_ODD -> "that's the bill's total"
    Say.UNPRINTED, Say.OPEN -> "no printed total was reached"
    else -> s.name.lowercase().replace('_', ' ')
}

/**
 * Every priced row of the reading [w], and what was made of it, with its reasons; and for each row
 * read another way by the next-best reading [other], why not that: what it would have cost.
 */
internal fun explain(w: Worked, other: Worked?): List<String> {
    val theirs = other?.way?.steps()?.associateBy { it.entry!!.row } ?: emptyMap()
    return w.way.steps().map { s ->
        val e = s.entry!!
        val why = s.says.list().map(::plainly)
        val line = "row ${e.row} ${e.what.name.lowercase()} ${e.amount}: ${s.took.name.lowercase()}" + (if (why.isEmpty()) "" else " (${why.joinToString("; ")})")
        val o = theirs[e.row]
        if (o == null || o.took == s.took) line
        else line + "  | why not ${o.took.name.lowercase()}? the reading that does comes to ${other!!.total} and costs %.1f more".format(other.cost - w.cost) +
            o.says.list().map(::plainly).let { if (it.isEmpty()) "" else " (${it.joinToString("; ")})" }
    }
}
