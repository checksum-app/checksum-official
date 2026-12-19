package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Bill layouts met in public receipt datasets (CORD, SROIE) that are easy to read wrong: the
 * total taken for an item, totals printed in stages, sections with their own totals, prices
 * whose point the recogniser lost, recap lines. Each is the smallest bill that shows it.
 */
class LayoutsTest {
    private val today = LocalDate.of(2026, 12, 7)
    private fun read(text: String) = reconcile(parseReceipt(rowsOfText(text.trimIndent()), today), "test", "INR").draft
    private fun rs(r: Long, p: Long = 0) = r * 100 + p

    /** "Total Cash 230": the total, paid in cash; not a second item. */
    @Test fun totalPaidInCashIsTheTotal() {
        val d = read(
            """
            Banaberry Cake      230.00
            Total Cash          230.00
            Change                0.00
            """,
        )
        assertEquals(listOf("Banaberry Cake"), d.lines.map { it.label })
        assertEquals(rs(230), d.total)
        assertEquals(d.total, d.computed)
    }

    /** The label unreadable, but the last line is the sum of all the others: that's the total. */
    @Test fun unlabelledTotalIsNotAnItem() {
        val d = read(
            """
            Masala Dosa     90
            Filter Coffee   40
            Vada            35
            ~T@#l          165
            """,
        )
        assertEquals(listOf("Masala Dosa", "Filter Coffee", "Vada"), d.lines.map { it.label })
        assertEquals(rs(165), d.total)
        assertEquals(d.total, d.computed)
    }

    /** "Grand total" with its amount on the payment line under it. */
    @Test fun totalLabelWithAmountOnThePaymentLine() {
        val d = read(
            """
            Cold Ocha        10.90
            Ebi Tempura      13.60
            Grand Total
            Visa card        24.50
            """,
        )
        assertEquals(rs(24, 50), d.total)
        assertEquals(d.total, d.computed)
    }

    /** A total, then service charge and tax, then the real total: the bill is the last one the sums reach. */
    @Test fun totalsInStages() {
        val d = read(
            """
            Saba Shio Yaki     53.70
            Salmon Shio Set    21.90
            Iced Green Tea      4.00
            Subtotal           79.60
            Discount          -30.00
            Total Amount       49.60
            Serv Charge 10%     4.96
            GST @ 6%            3.27
            Rounding Adj       -0.03
            Total Amount       57.80
            """,
        )
        assertEquals(rs(57, 80), d.total)
        assertEquals(d.total, d.computed)
    }

    /** "Total Rounded" is the total, not a round-off; "Total Incl GST" is the total, not tax. */
    @Test fun roundedAndInclusiveTotals() {
        val a = read(
            """
            Air Pressure Sprayer   19.00
            Waxco Cleaner           8.02
            Bopp Tape               3.02
            Fz-04 Hook              3.88
            Total                  33.92
            Rounding Adjustment    -0.02
            Total Rounded          33.90
            Cash                   50.00
            Change                 16.10
            """,
        )
        assertEquals(rs(33, 90), a.total)
        assertEquals(a.total, a.computed)
        val b = read(
            """
            Summer Cup 48x230ml   1  9.00  9.00
            Total Includes GST 6%      9.00
            """,
        )
        assertEquals(rs(9), b.total)
        assertEquals(b.total, b.computed)
    }

    /** Sections with their own totals (one with returns, so negative), and the bill's total under them all. */
    @Test fun sectionTotalsAndReturns() {
        val d = read(
            """
            O.C. White      2.13  10  1  0   9   19.17
            Wholemeal       2.78   5  0  0   5   13.90
            O.C Jumbo       2.97   5  3  0   2    5.94
            Total 0% Supplies:                   39.01
            Cr-Choclt       0.72   0  8  0  -8   -5.76
            Twig-Choc       1.33   0  9  0  -9  -11.97
            Total 6% Supplies (Excl. GST):      -17.73
            GST:                                 -1.07
            Total 6% Supplies (Inc. GST):       -18.80
            Total Payable:                       20.21
            """,
        )
        assertEquals(rs(20, 21), d.total)
        assertEquals(d.total, d.computed)
    }

    /** Group subtotals between the items ("Beverage 64,000") aren't more things bought. */
    @Test fun groupSubtotalsAreNotItems() {
        val d = read(
            """
            Blackcurrant         32,000
            Sprite               32,000
            Beverage             64,000
            Grilled Calamari     85,000
            Dine Set            129,000
            Food                214,000
            Subtotal            278,000
            """,
        )
        assertEquals(listOf("Blackcurrant", "Sprite", "Grilled Calamari", "Dine Set"), d.lines.map { it.label })
        assertEquals(rs(278_000), d.lines.sumOf { it.amount })
    }

    /** Free add-ons ("1 Roasted Almond 0") and price notes ("Disc item -40%") stay out of the names. */
    @Test fun addOnsAndNotesStayOutOfNames() {
        val d = read(
            """
            [LG] Black Sakura     59,091
            1 Longan               0
            1 Roasted Almond       0
            Talam Ungu             6,500
            Disc Item -40.000%
            Total                 65,591
            """,
        )
        assertEquals(listOf("LG Black Sakura", "Talam Ungu"), d.lines.map { it.label })
        assertTrue(d.lines.none { l -> l.label.any { it.isDigit() } })
    }

    /** Quantity and rate on one row, the name and amount on the next. */
    @Test fun rateRowThenNamedRow() {
        val d = read(
            """
            1X @11000
            Donat Gula     11,000
            2X 9000
            Lemper         18,000
            Total          29,000
            """,
        )
        assertEquals(listOf("Donat Gula" to rs(11_000), "Lemper" to rs(18_000)), d.lines.map { it.label to it.amount })
        assertEquals(listOf(1, 2), d.lines.map { it.quantity })
    }

    /** A code row under an item repeating its price is the same line, not another one. */
    @Test fun repeatedPriceUnderAnItem() {
        val d = read(
            """
            Copia 1 /GB  1  45,000.00
            2100252000358   45,000.00
            Copia 1 /GB  1  18,000.00
            2100252000358   18,000.00
            Total           63,000.00
            """,
        )
        assertEquals(listOf(rs(45_000), rs(18_000)), d.lines.map { it.amount })
        assertEquals(d.total, d.computed)
    }

    /** "Service Charge" is a charge (one letter from "change"), and "Cutting disc" is a thing bought. */
    @Test fun lookalikeWordsKeepTheirMeaning() {
        val d = read(
            """
            14in Cutting Disc       170.00
            Welding Glass            35.00
            Sub Total               205.00
            Service Charge 10%       20.50
            Total                   225.50
            """,
        )
        assertEquals(listOf(rs(170), rs(35)), d.lines.map { it.amount })
        assertEquals(rs(20, 50), d.tax)
        assertEquals(d.total, d.computed)
    }

    /** Names keep their own spelling unless the slip is a recogniser's (look-alike letters). */
    @Test fun dishNamesAreNotOverCorrected() {
        assertEquals("Sambal Matah", correctName("Sambal Matah"))
        assertEquals("Gulai Otak", correctName("Gulai Otak"))
        assertEquals("Paneer", correctName("Panner"))
        assertEquals("Lemon", correctName("Lomon"))
        assertEquals("Coffee", correctName("Coffe"))
    }

    /** Slips a camera makes: "$" read as "S", the point lost ("024"), "RH" for RM, tax codes in lowercase. */
    @Test fun cameraSlipsArePutRight() {
        val a = read(
            """
            Vege Rice          $4.40
            Add Vegetable      S0.50
            Add Chicken        $3.70
            Total Amount:      $8.60
            """,
        )
        assertEquals(rs(8, 60), a.total)
        assertEquals(listOf(rs(4, 40), rs(0, 50), rs(3, 70)), a.lines.map { it.amount })
        val b = read(
            """
            A4 Clr Copy          4.00 s
            Total GST            024
            Total Sales Incl GST 4.24
            """,
        )
        assertEquals(rs(4, 24), b.total)
        assertEquals(b.total, b.computed)
        val c = read(
            """
            Pilot Pen        RM 12.37
            Total            RH 12.37
            Cash             RM 50.00
            Change           RM 37.63
            """,
        )
        assertEquals(rs(12, 37), c.total)
        assertEquals(c.total, c.computed)
    }
}
