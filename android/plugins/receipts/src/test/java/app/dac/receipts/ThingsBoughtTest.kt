package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Things bought whose names have a bill's own words in them, or one letter from them. */
class ThingsBoughtTest {
    private fun read(t: String) = reconcile(parseReceipt(rowsOfText(t), LocalDate.of(2026, 12, 8)), "test", "INR").draft

    /** The bill with [name] between two other items, as three shops would print it. */
    private fun bills(name: String) = listOf(
        "FRESH STORES\nDate : 05/11/2026\nMasala Tea 1 40.00\n$name 1 120.00\nVeg Puff 1 50.00\nTotal 210.00",
        "FRESH STORES\nItem Qty Rate Amount\nMasala Tea 2 20.00 40.00\n$name 1 120.00 120.00\nVeg Puff 1 50.00 50.00\nTotal 210.00",
        "FRESH STORES\nMasala Tea 40\n$name 120\nVeg Puff 50\nTotal 210",
    )

    @Test fun productsWithLabelWordsInThemAreItems() {
        val names = listOf(
            // one letter from "round", "table", "batch"
            "Pound Cake", "Ground Coffee", "USB Cable", "Wrist Watch", "Tablet Sleeve",
            "Round Neck Tee", "Greeting Card", "Card Game", "Cash Box", "School Bag", "Garbage Bag", "Food Container", "Tip Top Bread",
            "Vat 69 60ml", "Mosquito Net", "New Balance Shoes", "Colgate Total", "Table Fan", "Fry Pan", "Pan Pizza", "Phone Case",
            "Mobile Cover", "Date Shake", "Less Sugar Cookies", "Bill Book", "Oil Change",
        )
        for (n in names) for (b in bills(n)) {
            val d = read(b)
            assertEquals("$n in\n$b", listOf(4000L, 12000L, 5000L), d.lines.map { it.amount })
            assertTrue("${d.lines[1].label} for $n", d.lines[1].label.equals(n, ignoreCase = true))
            assertEquals(n, 21000L, d.total)
            assertEquals(n, 0L, d.tax)
        }
    }

    /** Something no list names, read as a payment in the middle of the items: what's after it is still bought. */
    @Test fun aPaymentWordAmongTheItemsDoesNotEndThem() {
        val d = read(bills("Visa Sticker")[1])
        assertEquals(listOf("Masala Tea", "Visa Sticker", "Veg Puff"), d.lines.map { it.label })
    }

    /** The same words doing their own job still do it. */
    @Test fun theBillsOwnLabelsStillRead() {
        val d = read("FRESH STORES\nMasala Tea 1 40.00\nVeg Puff 1 50.40\nCarry Bag 1 10.00\nTip 5.00\nRound off -0.40\nNet 105.00\nCard 105.00")
        assertEquals(listOf(4000L, 5040L), d.lines.map { it.amount })
        assertEquals(10500L, d.total)
        assertEquals(10500L, d.computed)
        assertEquals(Kind.TAX, kindOf("VAT  69.00", true))
        assertEquals(Kind.ROUND, kindOf("Round  0.40", true))
        assertEquals(Kind.PAYMENT, kindOf("HDFC Card  473.02", true))
        assertEquals(Kind.META, kindOf("Table 12", true))
        assertEquals(Kind.META, kindOf("Ground Floor, No. 4", true))
    }

    /** Letters and numbers that belong in a name stay as printed. */
    @Test fun codesInNamesStay() {
        assertEquals("B1G1 Pizza", read(bills("B1G1 Pizza")[1]).lines[1].label)
        assertEquals("Combo1", read(bills("Combo1")[1]).lines[1].label)
        assertEquals("Vitamin B12", read(bills("Vitamin B12")[1]).lines[1].label)
        // and a misread l is still an l
        assertEquals("All", lettersFromDigits("Al1"))
        assertEquals("500 ml", lettersFromDigits("500 m1"))
        assertEquals("812.00", fixDigits("B12.00"))
    }

    /** "Total 0% supplies" adds up with the lines above it, but more lines and a grand total follow: it's a section's. */
    @Test fun aSectionsTotalIsNotTheBill() {
        val d = read("BAKERY\nWhite 3 2.13 6.39\nWholemeal 2 2.78 5.56\nTotal 0% supplies 11.95\nChoc 20 0.72 14.40\nBun 10 0.84 8.04\nTotal 6% supplies 22.80\nTotal Payable 34.75")
        assertEquals(3475L, d.total)
        assertEquals(4, d.lines.count { it.label != "Not read clearly" })
    }
}
