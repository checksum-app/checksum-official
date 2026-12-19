package app.dac

import app.dac.sync.CloudSync
import app.dac.ui.Calc
import app.dac.ui.ItemDraft
import app.dac.ui.extractCode
import app.dac.ui.packDrafts
import app.dac.ui.packScan
import app.dac.ui.paidNote
import app.dac.ui.middle
import app.dac.ui.panRoom
import app.dac.ui.grouped
import app.dac.ui.kb
import app.dac.ui.qrFrames
import app.dac.ui.rupees
import app.dac.ui.rupeesShort
import app.dac.ui.serialNo
import app.dac.ui.split
import app.dac.ui.tidyLabel
import app.dac.ui.troubleFor
import app.dac.ui.unpackDrafts
import app.dac.ui.unpackScan
import app.dac.ui.usesPrintedTotal
import app.dac.plugin.DraftLine
import app.dac.plugin.ExpenseDraft
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertFalse
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.random.Random

/**
 * The app's own logic, the parts in plain Kotlin: the price pad's maths, the cloud file's
 * wrapper, the animated QR's frames, codes pulled out of pasted messages, and amounts shown in
 * currencies other than the rupee (the rupee's grouping is Rust's, tested there). Fixed cases
 * first, then thousands of random ones that only check what must always hold.
 */
class AppLogicTest {
    private val rng = Random(20261210)

    // ---------------------------------------------------------------- a bill's photo, full screen

    @Test
    fun aZoomedPhotoStopsAtItsEdges() {
        val room = IntSize(1000, 2000)
        assertEquals(Offset.Zero, panRoom(IntSize(500, 1000), room, 1f))         // fits exactly: nowhere to go
        assertEquals(Offset(500f, 1000f), panRoom(IntSize(500, 1000), room, 2f))
        assertEquals(Offset(500f, 0f), panRoom(IntSize(1000, 1000), room, 2f))   // as tall as the screen now, no more
        assertEquals(Offset.Zero, panRoom(IntSize(0, 0), room, 3f))              // not loaded yet
    }

    @Test
    fun aTilesMiddleIsByAreaNotByCorners() {
        val square = listOf(Offset(0f, 0f), Offset(10f, 0f), Offset(10f, 10f), Offset(0f, 10f))
        assertEquals(Offset(5f, 5f), middle(square))
        // more corners along one side don't pull it over
        val m = middle(listOf(Offset(0f, 0f), Offset(10f, 0f), Offset(10f, 10f), Offset(0f, 10f), Offset(0f, 7f), Offset(0f, 5f), Offset(0f, 3f)))
        assertEquals(5f, m.x, 0.01f)
        assertEquals(5f, m.y, 0.01f)
        assertEquals(Offset(1f, 1f), middle(listOf(Offset(1f, 1f), Offset(2f, 2f), Offset(3f, 3f))))   // no area at all
    }

    // ---------------------------------------------------------------- the price pad

    private fun typed(vararg keys: String): String {
        var e = ""
        var c = 0
        for (k in keys) { val (e2, c2) = Calc.edit(e, c, k); e = e2; c = c2 }
        return e
    }

    private fun value(e: String) = Calc.eval(e)?.let(Calc::plain)

    @Test fun padMaths() {
        assertEquals("14", value("2+3×4"))
        assertEquals("0.3", value("0.1+0.2"))
        assertEquals("3.33", value("10÷3"))
        assertEquals("1", value("1÷3×3"))            // rounded once, at the end
        assertEquals("0.01", value("0.005×2"))
        assertEquals("100", value("100×"))           // a trailing operator is ignored
        assertEquals("12", value("12."))
        assertNull(value("5÷0"))
        assertNull(value("1−2"))                     // below zero isn't an amount
        assertEquals("0", value("2−2"))
        assertNull(value(""))
        assertEquals("1250.5", value("1000+250.50"))
    }

    @Test fun padTyping() {
        assertEquals("0.5", typed(".", "5"))
        assertEquals("5", typed("0", "5"))           // no leading zero
        assertEquals("1.5", typed("1", ".", ".", "5"))  // a second point does nothing
        assertEquals("1.25", typed("1", ".", "2", "5", "9"))  // a third decimal does nothing
        assertEquals("", typed("+"))                 // nothing to operate on yet
        assertEquals("5×", typed("5", "+", "×"))     // operators swap
        assertEquals("", typed("5", "+", "AC"))
        assertEquals("5", typed("5", "+", "⌫"))
    }

    /** Deleting the operator between two decimals would merge them into "1.52.25": refused. */
    @Test fun padNeverMergesDecimals() {
        val (e, c) = Calc.edit("1.5+2.25", 4, "⌫")
        assertEquals("1.5+2.25", e)
        assertEquals(4, c)
    }

    /** Exact decimal reference for the pad: × and ÷ first, then + and −, rounded half up at the end. */
    private fun reference(e: String): BigDecimal? {
        val t = e.trimEnd { it in Calc.OPS || it == '.' }
        if (t.isEmpty()) return null
        val terms = mutableListOf<Pair<Char, String>>()
        var sign = '+'
        var cur = StringBuilder()
        for ((i, ch) in t.withIndex()) {
            if ((ch == '+' || ch == '−') && i > 0 && cur.isNotEmpty() && cur.last() !in "×÷") {
                terms += sign to cur.toString(); sign = ch; cur = StringBuilder()
            } else cur.append(ch)
        }
        terms += sign to cur.toString()
        var acc = BigDecimal.ZERO
        for ((s, term) in terms) {
            val parts = Regex("[×÷]").split(term)
            val ops = term.filter { it in "×÷" }
            var v = parts[0].toBigDecimalOrNull() ?: return null
            for ((j, op) in ops.withIndex()) {
                val b = parts[j + 1].toBigDecimalOrNull() ?: return null
                v = if (op == '×') v.multiply(b) else { if (b.signum() == 0) return null; v.divide(b, 10, RoundingMode.HALF_UP) }
            }
            acc = if (s == '+') acc.add(v) else acc.subtract(v)
        }
        return acc.setScale(2, RoundingMode.HALF_UP).takeIf { it.signum() >= 0 }
    }

    @Test fun padAgreesWithExactArithmetic() {
        repeat(20_000) {
            val n = 1 + rng.nextInt(5)
            val e = buildString {
                repeat(n) { i ->
                    if (i > 0) append(Calc.OPS[rng.nextInt(4)])
                    append(rng.nextInt(0, 100_000))
                    if (rng.nextBoolean()) append('.').append(rng.nextInt(0, 100).toString().padStart(rng.nextInt(1, 3), '0').take(2))
                }
            }
            assertEquals("for $e", reference(e), Calc.eval(e))
        }
    }

    /** "12+5" with the 12 deleted: "+5" still takes keys, and is fixed by typing the number again. */
    @Test fun thePadWorksAfterDeletingTheFirstNumber() {
        var s = "12+5" to 2
        repeat(2) { s = Calc.edit(s.first, s.second, "⌫") }
        assertEquals("+5" to 0, s)
        assertEquals("+52", Calc.edit("+5", 2, "2").first)
        assertEquals("5++23", Calc.edit("5++2", 4, "3").first)
        assertEquals("7+5", Calc.edit("+5", 0, "7").first)
        assertEquals("+5", Calc.edit("+5", 0, "×").first)
    }

    /** Yen has no smaller unit. */
    @Test fun yenIsWhole() {
        assertEquals("¥1,500", rupees(150_000, "JPY"))
        assertEquals("¥333.33", rupees(33_333, "JPY"))
        assertEquals("€1,500.00", rupees(150_000, "EUR"))
    }

    /** Any keys at any caret: the line stays readable and the pad never throws. */
    @Test fun padSurvivesRandomKeys() {
        val keys = listOf("0", "1", "5", "9", ".", "+", "−", "×", "÷", "⌫", "⌫", "AC")
        repeat(3_000) {
            var e = ""
            var c = 0
            repeat(60) {
                val (e2, c2) = Calc.edit(e, rng.nextInt(-2, e.length + 3), keys[rng.nextInt(keys.size)])
                e = e2; c = c2
                assertTrue("caret $c in \"$e\"", c in 0..e.length)
                assertTrue("too long: $e", e.length <= 32)
                for (num in e.split('+', '−', '×', '÷')) {
                    assertTrue("number $num in $e", num.count { it == '.' } <= 1 && num.substringAfter('.', "").length <= 2)
                }
                val v = Calc.eval(e)
                if (v != null) assertTrue("value of $e: $v", v.signum() >= 0 && v.scale() == 2)
            }
        }
    }

    // ---------------------------------------------------------------- the cloud file

    @Test fun cloudFileRoundTrips() {
        repeat(2_000) {
            val updates = rng.nextBytes(rng.nextInt(0, 400))
            val photos = if (rng.nextBoolean()) rng.nextBytes(rng.nextInt(1, 300)) else null
            val file = CloudSync.wrap(updates, photos)
            assertArrayEquals(updates, CloudSync.unwrap(file))
            if (photos != null) assertArrayEquals(photos, CloudSync.photoSection(file)) else assertNull(CloudSync.photoSection(file))
            // written in place over a longer old file: the old tail is ignored
            val tail = file + rng.nextBytes(rng.nextInt(1, 200))
            assertArrayEquals(updates, CloudSync.unwrap(tail))
            // cut short by a write that didn't finish: never mistaken for a whole file
            if (file.size > 9) {
                val cut = file.copyOf(rng.nextInt(5, 9 + updates.size).coerceAtMost(file.size - 1))
                val u = CloudSync.unwrap(cut)
                assertTrue(u == null || u.contentEquals(updates))
            }
        }
    }

    @Test fun cloudFileSurvivesGarbage() {
        repeat(20_000) {
            val head = if (rng.nextBoolean()) "DACC1".toByteArray() else ByteArray(0)
            val b = head + rng.nextBytes(rng.nextInt(0, 40))
            // lengths that point anywhere, including past the end and below zero
            CloudSync.unwrap(b)
            CloudSync.photoSection(b)
        }
        val huge = "DACC1".toByteArray() + byteArrayOf(0x7f, -1, -1, -1) + ByteArray(8)
        assertNull(CloudSync.unwrap(huge))
        assertNull(CloudSync.photoSection(huge))
    }

    // ---------------------------------------------------------------- animated QR and pasted codes

    @Test fun qrFramesJoinBackIntoTheCode() {
        repeat(300) {
            val code = "DACU1:" + String(CharArray(rng.nextInt(0, 5_000)) { "abcXYZ019-_"[rng.nextInt(11)] })
            val frames = qrFrames(code)
            if (frames.size == 1) assertEquals(code, frames[0])
            else {
                val parts = frames.map { it.split(":", limit = 5) }
                assertTrue(parts.all { it[0] == "DACQ1" && it[1] == parts[0][1] && it[3].toInt() == frames.size })
                assertEquals((0 until frames.size).toList(), parts.map { it[2].toInt() })
                // in any order, as a camera catches them
                assertEquals(code, parts.shuffled(rng).sortedBy { it[2].toInt() }.joinToString("") { it[4] })
                assertTrue(frames.all { it.length < 400 })
            }
        }
    }

    @Test fun codesInsidePastedMessages() {
        assertEquals("DAC1:abc-_9", extractCode("Join Goa trip: DAC1:abc-_9 see you", "DAC1:"))
        assertEquals("DAC1:x", extractCode("DAC1:x\nthanks", "DAC1:"))
        assertNull(extractCode("DAC1:", "DAC1:"))
        assertNull(extractCode("no code here", "DAC1:"))
        assertEquals("DAC1:a", extractCode("dacm DACM1:zzz DAC1:a", "DAC1:"))
    }

    // ---------------------------------------------------------------- amounts in other currencies

    @Test fun internationalGrouping() {
        assertEquals("$1,234,567.89", rupees(123456789, "USD"))
        assertEquals("€0.05", rupees(5, "EUR"))
        assertEquals("−£1,000.00", rupees(-100000, "GBP"))
        assertEquals("$999.99", rupees(99999, "USD"))
        assertEquals("$240K", rupeesShort(24_000_000, "USD"))
        assertEquals("$1.2M", rupeesShort(120_000_000, "USD"))
        assertEquals("$40.50", rupeesShort(4050, "USD"))
        assertEquals("$32,400", rupeesShort(3_240_000, "USD"))
        // what would round up to a whole one of the next unit is said in it
        assertEquals("$999K", rupeesShort(99_940_000, "USD"))
        assertEquals("$1M", rupeesShort(99_995_000, "USD"))
        assertEquals("$1B", rupeesShort(99_999_999_999, "USD"))
        assertEquals("₹99.9L", rupeesShort(999_400_000, "INR"))
        assertEquals("−₹1Cr", rupeesShort(-999_999_900, "INR"))
        assertEquals("XYZ 1.00", rupees(100, "XYZ"))
    }

    /** Whatever the phone's language, amounts keep ASCII digits and a point. */
    @Test fun groupingIgnoresThePhonesLanguage() {
        val was = java.util.Locale.getDefault()
        try {
            for (tag in listOf("de-DE", "fr-FR", "mr-IN-u-nu-deva", "ar-EG-u-nu-arab")) {
                java.util.Locale.setDefault(java.util.Locale.forLanguageTag(tag))
                assertEquals(tag, "$1,234,567.89", rupees(123456789, "USD"))
                assertEquals(tag, "$1.2M", rupeesShort(120_000_000, "USD"))
                // and so does every other number the app writes
                assertEquals(tag, "#07", serialNo(7))
                assertEquals(tag, "12,345", grouped(12_345))
                assertEquals(tag, "1.5 MB", kb(1_572_864))
            }
        } finally {
            java.util.Locale.setDefault(was)
        }
    }

    /** What SQLite says when the records won't open, and what the person is told. */
    @Test fun whyTheRecordsWontOpen() {
        for (full in listOf("disk I/O error", "database or disk is full", "unable to open database file: /data/…/dac.db")) assertTrue(full, "storage is full" in troubleFor(full))
        for (bad in listOf("database disk image is malformed", "file is not a database")) assertTrue(bad, "damaged" in troubleFor(bad))
        assertEquals("Couldn't save. This phone's storage may be full", uniffi.dac.DacException.Storage("database or disk is full").userMessage())
    }

    // ---------------------------------------------------------------- subitem names

    @Test fun labelsTidyOnce() {
        assertEquals("Masala Dosa", tidyLabel("masala DOSA"))
        assertEquals("Masala Dosa", tidyLabel("MASALA dosa"))
        assertEquals("Coke 500ml", tidyLabel("COKE 500ML"))
        assertEquals("McSpicy with Cheese", tidyLabel("McSpicy WITH cheese"))
        assertEquals("BBQ Wings", tidyLabel("BBQ wings"))
        // letters from outside A to Z are letters too: these came out "\u00E9Clair", "Caf\u00C9", "JALAPE\u00D1O"
        assertEquals("\u00C9clair", tidyLabel("\u00E9clair"))
        assertEquals("Caf\u00E9", tidyLabel("CAF\u00C9"))
        assertEquals("Jalape\u00F1o (Hot)", tidyLabel("JALAPE\u00D1O (hot)"))
        assertEquals("McCaf\u00E9", tidyLabel("McCaf\u00E9"))
        assertEquals("Masala \u091A\u093E\u092F", tidyLabel("MASALA \u091A\u093E\u092F"))   // no capitals to give
        val words = listOf("paneer", "TIKKA", "of", "McAloo", "500ML", "x2", "a", "XL", "(veg)", "-", "&", "naan's", "", "  ", "\u00C9CLAIR", "na\u00EFve", "\u091A\u093E\u092F", "\uD83C\uDF55")
        repeat(5_000) {
            val s = List(rng.nextInt(0, 6)) { words[rng.nextInt(words.size)] }.joinToString(" ")
            val once = tidyLabel(s)
            assertEquals("tidying \"$s\" twice", once, tidyLabel(once))
        }
    }

    // ---------------------------------------------------------------- what a scan fills in

    private fun draft(total: Long?, vararg amounts: Long, unread: Long = 0) = ExpenseDraft(
        "Cafe", null, "INR", amounts.map { DraftLine("x", it) }, 0, 0, total, 0.8f, emptyList(), "test", unread = unread,
    )

    @Test fun printedTotalOnlyWhenItIsOne() {
        assertTrue(usesPrintedTotal(draft(50_000, 20_000, 20_000)))          // items 400, bill 500
        assertFalse(usesPrintedTotal(draft(40_050, 20_000, 20_000)))         // within a rupee
        assertFalse(usesPrintedTotal(draft(0, 20_000, 20_000)))              // "0" is no total
        assertFalse(usesPrintedTotal(draft(-500, 20_000, 20_000)))
        assertFalse(usesPrintedTotal(draft(2_000_000_000_000, 20_000, 20_000)))  // past what an expense can be
        assertFalse(usesPrintedTotal(draft(null, 20_000, 20_000)))
        assertFalse(usesPrintedTotal(draft(50_000, 40_000)))                 // one line: it's the price anyway
        assertFalse(usesPrintedTotal(draft(50_000, 20_000, 20_000, unread = 10_000)))
    }

    // ---------------------------------------------------------------- saving

    /** The money has moved: whatever was typed, the reference is kept and the ledger takes the note. */
    @Test fun aPaidNoteAlwaysFits() {
        assertEquals("UPI · ref 402112345678", paidNote("  ", "UPI · ref 402112345678"))
        assertEquals("rent · UPI", paidNote("rent ", "UPI"))
        for (n in listOf(1, 170, 180, 200, 500)) for (r in listOf("UPI", "UPI · ref 402112345678", "x".repeat(400))) {
            val note = paidNote("a".repeat(n), r)
            assertTrue("$n with ${r.length}: ${note.length}", note.length <= 200)
            assertTrue(note.endsWith(r.take(100)))
        }
    }

    /** Half an expense, kept as text while Android has the app closed, comes back as it was. */
    @Test fun aHalfFilledExpenseComesBack() {
        val drafts = listOf(
            ItemDraft(1).apply { label = "Dosa: 2, \"extra\" chutney"; price = "120.50"; who["Asha"] = true; who["Bala K"] = false; who["चित्रा"] = true },
            ItemDraft(4).apply { label = ""; price = ""; doubt = true },
            ItemDraft(7).apply { label = "-"; price = "300"; who["Bala K"] = true; saved = listOf(uniffi.dac.Share("Bala K", 10_000), uniffi.dac.Share("Dev", 20_000)) },
            ItemDraft(9).apply { saved = emptyList() },
        )
        val back = unpackDrafts(packDrafts(drafts))
        assertEquals(drafts.map { listOf(it.id, it.label, it.price, it.doubt, it.saved) }, back.map { listOf(it.id, it.label, it.price, it.doubt, it.saved) })
        val names = listOf("Asha", "Bala K", "चित्रा", "Dev")
        assertEquals(drafts.map { it.people(names) }, back.map { it.people(names) })
        assertTrue(unpackDrafts(packDrafts(emptyList())).isEmpty())
        // a hundred subitems for thirty people: far under what Android lets a screen keep (about 1 MB)
        val big = (1..100).map { i -> ItemDraft(i).apply { label = "x".repeat(80); price = "123456.78"; repeat(30) { who["Person with a long name $it"] = true } } }
        assertTrue(packDrafts(big).sumOf { it.length + 8 } < 40_000)

        val scan = ExpenseDraft(
            "=Cafe", null, "INR", listOf(DraftLine("", 100), DraftLine("=x", 250, 3, 0.25f)), 12, 3, null, 0.7f,
            listOf("Check it", ""), "Checksum Reader", listOf("/a b/1.jpg", "/a b/2.jpg"), 40,
        )
        assertEquals(scan, unpackScan(packScan(scan)))
        val bare = ExpenseDraft(null, "2026-12-01", null, emptyList(), 0, 0, 0, 0f, emptyList(), "")
        assertEquals(bare, unpackScan(packScan(bare)))
    }

    /** Opening an expense to fix its name mustn't share an uneven subitem out again. */
    @Test fun aSavedSubitemKeepsItsSplit() {
        val uneven = listOf(uniffi.dac.Share("Asha", 10_000), uniffi.dac.Share("Bala", 20_000))
        val d = ItemDraft(1).apply { saved = uneven }
        assertEquals(uneven, d.split(30_000, listOf("Bala", "Asha")))
    }
}
