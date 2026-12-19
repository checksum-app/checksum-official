package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ReceiptParserTest {
    private val today = LocalDate.of(2026, 12, 7)
    private fun read(text: String, currency: String? = "INR") = reconcile(parseReceipt(rowsOfText(text.trimIndent()), today), "test", currency).draft
    private fun rs(r: Long, p: Long = 0) = r * 100 + p

    @Test fun restaurantGstBill() {
        val d = read(
            """
            TOIT BREWPUB
            100 Feet Rd, Indiranagar, Bengaluru
            GSTIN: 29AABCT1234F1ZX
            Tax Invoice
            Bill No: 4521   Table: 12   Pax: 4
            Date: 05/12/2026  Time: 21:42
            Item              Qty   Rate    Amount
            Paneer Tikka       2   180.00   360.00
            Butter Naan        4    45.00   180.00
            Dal Makhani        1   260.00   260.00
            Fresh Lime Soda    2    90.00   180.00
            Sub Total                       980.00
            Service Charge 5%                49.00
            CGST @ 2.5%                      24.50
            SGST @ 2.5%                      24.50
            Round Off                         0.00
            Grand Total                    1078.00
            Paid by UPI                    1078.00
            Thank you! Visit again
            """,
        )
        assertEquals("Toit Brewpub", d.title)
        assertEquals("2026-12-05", d.date)
        assertEquals(listOf("Paneer Tikka", "Butter Naan", "Dal Makhani", "Fresh Lime Soda"), d.lines.map { it.label })
        assertEquals(listOf(2, 4, 1, 2), d.lines.map { it.quantity })
        assertEquals(rs(980), d.lines.sumOf { it.amount })
        assertEquals(rs(98), d.tax)
        assertEquals(rs(1078), d.total)
        assertEquals(d.total, d.computed)
        assertTrue("confident: ${d.confidence}", d.confidence > 0.8f)
    }

    @Test fun handwrittenChaiShop() {
        val d = read(
            """
            Sharma Tea Stall
            2 Chai - 40
            Samosa x3 = 45
            Bun maska 30
            Maggi 2 plates 80
            Total = 195
            """,
        )
        assertEquals(listOf("Chai", "Samosa", "Bun Maska", "Maggi"), d.lines.map { it.label })
        assertEquals(listOf(2, 3, 1, 2), d.lines.map { it.quantity })
        assertEquals(rs(195), d.total)
        assertEquals(d.total, d.computed)
    }

    @Test fun ocrMisreadsAreFixed() {
        val d = read(
            """
            Cafe Mocha
            Cappuccino      1 S0.OO  150.00
            Croissant         12O.00
            SUB-TOTA1        27O.OO
            T0TAL            27O.OO
            """,
        )
        assertEquals(rs(270), d.total)
        assertEquals(rs(270), d.lines.sumOf { it.amount })
    }

    @Test fun nameAndPriceOnSeparateRows() {
        val d = read(
            """
            Big Bazaar
            Aashirvaad Atta 5kg
            1 x 245.00              245.00
            Amul Butter 500g
            2 x 275.00              550.00
            Total                   795.00
            Cash                   1000.00
            Change                  205.00
            """,
        )
        assertEquals(listOf("Aashirvaad Atta 5kg", "Amul Butter 500g"), d.lines.map { it.label })
        assertEquals(listOf(1, 2), d.lines.map { it.quantity })
        assertEquals(rs(795), d.total)
        assertEquals(d.total, d.computed)
    }

    @Test fun taxIncludedPricesAreNotTaxedTwice() {
        val d = read(
            """
            Starbucks
            Java Chip Frappuccino   1  395.00
            Blueberry Muffin        1  225.00
            Total (incl. of all taxes) 620.00
            CGST 2.5%   14.76
            SGST 2.5%   14.76
            """,
        )
        assertEquals(rs(620), d.total)
        assertEquals(0L, d.tax)
        assertEquals(d.total, d.computed)
    }

    @Test fun indianGroupingAndSlashDash() {
        val d = read(
            """
            Royal Furniture
            Teak dining table   1,25,000/-
            Chairs (6)          36,000/-
            Total               1,61,000/-
            """,
        )
        assertEquals(rs(161_000), d.total)
        assertEquals(listOf(rs(125_000), rs(36_000)), d.lines.map { it.amount })
    }

    @Test fun usReceiptWithTip() {
        val d = read(
            """
            JOE'S DINER
            Dec 3, 2026
            Burger           $14.50
            Fries             $4.25
            Coke              $2.75
            Subtotal         $21.50
            Tax               $1.88
            Total            $23.38
            Tip               $4.00
            """,
            currency = "USD",
        )
        assertEquals("USD", d.currency)
        assertEquals("2026-12-03", d.date)
        assertEquals(rs(21, 50), d.lines.sumOf { it.amount })
        assertEquals(rs(1, 88) + rs(4), d.tax)
        // the tip is written under the printed total, so the bill comes to both
        assertEquals(rs(27, 38), d.total)
        assertEquals(d.total, d.computed)
        assertTrue(d.notes.any { "tip of 4.00" in it })
    }

    @Test fun europeanDecimalComma() {
        val d = read(
            """
            Bäckerei Schmidt
            Brezel          2,40
            Kaffee          3,20
            Kuchen          4,90
            Summe          10,50 €
            """,
            currency = "EUR",
        )
        assertEquals(listOf(rs(2, 40), rs(3, 20), rs(4, 90)), d.lines.map { it.amount })
        assertEquals("EUR", d.currency)
    }

    @Test fun discountAndNegativeRoundOff() {
        val d = read(
            """
            D Mart
            Surf Excel 1kg      2   120.00   240.00
            Tata Salt               28.00
            Discount               -20.00
            Round off               -0.40
            Net Payable            247.60
            """,
        )
        assertEquals(rs(268), d.lines.sumOf { it.amount })
        assertEquals(rs(20, 40), d.discount)
        assertEquals(rs(247, 60), d.total)
        assertEquals(d.total, d.computed)
    }

    @Test fun missingItemBecomesAnHonestLine() {
        val d = read(
            """
            Pizza Hut
            Margherita       399.00
            Garlic Bread     149.00
            Sub Total        747.00
            GST 5%            37.35
            Total            784.35
            """,
        )
        assertEquals("Not read clearly", d.lines.last().label)
        assertEquals(rs(199), d.lines.last().amount)
        assertEquals(d.total, d.computed)
    }

    @Test fun mismatchIsReportedNotHidden() {
        val d = read(
            """
            Corner Store
            Bread    40
            Milk     30
            Total   100
            """,
        )
        // the bill's total stands; what wasn't read is a line of its own, outlined, and said
        assertEquals(rs(100), d.total)
        assertEquals(rs(100), d.computed)
        assertEquals(rs(30), d.unread)
        assertEquals("Not read clearly" to rs(30), d.lines.last().let { it.label to it.amount })
        assertTrue(d.lines.last().confidence < 0.6f)
        assertTrue(d.notes.any { "come to 70.00, the bill to 100.00" in it })
        // more read than the bill says: reported, never hidden
        val over = read(
            """
            Bread    40
            Milk     75
            Total   100
            """,
        )
        assertEquals(rs(115), over.computed)
        assertTrue(over.notes.any { "come to 115.00 but the bill says 100.00" in it })
    }

    @Test fun noiseIsIgnored() {
        val d = read(
            """
            Hotel Saravana Bhavan
            Ph: 9876543210   FSSAI 10000000000001
            Order No 88  KOT 12
            Masala Dosa    2  90.00  180.00
            Filter Coffee  2  40.00   80.00
            Total Qty: 4
            Total          260.00
            """,
        )
        assertEquals(listOf("Masala Dosa", "Filter Coffee"), d.lines.map { it.label })
        assertEquals(rs(260), d.total)
    }

    @Test fun columnsSplitIntoSeparatePieces() {
        // names in one block on the left, prices in another on the right: rows from position
        val lines = listOf(
            OcrLine("FRESH MART", 30f, 0f, 300f, 40f),
            OcrLine("Apples", 10f, 60f, 120f, 80f),
            OcrLine("Bananas", 10f, 90f, 130f, 110f),
            OcrLine("TOTAL", 10f, 130f, 100f, 150f),
            OcrLine("120.00", 300f, 61f, 380f, 81f),
            OcrLine("60.00", 305f, 92f, 380f, 112f),
            OcrLine("180.00", 300f, 131f, 380f, 151f),
        )
        val d = reconcile(parseReceipt(rowsOf(lines), today), "test", "INR").draft
        assertEquals("Fresh Mart", d.title)
        assertEquals(listOf("Apples", "Bananas"), d.lines.map { it.label })
        assertEquals(rs(180), d.total)
        assertEquals(d.total, d.computed)
    }

    /** Real ML Kit output for a photo tilted about 2.5 degrees: prices sit higher than their names. */
    @Test fun tiltedPhotoFromRealRecogniser() {
        val lines = listOf(
            OcrLine("TOIT BREWPUB", 422f, 566f, 620f, 595f, 0.82f),
            OcrLine("Indiranagar, Bengaluru", 340f, 604f, 709f, 647f, 0.88f),
            OcrLine("GSTIN 29AABCT1234F1ZX", 349f, 648f, 704f, 686f, 0.79f),
            OcrLine("Bill No 4521 Table 12", 344f, 690f, 711f, 728f, 0.86f),
            OcrLine("Date 05/12/2026 21:42", 344f, 731f, 715f, 774f, 0.88f),
            OcrLine("Paneer Tikka", 266f, 829f, 465f, 862f, 0.86f),
            OcrLine("Butter Naan 4 x 45", 268f, 866f, 586f, 907f, 0.82f),
            OcrLine("Dal Makhani", 269f, 916f, 451f, 947f, 0.91f),
            OcrLine("Fresh Lime Soda", 272f, 957f, 521f, 990f, 0.85f),
            OcrLine("Sub Total", 275f, 1045f, 424f, 1076f, 0.83f),
            OcrLine("2 X 180", 504f, 825f, 619f, 850f, 0.64f),
            OcrLine("CGST 2.5%", 278f, 1131f, 428f, 1161f, 0.81f),
            OcrLine("Service Charge 5%", 277f, 1083f, 562f, 1119f, 0.87f),
            OcrLine("SGST 2.5%", 281f, 1175f, 431f, 1205f, 0.83f),
            OcrLine("Grand Total", 282f, 1215f, 465f, 1249f, 0.89f),
            OcrLine("2 X 90", 561f, 952f, 658f, 977f, 0.57f),
            OcrLine("360.00", 704f, 816f, 801f, 842f, 0.63f),
            OcrLine("180.00", 706f, 859f, 802f, 884f, 0.65f),
            OcrLine("260.00", 708f, 902f, 802f, 927f, 0.68f),
            OcrLine("180.00", 710f, 945f, 806f, 970f, 0.65f),
            OcrLine("980.00", 713f, 1030f, 810f, 1057f, 0.66f),
            OcrLine("49.00", 731f, 1075f, 812f, 1098f, 0.73f),
            OcrLine("24.50", 734f, 1117f, 814f, 1142f, 0.86f),
            OcrLine("24.50", 736f, 1160f, 817f, 1184f, 0.87f),
            OcrLine("1078.00", 704f, 1203f, 818f, 1229f, 0.67f),
            OcrLine("Thank you, visit again", 369f, 1291f, 739f, 1334f, 0.89f),
        )
        val d = reconcile(parseReceipt(rowsOf(lines), today), "test", "INR").draft
        assertEquals("Toit Brewpub", d.title)
        assertEquals("2026-12-05", d.date)
        assertEquals(listOf("Paneer Tikka" to rs(360), "Butter Naan" to rs(180), "Dal Makhani" to rs(260), "Fresh Lime Soda" to rs(180)), d.lines.map { it.label to it.amount })
        assertEquals(listOf(2, 4, 1, 2), d.lines.map { it.quantity })
        assertEquals(rs(98), d.tax)
        assertEquals(rs(1078), d.total)
        assertEquals(d.total, d.computed)
    }

    /** Real ML Kit output for handwriting: every item right, but the total's 9 read as a 4. */
    @Test fun handwrittenTotalMisreadByOneDigit() {
        val lines = listOf(
            OcrLine("Sharma Tea Stal", 382f, 654f, 723f, 707f, 0.79f),
            OcrLine("2 Chai", 270f, 800f, 394f, 836f, 0.75f),
            OcrLine("Samosa x3", 263f, 867f, 470f, 917f, 0.74f),
            OcrLine("Bun maska", 257f, 941f, 471f, 985f, 0.70f),
            OcrLine("Maggi 2 plates", 256f, 1016f, 553f, 1074f, 0.72f),
            OcrLine("Total", 248f, 1161f, 354f, 1197f, 0.74f),
            OcrLine("40", 770f, 826f, 824f, 862f, 0.73f),
            OcrLine("45", 766f, 899f, 821f, 934f, 0.81f),
            OcrLine("30", 764f, 970f, 818f, 1008f, 0.72f),
            OcrLine("80", 759f, 1043f, 812f, 1080f, 0.46f),
            OcrLine("145", 734f, 1190f, 806f, 1226f, 0.71f),
        )
        val d = reconcile(parseReceipt(rowsOf(lines), today), "test", "INR").draft
        assertEquals(listOf("Chai" to rs(40), "Samosa" to rs(45), "Bun Maska" to rs(30), "Maggi" to rs(80)), d.lines.map { it.label to it.amount })
        assertEquals(listOf(2, 3, 1, 2), d.lines.map { it.quantity })
        assertEquals(rs(195), d.computed)
        assertTrue(d.notes.any { "one digit off" in it })
        assertTrue(oneDigitApart(19500, 14500))
        assertFalse(oneDigitApart(19500, 14000))
        assertFalse(oneDigitApart(9900, 10000))
    }

    @Test fun nothingReadable() {
        val d = read("~~~ blurry ~~~")
        assertTrue(d.lines.isEmpty())
        assertNull(d.total)
        assertEquals(0f, d.confidence)
    }

    @Test fun moneyTokens() {
        assertEquals(listOf(rs(1250, 50)), numbersIn("Total 1,250.50").map { it.minor })
        assertEquals(listOf(rs(1250, 50)), numbersIn("Summe 1.250,50").map { it.minor })
        assertEquals(emptyList<Long>(), numbersIn("CGST @ 9% Time 12:30 Ph 9876543210").map { it.minor })
        assertEquals(listOf(rs(40)), numbersIn("Coke 500ml 40").map { it.minor })
        assertEquals(listOf(rs(40)), numbersIn("Chai - 40").map { it.minor })
        assertTrue(numbersIn("Round off -0.40").single().negative)
    }
}
