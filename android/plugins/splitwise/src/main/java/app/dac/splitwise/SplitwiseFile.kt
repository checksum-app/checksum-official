package app.dac.splitwise

import app.dac.plugin.DraftItem
import app.dac.plugin.DraftShare
import app.dac.plugin.GroupDraft
import app.dac.plugin.GroupFile
import app.dac.plugin.LeftOut
import app.dac.plugin.cut
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.abs

/*
 * Reading the spreadsheet (a CSV file) Splitwise exports.
 *
 * It has one row per expense or payment: date, description, category, cost, currency, then one
 * column per person holding what the row did to *their balance* (paid minus share). Who paid
 * how much, and each share, aren't in it. What can be worked out is:
 *  - one person up: they paid the whole cost, and the part of it nobody else owes is their share;
 *  - several people up: each paid what they're up plus a share, the unexplained part of the
 *    cost split equally between them (exact when the expense was split equally).
 * So everybody's balance always comes out as Splitwise has it, whatever the split was.
 *
 * The column names are translated into the account's language, so columns go by position.
 * Cells are rounded one by one, so a row can be off by a unit or so; see [settleRounding].
 */

/** Columns before the people: date, description, category, cost, currency. */
private const val Fixed = 5

private fun no(why: String): Nothing = throw IllegalArgumentException(why)

/** Runs of spaces become one, and none at the ends. */
private fun String.tidy(): String = buildString {
    for (c in this@tidy.trim()) if (!c.isWhitespace()) append(c) else if (last() != ' ') append(' ')
}

// ---- the file as a table ----

private fun textOf(d: ByteArray): String {
    fun starts(vararg b: Int) = d.size >= b.size && b.indices.all { d[it] == b[it].toByte() }
    if (starts('P'.code, 'K'.code, 3, 4) || starts(0xD0, 0xCF, 0x11, 0xE0)) no("That's an Excel file. Use the CSV file Splitwise gave you, or save this one as CSV")
    return when {
        starts(0xFF, 0xFE) -> String(d, 2, d.size - 2, Charsets.UTF_16LE)
        starts(0xFE, 0xFF) -> String(d, 2, d.size - 2, Charsets.UTF_16BE)
        starts(0xEF, 0xBB, 0xBF) -> String(d, 3, d.size - 3, Charsets.UTF_8)
        else -> runCatching {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(d)).toString()
        }.getOrElse { String(d, Charsets.ISO_8859_1) }   // re-saved by a spreadsheet in an older encoding, near enough
    }
}

/** [line]: where the row starts, as a spreadsheet numbers it. */
private class Cells(val line: Int, val cells: List<String>) {
    /** The cell there, without the space around it; "" past the end. */
    fun at(i: Int): String = cells.getOrElse(i) { "" }.trim()
}

/** Quoted cells may hold separators, line breaks and "" quotes. */
private fun rowsOf(text: String, sep: Char): List<Cells> {
    val out = ArrayList<Cells>()
    var row = ArrayList<String>()
    val cell = StringBuilder()
    var quoted = false
    var line = 1
    var start = 1
    fun endCell() { row.add(cell.toString()); cell.clear() }
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val next = text.getOrNull(i + 1)
        if (c == '\n') line++
        when {
            quoted && c == '"' -> if (next == '"') { cell.append('"'); i++ } else quoted = false
            quoted -> cell.append(c)
            c == '"' && cell.isBlank() -> { cell.clear(); quoted = true }
            c == '\r' && next == '\n' -> {}
            c == '\n' || c == '\r' -> { endCell(); out.add(Cells(start, row)); row = ArrayList(); start = line }
            c == sep -> endCell()
            else -> cell.append(c)
        }
        i++
    }
    if (cell.isNotEmpty() || row.isNotEmpty()) { endCell(); out.add(Cells(start, row)) }
    return out
}

private class Table(
    /** The people as written, in the columns from [Fixed] on. */
    val people: List<String>,
    val rows: List<Cells>,
    val commaDecimals: Boolean,
)

private fun currencyOf(cell: String): String? = cell.trim().uppercase().takeIf { it.length == 3 && it.all { c -> c in 'A'..'Z' } }

/**
 * Finds the header (the row above the first one shaped like an expense) whatever separates the
 * columns. Null: it isn't a Splitwise export.
 */
private fun tableOf(text: String): Table? {
    for (sep in charArrayOf(',', ';', '\t')) {
        val rows = rowsOf(text, sep)
        val commas = sep != ',' && decimalCommas(rows)
        val first = rows.indexOfFirst { it.cells.size > Fixed && number(it.at(3), commas) != null && currencyOf(it.at(4)) != null && dayParts(it.at(0)) != null }
        if (first < 0) continue
        val head = rows.subList(0, first).indexOfLast { r -> r.cells.size > Fixed && (0 until Fixed).all { r.at(it).isNotEmpty() } }
        if (head < 0) continue
        // trailing empty columns are the spreadsheet's doing; a gap between people is a person
        val end = rows[head].cells.indexOfLast { it.isNotBlank() } + 1
        if (end <= Fixed) continue
        return Table((Fixed until end).map { rows[head].cells[it].tidy() }, rows.subList(head + 1, rows.size), commas)
    }
    return null
}

private val EndsInDecimalComma = Regex(",\\d{1,2}$")

/** A file with another separator may use decimal commas: it does if any amount ends like one. */
private fun decimalCommas(rows: List<Cells>): Boolean = rows.any { r ->
    r.cells.size > Fixed && currencyOf(r.at(4)) != null && (listOf(3) + (Fixed until r.cells.size)).any { EndsInDecimalComma.containsMatchIn(r.at(it)) }
}

/** "-1,234.56" -> -123456. A third decimal (some currencies have one) is rounded off. */
private fun number(cell: String, commaDecimals: Boolean): Long? {
    var s = cell.filterNot { it.isWhitespace() }.replace('−', '-')
    val negative = s.startsWith('-')
    s = if (negative) s.drop(1) else s.removePrefix("+")
    val (group, point) = if (commaDecimals) '.' to ',' else ',' to '.'
    s = s.filterNot { it == group }
    val whole = s.substringBefore(point)
    val part = s.substringAfter(point, "")
    if (whole.isEmpty() && part.isEmpty() || (whole + part).any { it !in '0'..'9' }) return null
    if (whole.trimStart('0').length > 15) return null
    fun digit(i: Int) = part.getOrNull(i)?.digitToInt() ?: 0
    val v = whole.ifEmpty { "0" }.toLong() * 100 + digit(0) * 10 + digit(1) + if (digit(2) >= 5) 1 else 0
    return if (negative) -v else v
}

private class DayParts(val yearFirst: Boolean, val n: List<Int>)

private fun dayParts(cell: String): DayParts? {
    val p = cell.trim().substringBefore(' ').substringBefore('T').split('-', '/', '.').filter { it.isNotEmpty() }
    if (p.size != 3 || p.any { it.length > 4 || it.any { c -> c !in '0'..'9' } }) return null
    return DayParts(p[0].length == 4, p.map { it.toInt() })
}

private fun dayOf(cell: String, monthFirst: Boolean): LocalDate? {
    val d = dayParts(cell) ?: return null
    val (a, b, c) = d.n
    val year = if (d.yearFirst) a else c
    val (month, day) = if (d.yearFirst) b to c else if (monthFirst) a to b else b to a
    return runCatching { LocalDate.of(if (year < 100) 2000 + year else year, month, day) }.getOrNull()
}

/**
 * Splitwise writes 2024-05-03; a spreadsheet that re-saved the file writes it its own way, and
 * 3/5 reads two ways. The right one makes every date a real one, and as the file is in date
 * order, runs forwards.
 */
private fun monthsFirst(cells: List<String>): Boolean {
    fun score(monthFirst: Boolean): Pair<Int, Int> {
        val days = cells.mapNotNull { dayOf(it, monthFirst) }
        return days.size to days.zipWithNext().count { (a, b) -> a <= b }
    }
    val (m, d) = score(true) to score(false)
    return m.first > d.first || m.first == d.first && m.second > d.second
}

// ---- people ----

/** Names as the group will have them: never blank, short enough, and never two alike. */
private fun peopleNames(raw: List<String>): List<String> {
    val taken = HashSet<String>()
    return raw.mapIndexed { i, n ->
        val base = if (n.isEmpty()) "Person ${i + 1}" else n.cut(GroupFile.MAX_NAME).trim()
        var name = base
        var k = 2
        while (!taken.add(name.lowercase())) {
            val tail = " $k"
            name = base.cut(GroupFile.MAX_NAME - tail.length).trimEnd() + tail
            k++
        }
        name
    }
}

// ---- one row ----

/**
 * Splitwise's category for money handed over rather than spent, in the languages it's likely
 * to be exported in. Missing one only means it's kept as an expense: the balances are the same.
 */
private val PaymentWords = setOf(
    "payment", "payments", "zahlung", "zahlungen", "bezahlung", "pago", "pagos", "paiement", "paiements", "pagamento", "pagamenti",
    "betaling", "betalning", "płatność", "pembayaran", "支払い", "支付", "भुगतान",
)

/** What a row did to one person's balance. */
private class Effect(val who: Int, var amount: Long)

/**
 * Makes a row's effects add up to nothing again. Splitwise rounds each cell by itself, so one
 * may be a unit out per person; the unit goes to whoever it brings closest to the balance
 * Splitwise shows for them ([want]: how far each still has to move), so a long history doesn't
 * drift. False: the row is out by more than rounding can explain.
 */
private fun settleRounding(effects: List<Effect>, want: LongArray): Boolean {
    val over = effects.sumOf { it.amount }
    if (abs(over) > effects.size) return false
    val step = if (over > 0) -1L else 1L
    repeat(abs(over).toInt()) {
        val e = effects.filter { abs(it.amount) > 1 }
            .maxWithOrNull(compareBy({ step * want[it.who] }, { abs(it.amount) }, { -it.who })) ?: return false
        e.amount += step
        want[e.who] -= step
    }
    return true
}

/** Who paid and who owes, from a cost and what it did to each balance (adding up to nothing). */
private fun workOut(cost: Long, effects: List<Effect>, names: List<String>): Pair<List<DraftShare>, List<DraftShare>> {
    val up = effects.filter { it.amount > 0 }
    // the part of the cost nobody owes anybody: the payers' own shares
    val own = (cost - up.sumOf { it.amount }).coerceAtLeast(0)
    fun part(i: Int): Long = own / up.size + if (i < own % up.size) 1 else 0
    val paid = up.mapIndexed { i, e -> DraftShare(names[e.who], e.amount + part(i)) }
    val owed = up.mapIndexed { i, e -> DraftShare(names[e.who], part(i)) }.filter { it.amount > 0 } +
        effects.filter { it.amount < 0 }.map { DraftShare(names[it.who], -it.amount) }
    return paid to owed
}

private class Raw(val line: Int, val text: String, val payment: Boolean, val cost: Long, val effects: List<Effect>, val day: LocalDate?)

// ---- the whole file ----

/** Whether a file looks like a Splitwise export, whatever it's called. */
internal fun isSplitwise(bytes: ByteArray): Boolean {
    // a photo, a video or Checksum's own updates: not text, so don't go through all of it
    val utf16 = bytes.size >= 2 && (bytes[0] == 0xFF.toByte() || bytes[0] == 0xFE.toByte())
    if (!utf16 && (0 until minOf(bytes.size, 4096)).any { bytes[it] == 0.toByte() }) return false
    return runCatching { tableOf(textOf(bytes)) != null }.getOrDefault(false)
}

private fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"

/** Reads an export. Throws, with a message fit for the person, when it isn't one. */
internal fun readSplitwise(name: String, bytes: ByteArray, today: LocalDate = LocalDate.now(ZoneOffset.UTC)): GroupFile {
    val t = tableOf(textOf(bytes)) ?: no("That isn't a Splitwise export, or it has no expenses in it")
    if (t.rows.size > GroupFile.MAX_ITEMS) no("That file has more than ${GroupFile.MAX_ITEMS} rows")
    if (t.people.size > GroupFile.MAX_PEOPLE) no("That file has more than ${GroupFile.MAX_PEOPLE} people")
    val names = peopleNames(t.people)
    val monthFirst = monthsFirst(t.rows.map { it.at(0) })

    val leftOut = mutableListOf<LeftOut>()
    fun skip(line: Int, what: String, why: String) { leftOut += LeftOut("Row $line", what.cut(80), why) }
    val byCurrency = sortedMapOf<String, MutableList<Raw>>()
    val totals = HashMap<String, LongArray>()
    for (r in t.rows) {
        if (r.cells.all { it.isBlank() }) continue
        val what = r.at(1).ifEmpty { r.at(0) }
        val currency = currencyOf(r.at(4))
        if (currency == null) { skip(r.line, what, "there's no currency on it"); continue }
        val people = names.indices.mapNotNull { i -> r.at(Fixed + i).let { if (it.isEmpty()) 0L else number(it, t.commaDecimals) } }
        if (people.size < names.size) { skip(r.line, what, "an amount on it can't be read"); continue }
        if (r.at(3).isEmpty()) {
            // the closing "Total balance" row (one per currency), in whatever language
            totals[currency] = people.toLongArray()
            continue
        }
        val cost = number(r.at(3), t.commaDecimals)?.let { abs(it) }
        if (cost == null) { skip(r.line, what, "its cost can't be read"); continue }
        if (cost > GroupFile.MAX_AMOUNT || people.any { abs(it) > GroupFile.MAX_AMOUNT }) { skip(r.line, what, "its amount is too large"); continue }
        val effects = people.withIndex().filter { it.value != 0L }.map { Effect(it.index, it.value) }
        val day = dayOf(r.at(0), monthFirst)?.takeIf { it.year >= 2000 && it <= today.plusDays(1) }
        byCurrency.getOrPut(currency) { mutableListOf() } += Raw(r.line, r.at(1), r.at(2).lowercase() in PaymentWords, cost, effects, day)
    }

    var noEffect = 0
    val groups = byCurrency.mapNotNull { (currency, raws) ->
        val total = totals[currency]
        val want = LongArray(names.size) { total?.get(it) ?: 0 }
        if (total != null) raws.forEach { r -> r.effects.forEach { want[it.who] -= it.amount } }
        var severalPayers = 0
        val items = mutableListOf<DraftItem>()
        for (r in raws) {
            val what = r.text.ifEmpty { "No description" }
            if (!settleRounding(r.effects, want)) { skip(r.line, what, "the amounts on it don't add up"); continue }
            if (r.effects.isEmpty()) { noEffect++; continue }
            val (paid, owed) = workOut(r.cost, r.effects, names)
            if (paid.sumOf { it.amount } > GroupFile.MAX_AMOUNT) { skip(r.line, what, "its amount is too large"); continue }
            var note = r.text.tidy().filterNot { it.isISOControl() }
            if (note.codePointCount(0, note.length) > GroupFile.MAX_NOTE) note = note.cut(GroupFile.MAX_NOTE - 1).trimEnd() + "…"
            val payment = r.payment && paid.size == 1 && owed.size == 1
            if (payment) {
                // "Bala paid Asha" and "Payment" say nothing the payment doesn't
                val words = note.lowercase().split(' ')
                if (note.lowercase() in PaymentWords || (paid + owed).all { it.name.lowercase().substringBefore(' ') in words }) note = ""
            } else if (paid.size > 1) severalPayers++
            items += DraftItem(note.ifEmpty { null }, r.day?.toString(), payment, paid, owed)
        }
        if (items.isEmpty()) null
        else GroupDraft(
            currency = currency, people = names, items = items,
            balances = total?.let { v -> names.indices.associate { names[it] to v[it] } },
            notes = if (severalPayers == 0) emptyList() else listOf(
                "When several people paid, the file doesn't say how much each put in. ${count(severalPayers, "expense is", "expenses are")} " +
                    "worked out from the balances; you can edit ${if (severalPayers == 1) "it" else "them"}.",
            ),
        )
    }.sortedByDescending { it.items.size }
    if (groups.isEmpty()) no("Nothing in that file could be brought over")
    return GroupFile(
        name = groupNameFrom(name),
        // a second currency is only between the people who used it (the first has everybody)
        groups = groups.mapIndexed { i, g ->
            val used = g.items.flatMap { it.paidBy + it.owedBy }.map { it.name }.toSet()
            if (i == 0) g else g.copy(people = g.people.filter { it in used })
        },
        leftOut = leftOut,
        notes = if (noEffect == 0) emptyList() else listOf("${count(noEffect, "row", "rows")} changed nobody's balance, so ${if (noEffect == 1) "it isn't" else "they aren't"} brought over."),
    )
}

/** "goa-trip_2024-05-01_export (1).csv" -> "Goa trip"; null when the name says nothing. */
internal fun groupNameFrom(file: String): String? =
    file.substringAfterLast('/').let { it.substringBeforeLast('.', it) }
        .replace(Regex("\\(\\d+\\)"), " ")
        .replace(Regex("\\d{4}[-_]\\d{2}[-_]\\d{2}"), " ")
        .split('-', '_', ' ')
        .filter { it.isNotBlank() && it.lowercase() !in setOf("export", "splitwise") }
        .joinToString(" ")
        .replaceFirstChar { it.uppercase() }.cut(GroupFile.MAX_NAME).trim().ifEmpty { null }
