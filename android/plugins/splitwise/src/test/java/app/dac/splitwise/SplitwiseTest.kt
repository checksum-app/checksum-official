package app.dac.splitwise

import app.dac.plugin.DraftItem
import app.dac.plugin.GroupDraft
import app.dac.plugin.GroupFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.random.Random

/** Files made to look like Splitwise's, with made-up people. */
class SplitwiseTest {
    private val today = LocalDate.of(2026, 12, 12)
    private fun read(text: String, name: String = "x.csv") = readSplitwise(name, text.toByteArray(), today)
    private val DraftItem.paid get() = paidBy.map { it.name to it.amount }
    private val DraftItem.owed get() = owedBy.map { it.name to it.amount }

    private fun net(g: GroupDraft): Map<String, Long> {
        val m = g.people.associateWith { 0L }.toMutableMap()
        g.items.forEach { i ->
            i.paidBy.forEach { m[it.name] = m.getValue(it.name) + it.amount }
            i.owedBy.forEach { m[it.name] = m.getValue(it.name) - it.amount }
        }
        return m
    }

    private fun fails(bytes: ByteArray): String {
        val e = runCatching { readSplitwise("x.csv", bytes, today) }.exceptionOrNull()
        assertTrue("$e", e is IllegalArgumentException)
        return e!!.message!!
    }

    private val head = "Date,Description,Category,Cost,Currency,Asha,Bala,Chirag\n\n"

    @Test fun sharesAreWorkedOutFromTheBalances() {
        val f = read(
            head + "2024-05-01,Dinner,Dining out,90.00,INR,60.00,-30.00,-30.00\n" +
                "2024-05-02,\"Cab, \"\"airport\"\"\",Taxi,40.00,INR,0.00,40.00,-40.00\n" +
                "2024-05-03,Villa,Hotel,150.00,INR,25.00,25.00,-50.00\n" +
                "2024-05-04,Bala paid Asha,Payment,10.00,INR,-10.00,10.00,0.00\n\n" +
                "2024-05-04,Total balance, , ,INR,75.00,45.00,-120.00\n",
            "goa-trip_2024-05-04_export.csv",
        )
        val g = f.groups.single()
        assertEquals("Goa trip", f.name)
        assertEquals(listOf("Asha" to 9000L), g.items[0].paid)
        assertEquals(listOf("Asha" to 3000L, "Bala" to 3000L, "Chirag" to 3000L), g.items[0].owed)
        // paid for somebody else only
        assertEquals(listOf("Bala" to 4000L) to listOf("Chirag" to 4000L), g.items[1].paid to g.items[1].owed)
        assertEquals("Cab, \"airport\"", g.items[1].note)
        // two payers of an equal split
        assertEquals(listOf("Asha" to 7500L, "Bala" to 7500L), g.items[2].paid)
        assertEquals(listOf("Asha" to 5000L, "Bala" to 5000L, "Chirag" to 5000L), g.items[2].owed)
        assertTrue(g.notes.single().contains("1 expense is worked out"))
        val p = g.items[3]
        assertEquals(listOf(true, null, listOf("Bala" to 1000L), listOf("Asha" to 1000L)), listOf(p.payment, p.note, p.paid, p.owed))
        assertEquals(listOf("2024-05-01", "2024-05-02", "2024-05-03", "2024-05-04"), g.items.map { it.day })
        assertEquals(net(g), g.balances)
        assertTrue(f.leftOut.isEmpty() && f.notes.isEmpty())
    }

    /** Splitwise rounds each cell by itself: 1.55 two ways is 0.78 and -0.77. */
    @Test fun roundingNeverBreaksARowOrDrifts() {
        val start = "Date,Description,Category,Cost,Currency,A,B\n" +
            (1..28).joinToString("") { "2024-02-%02d,Tea,General,1.55,EUR,0.78,-0.77\n".format(it) }
        val f = read(start + "2024-02-28,Total balance, , ,EUR,21.70,-21.70\n")
        val g = f.groups.single()
        assertTrue(f.leftOut.isEmpty())
        assertEquals("the stray cents land where Splitwise has them", g.balances, net(g))
        g.items.forEach { i -> assertEquals(155L to 155L, i.paidBy.sumOf { it.amount } to i.owedBy.sumOf { it.amount }) }
        // nothing to aim at: nobody collects all the odd cents
        val bare = read(start).groups.single()
        assertNull(bare.balances)
        assertTrue("${net(bare)}", net(bare).getValue("A") in 28L * 77 + 12..28L * 78 - 12)
    }

    @Test fun rowsThatMakeNoSenseAreReportedNotGuessed() {
        val f = read(
            head + "2024-05-01,Good,General,90.00,INR,60.00,-30.00,-30.00\n" +
                "2024-05-02,Doesn't add up,General,90.00,INR,60.00,-30.00,0.00\n" +
                "2024-05-03,Own lunch,General,12.00,INR,0.00,0.00,0.00\n" +
                "2024-05-04,Broken,General,12.00,INR,abc,0.00,0.00\n" +
                "2024-05-05,No money,General,12.00,,6.00,-6.00,0.00\n" +
                "2024-05-06,Cost?,General,twelve,INR,6.00,-6.00,0.00\n" +
                "someday,No date,General,12.00,INR,6.00,-6.00,0.00\n" +
                "2199-01-01,Future,General,12.00,INR,6.00,-6.00,0.00\n" +
                "1999-12-31,Long ago,General,12.00,INR,6.00,-6.00,0.00\n" +
                "2024-05-07,Huge,General,99999999999999.00,INR,1.00,-1.00,0.00\n" +
                "2024-05-08,Endless,General,${"9".repeat(40)},INR,1.00,-1.00,0.00\n",
        )
        assertEquals(setOf("Doesn't add up", "Broken", "No money", "Cost?", "Huge", "Endless"), f.leftOut.map { it.what }.toSet())
        assertEquals("the line a spreadsheet shows", "Row 6", f.leftOut.single { it.what == "Broken" }.where)
        assertTrue(f.notes.single().startsWith("1 row changed nobody's balance"))
        // money without a usable date still comes over, undated
        assertEquals(listOf("2024-05-01", null, null, null), f.groups.single().items.map { it.day })
    }

    @Test fun otherLanguagesSpreadsheetsAndEncodings() {
        // German headers; saved again with semicolons and decimal commas
        val de = read(
            "Datum;Beschreibung;Kategorie;Kosten;Währung;Jörg;Anna\n01.02.2024;Miete;Miete;1.200,50;EUR;600,25;-600,25\n" +
                "13.02.2024;Anna bezahlte;Zahlung;100,00;EUR;-100,00;100,00\n;Gesamtsaldo;;;EUR;500,25;-500,25\n",
        ).groups.single()
        assertEquals(listOf("Jörg" to 120_050L), de.items[0].paid)
        assertEquals("2024-02-01", de.items[0].day)
        assertTrue(de.items[1].payment)
        assertEquals(de.balances, net(de))
        // American dates from a spreadsheet, told apart by the order of the file
        val us = read("Date,Description,Category,Cost,Currency,Friend,Me\n,,,,,,\n7/8/18,Rent,Rent,500,USD,-250,250\n8/1/18,Lights,General,10,USD,5,-5\n9/2/18,Tea,General,10,USD,5,-5\n")
        assertEquals(listOf("2018-07-08", "2018-08-01", "2018-09-02"), us.groups.single().items.map { it.day })
        // UTF-16, a byte order mark, and Windows line ends
        val plain = head + "2024-05-01,चाय,General,9.00,INR,6.00,-3.00,-3.00\n"
        val wide = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + plain.toByteArray(Charsets.UTF_16LE)
        val marked = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + plain.toByteArray()
        for (b in listOf(wide, marked, plain.replace("\n", "\r\n").toByteArray())) {
            assertTrue(isSplitwise(b))
            assertEquals("चाय", readSplitwise("x.csv", b, today).groups.single().items.single().note)
        }
        // an older encoding
        val old = plain.replace("चाय", "Café").toByteArray(Charsets.ISO_8859_1)
        assertEquals("Café", readSplitwise("x.csv", old, today).groups.single().items.single().note)
    }

    @Test fun namesStayUsableAndApart() {
        val long = "x".repeat(60)
        val face = "🙂".repeat(50)   // two units each: never cut in half
        val people = read(
            "Date,Description,Category,Cost,Currency, Raj  Kumar ,raj kumar,,$long,$long,$face\n2024-05-01,Tea,General,6.00,INR,5.00,-1.00,-1.00,-1.00,-1.00,-1.00\n",
        ).groups.single().people
        assertEquals(listOf("Raj Kumar", "raj kumar 2", "Person 3"), people.take(3))
        assertTrue(people[4].endsWith(" 2") && people.all { it.codePointCount(0, it.length) <= GroupFile.MAX_NAME })
        assertEquals(face.take(80), people[5])
    }

    @Test fun longDescriptionsAreCutNotRefused() {
        val note = read(head + "2024-05-01,${"tea ".repeat(90)},General,90.00,INR,60.00,-30.00,-30.00\n").groups.single().items.single().note!!
        assertTrue(note.endsWith("…") && note.length <= GroupFile.MAX_NOTE)
    }

    @Test fun eachCurrencyIsItsOwnGroup() {
        val f = read(
            head + "2024-05-01,Dinner,General,90.00,INR,60.00,-30.00,-30.00\n2024-05-01,Tea,General,9.00,INR,6.00,-3.00,-3.00\n" +
                "2024-05-02,Museum,General,20.00,EUR,10.00,-10.00,0.00\n" +
                "2024-05-02,Total balance, , ,EUR,10.00,-10.00,0.00\n2024-05-02,Total balance, , ,INR,66.00,-33.00,-33.00\n",
        )
        assertEquals(listOf("INR" to 3, "EUR" to 2), f.groups.map { it.currency to it.people.size })
        f.groups.forEach { g -> assertTrue(g.balances!!.all { (n, v) -> (net(g)[n] ?: 0L) == v }) }
    }

    @Test fun otherFilesAreTurnedAway() {
        val junk = listOf(
            "", "hello", "a,b,c\n1,2,3\n", "Date,Description,Category,Cost,Currency,A,B\n",
            "Date,Amount,Balance,Type,Cur,Ref\n2024-01-01,5,10,12,x,y\n", "\"unclosed,quote\n,,,,,",
        )
        for (j in junk) {
            fails(j.toByteArray())
            assertFalse(j, isSplitwise(j.toByteArray()))
        }
        assertTrue(fails("PK\u0003\u0004rest".toByteArray()).contains("Excel"))
        fails(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
        fails(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x41))
        assertTrue(fails((head + "2024-05-01,T,G,9.00,INR,6.00,-3.00,-3.00\n".repeat(20_001)).toByteArray()).contains("20000 rows"))
        // Checksum's own updates, and anything else that isn't text
        assertFalse(isSplitwise("DACX2".toByteArray() + ByteArray(64)))
    }

    /**
     * Histories made up at random, written out the way Splitwise would (every cell rounded by
     * itself, so rows are off by a unit here and there) and read back.
     */
    @Test fun randomHistoriesKeepTheirBalances() {
        val rng = Random(7)
        fun money(v: Long) = (if (v < 0) "-" else "") + "${abs(v) / 100}." + "%02d".format(abs(v) % 100)
        repeat(300) { round ->
            val n = 2 + rng.nextInt(7)
            val text = StringBuilder("Date,Description,Category,Cost,Currency,${(0 until n).joinToString(",") { "P$it" }}\n\n")
            val sum = LongArray(n)
            var real = 0
            for (k in 0 until 60) {
                val cost = 1 + rng.nextLong(if (rng.nextInt(4) == 0) 50 else 500_000)
                // one to three payers, anyone's share by weight, each person's net rounded alone
                val payers = 1 + rng.nextInt(minOf(3, n))
                val w = List(n) { rng.nextInt(4) }
                val all = w.sum()
                if (all == 0) continue
                val cells = List(n) { i -> ((if (i < payers) cost.toDouble() / payers else 0.0) - cost.toDouble() * w[i] / all).roundToLong() }
                cells.forEachIndexed { i, c -> sum[i] += c }
                real++
                text.append("2025-01-").append("%02d".format(1 + k / 3)).append(",Item $k,General,${money(cost)},INR,${cells.joinToString(",") { money(it) }}\n")
            }
            // what Splitwise shows at the end adds up, so any stray units are taken out somewhere
            val stray = sum.sum()
            sum[0] -= stray
            text.append("\n2025-01-31,Total balance, , ,INR,${sum.joinToString(",") { money(it) }}\n")

            val f = read(text.toString())
            val g = f.groups.single()
            // (a row of nothing but stray units can't be made sense of, or comes to nothing)
            assertTrue("${f.leftOut}", f.leftOut.all { "add up" in it.why })
            val none = f.notes.firstOrNull()?.substringBefore(' ')?.toInt() ?: 0
            assertEquals(real, g.items.size + f.leftOut.size + none)
            g.items.forEach { i ->
                assertEquals(i.paidBy.sumOf { it.amount }, i.owedBy.sumOf { it.amount })
                assertTrue((i.paidBy + i.owedBy).all { it.amount > 0 })
            }
            val off = net(g).maxOf { (p, v) -> abs(v - g.balances!!.getValue(p)) }
            assertTrue("round $round: off by $off, stray $stray", off <= maxOf(abs(stray), (f.leftOut.size + none) * n + 1L))
        }
    }

    /** Whatever is in the file, reading it ends in an answer, and what it gives adds up. */
    @Test fun damagedFilesNeverCrashIt() {
        val rng = Random(42)
        val good = (
            head + "2024-05-01,Dinner,Dining out,90.00,INR,60.00,-30.00,-30.00\n2024-05-01,Cab,Taxi,40.00,INR,0.00,40.00,-40.00\n" +
                "2024-05-03,Villa,Hotel,150.00,INR,25.00,25.00,-50.00\n2024-05-04,Bala paid Asha,Payment,10.00,INR,-10.00,10.00,0.00\n" +
                "2024-05-05,Museum,General,20.00,EUR,10.00,-10.00,0.00\n\n2024-05-05,Total balance, , ,INR,75.00,45.00,-120.00\n"
            ).toByteArray()
        var read = 0
        for (round in 0 until 20_000) {
            var b = good
            for (hit in 0..rng.nextInt(12)) {
                if (b.size < 2) break
                val i = rng.nextInt(b.size)
                b = when (rng.nextInt(if (rng.nextInt(6) == 0) 4 else 3)) {
                    0 -> b.copyOf().also { it[i] = rng.nextInt(256).toByte() }
                    1 -> b.copyOfRange(0, i) + b.copyOfRange(i + 1, b.size)
                    2 -> b.copyOfRange(0, i) + ",\"\n-.;9"[rng.nextInt(7)].code.toByte() + b.copyOfRange(i, b.size)
                    else -> b.copyOf(maxOf(i, 1))
                }
            }
            val r = runCatching { readSplitwise("x.csv", b, today) }
            r.exceptionOrNull()?.let { assertTrue("$it", it is IllegalArgumentException) }
            val f = r.getOrNull() ?: continue
            read++
            f.groups.forEach { g ->
                assertEquals(0L, net(g).values.sum())
                g.items.forEach { i -> assertEquals(i.paidBy.sumOf { it.amount }, i.owedBy.sumOf { it.amount }) }
            }
        }
        assertTrue("only $read were readable", read > 2_000)
    }

    @Test fun theGroupIsNamedAfterTheFile() {
        assertEquals("Goa trip", groupNameFrom("goa-trip_2024-05-01_export.csv"))
        assertEquals("Goa trip", groupNameFrom("goa-trip_2024-05-01_export (1).csv"))
        assertEquals("Flat 402", groupNameFrom("Flat 402.csv"))
        for (nothing in listOf("export.csv", "2024-05-01_export.csv", "")) assertNull(groupNameFrom(nothing))
        // a word that only starts like one it drops stays
        assertEquals("Exporters club", groupNameFrom("exporters_club_export.csv"))
        assertEquals(40, groupNameFrom("a".repeat(90) + ".csv")!!.length)
    }
}
