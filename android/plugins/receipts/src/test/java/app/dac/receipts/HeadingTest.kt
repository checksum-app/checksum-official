package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.LocalDate

/**
 * The heading read as a form: a name, then what owns or describes it, then where it is. The name is
 * the line that leaves the others explained. (Made-up bills.)
 */
class HeadingTest {
    private val today = LocalDate.of(2026, 12, 17)
    private fun shop(text: String) = parseReceipt(rowsOfText(text.trimIndent()), today).merchant

    /** An address line can't be the name when a plain line above it would be left unexplained. */
    @Test fun theNameComesBeforeItsAddress() {
        assertEquals("The Lantern", shop("""
            TAX INVOICE
            THE LANTERN
            (A unit of Bluebay Hospitality Pvt Ltd)
            Plot 7, Ground Floor,
            City Centre, Sector 5,
            BILL NO 41  TABLE 6
            ITEM  QTY  AMOUNT
            Lemon Soda  1  90.00
            Total  90.00
        """))
    }

    /** A company's legal name printed first is the name; a dealer's line under it is a description. */
    @Test fun aCompanyFirstIsTheName() {
        assertEquals("Sunrise Motors PVT. LTD", shop("""
            TAX INVOICE
            SUNRISE MOTORS PVT. LTD.
            HONDA Authorised Service Centre & Spares
            Shop 3, Lake Road, Pune 411001
            E-mail: care@sunrisemotors.in
            ITEM  QTY  AMOUNT
            Engine Oil  1  450.00
            Total  450.00
        """))
    }

    /** A line that is only a company's legal ending belongs to the line above. */
    @Test fun aLegalEndingAloneIsNoName() {
        val name = shop("""
            RECEIPT
            GREENFIELD TRADERS
            SDN BHD
            NO 12, JALAN MAWAR 3
            ITEM  QTY  AMOUNT
            Rice 5kg  1  21.90
            Total  21.90
        """)
        assertEquals("Greenfield Traders", name)
    }

    /** A name in brackets under the name is an aside to it. */
    @Test fun anAsideInBracketsIsNoName() {
        assertEquals("Kamath Dhaba", shop("""
            BILL
            KAMATH DHABA
            (PURANI DILLI WALA)
            Road No 8, Ring Road
            ITEM  QTY  AMOUNT
            Dal Fry  1  140.00
            Total  140.00
        """))
    }

    /** A line taken for something bought, from above the list's heading, is left out when the sums close without it. */
    @Test fun nothingAboveTheListIsBought() {
        fun entry(row: Int, v: Long, outside: Boolean = false) = ReadItem("Line $row", v, 1, row = row).let { Entry(What.ITEM, row, v, item = it, outside = outside) }
        val sum = PrintedSum(70_000, 2, row = 9)
        val raw = RawReceipt(entries = listOf(entry(1, 9_900, outside = true), entry(5, 60_000), entry(6, 10_000), Entry(What.SUM, 9, 70_000, 2, sum = sum)))
        val best = solve(raw).first()
        assertEquals(70_000L, best.total)
        assertFalse(best.raw.items.any { it.row == 1 })
    }
}
