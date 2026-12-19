package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Slips (fuel, toll, parking: fields and no item table), a total whose paise were lost, a
 * date on the total's row, and the shop's name taken from a heading with other things on it.
 * The bills are made up, shaped like ones people scanned.
 */
class SlipsAndNamesTest {
    private val today = LocalDate.of(2026, 12, 8)
    private fun rs(r: Long, p: Long = 0) = r * 100 + p
    private fun read(text: String) = reconcile(parseReceipt(rowsOfText(text.trimIndent()), today), "test", "INR").draft

    /** A pump's slip: no total printed, the sale is the rate times the litres, the item is the fuel. */
    @Test fun pumpSlip() {
        val d = read("""
            SHREE GANESH FUELS
            Receipt No : 4821
            Date : 05/11/2026
            Nozzle No : 2
            Product : Petrol
            Rate : 102.50
            Volume : 9.76
            Value : 1000.40
        """)
        assertEquals(rs(1000, 40), d.total)
        assertEquals(listOf("Petrol" to rs(1000, 40)), d.lines.map { it.label to it.amount })
        assertEquals("Shree Ganesh Fuels", d.title)
    }

    /** A pump's slip with no labels: the fuel, its litres and the amount; the rate misread as an item isn't one. */
    @Test fun pumpSlipWithoutLabels() {
        val d = read("""
            CITY FUEL STATION
            ID 12 70818
            DIESEL
            14.73L
            NIT RICE(RS.) 67.90
            AMOUN (Rs.) 1000.00
            THANK YOU
        """)
        assertEquals(rs(1000), d.total)
        assertEquals(listOf("Diesel" to rs(1000)), d.lines.map { it.label to it.amount })
    }

    /** A toll slip: the one amount marked as rupees is the fare, and the line says Toll. */
    @Test fun tollSlip() {
        val d = read("""
            NORTHGATE TOLLWAYS
            Toll Plaza Name : Kherki
            Lane No : 7
            Vehicle No : XX00AA0000
            Vehicle Type : Car
            Date : 05/11/2026 10:22
            Fare : Rs. 85.00
        """)
        assertEquals(rs(85), d.total)
        assertEquals(listOf("Toll" to rs(85)), d.lines.map { it.label to it.amount })
    }

    @Test fun slipRules() {
        assertTrue(isSlip(listOf("Toll Plaza : Kherki", "Lane : 7", "Vehicle No : AB12", "Fare : 85.00")))
        // a shop's bill has a field or two and no slip words
        assertFalse(isSlip(listOf("Bill No : 12", "Date : 05/11/2026", "Table : 4", "Paneer Tikka 240.00")))
        assertEquals(rs(1000, 40), pumpSale(listOf("Rate : 102.50", "Volume : 9.76", "Amount : 1000.40")))
        // rate, litres and sale on one row is an item's row, not a pump's sale
        assertNull(pumpSale(listOf("Oil 2.00 x 60.00 120.00")))
        assertEquals("Diesel", slipItem(listOf("Product : HSD Diesel", "Rate : 90.10")))
        assertEquals("Parking", slipItem(listOf("Parking Slip", "In Time : 10:22")))
        // a labelled total wins over the rate times the litres
        assertEquals(rs(500), slipTotal(listOf("Rate : 100.00", "Volume : 5.00"), listOf(rs(500) to true)))
    }

    /** "TOTAL 450" with its paise lost, and the card paid 450.50: the bill is 450.50. */
    @Test fun paiseLostFromTheTotal() {
        val d = read("""
            CAFE LAVANYA
            Masala Tea 1 200.25
            Veg Puff 1 250.25
            TOTAL 450
            CARD 450.50
        """)
        assertEquals(rs(450, 50), d.total)
    }

    /** "Service Tax @15.00 % On Rs." read as "Service Tex ei5.00 S on Ra": a tax line, not an item. */
    @Test fun misreadTaxLine() {
        val d = read("""
            CITY AUTO WORKS
            Engine Oil 1 1000.00
            Labour 1 500.00
            Vat @ 14.5 % On Rs. 1000.00 145.00
            Service Tex ei5.00 S on Ra 500.00 75.00
            Total 1720.00
        """)
        assertEquals(listOf("Engine Oil", "Labour"), d.lines.map { it.label })
        assertEquals(rs(1720), d.total)
        assertEquals(rs(1720), d.computed)
    }

    /** The date printed on the total's row doesn't make it a line of the date. */
    @Test fun dateOnTheTotalRow() {
        val d = read("""
            CAFE LAVANYA
            Masala Tea 1 120.00
            Veg Puff 1 80.00
            05/11/2026 Grand Total 200.00
        """)
        assertEquals(rs(200), d.total)
    }

    /** A heading's stray number, "A unit of" and phone number aren't the shop's name. */
    @Test fun nameFromABusyHeading() {
        assertEquals("Sharma Sweets", read("""
            12  SHARMA SWEETS  Ph: 98000 00000
            Kaju Katli 1 450.00
            TOTAL 450.00
        """).title)
        assertEquals("Lakeview Hospitality", read("""
            A UNIT OF LAKEVIEW HOSPITALITY
            Coffee 1 150.00
            TOTAL 150.00
        """).title)
    }

    /** "Pure Veg Restaurant" says what the place is; its name is the line above. */
    @Test fun describedPlace() {
        assertEquals("Annapoorani", read("""
            ANNAPOORANI
            PURE VEG RESTAURANT
            Idli 2 80.00
            Vada 1 40.00
            TOTAL 120.00
        """).title)
    }

    /** No name printed on top: the shop's social page names it. */
    @Test fun nameFromTheWebAddress() {
        assertEquals("Blue Orchid", read("""
            Item Qty Amount
            Shirt 1 999.00
            TOTAL 999.00
            www.facebook.com/blue_orchid
        """).title)
    }

    /** A product code after a name is another column, not the name. */
    @Test fun codesAfterTheName() {
        val d = read("""
            SAI STATIONERS
            Notebook A5 0802 60.00
            Gel Pen 40.00
            TOTAL 100.00
        """)
        assertEquals(listOf("Notebook A5", "Gel Pen"), d.lines.map { it.label })
    }

    /** A charge taken back is printed as a minus: it comes off the bill, it isn't a tax of less than nothing. */
    @Test fun aChargeTakenBackIsADiscount() {
        val text = "HOTEL SAGAR\nMasala Dosa 1 120.00\nFilter Coffee 1 40.00\nDelivery charge -20.00\nTotal 140.00"
        val d = reconcile(parseReceipt(rowsOfText(text), LocalDate.of(2026, 12, 10)), "test", "INR").draft
        assertEquals(listOf("Masala Dosa" to 12000L, "Filter Coffee" to 4000L), d.lines.map { it.label to it.amount })
        assertEquals(0L to 2000L, d.tax to d.discount)
        assertEquals(14000L, d.total)
        assertEquals(14000L, d.computed)
    }

    /** A line that's only a stock code, under an item with no name of its own, doesn't leave it blank. */
    @Test fun aCodeUnderANamelessItemKeepsAName() {
        val text = "CASH MEMO\nZ417  160.00\nLBFM330\nCotton Towel 1 90.00\nTotal 250.00"
        val d = reconcile(parseReceipt(rowsOfText(text), LocalDate.of(2026, 12, 10)), "test", "INR").draft
        assertTrue(d.lines.toString(), d.lines.isNotEmpty() && d.lines.none { it.label.isBlank() })
    }
}
