package app.dac.receipts

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import kotlin.random.Random

/**
 * The reader never crashes on what a phone can hand it: bills cut, shuffled and misread
 * (lines dropped, swapped, doubled, truncated, letters changed), boxes of no size or inverted,
 * huge and odd numbers, symbols. Each case runs the whole read (rows, parse, the bill's check);
 * a crash there would lose the scan. Starts from made-up bills, and from the bench's receipts
 * when they're present (build/bench, not checked in).
 */
class FuzzTest {
    private val seedBills = listOf(
        "SHREE GANESH FUELS\nReceipt No : 4821\nDate : 05/11/2026\nNozzle No : 2\nProduct : Petrol\nRate : 102.50\nVolume : 9.76\nValue : 1000.40",
        "CAFE LAVANYA\nMasala Tea 1 200.25\nVeg Puff 1 250.25\nCGST 2.5% 11.26\nSGST 2.5% 11.26\nTOTAL 473\nCARD 473.02",
        "SAI STATIONERS\nItem Qty Rate Amount\nNotebook A5 0802 2 30.00 60.00\nGel Pen 4 10.00 40.00\nDiscount -5.00\nRound off 0.00\nNet Amount 95.00",
        "NORTHGATE TOLLWAYS\nToll Plaza Name : Kherki\nLane No : 7\nVehicle No : XX00AA0000\nFare : Rs. 85.00",
        "www.facebook.com/blue_orchid\nShirt 1 999.00\nJeans 1 1,499.00\nTOTAL 2,498.00\nVISA 2498.00\nChange 0.00",
    )
    private val junk = listOf("", " ", "₹", "Rs.", ":", "%", "-", "—", "@", "x", "0", "0.00", "-0", ".5", "1,", ",5", "99999999999999999999",
        "1e9", "NaN", "∞", "١٢٣", "₹₹₹", "TOTAL", "Total:", "SUBTOTAL", "GST", "Discount", "Qty", "( )", "))((", "|", "\u0000", "\t", "١.٠٠")

    private fun lines(text: String) = text.lines().mapIndexed { i, s -> OcrLine(s, 10f, i * 30f, 10f + 12f * s.length.coerceAtLeast(1), i * 30f + 20f, 0.9f) }

    private fun mutate(src: List<OcrLine>, r: Random): List<OcrLine> {
        var l = src.toMutableList()
        repeat(1 + r.nextInt(6)) {
            if (l.isEmpty()) { l += OcrLine(junk.random(r), 0f, 0f, 1f, 1f, 0.5f); return@repeat }
            val i = r.nextInt(l.size)
            val o = l[i]
            when (r.nextInt(12)) {
                0 -> l.removeAt(i)
                1 -> l.shuffle(r)
                2 -> l.add(i, o)
                3 -> l[i] = o.copy(text = o.text.take(r.nextInt(o.text.length + 1)))
                4 -> l[i] = o.copy(text = o.text.map { c -> if (r.nextInt(5) == 0) "0123456789.,:;-Rs₹%OolI|S5B8 ".random(r) else c }.joinToString(""))
                5 -> l[i] = o.copy(text = o.text + " " + junk.random(r))
                6 -> l[i] = o.copy(text = junk.random(r))
                7 -> l[i] = o.copy(left = o.right, right = o.left)                      // inverted box
                8 -> l[i] = o.copy(top = o.bottom, bottom = o.top)
                9 -> l[i] = o.copy(right = o.left, bottom = o.top)                      // no size
                10 -> l[i] = o.copy(left = o.left + r.nextInt(-5000, 5000), top = o.top + r.nextInt(-5000, 5000))
                else -> l = l.take(r.nextInt(l.size + 1)).toMutableList()                // cut off
            }
        }
        return l
    }

    private fun bench(): List<List<OcrLine>> = listOf("in154", "photos", "in").flatMap { d ->
        File("build/bench/$d").listFiles { f -> f.name.endsWith(".txt") }.orEmpty().sortedBy { it.name }.take(80).map { f ->
            f.readLines().mapNotNull { l ->
                val p = l.split('|')
                if (p.size < 7 || p[0] != "L") null
                else OcrLine(p.subList(1, p.size - 5).joinToString("|"), p[p.size - 5].toFloat(), p[p.size - 4].toFloat(), p[p.size - 3].toFloat(), p[p.size - 2].toFloat(), p.last().toFloat())
            }
        }
    }

    @Test fun neverCrashes() {
        val r = Random(20261210)
        val starts = seedBills.map(::lines) + bench()
        val failures = mutableListOf<String>()
        for (n in 0 until 6000) {
            val case = mutate(starts[n % starts.size], r)
            val err = runCatching { reconcile(parseReceipt(rowsOf(case), LocalDate.of(2026, 12, 10)), "fuzz", "INR") }.exceptionOrNull()
            if (err != null && failures.size < 5) {
                failures += "${err::class.simpleName}: ${err.message}\n  at ${err.stackTrace.take(4).joinToString("\n  at ")}\n  on: ${case.joinToString(" / ") { it.text }}"
            }
        }
        assertTrue(failures.joinToString("\n\n"), failures.isEmpty())
    }

    /** What the app relies on in every reading, however bad the photo. */
    private fun problems(d: app.dac.plugin.ExpenseDraft): List<String> = buildList {
        val max = 1_000_000_000_000L
        if (d.lines.any { it.amount !in 1..max }) add("a line outside 1..max: ${d.lines.map { it.amount }}")
        if (d.lines.any { it.quantity < 1 }) add("quantity below 1")
        if (d.lines.any { it.confidence !in 0f..1f } || d.confidence !in 0f..1f) add("confidence outside 0..1")
        if (d.tax !in 0..max || d.discount !in 0..max) add("tax ${d.tax} / discount ${d.discount}")
        if (d.total != null && d.total!! !in 1..max) add("total ${d.total}")
        if (d.unread !in 0..max) add("unread ${d.unread}")
        if (d.discount > 0 && d.discount >= d.lines.sumOf { it.amount } + d.tax) add("discount ${d.discount} swallows the bill")
        if (d.lines.sumOf { it.amount } > max) add("lines add up past max")
        d.date?.let { if (runCatching { LocalDate.parse(it) }.isFailure) add("date $it") }
        if (d.lines.any { it.label.isBlank() || it.label.length > 500 }) add("blank or huge label")
    }

    @Test fun readingsAlwaysMakeSense() {
        val r = Random(7)
        val starts = seedBills.map(::lines) + bench()
        val failures = mutableListOf<String>()
        for (n in 0 until 6000) {
            val case = mutate(starts[n % starts.size], r)
            val d = runCatching { reconcile(parseReceipt(rowsOf(case), LocalDate.of(2026, 12, 10)), "fuzz", "INR").draft }.getOrNull() ?: continue
            val p = problems(d)
            if (p.isNotEmpty() && failures.size < 6) failures += p.joinToString("; ") + "\n  on: " + case.joinToString(" / ") { it.text }
        }
        assertTrue(failures.joinToString("\n\n"), failures.isEmpty())
    }

    /** Oversized input reads in reasonable time: no pattern that blows up on long lines or many rows. */
    @Test fun hugeInputStaysQuick() {
        val r = Random(3)
        val cases = mapOf(
            "2,000 item rows" to (1..2000).joinToString("\n") { "Item number $it ${r.nextInt(1, 9)} ${r.nextInt(10, 999)}.${r.nextInt(10, 99)}" } + "\nTOTAL 999999.00",
            "one 20,000-character line" to "Rs".repeat(2000) + " 1,".repeat(3000) + "0".repeat(5000),
            "400 lines of digits" to (1..400).joinToString("\n") { "9".repeat(300) },
            "spaces and dots" to (1..300).joinToString("\n") { ". . . ".repeat(80) + "1.00" },
            "commas" to (1..200).joinToString("\n") { "1," .repeat(200) + "00" },
            "letters only" to (1..800).joinToString("\n") { "ABCDEFGHIJ".repeat(20) },
        )
        for ((what, text) in cases) {
            val t0 = System.nanoTime()
            runCatching { reconcile(parseReceipt(rowsOf(lines(text)), LocalDate.of(2026, 12, 10)), "stress", "INR") }
                .onFailure { throw AssertionError("$what crashed", it) }
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("$what took $ms ms", ms < 8_000)
        }
    }
}
