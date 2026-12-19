package app.dac.receipts

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * Benchmark over public receipt datasets (not checked in). When build/bench/in holds receipts
 * as "L|text|left|top|right|bottom|conf" lines, each is read the way the app reads one and the
 * result written to build/bench/out.jsonl for scoring against the datasets' own answers.
 * Skipped when there's nothing there.
 */
class BenchTest {
    @Test fun bench() = run("in", "out.jsonl")

    /** The same over real phone photos of Indian bills (build/bench/photos -> build/bench/photos.jsonl). */
    @Test fun photos() = run("photos", "photos.jsonl")

    /** A second, larger set of phone photos (build/bench/in154 -> build/bench/in154.jsonl). */
    @Test fun in154() = run("in154", "in154.jsonl")

    /** The bill-structure model, as the app reads with it. */
    private val graph by lazy { GraphModel.load(File("src/main/assets/checksum-reader/graph.bin").readBytes()) }

    private fun run(input: String, output: String) {
        val dir = File("build/bench/$input")
        assumeTrue(dir.isDirectory)
        val out = StringBuilder()
        fun q(s: String?) = if (s == null) "null" else "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        dir.listFiles { f -> f.name.endsWith(".txt") }!!.sortedBy { it.name }.forEach { f ->
            val lines = f.readLines().mapNotNull { l ->
                val p = l.split('|')
                if (p.size < 7 || p[0] != "L") null
                else OcrLine(p.subList(1, p.size - 5).joinToString("|"), p[p.size - 5].toFloat(), p[p.size - 4].toFloat(), p[p.size - 3].toFloat(), p[p.size - 2].toFloat(), p.last().toFloat())
            }
            val rows = rowsOf(lines)
            val rd = runCatching { readBill(lines, "bench", today = if (f.name.startsWith("sroie")) LocalDate.of(2019, 6, 1) else LocalDate.of(2026, 12, 7), graph = graph) }.getOrNull()
            val d = rd?.draft
            out.append("{\"id\":").append(q(f.name.removeSuffix(".txt")))
            if (d == null) out.append(",\"crash\":true}\n")
            else {
                out.append(",\"merchant\":").append(q(d.title)).append(",\"date\":").append(q(d.date))
                    .append(",\"total\":").append(d.total).append(",\"computed\":").append(d.computed).append(",\"unread\":").append(d.unread).append(",\"score\":").append(rd!!.score)
                    .append(",\"items\":[")
                    .append(d.lines.joinToString(",") { "{\"nm\":${q(it.label)},\"q\":${it.quantity},\"a\":${it.amount}}" })
                    .append("],\"notes\":[").append(d.notes.joinToString(",") { q(it) })
                    .append("],\"rows\":[").append(rows.joinToString(",") { q(it.text) }).append("]}\n")
            }
        }
        File("build/bench/$output").writeText(out.toString())
    }
}
