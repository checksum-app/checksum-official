package app.dac.receipts

import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Made-up bills printed the ways shops print them, with the round prices that make chance look
 * like arithmetic (three things at 40, 80 and 120; two at the same price; one costing what the
 * tax comes to), read back: every thing bought, its quantity, what was added and the total must
 * come out as they went in. Nothing is misread here, so anything wrong is the reader's own doing.
 */
class RoundTripTest {
    private class Thing(val name: String, val qty: Int, val rate: Long) { val amount = qty * rate }
    private class Bill(val things: List<Thing>, val layout: Int, val foot: Int, val rows: List<OcrLine>, val added: Long, val off: Long, val total: Long) {
        val text get() = rowsOf(rows).joinToString("\n") { it.text }
    }

    private val names = listOf(
        "Masala Tea", "Filter Coffee", "Samosa", "Veg Puff", "Plum Cake", "Paneer Tikka", "Butter Naan", "Dal Makhani", "Jeera Rice", "Veg Biryani",
        "Chicken Biryani", "Egg Curry", "Gobi Manchurian", "Hakka Noodles", "Spring Roll", "Cold Coffee", "Lime Soda", "Mineral Water", "Gulab Jamun", "Ice Cream",
        "Masala Dosa", "Idli Vada", "Poori Bhaji", "Curd Rice", "Sweet Lassi", "Fresh Juice", "Mushroom Soup", "Garlic Bread", "Margherita Pizza", "French Fries",
        "Cheese Burger", "Brownie", "Notebook A5", "Gel Pen", "Toor Dal 1kg", "Sugar 1kg", "Butter 500g", "Milk 1L", "Brown Bread", "Shampoo 200ml",
        "Bath Soap", "Wooden Table", "Dust Pan", "Paint Brush", "Broad Beans", "Bone Less Chicken", "Round Bread", "Cutting Disc", "Plastic Cover", "Toothpaste 150g", "Basmati Rice 5kg", "Onion", "Tomato", "Potato", "Banana", "Detergent 1kg", "Coke 500ml", "Pepsi 2L",
    )
    private val rates = listOf(5L, 10, 15, 20, 25, 30, 40, 50, 60, 70, 75, 80, 90, 100, 110, 120, 140, 150, 160, 180, 200, 220, 240, 250, 280, 300, 350, 360, 400, 450, 500)

    private fun paise(v: Long) = (if (v < 0) "-" else "") + kotlin.math.abs(v).let { "${it / 100}.${(it % 100).toString().padStart(2, '0')}" }

    /** [what] printed by one of [Layouts] layouts and [Feet] endings, as the pieces the recogniser gives. */
    private fun print(r: Random, layout: Int, foot: Int): Bill {
        val whole = layout == 4
        val things = names.shuffled(r).take(r.nextInt(1, 9)).map { Thing(it, if (layout == 3 || layout == 4) 1 else listOf(1, 1, 1, 2, 2, 3, 4, 5).random(r), rates.random(r) * 100) }
        val out = mutableListOf<OcrLine>()
        var y = 0f
        fun money(v: Long) = if (whole) "${v / 100}" else paise(v)
        /** A row of pieces: (text, where it starts); a negative place is where it ends. */
        fun row(vararg p: Pair<String, Float>) {
            p.forEach { (t, x) -> val w = t.length * 12f; if (x < 0) out += OcrLine(t, -x - w, y, -x, y + 20f, 0.95f) else out += OcrLine(t, x, y, x + w, y + 20f, 0.95f) }
            y += 32f
        }
        row("GREEN LEAF CAFE" to 300f)
        row("12, Lake Road, Pune" to 280f)
        row("Bill No : 4821" to 0f, "Date : 05/11/2026" to -900f)
        when (layout) {
            1 -> row("Item" to 0f, "Qty" to 560f, "Rate" to -760f, "Amount" to -900f)
            2 -> row("Sl" to 0f, "Item" to 50f, "Qty" to 560f, "Rate" to -760f, "Amt" to -900f)
            5 -> row("Qty" to 0f, "Item" to 70f, "Amount" to -900f)
        }
        things.forEachIndexed { i, t ->
            when (layout) {
                0 -> row(t.name to 0f, "${t.qty}" to 600f, money(t.amount) to -900f)
                1 -> row(t.name to 0f, "${t.qty}" to 580f, money(t.rate) to -760f, money(t.amount) to -900f)
                2 -> row("${i + 1}" to 0f, t.name to 50f, "${t.qty}" to 580f, money(t.rate) to -760f, money(t.amount) to -900f)
                3, 4 -> row(t.name to 0f, money(t.amount) to -900f)
                5 -> row("${t.qty}" to 10f, t.name to 70f, money(t.amount) to -900f)
                6 -> row("${t.name} x ${t.qty}" to 0f, money(t.amount) to -900f)
                else -> { row(t.name to 0f); row("${t.qty} x ${money(t.rate)}" to 40f, money(t.amount) to -900f) }
            }
        }
        val sub = things.sumOf { it.amount }
        fun pct(p: Double) = (sub * p / 100).roundToLong()
        fun line(label: String, v: Long) = row(label to 0f, money(v) to -900f)
        var added = 0L; var off = 0L; var total = sub
        when (foot) {
            0 -> line("Total", sub)
            1 -> { added = 2 * pct(2.5); total = sub + added; line("Sub Total", sub); line("CGST 2.5%", pct(2.5)); line("SGST 2.5%", pct(2.5)); line("Grand Total", total) }
            2 -> {
                val raw = sub + 2 * pct(2.5); total = (raw + 50) / 100 * 100
                line("Sub Total", sub); line("CGST 2.5%", pct(2.5)); line("SGST 2.5%", pct(2.5)); line("Round Off", total - raw); line("Net Payable", total)
                val round = total - raw; added = 2 * pct(2.5) + maxOf(round, 0L); off = maxOf(-round, 0L)
            }
            3 -> { line("Total", sub); line("Cash", sub + 10000); line("Change", 10000) }
            4 -> { off = pct(10.0); total = sub - off; line("Sub Total", sub); line("Discount 10%", -off); line("Total", total) }
            5 -> { added = pct(10.0) + 2 * pct(2.5); total = sub + added; line("Sub Total", sub); line("Service Charge 10%", pct(10.0)); line("CGST 2.5%", pct(2.5)); line("SGST 2.5%", pct(2.5)); line("Total Amount", total) }
            6 -> { line("Grand Total", sub); line("Paid by UPI", sub) }
            7 -> { row("Total Qty" to 0f, "${things.sumOf { it.qty }}" to 600f); line("Total", sub) }
            8 -> { added = 2 * pct(2.5); total = sub + added; line("CGST 2.5%", pct(2.5)); line("SGST 2.5%", pct(2.5)); line("Total", total) }
            9 -> { added = 2500L; total = sub + added; line("Item Total", sub); line("Packing Charges", 2500); line("Bill Amount", total) }
            else -> { row("Total" to 0f, "${things.sumOf { it.qty }}" to 600f, money(sub) to -900f) }
        }
        row("Thank you, visit again" to 250f)
        // (a bill in whole rupees prints its tax so too: only the endings with nothing in paise)
        return Bill(things, layout, foot, out, added, off, total)
    }

    private fun wrong(b: Bill): String? {
        val d = reconcile(parseReceipt(rowsOf(b.rows), LocalDate.of(2026, 12, 14)), "test", "INR").draft
        val want = b.things.map { Triple(it.name.lowercase(), it.qty, it.amount) }
        val got = d.lines.map { Triple(it.label.lowercase(), it.quantity, it.amount) }
        return when {
            d.unread != 0L -> "not read clearly"
            d.title != "Green Leaf Cafe" -> "shop ${d.title}"
            got.map { it.third } != want.map { it.third } -> "amounts"
            d.total != b.total || d.computed != b.total -> "total"
            d.tax != b.added || d.discount != b.off -> "added"
            got.map { it.first } != want.map { it.first } -> "names"
            got.map { it.second } != want.map { it.second } -> "quantities"
            else -> return null
        } + "\n   got ${d.lines.map { "${it.label}|${it.quantity}|${it.amount}" }} tax ${d.tax} off ${d.discount} total ${d.total} adds ${d.computed}\n   ${d.notes}"
    }

    @Test fun whatWasPrintedIsWhatIsRead() {
        val r = Random(System.getProperty("bills.seed")?.toInt() ?: 20261214)
        val n = System.getProperty("bills.count")?.toInt() ?: 2400
        val bad = LinkedHashMap<String, MutableList<String>>()
        repeat(n) {
            val layout = it % Layouts
            val foot = if (layout == 4) listOf(0, 3, 6, 7, 10).random(r) else r.nextInt(Feet)
            val b = print(r, layout, foot)
            wrong(b)?.let { w -> bad.getOrPut("layout $layout foot $foot: ${w.lineSequence().first()}") { mutableListOf() } += b.text.prependIndent("   | ") + "\n" + w }
        }
        java.io.File("build/bench").takeIf { it.isDirectory }?.resolve("roundtrip.txt")?.writeText(
            bad.entries.sortedByDescending { it.value.size }.joinToString("\n\n") { (k, v) -> "## $k: ${v.size}\n" + v.take(3).joinToString("\n  ----\n") },
        )
        val total = bad.values.sumOf { it.size }
        assertTrue("$total of $n read wrong:\n" + bad.entries.sortedByDescending { it.value.size }.take(8).joinToString("\n\n") { (k, v) -> "$k: ${v.size}\n${v[0]}" }, total == 0)
    }

    private companion object { const val Layouts = 8; const val Feet = 11 }
}
