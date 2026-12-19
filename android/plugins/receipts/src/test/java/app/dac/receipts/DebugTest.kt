package app.dac.receipts

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** Prints what the parser makes of the bench files named in build/bench/debug.txt. Skipped without it. */
class DebugTest {
    @Test fun debug() {
        val list = File("build/bench/debug.txt")
        assumeTrue(list.isFile)
        val out = StringBuilder()
        list.readLines().filter { it.isNotBlank() }.forEach { id ->
            val f = listOf("photos", "in", "in154").map { File("build/bench/$it/$id.txt") }.first { it.isFile }
            val lines = f.readLines().mapNotNull { l ->
                val p = l.split('|')
                if (p.size < 7 || p[0] != "L") null
                else OcrLine(p.subList(1, p.size - 5).joinToString("|"), p[p.size - 5].toFloat(), p[p.size - 4].toFloat(), p[p.size - 3].toFloat(), p[p.size - 2].toFloat(), p.last().toFloat())
            }
            val rows = rowsOf(lines)
            val raw = parseReceipt(rows, LocalDate.of(2026, 12, 7))
            out.append("== $id\n")
            repairOcr(rows).forEach { r ->
                val n = numbersIn(fixDigits(r.text))
                out.append("   | ").append(r.text).append("   [").append(kindOf(fixDigits(r.text), n.isNotEmpty(), n.lastOrNull()?.plainInt ?: true)).append("]\n")
            }
            out.append("   merchant=${raw.merchant} totals=${raw.totals} subtotals=${raw.subtotals} paid=${raw.paid} change=${raw.change}\n")
            out.append("   adj=${raw.adjustments}\n   sums=${raw.sums}\n")
            raw.items.forEach { out.append("   * ${it.name} | ${it.quantity} | ${it.amount}\n") }
            val d = reconcile(raw, "x").draft
            out.append("   => total=${d.total} computed=${d.computed} notes=${d.notes}\n")
        }
        File("build/bench/debug.out").writeText(out.toString())
    }
}
