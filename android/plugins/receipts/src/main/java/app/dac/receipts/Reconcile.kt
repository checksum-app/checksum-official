package app.dac.receipts

import app.dac.plugin.DraftLine
import app.dac.plugin.ExpenseDraft
import kotlin.math.abs

/*
 * Checking the sums.
 *
 * A receipt checks itself: the items add up to the subtotal, and the subtotal plus tax,
 * charges and tip, less discounts, plus round-off, is the total. Whatever was read is put
 * through that arithmetic. When it balances, the reading is almost certainly right; when
 * it doesn't, the difference says what went wrong (a missed item, a misread price), and
 * the person is told in plain words instead of being handed a confident wrong number.
 *
 * The arithmetic also settles what the words can't. A bill may print several totals (before
 * tax, after tax, rounded): the one the sums lead to, lowest on the page, is the bill. Lines
 * at the end that add up to everything above them are a recap ("Food 1,213 / Drinks 60"), or
 * the total itself with its label lost, not more things bought.
 *
 * Nothing is fudged to make a sum work. The one exception is honest and labelled: when the
 * printed subtotal and total agree with each other but the items fall short, the gap
 * becomes a line called "Not read clearly", so the total is right and the line is obvious.
 */

/** Two amounts that agree, allowing for round-off (up to one rupee/dollar). */
private fun same(a: Long, b: Long) = abs(a - b) <= 100

/** Two amounts written with the same number of digits that differ in exactly one of them. */
internal fun oneDigitApart(a: Long, b: Long): Boolean {
    val x = a.toString(); val y = b.toString()
    return a > 0 && b > 0 && x.length == y.length && x.indices.count { x[it] != y[it] } == 1
}

/** [read] is plausibly [meant] misread: its digits hold all of meant's (a symbol or point lost), or one digit differs. */
internal fun misreadAs(meant: Long, read: Long): Boolean {
    val m = meant.toString()
    return m.length >= 3 && ((read > meant && m in read.toString()) || oneDigitApart(meant, read))
}

/** How sure a reading is, and the draft it makes. */
data class Reading(val draft: ExpenseDraft, val score: Float)

/**
 * Lines that add up to the lines above them: a group's subtotal between groups ("Beverage 64,000"
 * under the drinks), or a recap at the end ("Food 1,213,000 / Drinks 60,000"), or the total
 * read as an item.
 */
private fun withoutRecap(all: List<ReadItem>): List<ReadItem> {
    // within the list: a line equal to the two or more since the last such line
    val items = mutableListOf<ReadItem>()
    var run = 0L; var count = 0
    for (it in all) {
        if (count >= 2 && it.amount == run) { run = 0; count = 0; continue }
        items += it; run += it.amount; count++
    }
    for (k in 1..minOf(4, items.size - 1)) {
        val head = items.dropLast(k)
        if (head.size >= 2 && head.size >= k && items.takeLast(k).sumOf { it.amount } == head.sumOf { it.amount }) return head
    }
    return if (items.size == all.size) all else items
}

/**
 * A bill from its recognised text: laid out in rows, each row told for what it is (by [graph],
 * the bill-structure model, when given; else by the words in it), and the whole checked against
 * its own sums.
 */
fun readBill(lines: List<OcrLine>, engine: String, groupCurrency: String? = null, today: java.time.LocalDate = java.time.LocalDate.now(), graph: GraphModel? = null): Reading {
    // (a bill that writes its decimals with a point reads "2.000" as two, not two thousand)
    decimalPoint.set(pointIsDecimal(lines.map { it.text }))
    try {
        val seen = graph?.let { Seen() }
        val raw = parseReceipt(rowsOf(lines), today, seen)
        val said = if (graph != null && seen != null) graph.read(seen) else null
        return reconcile(if (said != null) graphRaw(raw, said, seen) else raw, engine, groupCurrency)
    } finally { decimalPoint.set(false) }
}

/**
 * Photos picked together that each hold a whole bill on their own: a printed total their own lines
 * come to. Pages of one long bill don't: the bill's total, read across them all, is more than any
 * one page's (a page's "Subtotal" is carried on to the next). So when two or more photos close on
 * their own and the [whole] reading's total isn't more than theirs, they're likely separate bills.
 * [photo] is each line's photo.
 */
fun billsApart(lines: List<OcrLine>, photo: List<Int>, whole: ExpenseDraft, groupCurrency: String? = null, today: java.time.LocalDate = java.time.LocalDate.now(), graph: GraphModel? = null): List<ExpenseDraft> {
    if (photo.distinct().size < 2) return emptyList()
    val apart = lines.indices.groupBy { photo[it] }.values.map { ix -> readBill(ix.map { lines[it] }, whole.engine, groupCurrency, today, graph) }
        .filter { it.agrees() && it.draft.total!! > 0 }.map { it.draft }
    val all = whole.total ?: whole.computed
    return if (apart.size >= 2 && apart.none { all > it.total!! + 100 }) apart else emptyList()
}

/** [read], with a warning first when its photos are [apart] bills rather than pages of one. */
fun warnApart(read: ExpenseDraft, apart: List<ExpenseDraft>, groupCurrency: String? = null): ExpenseDraft {
    if (apart.size < 2) return read
    val indian = (groupCurrency ?: "INR") == "INR"
    val each = apart.joinToString("; ") { d -> listOfNotNull(d.title, show(d.total!!, indian)).joinToString(" ") }
    return read.copy(notes = listOf("These photos look like ${apart.size} different bills ($each), read here as one expense. Check it, or scan each bill on its own.") + read.notes)
}

/** The reading holds together: what was read comes to the total the bill prints. */
private fun Reading.agrees() = draft.total != null && same(draft.total!!, draft.computed) && draft.unread == 0L

/**
 * Checks a receipt against its own sums, taking each row for what its words say; and, when the
 * sums say otherwise, for what they make of it ([solve]).
 */
fun reconcile(raw: RawReceipt, engine: String, groupCurrency: String? = null): Reading {
    val asRead = settle(raw, engine, groupCurrency)
    val ways = solve(raw)
    val best = ways.firstOrNull() ?: return asRead
    val total = asRead.draft.total ?: asRead.draft.computed
    if (same(best.total, total) && asRead.agrees()) return asRead
    val worked = settle(best.raw, engine, groupCurrency)
    if (same(best.total, total)) return if (worked.agrees()) worked else asRead
    // a reading that holds together as it is takes more to overturn
    val mine = ways.firstOrNull { same(it.total, total) }?.cost ?: (best.cost + 3f)
    return if (best.cost + (if (asRead.agrees()) 1f else 0.3f) <= mine) worked else asRead
}

internal fun settle(raw: RawReceipt, engine: String, groupCurrency: String?): Reading {
    // amounts in the notes are grouped the way the group's money is: lakhs for rupees, thousands otherwise
    val indian = (groupCurrency ?: "INR") == "INR"
    val show = { minor: Long -> show(minor, indian) }
    val notes = mutableListOf<String>()
    val tips = raw.tips.sum()
    var score = 0.45f

    // tax, charges, discounts and round-off, with where each was printed (sources that don't
    // say where list them as all coming before the total)
    val printed = raw.adjustments.ifEmpty {
        raw.taxes.map { Adjustment(Kind.TAX, it) } + raw.charges.map { Adjustment(Kind.CHARGE, it) } +
            raw.discounts.map { Adjustment(Kind.DISCOUNT, -abs(it)) } + listOfNotNull(raw.roundOff.takeIf { it != 0L }?.let { Adjustment(Kind.ROUND, it) })
    }
    // a discount the bill comes to without: one as large as the items themselves, misread
    // ("2  60.000  60.000 / TOTAL DISC  -60.000 / TOTAL 60.000"), or one the prices have in them
    // already ("Item discount -5.00", "You saved 45.00")
    val whole = raw.items.sumOf { maxOf(it.amount, 0L) }
    val says = (raw.sums.lastOrNull { it.label >= 1 } ?: raw.sums.lastOrNull())?.amount
    fun comes(with: List<Adjustment>) = listOf(with, with.filter { it.kind != Kind.TAX }).any { a -> same(whole + a.sumOf { it.amount }, says!!) }
    val saved = printed.filter { it.kind == Kind.DISCOUNT }
    val adj = if (says == null || whole <= 0 || comes(printed)) printed
        else (listOf(saved.filter { -it.amount >= whole }) + saved.map { listOf(it) } + listOf(saved)).filter { it.isNotEmpty() }.map { printed - it.toSet() }.firstOrNull(::comes)
            // or one added that the bill takes off, in words of its own ("Gross 4600 / Staff benefit 200 / Net 4400")
            // (exactly, and more than the rupee a bill may round: a small one could agree by chance)
            ?: printed.filter { it.kind == Kind.CHARGE && it.amount >= 500 && raw.sums.any { s -> s.label >= 1 } }.map { c -> printed.map { if (it === c) it.copy(kind = Kind.DISCOUNT, amount = -it.amount) else it } }.firstOrNull(::comes)
            ?: printed
    val hasTax = adj.any { it.kind == Kind.TAX }

    /** Which adjustments lead to the total printed [j]th: those above it; or all, tax printed under it; or none of the tax, when prices include it. */
    fun counted(j: Int, mode: Int): List<Adjustment> = when (mode) {
        0 -> adj.filter { it.after <= j }
        1 -> adj.filter { it.after <= j && it.kind != Kind.TAX }
        else -> adj
    }
    val modes = if (raw.taxIncluded) listOf(1, 0, 2) else listOf(0, 1, 2)

    // Ways the items may have been over-read, most likely first: as read; without a recap at the
    // end; without a line read twice; without one or two stray lines at the end (only ever
    // taken when the bill's own total then agrees).
    val read = raw.items.filter { it.amount > 0 }
    val clean = withoutRecap(read)
    val variants = buildList {
        add(clean)
        if (clean !== read) add(read)
        for (k in 1 until clean.size) if (clean[k].amount == clean[k - 1].amount) add(clean.filterIndexed { i, _ -> i != k })
        for (k in 1..minOf(2, clean.size - 1)) add(clean.dropLast(k))
    }

    // the bottom-most printed sum the arithmetic reaches, for the likeliest reading of the items.
    // A sum can be the bill when it's labelled a total, or when it's the last one printed
    // ("Net Total 467 / CGST / SGST / Gross Amount 490"), whatever its words.
    data class Fit(val items: List<ReadItem>, val j: Int, val mode: Int, val total: Long, val skip: Adjustment? = null, val fix: Long? = null)
    var sums = raw.sums.ifEmpty { raw.subtotals.map { PrintedSum(it, 0) } + raw.totals.map { PrintedSum(it.first, if (it.second) 2 else 1) } }
    val canBeTotal = sums.indices.filter { sums[it].label >= 1 || it == sums.lastIndex }
    // tendered less change: the amount paid, which is the total
    val paidTotals = raw.paid.filter { it > 0 } + raw.paid.flatMap { p -> raw.change.filter { it in 1 until p }.map { p - it } }
    /** The sum printed [j]th, when it's what [sj] (the items above it) and the lines between come to: as printed, or with a decimal point the recogniser lost put back. */
    fun agrees(items: List<ReadItem>, sj: Long, j: Int): Fit? {
        if (sj > 0) for (mode in modes) {
            if (mode == 1 && !hasTax) continue
            val x = sj + tips + counted(j, mode).sumOf { it.amount }
            val hit = sums[j].amount.takeIf { same(x, it) } ?: sums[j].alt?.takeIf { same(x, it) }
            if (hit != null) return Fit(items, j, mode, hit)
        }
        return null
    }
    var fit: Fit? = null
    // a line worth as much as those above it ("Cake 120" under 40 and 80): when the bill's last
    // word counts it, and doesn't agree without it, it's something bought, and there's no need to
    // take it out and then look for another line to put right
    if (clean !== read) canBeTotal.lastOrNull()?.let { j ->
        fun at(items: List<ReadItem>) = items.filter { it.after <= j }.let { above -> agrees(above, above.sumOf { it.amount }, j) }
        if (at(clean) == null) fit = at(read)
    }
    // short of what's printed: a row left out for a word on it, whose price is exactly what's missing,
    // was bought after all (when only one row, or one set of them, comes to that). Before any of the
    // lines that were read is taken for a misreading
    fun settled(items: List<ReadItem>) = canBeTotal.any { j -> items.filter { it.after <= j }.let { above -> agrees(above, above.sumOf { it.amount }, j) } != null } ||
        paidTotals.any { same(items.sumOf { i -> i.amount } + tips + adj.sumOf { a -> a.amount }, it) }
    if (fit == null && raw.aside.isNotEmpty() && !settled(clean) && !settled(read)) putBack@ for (items in listOf(read, clean).distinct()) for (j in canBeTotal.reversed()) for (mode in modes - 2) for (cut in 0..1) {
        if (mode == 1 && !hasTax) continue
        // (the last line may be the sum of them all, once they're all there)
        if (cut == 1 && (items.size < 2 || !same(items.last().amount, sums[j].amount))) continue
        val above = items.dropLast(cut).filter { it.after <= j }
        val short = sums[j].amount - above.sumOf { it.amount } - tips - counted(j, mode).sumOf { it.amount }
        val rows = raw.aside.filter { it.item.after <= j && it.gain <= short + 100 }.takeLast(10)
        if (short <= 0 || rows.isEmpty()) continue
        val set = (1 until (1 shl rows.size)).map { m -> rows.filterIndexed { k, _ -> m shr k and 1 == 1 } }
            .filter { s -> s.count { it.instead != null } <= 1 && same(s.sumOf { it.gain }, short) }.singleOrNull() ?: continue
        val all = above.toMutableList()
        set.asReversed().forEach { all.add(it.at.coerceAtMost(all.size), it.item) }
        fit = Fit(all, j, mode, sums[j].amount, skip = set.firstNotNullOfOrNull { it.instead })
        break@putBack
    }

    if (fit == null) search@ for (items in variants) {
        val s = items.sumOf { it.amount }
        if (s == 0L) continue
        for (j in canBeTotal.reversed()) {
            // a total covers the items printed above it
            val above = items.filter { it.after <= j }
            val sj = above.sumOf { it.amount }
            // more was bought under this total, and a larger grand total stands below it ("Total 0%
            // supplies 17.89" / three more lines / "Total payable 60.24"): it's a section's, so its
            // own lines adding up to it says nothing about the bill
            if (above.size < items.size && sums.drop(j + 1).any { it.label == 2 && it.amount > sums[j].amount + 100 }) continue
            agrees(above, sj, j)?.let { fit = it; break@search }
            // the grand total (or the last sum) is worth more than a total higher up: one line
            // between misread as an adjustment ("...L 6% supplies 32.10") shouldn't hand the bill
            // to a section's total
            if (sj > 0 && (sums[j].label == 2 || j == sums.lastIndex)) {
                val base = counted(j, 0)
                if (base.size in 2..10) base.firstOrNull { x -> same(sj + tips + base.sumOf { it.amount } - x.amount, sums[j].amount) }
                    ?.let { x -> fit = Fit(above, j, 0, sums[j].amount, x); break@search }
                // or one misread ("Gratuity S1224": $12.24 with the $ as a 5 and the point lost),
                // when what the total leaves for it is written in its digits
                if (base.size in 2..10) base.firstNotNullOfOrNull { x ->
                    val r = sums[j].amount - (sj + tips + base.sumOf { it.amount } - x.amount)
                    if (r > 0 && r != x.amount && misreadAs(r, x.amount)) x to r else null
                }?.let { (x, r) -> fit = Fit(above, j, 0, sums[j].amount, x, r); break@search }
            }
        }
        // no total printed (or none reached): what was paid
        if (items === clean || items === read) for (p in paidTotals) {
            if (same(s + tips + adj.sumOf { it.amount }, p)) { fit = Fit(items, sums.size, 0, p); break@search }
        }
        // only the cheapest readings without a printed total's agreement
        if (items === clean && canBeTotal.isEmpty() && paidTotals.isEmpty()) break
    }

    // a subtotal reached, with tax printed under it and the bill's payment the two together
    // ("Subtotal 223.80 / CGST 5.60 / SGST 5.60 / Payment 235.00"): the payment is the total
    fit?.let { f ->
        if (sums.getOrNull(f.j)?.label != 0) return@let
        val rest = adj.filter { it.after > f.j }.sumOf { it.amount }
        if (rest != 0L) paidTotals.firstOrNull { same(f.total + rest, it) }?.let { p -> fit = Fit(f.items, sums.size, 0, p) }
        // or more was paid than that, going by the change: the total wasn't read, and the bill is what was paid
        else if (f.j == sums.lastIndex) raw.paid.flatMap { p -> raw.change.filter { it in 0 until p }.map { p - it } }.singleOrNull()
            ?.takeIf { it > f.total + 100 && it <= f.total * 3 / 2 }?.let { p -> sums = sums + PrintedSum(p, 2); fit = null }
    }
    // The arithmetic stopped part of the way down ("Net total 194" over a service charge that
    // wasn't read) when another total stands under that, and it's what was paid, or it's the grand
    // total and more: the bill is that one, and what's between the two gets said
    fit?.let { f ->
        val settledFor = raw.paid.flatMap { p -> raw.change.filter { it in 0 until p }.map { p - it } }.ifEmpty { raw.paid.filter { it > 0 } }
        if (settledFor.none { same(it, f.total) } && (f.j + 1..sums.lastIndex).any { k ->
                // (what was handed over less the bill is the change, its label smudged: "Changf due 34.10")
                sums[k].label >= 1 && !same(sums[k].amount, f.total) && raw.paid.none { same(it - f.total, sums[k].amount) } && (settledFor.any { same(it, sums[k].amount) } || sums[k].label == 2 && sums[f.j].label < 2 && sums[k].amount > f.total)
            }) fit = null
    }
    // when nothing agrees: the lines as read, as long as the bill comes to that much (a line worth
    // as much as those above it is likelier bought than a sum, then), else without the recap
    val most = sums.maxOfOrNull { it.amount } ?: paidTotals.maxOrNull()
    val likeliest = if (most != null && read.sumOf { it.amount } <= most) read else clean
    var items0 = fit?.items ?: likeliest
    // the total when the sums didn't settle it: what was paid if that's one of the totals, else
    // the strongest label (the grand total sits under the others), else the largest total
    val labelled = sums.indices.filter { sums[it].label >= 1 }
    var j: Int
    var total: Long?
    if (fit != null) { j = fit.j; total = fit.total }
    // none labelled a total, but the last sum printed sits under another and is the largest
    // ("Sub Total 289 / CGST / SGST / Gross Total 312"): that's what the bill comes to
    else if (labelled.isEmpty() && sums.size >= 2 && sums.last().amount > items0.sumOf { it.amount } && sums.last().amount == sums.maxOf { it.amount }) {
        j = sums.lastIndex; total = sums.last().amount
    }
    else if (labelled.isEmpty()) { j = sums.size; total = null }
    else {
        val k = labelled.lastOrNull { i -> paidTotals.any { same(it, sums[i].amount) } }
            ?: labelled.lastOrNull { sums[it].label == 2 }
            ?: labelled.maxBy { sums[it].amount }
        j = k; total = sums[k].amount
        items0 = items0.filter { it.after <= k }
    }
    // "Total 1,109.10 / RazorPay 853.00 / Due 156.10": what's left after part was paid isn't the bill
    if (fit == null && total != null && raw.paid.sum() > 0) {
        val t = total
        sums.indices.lastOrNull { i -> sums[i].label >= 1 && sums[i].amount > t && same(sums[i].amount - raw.paid.sum(), t) }?.let { i ->
            j = i; total = sums[i].amount; items0 = (fit?.items ?: likeliest).filter { it.after <= i }
        }
    }
    // "Total 3322" over "Card Payment 3322.42": the total read with its paise lost
    total?.let { t -> if (t % 100 == 0L && sums.getOrNull(j)?.whole == true) paidTotals.firstOrNull { p -> p % 100 != 0L && p > t && p - t < 100 }?.let { total = it } }
    val mode = fit?.mode ?: if (raw.taxIncluded) 1 else 0
    val use = counted(j, mode).let { u -> fit?.skip?.let { x -> u - x + listOfNotNull(fit.fix?.let { x.copy(amount = it) }) } ?: u }
    fit?.fix?.let { r -> notes += "A line read as ${show(fit.skip!!.amount)}; the total leaves ${show(r)} for it, so that's used: check it against the photo." }
    var tax = use.filter { it.kind == Kind.TAX }.sumOf { it.amount }
    var charges = use.filter { it.kind == Kind.CHARGE }.sumOf { it.amount }
    val discount = -use.filter { it.kind == Kind.DISCOUNT }.sumOf { it.amount }
    val round = use.filter { it.kind == Kind.ROUND }.sumOf { it.amount }
    // a tip counts toward the total it's printed above; one written under the total is on top of it
    val tipsAbove = tips + use.filter { it.kind == Kind.TIP }.sumOf { it.amount }
    val tipsUnder = adj.filter { it.kind == Kind.TIP && it !in use && it != fit?.skip }.sumOf { it.amount }
    if (mode == 1 && hasTax && adj.any { it.kind == Kind.TAX && it.after <= j }) notes += "Prices include tax, so it isn't added twice."
    if (mode == 1) tax = 0

    // The sums didn't agree with the items as read. The bill's own arithmetic can still say which
    // line is wrong: when exactly one way of putting one or two lines right (a decimal point the
    // recogniser lost, "2.00" read as "200"; or a line that isn't a price, "Spicy 3") makes the
    // items come to the printed subtotal (with the bill's total agreeing) or to the total, that's
    // what was printed. Those lines are outlined and the change is said.
    if (fit == null && total != null) {
        // (as printed, or with the tax in the prices already: then it isn't added)
        for (taxed in listOf(tax, 0L).distinct()) {
            val extra = taxed + charges + tipsAbove - discount + round
            val subs = sums.filter { it.label == 0 }.map { it.amount }
            // (and what it was before it was rounded: "Total 177.22 / Rounded 177.20")
            val targets = (subs.filter { same(it + extra, total) } + (total - extra) + sums.filter { it.label >= 1 && same(it.amount, total) }.map { it.amount - extra }).distinct()
            val (fixed, said) = targets.filter { it > 0 }.firstNotNullOfOrNull { t -> repaired(items0, t, indian) } ?: continue
            if (taxed != tax) { tax = 0; notes += "Prices include tax, so it isn't added twice." }
            items0 = fixed
            notes += said
            score -= 0.05f
            break
        }
    }
    val s = items0.sumOf { it.amount }

    // the subtotal that matches the items best (a receipt may print several)
    val printedSubs = sums.filter { it.label == 0 }.map { it.amount }
    val sub = sums.map { it.amount }.minByOrNull { abs(it - s) }?.takeIf { printedSubs.isNotEmpty() || same(it, s) }
    if (sub != null && s > 0 && same(sub, s)) score += 0.15f

    var items = items0
    val computed = s + tax + charges + tipsAbove - discount + round
    when {
        total == null && s == 0L && raw.orderSlip -> {
            notes += "This is a kitchen order ticket: it lists what was ordered but not the prices. Scan the bill instead."
            score = 0f
        }
        total == null && s == 0L -> {
            notes += "Couldn't read any prices. Try again in better light, or type it in."
            score = 0f
        }
        total == null -> notes += "No total printed, so the items' sum is used."
        s == 0L -> {
            notes += "Read the total but not the items, so it's one amount."
            score += 0.1f
        }
        same(computed, total) -> score += 0.35f
        // no tax line read, and the gap to the total is GST at one of its rates on the items
        // ("Sub Total 105.71 … Grand Total 111.00": 5%): it's the tax, not a missed line
        tax == 0L && mode != 1 && total > computed + 100 && gstOn(s, total - computed) != null -> {
            val rate = gstOn(s, total - computed)!!
            notes += "No tax line was read, but the ${show(total - computed)} between the items and the total is $rate% GST on them, so it's counted as tax."
            tax = total - computed
            score += 0.2f
        }
        printedSubs.any { it > s && same(it + (computed - s), total) } -> {
            // the receipt's own subtotal and total agree; some items weren't read
            val printed = printedSubs.first { it > s && same(it + (computed - s), total) }
            items = items + ReadItem("Not read clearly", printed - s, confidence = 0.2f)
            notes += "${show(printed - s)} of items couldn't be read. It's on a line called \"Not read clearly\": rename or split it."
            score += 0.1f
        }
        computed > total && oneDigitApart(computed, total) -> {
            // "195" read as "145": with every line read, one wrong digit is far likelier in the
            // single number than in the lines that agree with each other. (Only when the lines come
            // to more: 200 on a bill of 250 is a line of 50 that wasn't read, not a 0 read as a 5)
            notes += "The total read as ${show(total)}, one digit off the items' ${show(computed)}. Using ${show(computed)}."
            score -= 0.1f
        }
        // every item is there (the bill's own subtotal says so, or the gap is too small to be a
        // dish) and the grand total is more: a charge the bill didn't itemise (a service,
        // packing or processing charge). The total is what was paid, so it's trusted, and the
        // gap goes with the tax and charges, split like them. (Not when it's more than half as much
        // again as the items: no charge is, so there it's something that wasn't read)
        total > computed && s > 0 && (printedSubs.any { same(it, s) } && (total - computed) * 2 <= s || (total - computed) * 10 <= s) -> {
            charges += total - computed
            notes += "The bill comes to ${show(total)}, ${show(total - computed)} more than its items and tax. That's counted as an unlisted charge (service, packing or processing): check it against the photo."
            score += 0.1f
        }
        total > computed -> {
            // lines the camera missed: the bill's total is what was paid, so the gap goes on a
            // line of its own, outlined, rather than the expense coming out short. (Over 1,400
            // public receipts, this never turned a right amount wrong.)
            items = items + ReadItem("Not read clearly", total - computed, confidence = 0.2f)
            notes += "The items read come to ${show(computed)}, the bill to ${show(total)}. The ${show(total - computed)} between is on a line called \"Not read clearly\": check it against the photo."
            score -= 0.15f
        }
        else -> {
            notes += "The items come to ${show(computed)} but the bill says ${show(total)}. A price is likely misread."
            score -= 0.25f
        }
    }
    val sNow = items.sumOf { it.amount }
    if (items.any { it.confidence < 0.6f && it.name != "Not read clearly" }) {
        notes += if (items.size >= 2) "Lines outlined in amber were hard to read." else "This was hard to read: check the amount."
    }
    if (raw.currency != null && groupCurrency != null && raw.currency != groupCurrency) {
        notes += "This bill looks like ${raw.currency}; the group uses $groupCurrency. Amounts aren't converted."
        score -= 0.1f
    }
    score = if (score <= 0f) 0f else (score * 0.75f + raw.ocrConfidence * 0.25f).coerceIn(0f, 1f)

    // what the sums showed that no line says
    raw.left.forEach { notes += "\"${it.name}\" (${show(it.amount)}) isn't counted: the bill's own sums leave it out." }
    raw.owedOut?.let { o -> if (total != null && o != total) notes += "What was handed over less the change comes to ${show(o)}, not the ${show(total)} the bill adds up to: check it against the photo." }
    raw.mended.forEach { notes += "\"${it.name}\" read as ${show(it.read)}; ${show(it.used)} makes the bill's sums come out right, so that's used: check it against the photo." }
    raw.offer?.let { o ->
        notes += when {
            !o.sure -> "The bill's own subtotal is ${show(o.amount)} less than what's above it, and no line says why. That's entered as a discount: check the prices against the photo."
            o.free != null -> "The bill charges nothing for \"${o.free}\" without saying so, so its ${show(o.amount)} is entered as a discount."
            else -> "The bill takes ${o.percent}% off without saying so, so ${show(o.amount)} is entered as a discount."
        }
    }
    if (total != null && tipsUnder > 0) notes += "Includes a tip of ${show(tipsUnder)} written under the total."
    val finalComputed = sNow + tax + charges + tipsAbove + tipsUnder - discount + round
    val billTotal = total?.plus(tipsUnder)
    // within a rupee of the bill: the paise between are the bill's own rounding, so the expense
    // comes to exactly what was paid
    val settle = if (billTotal != null && finalComputed != billTotal && same(finalComputed, billTotal)) billTotal - finalComputed else 0L
    // what's added on top, and what's taken off: a negative round-off is a small discount, and a
    // charge taken back ("Delivery charge -20.00") is one too (the app only adds a tax above
    // zero, so as a tax of -20 it was dropped and the expense came to more than the bill)
    val added = tax + charges + tipsAbove + tipsUnder
    val onTop = maxOf(added, 0L) + maxOf(round + settle, 0L) + maxOf(-discount, 0L)
    var off = maxOf(discount, 0L) + maxOf(-(round + settle), 0L) + maxOf(-added, 0L)
    // a discount as large as everything it's taken from is a misreading (or a free bill, which
    // isn't an expense): left out, and said, rather than bringing the bill to nothing or below
    if (off > 0 && off >= items.sumOf { it.amount } + onTop) {
        notes += "A discount of ${show(off)} was read, as much as the whole bill, so it's left out: check it against the photo."
        off = 0
    }
    return Reading(
        ExpenseDraft(
            title = raw.merchant,
            date = raw.date,
            currency = raw.currency,
            lines = items.map { DraftLine(it.name.ifBlank { "Item" }, it.amount, it.quantity, it.confidence) },
            tax = onTop,
            discount = off,
            // a total of nothing is a misreading (or a free bill): no total, not ₹0
            total = billTotal?.takeIf { it > 0 },
            confidence = score,
            notes = notes,
            engine = engine,
            unread = items.filter { it.name == "Not read clearly" }.sumOf { it.amount },
            assumed = raw.offer?.takeIf { !it.sure && off > 0 }?.amount ?: 0L,
        ),
        score,
    )
}

/**
 * [items] with one or two lines put right so they come to [target]: a lost decimal point taken
 * back out ("200.00" for 2.00), or a line that isn't something bought left out. Only when there's
 * exactly one such way (the fewest changes first): a guess between two is no better than none.
 * Returns the items and what was changed, in words.
 */
internal fun repaired(items: List<ReadItem>, target: Long, indian: Boolean = true): Pair<List<ReadItem>, List<String>>? {
    val sum = items.sumOf { it.amount }
    if (items.size < 2 || items.size > 60 || same(sum, target)) return null
    // what each line could be instead: (index, new amount; 0 is left out). Over the target, a
    // lost point or a line too many; either way, the row's own rate times its quantity
    val options = items.flatMapIndexed { i, it ->
        buildList {
            if (sum > target && it.amount % 100 == 0L && it.amount >= 10_000) add(i to it.amount / 100)
            if (sum > target) add(i to 0L)
            it.alt?.let { a -> add(i to a) }
        }
    }
    if (options.isEmpty()) return null
    fun gain(o: Pair<Int, Long>) = items[o.first].amount - o.second
    val gap = sum - target
    val one = options.filter { gain(it) == gap }
    val pick: List<Pair<Int, Long>> = when {
        one.size == 1 -> one
        one.size > 1 -> return null
        else -> {
            val two = mutableListOf<List<Pair<Int, Long>>>()
            for (a in options.indices) for (b in a + 1 until options.size) {
                val x = options[a]; val y = options[b]
                if (x.first != y.first && gain(x) + gain(y) == gap) two += listOf(x, y)
                if (two.size > 1) return null
            }
            two.singleOrNull() ?: return null
        }
    }
    val show = { minor: Long -> show(minor, indian) }
    val said = mutableListOf<String>()
    val out = items.mapIndexedNotNull { i, it ->
        val o = pick.firstOrNull { p -> p.first == i } ?: return@mapIndexedNotNull it
        if (o.second == 0L) { said += "\"${it.name}\" (${show(it.amount)}) isn't counted: without it the items come to the bill's ${show(target)}."; null }
        else { said += "\"${it.name}\" read as ${show(it.amount)}; ${show(o.second)} makes the items come to the bill's ${show(target)}."; it.copy(amount = o.second, alt = null, confidence = minOf(it.confidence, 0.4f)) }
    }
    return out to said + "Check those lines against the photo."
}

/** The GST rate (5, 12, 18 or 28%) that [gap] is on [items], to the rupee the total is rounded to; null if none. */
private fun gstOn(items: Long, gap: Long): Int? = listOf(5, 12, 18, 28).firstOrNull { abs(items * it / 100 - gap) <= 100 }

/**
 * Amounts in notes: plain, two decimals, grouped as the reader expects them: the Indian way for
 * rupees ("1,23,456.00"), in thousands for every other currency ("123,456.00"). ASCII digits and
 * commas whatever the phone's language. The app shows its own symbol elsewhere.
 */
internal fun show(minor: Long, indian: Boolean): String {
    val a = abs(minor)
    val whole = (a / 100).toString()
    val grouped = if (!indian || whole.length <= 3) whole.reversed().chunked(3).joinToString(",").reversed()
    else whole.dropLast(3).reversed().chunked(2).joinToString(",").reversed() + "," + whole.takeLast(3)
    return grouped + "." + (a % 100).toString().padStart(2, '0')
}
