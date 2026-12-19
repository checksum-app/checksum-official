package app.dac.receipts

import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * The bill's structure, read by a model rather than by word lists. Each word of the bill is a
 * point on the page; every pair of words is linked by how they stand to each other: how far
 * across and down, whether on one row or in one column, which comes first, whether they are the
 * same amount, whether one number times another is a third. From that the model says what each
 * word is (an item's name, its count, its rate, its price, a tax, a charge, the total, what was
 * paid) and which price each name and count belongs to. The sums are then checked as before
 * ([reconcile]): the model only says what each line is.
 *
 * It was trained on the CORD receipts (CC BY 4.0) and on made-up Indian-style bills, never on a
 * user's photos. Several copies, trained apart, are averaged. tools/make_graph_model.py writes
 * the weights (graph.bin); this file runs them, with no runtime library.
 */

/** One row as the parser left it: what its words make it, its text, the numbers in that text, and where its pieces are. */
class SeenRow(val kind: Kind, val text: String, val nums: List<Num>, val row: Row)

/** What the parser saw, kept for the model: its rows and, for each priced row, the shape of it ([rowShapes]). */
class Seen {
    var rows: List<SeenRow> = emptyList()
    var shapes: Map<Int, FloatArray> = emptyMap()
}

/** A row with a price, for [rowShapes]. */
internal class Priced(val at: Int, val text: String, val v: Long, val nums: List<Num>, val row: Row)

/**
 * What each priced row looks like, with no word lists: where it stands, how its amount fits the
 * others (the largest, a run of rows above it adding up to it, a percentage of another), what
 * shape its text has. Forty-six measures a row.
 */
internal fun rowShapes(ps: List<Priced>, all: List<Row>): List<FloatArray> {
    val pct = Regex("""(\d{1,2}(?:[.,]\d{1,3})?)\s*[%]|@\s*(\d{1,2}(?:[.,]\d{1,3})?)(?!\d)""")
    fun like(a: String, b: String): Float {
        val x = a.filter { it.isLetter() }.lowercase(); val y = b.filter { it.isLetter() }.lowercase(); if (x.length < 3 || y.length < 3) return 0f
        var d = IntArray(y.length + 1) { it }
        for (i in x.indices) { val n = IntArray(y.length + 1); n[0] = i + 1; for (j in y.indices) n[j + 1] = min(min(n[j], d[j + 1]) + 1, d[j] + if (x[i] == y[j]) 0 else 1); d = n }
        return 1f - d[y.length].toFloat() / max(x.length, y.length)
    }
    val n = ps.size; val v = ps.map { it.v }; val big = max(1L, v.maxOrNull() ?: 1L); val pos = v.filter { it > 0 }.sorted(); val med = if (pos.isEmpty()) 1L else max(1L, pos[pos.size / 2])
    val l0 = all.minOf { it.parts.first().left }; val w = max(1f, all.maxOf { it.parts.last().right } - l0); val t0 = all.minOf { it.top }; val h = max(1f, all.maxOf { it.bottom } - t0)
    val hs = all.map { it.height }.sorted()[all.size / 2].coerceAtLeast(1f)
    fun eq(a: Long, b: Long) = abs(a - b) <= max(2L, min(100L, b / 2000))
    // a row that is what a run of two or more right above it comes to (and so may be a sum)
    val run = IntArray(n); val run1 = BooleanArray(n)
    for (i in 0 until n) { var s = 0L; for (j in i - 1 downTo 0) { s += v[j]; if (v[i] > 0 && eq(s, v[i])) { if (i - j >= 2) run[i] = max(run[i], i - j) else run1[i] = true } } }
    val isSum = BooleanArray(n) { run[it] >= 2 || run1[it] }
    // between a figure and a later one that is that figure and everything between them
    val chain = BooleanArray(n)
    for (j in 0 until n) { var s = v[j]; if (v[j] <= 0) continue; for (k in j + 1 until min(n, j + 9)) { if (k > j + 1 && v[k] > v[j] && eq(s, v[k])) for (i in j + 1 until k) if (abs(v[i]) * 2 < v[j]) chain[i] = true; s += v[k] } }
    return ps.mapIndexed { i, p ->
        val t = p.text; val x = v[i]; val rates = pct.findAll(t).mapNotNull { m -> (m.groupValues[1] + m.groupValues[2]).replace(',', '.').toBigDecimalOrNull() }.filter { it.signum() > 0 && it < SIXTY }.toList()
        val bases = (0 until i).map { v[it] }.filter { it > x }.let { b -> if (i > 1) b + v.take(i).filter { it > 0 }.sum() else b }
        // (in paise, exactly: a base times a rate is the line, to within a paisa and a half or a share of it)
        fun isRate(r: BigDecimal, tol: BigDecimal) = x > 0 && bases.any { b -> (b.toBigDecimal() * r.movePointLeft(2) - x.toBigDecimal()).abs() <= maxOf(ONE_HALF, x.toBigDecimal() * tol) }
        val before = p.nums.dropLast(1); val q = before.filter { it.plainInt && it.whole in 1..99 }
        val letters = t.count { it.isLetter() }
        fun gap(a: Int, b: Int) = if (a < 0 || b >= all.size) 3f else ((all[b].top + all[b].bottom - all[a].top - all[a].bottom) / 2 / hs).coerceIn(-1f, 8f)
        fun times(z: Priced) = z.nums.dropLast(1).let { b -> b.filter { it.plainInt && it.whole in 1..99 }.any { a -> b.any { c -> c !== a && z.v > 0 && abs(a.whole * c.minor - z.v) <= a.whole } } }
        val rest = ps.filter { it !== p }; val mine = times(p)
        // pieces of its row standing where another row's pieces stand: the same columns
        fun columns(z: Priced) = p.row.parts.count { a -> z.row.parts.any { b -> abs(a.right - b.right) < .02f * w || abs(a.left - b.left) < .02f * w } }.toFloat() / max(p.row.parts.size, z.row.parts.size)
        val alike = if (rest.isEmpty()) 0f else rest.map { columns(it) }.sortedDescending().take(3).average().toFloat()
        floatArrayOf(i / max(1f, n - 1f), i.toFloat(), (n - 1 - i).toFloat(), (p.row.top - t0) / h, x.toFloat() / big, if (x == big) 1f else 0f, (x.toFloat() / med).coerceIn(-5f, 50f), if (i > 0 && x >= v.take(i).max()) 1f else 0f,
            min(5, v.take(i).count { it == x }).toFloat(), min(5, v.drop(i + 1).count { it == x }).toFloat(), run[i].toFloat(), if (run1[i]) 1f else 0f, if (chain[i]) 1f else 0f,
            if (rates.any { isRate(it, LOOSE) }) 1f else 0f, if (TAX_RATES.any { isRate(it, CLOSE) }) 1f else 0f, if ('%' in t) 1f else 0f, if ('@' in t) 1f else 0f, rates.maxOrNull()?.toFloat() ?: 0f,
            if (i > 0 && v[i - 1] == x) 1f else 0f, if (i < n - 1 && v[i + 1] == x) 1f else 0f, max(if (i > 0 && v[i - 1] == x) like(t, ps[i - 1].text) else 0f, if (i < n - 1 && v[i + 1] == x) like(t, ps[i + 1].text) else 0f),
            p.nums.size.toFloat(), if (Regex("""^\s*\d{1,2}\s*[xX×]?\s+[A-Za-z]""").containsMatchIn(t)) 1f else 0f, if (q.any { a -> before.any { b -> b !== a && x > 0 && abs(a.whole * b.minor - x) <= a.whole } }) 1f else 0f,
            letters.toFloat(), t.split(Regex("\\s+")).count { s -> s.count { it.isLetter() } >= 2 }.toFloat(), t.count { it.isDigit() } / max(1f, t.length.toFloat()), if (':' in t) 1f else 0f, if ('(' in t) 1f else 0f, if (x < 0 || Regex("""-\s*\d""").containsMatchIn(t)) 1f else 0f,
            if (letters == 0) 0f else t.count { it.isUpperCase() } / letters.toFloat(), (p.row.parts.first().left - l0) / w, (p.row.parts.last().right - l0) / w, p.row.height / hs, gap(p.at - 1, p.at), gap(p.at, p.at + 1), p.row.parts.size.toFloat(), p.row.confidence,
            if (x == 0L) 1f else 0f, if (i > 0 && x < v[i - 1]) 1f else 0f, isSum.take(i).count { it }.toFloat(), if (i > 0 && isSum[i - 1]) 1f else 0f, x.toString().length.toFloat() - big.toString().length, alike,
            if (rest.isEmpty()) 0f else rest.count { times(it) == mine } / rest.size.toFloat(), if (rest.isEmpty()) 0f else rest.count { it.nums.size == p.nums.size } / rest.size.toFloat())
    }
}

/** A word of the bill: its text, its box, the row it's on, what its row was taken for, and the number it carries. */
internal class Word(val t: String, val x0: Float, val y0: Float, val x1: Float, val y1: Float, val row: Int, val kind: Kind, val num: Num?)

/** What the model says is on the bill, one line of it: an item ([what] ITEM, with its count, the rate times count if that's off, its name) or a sum, tax, charge, discount, payment. */
internal class Said(val what: String, val row: Int, val v: Long, val count: Int = 1, val alt: Long = 0, val counted: Boolean = false, val name: String = "")

class GraphModel private constructor(private val copies: List<Map<String, FloatArray>>) {

    companion object {
        private val CLS = listOf("OTHER", "KEY", "NAME", "SUBNAME", "QTY", "UNIT", "PRICE", "SUBTOTAL", "TAX", "CHARGE", "DISCOUNT", "TOTAL", "PAYMENT", "CHANGE")
        private val MONEY = CLS.drop(4).map { CLS.indexOf(it) }.toSet()
        private val ITEMISH = listOf("NAME", "SUBNAME", "QTY", "UNIT").map { CLS.indexOf(it) }.toSet()
        private val KINDS = listOf(Kind.ITEM, Kind.SUBTOTAL, Kind.TOTAL, Kind.TAX, Kind.CHARGE, Kind.DISCOUNT, Kind.ROUND, Kind.TIP, Kind.PAYMENT, Kind.META, Kind.HEADER, Kind.TEXT)
        private const val NB = 2048
        private const val NX = 24 + 12 + 1 + 46
        private const val NE = 20
        private const val D = 112
        private const val HEADS = 4
        private const val LAYERS = 4

        /** The model from graph.bin (tools/make_graph_model.py). */
        fun load(bytes: ByteArray): GraphModel {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4).also { b.get(it) }
            require(String(magic, Charsets.US_ASCII) == "CKG1") { "not a graph model" }
            val nc = b.int; val nt = b.int
            val copies = List(nc) {
                val m = HashMap<String, FloatArray>()
                repeat(nt) {
                    val name = ByteArray(b.short.toInt() and 0xFFFF).also { b.get(it) }.toString(Charsets.UTF_8)
                    var size = 1; repeat(b.get().toInt()) { size *= b.int }
                    m[name] = FloatArray(size) { halfToFloat(b.short.toInt() and 0xFFFF) }
                }
                m
            }
            return GraphModel(copies)
        }

        /** A 16-bit float's value. */
        internal fun halfToFloat(h: Int): Float {
            val sign = if (h and 0x8000 != 0) -1f else 1f
            val e = (h ushr 10) and 0x1F; val m = h and 0x3FF
            return when (e) {
                0 -> sign * m * (1f / (1 shl 24))
                31 -> if (m == 0) sign * Float.POSITIVE_INFINITY else Float.NaN
                else -> sign * Float.fromBits(((e - 15 + 127) shl 23) or (m shl 13))
            }
        }

        /** The pieces of a word (two to four letters, its ends marked) as places in the model's table: no list of words anywhere. */
        internal fun pieces(text: String): List<Int> {
            val out = sortedSetOf<Int>()
            val t = text.lowercase().replace(Regex("[^a-z%@#]+"), " ").trim()
            for (w in t.split(' ')) {
                if (w.isEmpty()) continue
                val s = "^$w$"
                for (n in 2..4) for (i in 0..s.length - n) {
                    var h = 7
                    for (k in i until i + n) h = h * 31 + s[k].code
                    out += ((h xor (h ushr 15)) and 0x7fffffff) % (NB - 1) + 1
                }
            }
            return if (out.isEmpty()) listOf(0) else out.take(24)
        }

        /** The words of the rows, each with its own box: a row's letters spread along its pieces as they were found. */
        internal fun words(rows: List<SeenRow>): List<Word> {
            val out = mutableListOf<Word>()
            rows.forEachIndexed { ri, q ->
                class Ch(val c: Char, val a: Float, val y0: Float, val b: Float, val y1: Float)
                val stream = mutableListOf<Ch>()
                for (p in q.row.parts) {
                    val t = p.text
                    t.forEachIndexed { i, ch -> if (!ch.isWhitespace()) stream += Ch(ch, p.left + (p.right - p.left) * i / t.length, p.top, p.left + (p.right - p.left) * (i + 1) / t.length, p.bottom) }
                }
                val T = q.text
                val pos = T.indices.filter { !T[it].isWhitespace() }
                val a = pos.map { T[it] }.joinToString(""); val b = stream.map { it.c }.joinToString("")
                val m = HashMap<Int, Int>()
                if (a == b) pos.forEachIndexed { i, p -> m[p] = i }
                else for (op in opcodes(a, b)) { val (i1, i2, j1, j2) = op; for (i in i1 until i2) if (j2 > j1) m[pos[i]] = min(j2 - 1, j1 + (i - i1)) }
                // (a word holding two numbers, "20.00~1.000" or "2@549", is cut where each begins and ends: two columns read as one)
                val spans = Regex("""\S+""").findAll(T).flatMap { w ->
                    val inside = q.nums.filter { it.start >= w.range.first && it.end <= w.range.last + 1 }
                    if (inside.size < 2 || Regex("[A-Za-z]{2}").containsMatchIn(w.value)) sequenceOf(w.range)
                    else (listOf(w.range.first) + inside.flatMap { listOf(it.start, it.end) } + (w.range.last + 1)).distinct().sorted().zipWithNext { a, b -> a until b }.filter { !it.isEmpty() }.asSequence()
                }
                for (r in spans) {
                    val s = r.mapNotNull { m[it] }.map { stream[it] }
                    if (s.isEmpty()) continue
                    val num = q.nums.lastOrNull { it.start < r.last + 1 && it.end > r.first }
                    out += Word(T.substring(r.first, r.last + 1), s.minOf { it.a }, s.minOf { it.y0 }, s.maxOf { it.b }, s.maxOf { it.y1 }, ri, q.kind, num)
                }
            }
            return out
        }

        /** How [a] turns into [b], as runs (i1, i2, j1, j2) of [a] matched, changed or dropped: Ratcliff and Obershelp's longest matching blocks. */
        internal fun opcodes(a: String, b: String): List<IntArray> {
            val b2j = HashMap<Char, MutableList<Int>>(); b.forEachIndexed { j, c -> b2j.getOrPut(c) { mutableListOf() } += j }
            fun longest(alo: Int, ahi: Int, blo: Int, bhi: Int): IntArray {
                var bi = alo; var bj = blo; var bs = 0
                var j2len = HashMap<Int, Int>()
                for (i in alo until ahi) {
                    val next = HashMap<Int, Int>()
                    for (j in b2j[a[i]] ?: emptyList()) {
                        if (j < blo) continue
                        if (j >= bhi) break
                        val k = (j2len[j - 1] ?: 0) + 1; next[j] = k
                        if (k > bs) { bi = i - k + 1; bj = j - k + 1; bs = k }
                    }
                    j2len = next
                }
                return intArrayOf(bi, bj, bs)
            }
            val blocks = mutableListOf<IntArray>(); val queue = ArrayDeque<IntArray>(); queue.addLast(intArrayOf(0, a.length, 0, b.length))
            while (queue.isNotEmpty()) {
                val (alo, ahi, blo, bhi) = queue.removeLast()
                val x = longest(alo, ahi, blo, bhi); val (i, j, k) = x
                if (k > 0) {
                    blocks += x
                    if (alo < i && blo < j) queue.addLast(intArrayOf(alo, i, blo, j))
                    if (i + k < ahi && j + k < bhi) queue.addLast(intArrayOf(i + k, ahi, j + k, bhi))
                }
            }
            blocks.sortWith(compareBy<IntArray>({ it[0] }, { it[1] }, { it[2] }))
            val joined = mutableListOf<IntArray>(); var i1 = 0; var j1 = 0; var k1 = 0
            for ((i2, j2, k2) in blocks) {
                if (i1 + k1 == i2 && j1 + k1 == j2) k1 += k2
                else { if (k1 > 0) joined += intArrayOf(i1, j1, k1); i1 = i2; j1 = j2; k1 = k2 }
            }
            if (k1 > 0) joined += intArrayOf(i1, j1, k1)
            joined += intArrayOf(a.length, b.length, 0)
            val out = mutableListOf<IntArray>(); var i = 0; var j = 0
            for ((ai, bj, size) in joined) {
                if (i < ai || j < bj) out += intArrayOf(i, ai, j, bj)
                i = ai + size; j = bj + size
                if (size > 0) out += intArrayOf(ai, i, bj, j)
            }
            return out
        }

        /** The error function, to double precision (W. J. Cody's rational approximations). */
        internal fun erf(x: Double): Double {
            val y = abs(x)
            if (y < 0.5) {
                val a = doubleArrayOf(3.16112374387056560, 113.864154151050156, 377.485237685302021, 3209.37758913846947, 0.185777706184603153)
                val b = doubleArrayOf(23.6012909523441209, 244.024637934444173, 1282.61652607737228, 2844.23683343917062)
                val z = y * y; var num = a[4] * z; var den = z
                for (i in 0 until 3) { num = (num + a[i]) * z; den = (den + b[i]) * z }
                return x * (num + a[3]) / (den + b[3])
            }
            val erfc = if (y < 4.0) {
                val c = doubleArrayOf(0.564188496988670089, 8.88314979438837594, 66.1191906371416295, 298.635138197400131, 881.952221241769090, 1712.04761263407058, 2051.07837782607147, 1230.33935479799725, 2.15311535474403846e-8)
                val d = doubleArrayOf(15.7449261107098347, 117.693950891312499, 537.181101862009858, 1621.38957456669019, 3290.79923573345963, 4362.61909014324716, 3439.36767414372164, 1230.33935480374942)
                var num = c[8] * y; var den = y
                for (i in 0 until 7) { num = (num + c[i]) * y; den = (den + d[i]) * y }
                exp(-y * y) * (num + c[7]) / (den + d[7])
            } else {
                val p = doubleArrayOf(0.305326634961232344, 0.360344899949804439, 0.125781726111229246, 0.0160837851487422766, 6.58749161529837803e-4, 0.0163153871373020978)
                val q = doubleArrayOf(2.56852019228982242, 1.87295284992346725, 0.527905102951428412, 0.0605183413124413191, 0.00233520497626869185)
                val z = 1 / (y * y); var num = p[5] * z; var den = z
                for (i in 0 until 4) { num = (num + p[i]) * z; den = (den + q[i]) * z }
                exp(-y * y) * (0.56418958354775628695 - z * (num + p[4]) / (den + q[4])) / y
            }
            return if (x < 0) erfc - 1 else 1 - erfc
        }

        /** GELU, x times the chance a standard normal is below x, from a table every 1/1024 (off by about 1e-7, well under the weights' own rounding). */
        private val GELU = FloatArray(16 * 1024 + 2) { val x = -8.0 + it / 1024.0; (0.5 * x * (1 + erf(x / 1.4142135623730951))).toFloat() }
        private fun gelu(x: Float): Float {
            if (x <= -8f) return 0f
            if (x >= 8f) return x
            val t = (x + 8f) * 1024f; val i = t.toInt(); val f = t - i
            return GELU[i] + (GELU[i + 1] - GELU[i]) * f
        }
    }

    /** What the model makes of the bill the parser [seen], ready for [graphRaw]; null when it has no words to go on. */
    internal fun read(seen: Seen): List<Said>? {
        val W = words(seen.rows)
        if (W.isEmpty()) return null
        val n = W.size
        val (X, ids, E) = inputs(W, seen.shapes)
        // the copies' answers averaged: how likely each word is each thing, how strongly it points at each price, at none
        val P = Array(n) { FloatArray(CLS.size) }; val lk = Array(n) { FloatArray(n) }; val no = FloatArray(n)
        // (each copy on its own thread: they share nothing but the inputs)
        val got = arrayOfNulls<Triple<Array<FloatArray>, Array<FloatArray>, FloatArray>>(copies.size); var failed: Throwable? = null
        copies.mapIndexed { k, c -> Thread { try { got[k] = forward(c, X, ids, E, n) } catch (e: Throwable) { failed = e } }.also { it.start() } }.forEach { it.join() }
        failed?.let { throw it }
        for (r in got) {
            val (p, l, o) = r!!
            for (i in 0 until n) { for (k in CLS.indices) P[i][k] += p[i][k] / copies.size; for (j in 0 until n) lk[i][j] += l[i][j] / copies.size; no[i] += o[i] / copies.size }
        }
        return decode(W, P, lk, no)
    }

    /** The model's inputs: a row of measures a word ([X]), its word pieces, and for each pair of words twenty measures of how they stand to each other ([E], n*n*20). */
    private fun inputs(W: List<Word>, shapes: Map<Int, FloatArray>): Triple<Array<FloatArray>, List<List<Int>>, FloatArray> {
        val n = W.size
        val L = W.minOf { it.x0 }; val R = W.maxOf { it.x1 }; val w = max(1f, R - L)
        val H = FloatArray(n) { W[it].y1 - W[it].y0 }
        val hs = H.sorted(); val h = max(1.0, if (n % 2 == 1) hs[n / 2].toDouble() else (hs[n / 2 - 1].toDouble() + hs[n / 2]) / 2).toFloat()
        val cx = FloatArray(n) { (W[it].x0 + W[it].x1) / 2 }; val cy = FloatArray(n) { (W[it].y0 + W[it].y1) / 2 }
        val rows = W.map { it.row }.distinct().sorted(); val rank = rows.withIndex().associate { (i, r) -> r to i }; val rk = IntArray(n) { rank.getValue(W[it].row) }
        val v = DoubleArray(n) { W[it].num?.let { m -> abs(m.minor).toDouble() } ?: 0.0 }
        val good = (0 until n).filter { W[it].num != null && W[it].kind !in setOf(Kind.META, Kind.HEADER, Kind.TEXT) }.map { v[it] }
        val big = (good.maxOrNull() ?: 1.0).let { if (it == 0.0) 1.0 else it }
        val by = (0 until n).groupBy { rk[it] }
        val hv = BooleanArray(n) { v[it] > 0 }
        // one number times another on its row, or the rows beside it, is a third: a count, a rate and an amount
        val prod = Array(n) { BooleanArray(n) }; val pq = FloatArray(n); val pr = FloatArray(n); val pu = FloatArray(n)
        for ((r, all) in by) {
            val I = all.filter { hv[it] }; val near = I + listOf(r - 1, r + 1).flatMap { q -> (by[q] ?: emptyList()).filter { hv[it] } }
            for (j in I) for (a in near) {
                val qa = v[a] / 100
                if (a == j || !(qa > 1 && qa <= 99) || abs(qa - Math.rint(qa * 1000) / 1000) > 1e-6) continue
                for (b in near) {
                    if (b == a || b == j || v[b] <= 0) continue
                    if (abs(qa * v[b] - v[j]) <= max(1.0, qa * .5)) { prod[a][j] = true; prod[j][a] = true; prod[b][j] = true; prod[j][b] = true; pq[a] = 1f; pu[b] = 1f; pr[j] = 1f }
                }
            }
        }
        val X = Array(n) { FloatArray(NX) }; val ids = ArrayList<List<Int>>(n)
        for (i in 0 until n) {
            val s = W[i].t; val nm = W[i].num; val le = s.count { it.isLetter() }; val di = s.count { it.isDigit() }; val I = by.getValue(rk[i]); val nums = I.filter { hv[it] }
            val d = nm != null && nm.decimals; val pi = nm != null && nm.plainInt
            val f = floatArrayOf(if (nm != null) 1f else 0f, min(1.5, v[i] / big).toFloat(), if (v[i] >= big) 1f else 0f, if (v[i] > 0) max(-6.0, log10(v[i] / big)).toFloat() else 0f,
                if (d) 1f else 0f, if (pi) 1f else 0f, if (pi && v[i] in 100.0..2000.0) 1f else 0f, if (pi && v[i] == 100.0) 1f else 0f,
                I.indexOf(i).toFloat() / max(1, I.size - 1), if (nums.isNotEmpty() && nums.last() == i) 1f else 0f, nums.size / 4f,
                if ('%' in s) 1f else 0f, if ('@' in s || s.lowercase() == "x" || s.lowercase() == "*") 1f else 0f,
                le.toFloat() / max(1, s.length), di.toFloat() / max(1, s.length), min(le, 12) / 12f, s.count { it.isUpperCase() }.toFloat() / max(1, le),
                (W[i].x0 - L) / w, (W[i].x1 - L) / w, H[i] / h - 1, if ((nm != null && nm.negative) || s.startsWith("(")) 1f else 0f, pq[i], pu[i], pr[i])
            f.copyInto(X[i])
            val k = KINDS.indexOf(W[i].kind); if (k >= 0) X[i][24 + k] = 1f; X[i][24 + KINDS.size] = 1f
            shapes[W[i].row]?.forEachIndexed { j, z -> X[i][37 + j] = z.coerceIn(-8f, 8f) }
            ids += pieces(s)
        }
        val E = FloatArray(n * n * NE)
        for (i in 0 until n) for (j in 0 until n) {
            val o = (i * n + j) * NE
            val dx = (cx[j] - cx[i]) / w; val dl = (W[j].x0 - W[i].x0) / w; val dr = (W[j].x1 - W[i].x1) / w; val dy = (cy[j] - cy[i]) / h
            val ov = (min(W[i].x1, W[j].x1) - max(W[i].x0, W[j].x0)) / w; val oy = (min(W[i].y1, W[j].y1) - max(W[i].y0, W[j].y0)) / h
            val dd = rk[j] - rk[i]; val dj = j - i
            E[o] = dx; E[o + 1] = abs(dx); E[o + 2] = dl.coerceIn(-1f, 1f); E[o + 3] = if (abs(dl) < .02f) 1f else 0f; E[o + 4] = if (abs(dr) < .02f) 1f else 0f
            E[o + 5] = dy.coerceIn(-4f, 4f) / 2; E[o + 6] = dy.coerceIn(-30f, 30f) / 15; E[o + 7] = exp(-(dy * dy).toDouble()).toFloat(); E[o + 8] = ov.coerceIn(-.3f, .5f); E[o + 9] = oy.coerceIn(-1f, 1f)
            E[o + 10] = if (dd == 0) 1f else 0f; E[o + 11] = if (dd == 1) 1f else 0f; E[o + 12] = if (dd == -1) 1f else 0f; E[o + 13] = dd.coerceIn(-8, 8) / 8f
            E[o + 14] = if (dj == 1) 1f else 0f; E[o + 15] = if (dj == -1) 1f else 0f
            E[o + 16] = if (hv[i] && hv[j] && abs(v[j] - v[i]) <= max(2.0, v[j] * .0005)) 1f else 0f; E[o + 17] = if (prod[i][j]) 1f else 0f; E[o + 18] = if (dj > 0) 1f else 0f; E[o + 19] = if (hv[j]) 1f else 0f
        }
        return Triple(X, ids, E)
    }

    /** The sum of a[ao + k] * b[bo + k] for k below [len], four at a time. */
    private fun dot(a: FloatArray, ao: Int, b: FloatArray, bo: Int, len: Int): Float {
        var s0 = 0f; var s1 = 0f; var s2 = 0f; var s3 = 0f; var k = 0
        while (k + 3 < len) { s0 += a[ao + k] * b[bo + k]; s1 += a[ao + k + 1] * b[bo + k + 1]; s2 += a[ao + k + 2] * b[bo + k + 2]; s3 += a[ao + k + 3] * b[bo + k + 3]; k += 4 }
        while (k < len) { s0 += a[ao + k] * b[bo + k]; k++ }
        return (s0 + s1) + (s2 + s3)
    }

    /** out = x W^T + b, for each of [rows] rows of [x] (each [inN] long). */
    private fun linear(x: FloatArray, rows: Int, inN: Int, Wt: FloatArray, b: FloatArray, outN: Int): FloatArray {
        val y = FloatArray(rows * outN)
        for (r in 0 until rows) { val xo = r * inN; val yo = r * outN; for (o in 0 until outN) y[yo + o] = b[o] + dot(x, xo, Wt, o * inN, inN) }
        return y
    }

    private fun norm(x: FloatArray, rows: Int, g: FloatArray, b: FloatArray): FloatArray {
        val y = FloatArray(x.size)
        for (r in 0 until rows) { val o = r * D; var m = 0.0; for (k in 0 until D) m += x[o + k]; m /= D; var s = 0.0; for (k in 0 until D) { val d = x[o + k] - m; s += d * d }
            val inv = 1 / sqrt(s / D + 1e-5); for (k in 0 until D) y[o + k] = ((x[o + k] - m) * inv * g[k] + b[k]).toFloat() }
        return y
    }

    /** One copy on the bill: for each word, how likely each thing; for each pair, how strongly the first belongs to the second's price; for each word, to none. */
    private fun forward(c: Map<String, FloatArray>, X: Array<FloatArray>, ids: List<List<Int>>, E: FloatArray, n: Int): Triple<Array<FloatArray>, Array<FloatArray>, FloatArray> {
        fun p(name: String) = c.getValue(name)
        val emb = p("emb.weight")
        val inp = FloatArray(n * (NX + 48))
        for (i in 0 until n) {
            X[i].copyInto(inp, i * (NX + 48))
            val ws = ids[i]; for (id in ws) for (k in 0 until 48) inp[i * (NX + 48) + NX + k] += emb[id * 48 + k] / ws.size
        }
        var x = linear(inp, n, NX + 48, p("inp.0.weight"), p("inp.0.bias"), D).also { for (k in it.indices) it[k] = gelu(it[k]) }
        x = linear(x, n, D, p("inp.2.weight"), p("inp.2.bias"), D)
        // the pairs' measures, as a nudge to each head's attention in each layer, and to which
        // price a word belongs (worked out pair by pair: a long bill has many pairs; most of a
        // pair's measures are yes-or-no and no, and those are passed over)
        val bias = FloatArray(n * n * LAYERS * HEADS); val le = FloatArray(n * n)
        run {
            val w1 = p("edge.0.weight"); val b1 = p("edge.0.bias"); val w2 = p("edge.2.weight"); val b2 = p("edge.2.bias")
            val v1 = p("le.0.weight"); val c1 = p("le.0.bias"); val v2 = p("le.2.weight"); val c2 = p("le.2.bias")
            val w1t = FloatArray(NE * 48) { val k = it / 48; val o = it % 48; w1[o * NE + k] }
            val v1t = FloatArray(NE * 32) { val k = it / 32; val o = it % 32; v1[o * NE + k] }
            val hid = FloatArray(48); val hid2 = FloatArray(32); val nb = LAYERS * HEADS
            for (pq in 0 until n * n) {
                val e = pq * NE
                b1.copyInto(hid); c1.copyInto(hid2)
                for (k in 0 until NE) {
                    val z = E[e + k]; if (z == 0f) continue
                    val a = k * 48; for (o in 0 until 48) hid[o] += z * w1t[a + o]
                    val b = k * 32; for (o in 0 until 32) hid2[o] += z * v1t[b + o]
                }
                for (o in 0 until 48) hid[o] = gelu(hid[o])
                val out = pq * nb
                for (o in 0 until nb) bias[out + o] = b2[o] + dot(hid, 0, w2, o * 48, 48)
                var s = c2[0]; for (k in 0 until 32) s += gelu(hid2[k]) * v2[k]; le[pq] = s
            }
        }
        val dh = D / HEADS; val scale = 1 / sqrt(dh.toDouble()).toFloat(); val nb = LAYERS * HEADS
        val q = FloatArray(n * dh); val k = FloatArray(n * dh); val v = FloatArray(n * dh); val a = FloatArray(n)
        for (l in 0 until LAYERS) {
            val qkv = linear(norm(x, n, p("n1.$l.weight"), p("n1.$l.bias")), n, D, p("q.$l.weight"), p("q.$l.bias"), 3 * D)
            val att = FloatArray(n * D)
            for (hd in 0 until HEADS) {
                // this head's queries, keys and values, each word's together
                for (i in 0 until n) for (c in 0 until dh) { val o = i * 3 * D + hd * dh + c; q[i * dh + c] = qkv[o]; k[i * dh + c] = qkv[o + D]; v[i * dh + c] = qkv[o + 2 * D] }
                for (i in 0 until n) {
                    var mx = Float.NEGATIVE_INFINITY; val qi = i * dh; val bi = i * n * nb + l * HEADS + hd
                    for (j in 0 until n) { val s = dot(q, qi, k, j * dh, dh) * scale + bias[bi + j * nb]; a[j] = s; if (s > mx) mx = s }
                    var z = 0f; for (j in 0 until n) { a[j] = exp((a[j] - mx).toDouble()).toFloat(); z += a[j] }
                    val o = i * D + hd * dh
                    for (j in 0 until n) { val wgt = a[j] / z; val vj = j * dh; for (c in 0 until dh) att[o + c] += wgt * v[vj + c] }
                }
            }
            val o = linear(att, n, D, p("o.$l.weight"), p("o.$l.bias"), D); for (k in x.indices) x[k] += o[k]
            val f1 = linear(norm(x, n, p("n2.$l.weight"), p("n2.$l.bias")), n, D, p("f.$l.0.weight"), p("f.$l.0.bias"), 2 * D).also { for (k in it.indices) it[k] = gelu(it[k]) }
            val f2 = linear(f1, n, 2 * D, p("f.$l.3.weight"), p("f.$l.3.bias"), D); for (k in x.indices) x[k] += f2[k]
        }
        x = norm(x, n, p("ln.weight"), p("ln.bias"))
        val logits = linear(x, n, D, p("cl.weight"), p("cl.bias"), CLS.size)
        val P = Array(n) { i -> val r = FloatArray(CLS.size) { logits[i * CLS.size + it] }; val m = r.max(); var z = 0.0; for (k in r.indices) { r[k] = exp((r[k] - m).toDouble()).toFloat(); z += r[k] }; for (k in r.indices) r[k] = (r[k] / z).toFloat(); r }
        val A = linear(x, n, D, p("a.weight"), p("a.bias"), 48); val B = linear(x, n, D, p("b.weight"), p("b.bias"), 48)
        val lk = Array(n) { i -> FloatArray(n) { j -> dot(A, i * 48, B, j * 48, 48) / 7 + le[i * n + j] } }
        val no = linear(x, n, D, p("no.weight"), p("no.bias"), 1)
        return Triple(P, lk, no)
    }

    private fun qty(s: String): BigDecimal? = s.replace(Regex("[^0-9.,]"), "").replace(',', '.').trim('.').toBigDecimalOrNull()

    /** The answer as lines: one thing of each kind a row, every item with the words that chose its price; then a round-off or tip as the words call it. */
    private fun decode(W: List<Word>, P0: Array<FloatArray>, lk: Array<FloatArray>, no: FloatArray): List<Said> {
        val n = W.size
        val P = Array(n) { P0[it].copyOf() }
        for (i in 0 until n) if (W[i].num == null || '%' in W[i].t) for (k in MONEY) P[i][k] = 0f
        val c = IntArray(n) { i -> P[i].indices.maxBy { P[i][it] } }
        val mon = W.filter { it.num != null && it.kind !in setOf(Kind.META, Kind.HEADER, Kind.TEXT) }.map { it.num!! }
        val paise = mon.size >= 4 && mon.count { it.decimals } * 10 >= mon.size * 3
        val byRow = LinkedHashMap<Int, MutableList<Int>>()
        for (i in 0 until n) if (c[i] in MONEY && CLS[c[i]] != "QTY" && CLS[c[i]] != "UNIT") byRow.getOrPut(W[i].row) { mutableListOf() } += i
        val keep = sortedSetOf<Int>()
        for ((_, I) in byRow) for (k in I.map { c[it] }.toSet()) {
            val of = I.filter { c[it] == k }
            // (the first of the surest, as Python's max)
            keep += of.maxWith(compareBy<Int>({ if (P[it][c[it]] > .5f) 1 else 0 }, { if (CLS[k] != "PRICE") it.toDouble() else P[it][c[it]].toDouble() }))
        }
        val pr = keep.filter { CLS[c[it]] == "PRICE" }; val own = pr.associateWith { mutableListOf<Int>() }
        for (i in 0 until n) if (c[i] in ITEMISH && CLS[c[i]] != "SUBNAME" && pr.isNotEmpty()) {
            val s = pr.map { lk[i][it] }; val b = s.indices.maxBy { s[it] }
            if (s[b] > no[i]) own.getValue(pr[b]) += i
        }
        val out = mutableListOf<Said>()
        for (i in keep.sortedWith(compareBy({ W[it].row }, { it }))) {
            val t = W[i]; val k = CLS[c[i]]; val num = t.num!!; val v = if (num.negative) -num.minor else num.minor
            if (k != "PRICE") { out += Said(k, t.row, v); continue }
            val mine = own.getValue(i)
            // a long run of digits on its own in a name is a stock or tax code, not part of it
            val nm = mine.sorted().filter { CLS[c[it]] == "NAME" && !Regex("""[#:]?\d{4,}[:.]?""").matches(W[it].t) }.joinToString(" ") { W[it].t }
            val q = mine.filter { CLS[c[it]] == "QTY" }; val u = mine.filter { CLS[c[it]] == "UNIT" }
            // a bare whole number on a bill priced in paise: a code, not a price
            if (nm.isEmpty() && q.isEmpty() && u.isEmpty() && paise && !num.decimals) continue
            var qv = if (q.isNotEmpty()) qty(W[q.maxBy { P[it][c[it]] }].t) else null
            var uv = if (u.isNotEmpty()) W[u.maxBy { P[it][c[it]] }].num!!.minor else null
            // the row's numbers must multiply out: the model's count times a rate is the amount; a weight (1.725 x 24.00) counts as one.
            // (all in paise: a count read with paise is in hundredths, so count x rate is 100 times the amount, and the
            // allowance, two paise or one part in 2,000, is 100 times too)
            val near = (mine.toSet() + (0 until n).filter { W[it].row == t.row }).sorted().filter { it != i && W[it].num != null && W[it].num!!.minor > 0 }
            var best: Triple<BooleanArray, Long, Long>? = null
            for (a in near) {
                val qa = W[a].num!!.minor
                for (b in near) {
                    if (a == b || (qa.toBigInteger() * W[b].num!!.minor.toBigInteger() - (v * 100).toBigInteger()).abs() > maxOf(200L, v / 20).toBigInteger()) continue
                    val sc = booleanArrayOf(qa % 100 == 0L && qa in 100L..99_900L, CLS[c[a]] == "QTY", W[a].num!!.plainInt, qa <= 2000)
                    if (best == null || greater(sc, best.first)) best = Triple(sc, qa, W[b].num!!.minor)
                }
            }
            fun whole(q: BigDecimal) = q.signum() != 0 && q.stripTrailingZeros().scale() <= 0
            if (best != null && best.first[0] && (best.first[1] || best.first[2])) { qv = BigDecimal.valueOf(best.second, 2); uv = best.third }
            else if (best != null && !best.first[0] && qv != null && qv.signum() != 0 && !whole(qv)) qv = BigDecimal.ONE
            else if (uv != null && uv != 0L && abs(uv - v) <= 2 && qv != null && qv > BigDecimal.ONE) qv = BigDecimal.ONE
            if (qv == null && uv != null && uv != 0L && uv < v && v % uv == 0L && v / uv < 100) qv = BigDecimal.valueOf(v / uv)
            val cnt = qv?.takeIf { whole(it) }?.toLong(); val rate = uv
            val alt = if (cnt != null && rate != null && rate != 0L && abs(cnt * rate - v) > max(2L, cnt)) cnt * rate else 0L
            out += Said("ITEM", t.row, v, if (cnt != null && cnt in 1L..999L) cnt.toInt() else 1, alt, q.isNotEmpty() || u.isNotEmpty(), nm.replace(Regex("""\s+"""), " "))
        }
        // a row today's words call a round-off or a tip stays one
        val rt = LinkedHashMap<Int, Said>()
        for (t in W) if ((t.kind == Kind.ROUND || t.kind == Kind.TIP) && t.num != null) rt[t.row] = Said(t.kind.name, t.row, if (t.num.negative) -t.num.minor else t.num.minor)
        return (out.filter { it.row !in rt } + rt.values).sortedBy { it.row }
    }

    private fun greater(a: BooleanArray, b: BooleanArray): Boolean { for (k in a.indices) if (a[k] != b[k]) return a[k]; return false }

}

/** The bill as the model reads it, in place of what the words say; a sum keeps what the parser knows of it (strong or not, its other reading). */
internal fun graphRaw(r: RawReceipt, said: List<Said>, seen: Seen? = null): RawReceipt {
    // where the list of things bought begins: under the heading of its columns ("QTY  PRODUCT  AMOUNT"),
    // the last such heading above the first sum with something said bought under it
    val firstSum = said.firstOrNull { it.what == "SUBTOTAL" || it.what == "TOTAL" }?.row ?: Int.MAX_VALUE
    val listFrom = seen?.rows?.withIndex()?.lastOrNull { (i, s) -> s.kind == Kind.HEADER && i < firstSum && said.any { it.what == "ITEM" && it.row in i + 1 until firstSum } }?.index ?: -1
    if (r.entries.isEmpty() && r.sums.isNotEmpty()) return r   // a slip: its words are its layout
    val items = mutableListOf<ReadItem>(); val adj = mutableListOf<Adjustment>(); val sums = mutableListOf<PrintedSum>(); val paid = mutableListOf<Long>(); val change = mutableListOf<Long>(); val es = mutableListOf<Entry>()
    for (x in said) {
        val row = x.row; val v = x.v
        when (x.what) {
            "ITEM" -> { val it = ReadItem(cleanName(x.name).ifEmpty { "Item" }, v, x.count, after = sums.size, alt = x.alt.takeIf { it > 0 }, row = row, counted = x.counted); items += it; es += Entry(What.ITEM, row, v, item = it, outside = row < listFrom) }
            "SUBTOTAL", "TOTAL" -> { val was = r.sums.firstOrNull { it.row == row && it.amount == v }; val p = PrintedSum(v, if (x.what == "SUBTOTAL") 0 else maxOf(1, was?.label ?: 1), was?.alt, was?.whole ?: false, row); sums += p; es += Entry(What.SUM, row, v, p.label, sum = p) }
            "TAX", "CHARGE", "DISCOUNT", "ROUND", "TIP" -> { val k = Kind.valueOf(x.what); val z = Adjustment(k, if (k == Kind.DISCOUNT) -abs(v) else v, sums.size, row); adj += z; es += Entry(What.ADDED, row, z.amount, adj = z) }
            "PAYMENT" -> { paid += v; es += Entry(What.PAID, row, v) }
            "CHANGE" -> { change += v; es += Entry(What.CHANGE, row, v) }
        }
    }
    return r.copy(items = items, adjustments = adj, sums = sums, subtotals = sums.filter { it.label == 0 }.map { it.amount }, totals = sums.filter { it.label > 0 }.map { it.amount to (it.label == 2) }, paid = paid, change = change,
        aside = emptyList(), entries = es, tips = adj.filter { it.kind == Kind.TIP }.map { it.amount }, orderSlip = false)
}

// exact decimals for percentages on a line
private val SIXTY = BigDecimal(60)
private val ONE_HALF = BigDecimal("1.5")
private val LOOSE = BigDecimal("0.004")
private val CLOSE = BigDecimal("0.001")
private val TAX_RATES = listOf("2.5", "5", "6", "9", "10", "11", "12.5", "14", "18").map { BigDecimal(it) }
