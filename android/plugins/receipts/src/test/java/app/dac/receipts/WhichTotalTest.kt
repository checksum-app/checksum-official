package app.dac.receipts

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which of the sums on a bill is the bill. Every name and number here is made up. */
class WhichTotalTest {
    private fun read(vararg rows: String) = reconcile(parseReceipt(rowsOfText(rows.joinToString("\n")), LocalDate.of(2026, 12, 14)), "x").draft
    private fun cafe(vararg rest: String) = read("Green Leaf Cafe", "Masala Tea 40.00", "Samosa 80.00", *rest)

    /** The items agree with the net total, but the bill goes on: a service charge, tax, and what was paid. */
    @Test fun aTotalPartWayDownIsntTheBill() {
        cafe("Net Total 120.00", "Srv Ch 12.00", "GST 6.60", "Total 138.60", "Card 138.60").let { d ->
            assertEquals(13860L, d.total); assertEquals(13860L, d.computed); assertEquals(1860L, d.tax); assertEquals(emptyList<String>(), d.notes)
        }
        // the line between can't be told: the bill is still what was paid, and the gap is said
        cafe("Net Total 120.00", "Srvxx Qh 12.00", "Total 132.00", "Card 132.00").let { d ->
            assertEquals(13200L, d.total); assertEquals(13200L, d.computed); assertTrue(d.notes.isNotEmpty())
        }
        // two sections, the second's lines unread: the grand total counts
        read("Daily Bakers", "White Bread 2.13 12.78", "Wholemeal 2.78 8.34", "Total 0% supplies 21.12", "Total payable 38.93").let { d ->
            assertEquals(3893L, d.total); assertEquals(1781L, d.unread)
        }
    }

    @Test fun aCountOfItemsIsntAnAmount() {
        for (count in listOf("Total Item(s) : 2", "Total Qty Tender : 2", "Total Items Sold 2", "Total Qty 2"))
            cafe("Total 120.00", "Cash 200.00", "Change 80.00", count).let { d -> assertEquals(count, 12000L, d.total); assertEquals(count, 12000L, d.computed) }
    }

    @Test fun anItemsDiscountIsMoneyOff() {
        cafe("Item Discount -20.00", "Total 100.00").let { d -> assertEquals(2000L, d.discount); assertEquals(10000L, d.computed) }
        cafe("Item Discount 10% -8.00", "Total 112.00").let { d -> assertEquals(800L, d.discount); assertEquals(11200L, d.computed) }
        // unless the prices have it in them already
        for (said in listOf("Item Discount -20.00", "You saved 20.00", "Total Savings 20.00"))
            cafe(said, "Net Payable 120.00").let { d -> assertEquals(said, 0L, d.discount); assertEquals(said, 12000L, d.computed); assertEquals(said, emptyList<String>(), d.notes) }
    }

    /** Taken off under a name of its own: the bill's arithmetic says which way a line goes. */
    @Test fun aLineTheTotalTakesOffIsADiscount() {
        for (said in listOf("Concession 20.00", "Staff Benefit 20.00"))
            cafe("Sub Total 120.00", said, "Net Payable 100.00").let { d -> assertEquals(said, 2000L, d.discount); assertEquals(said, 10000L, d.total); assertEquals(said, 10000L, d.computed) }
        cafe("Sub Total 120.00", "Music Fee 20.00", "Total 140.00").let { d -> assertEquals(2000L, d.tax); assertEquals(14000L, d.computed) }
    }

    @Test fun theTotalWithTheTipIsntTheTip() {
        cafe("Total 120.00", "Tip 12.00", "Total with tip 132.00", "Card 132.00").let { d -> assertEquals(13200L, d.total); assertEquals(13200L, d.computed); assertEquals(1200L, d.tax) }
    }

    /** "Liquor Total 0.00" over two equal halves of tax: the second half isn't a total. */
    @Test fun aSectionThatCameToNothingChangesNothing() {
        cafe("Food Total 120.00", "Liquor Total 0.00", "CGST 2.5% 3.00", "SGST 2.5% 3.00", "Net Amount 126.00").let { d ->
            assertEquals(12600L, d.computed); assertEquals(600L, d.tax); assertEquals(emptyList<String>(), d.notes)
        }
    }

    /** Nothing after the subtotal but what was paid, and the cash less the change doesn't match: the sums the bill shows win, and the gap is said. */
    @Test fun whatWasPaidLessTheChangeIsTheBill() {
        cafe("Sub Total 120.00", "Tax 0.00", "Cash 200.00", "Change 72.80").let { d -> assertEquals(12000L, d.computed); assertTrue(d.notes.any { "127.20" in it }) }
        cafe("Sub Total 120.00", "Cash 200.00", "Change 80.00").let { d -> assertEquals(12000L, d.computed); assertEquals(emptyList<String>(), d.notes) }
    }

    /** Two or more labels, each with its amount, on one line. */
    @Test fun amountsSideBySideAreEachCounted() {
        cafe("Sub Total 120.00", "CGST 2.5% 3.00 SGST 2.5% 3.00", "Total 126.00").let { d -> assertEquals(600L, d.tax); assertEquals(12600L, d.computed); assertEquals(emptyList<String>(), d.notes) }
        cafe("Sub Total 120.00 GST 6.00 Total 126.00").let { d -> assertEquals(12600L, d.total); assertEquals(600L, d.tax); assertEquals(12600L, d.computed) }
        cafe("Total 120.00 Cash 200.00 Change 80.00").let { d -> assertEquals(12000L, d.total); assertEquals(12000L, d.computed) }
        // things bought stay whole
        read("Mega Mart", "Vitamin 12.50 Strip 1 25.00", "Total 25.00").let { d -> assertEquals(1, d.lines.size); assertEquals(2500L, d.computed) }
    }

    @Test fun whatTheBillRoundsToIsTheBill() {
        cafe("Total 120.00", "Discount 5% 6.40", "Net 113.60", "Rounded 114.00").let { d -> assertEquals(11400L, d.total); assertEquals(11400L, d.computed) }
        cafe("Total 120.00", "Discount 5% 6.40", "Net 113.60", "Round off 0.40", "Payable 114.00").let { d -> assertEquals(11400L, d.total); assertEquals(11400L, d.computed) }
    }

    /** "@89.21": the item's price once its discount is off, said again. */
    @Test fun aPriceAfterItsDiscountIsntBoughtTwice() {
        read("Mega Mart", "Steel Pan 93.90", "Card disc -4.69", "@89.21", "Kettle 169.00", "Item promo -20.00", "Card disc -7.45", "@141.55", "Sub-total 230.76", "Total 230.76").let { d ->
            assertEquals(listOf("Steel Pan" to 9390L, "Kettle" to 16900L), d.lines.map { it.label to it.amount })
            assertEquals(3214L, d.discount); assertEquals(23076L, d.computed)
        }
    }

    /** The change, its label smudged, is no total however large. */
    @Test fun theChangeIsntTheBill() {
        cafe("Sub Total 120.00", "Total 120.00", "Payment 500.00", "Changf Due 380.00").let { d -> assertEquals(12000L, d.total); assertEquals(12000L, d.computed) }
    }
}
