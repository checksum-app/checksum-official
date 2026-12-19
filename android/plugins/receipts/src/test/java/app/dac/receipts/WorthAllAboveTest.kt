package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * A line that comes to exactly what the ones above it do: something bought that happens to cost
 * that much (tea 40, samosa 80, cake 120), or a group's subtotal, or the total with its label
 * lost. The line alone can't say; what the bill comes to does.
 */
class WorthAllAboveTest {
    private fun rs(r: Long, p: Long = 0) = r * 100 + p
    private fun read(text: String) = reconcile(parseReceipt(rowsOfText(text.trimIndent()), LocalDate.of(2026, 12, 14)), "test", "INR").draft
    private fun app.dac.plugin.ExpenseDraft.bought() = lines.map { it.label to it.amount }

    private val tea = "Masala Tea" to rs(40)
    private val samosa = "Samosa" to rs(80)
    private val cake = "Plum Cake" to rs(120)

    @Test fun somethingCostingAsMuchAsTheRestIsBought() {
        val bills = mapOf(
            "with its quantities" to "TEST CAFE\nMasala Tea 2 40.00\nSamosa 4 80.00\nPlum Cake 1 120.00\nTOTAL 240.00",
            "plain" to "TEST CAFE\nMasala Tea 40\nSamosa 80\nPlum Cake 120\nTotal 240",
            "under headings" to "TEST CAFE\nItem Qty Rate Amount\nMasala Tea 2 20.00 40.00\nSamosa 4 20.00 80.00\nPlum Cake 1 120.00 120.00\nGrand Total 240.00",
            "no total, paid in cash" to "TEST CAFE\nMasala Tea 2 40.00\nSamosa 4 80.00\nPlum Cake 1 120.00\nCash 500.00\nChange 260.00",
            "no total, paid by UPI" to "TEST CAFE\nMasala Tea 2 40.00\nSamosa 4 80.00\nPlum Cake 1 120.00\nUPI 240.00",
        )
        for ((what, bill) in bills) {
            val d = read(bill)
            assertEquals(what, listOf(tea, samosa, cake), d.bought())
            assertEquals(what, rs(240), d.total)
            assertEquals(what, rs(240), d.computed)
            assertEquals("$what: ${d.notes}", 0L, d.tax)
            assertEquals(what, emptyList<String>(), d.notes)
        }
    }

    @Test fun withTaxOnTop() {
        val d = read("TEST CAFE\nMasala Tea 2 40.00\nSamosa 4 80.00\nPlum Cake 1 120.00\nCGST 2.5% 6.00\nSGST 2.5% 6.00\nTotal 252.00")
        assertEquals(listOf(tea, samosa, cake), d.bought())
        assertEquals(rs(12), d.tax)
        assertEquals(rs(252), d.computed)
        val s = read("TEST CAFE\nMasala Tea 2 40.00\nSamosa 4 80.00\nPlum Cake 1 120.00\nSub Total 240.00\nCGST 2.5% 6.00\nSGST 2.5% 6.00\nGrand Total 252.00")
        assertEquals(listOf(tea, samosa, cake), s.bought())
        assertEquals(rs(252), s.total)
        // the tax counted in the prices already
        val i = read("TEST CAFE\nMasala Tea 2 40.00\nSamosa 4 80.00\nPlum Cake 1 120.00\nGST 11.43\nTotal 240.00")
        assertEquals(listOf(tea, samosa, cake), i.bought())
        assertEquals(rs(240), i.computed)
    }

    @Test fun inTheMiddleWithMoreUnderIt() {
        val d = read("TEST CAFE\nMasala Tea 2 40.00\nSamosa 4 80.00\nPlum Cake 1 120.00\nVeg Puff 1 30.00\nTotal 270.00")
        assertEquals(listOf(tea, samosa, cake, "Veg Puff" to rs(30)), d.bought())
        assertEquals(rs(270), d.computed)
    }

    /** One line not read: what was is kept, and only what's missing is left to fill in. */
    @Test fun aMissedLineDoesNotTakeItAwayToo() {
        for (b in listOf("Plum Cake 1 120.00", "Plum Cake 1 120.00\nVeg Roll 1 60.00")) {
            val d = read("TEST CAFE\nMasala Tea 2 40.00\nSamosa 4 80.00\n$b\nTotal 395.00")
            assertTrue("${d.bought()}", d.bought().containsAll(listOf(tea, samosa, cake)))
            assertEquals(rs(395), d.computed)
            assertEquals(if ("Roll" in b) rs(95) else rs(155), d.unread)
        }
    }

    /** The same line when it is the bill's own: the total, or a group's, with nothing to say so in words. */
    @Test fun aSumReadAsAnItemIsNotBought() {
        // the total's label lost, the tax and the grand total under it
        val d = read("TEST CAFE\nMasala Tea 2 40.00\nSamosa 4 80.00\nTxxl 120.00\nCGST 2.5% 3.00\nSGST 2.5% 3.00\nGrand Total 126.00")
        assertEquals(listOf(tea, samosa), d.bought())
        assertEquals(rs(126), d.computed)
        // the only total there is
        val t = read("TEST CAFE\nMasala Tea 2 40.00\nSamosa 4 80.00\nTxxl 120.00")
        assertEquals(listOf(tea, samosa), t.bought())
        assertEquals(rs(120), t.computed)
        // the groups added up again at the end
        val g = read("TEST CAFE\nMasala Tea 2 40.00\nSamosa 4 80.00\nPlum Cake 1 100.00\nSnacks 80.00\nBakery 140.00\nTotal 220.00")
        assertEquals(listOf(tea, samosa, "Plum Cake" to rs(100)), g.bought())
        assertEquals(rs(220), g.computed)
    }

    /** A "discount" of the whole bill, which still comes to all of it: not one. */
    @Test fun aDiscountOfEverythingIsAMisreading() {
        val d = read("TICKETS\nTicket CP 2 600.00\nTotal Disc -600.00\nTax 54.55\nSub Total 600.00\nTotal 600.00")
        assertEquals(listOf("Ticket CP" to rs(600)), d.bought())
        assertEquals(rs(600), d.computed)
        assertEquals(0L, d.discount)
        assertEquals(0L, d.unread)
    }

    /**
     * The items come to the bill's subtotal and the total is far above it: more than a charge for
     * service or packing would be, so it's shown as not read, not passed off as one.
     */
    @Test fun aGapAsLargeAsTheBillIsNotACharge() {
        val d = read("TEST CAFE\nMasala Tea 2 40.00\nSamosa 4 80.00\nSub Total 120.00\nGrand Total 240.00")
        assertEquals(rs(120), d.unread)
        assertEquals(0L, d.tax)
        assertEquals(rs(240), d.computed)
        // one that could be: 45 for packing and service on 120
        val p = read("TEST CAFE\nMasala Tea 2 40.00\nSamosa 4 80.00\nSub Total 120.00\nGrand Total 165.00")
        assertEquals(0L, p.unread)
        assertEquals(rs(45), p.tax)
        assertTrue("${p.notes}", p.notes.any { "unlisted charge" in it })
    }
}
