package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** The bill-structure model (GraphModel.kt): its parts against the trained model's own, and whole made-up bills. */
class GraphModelTest {
    private val today = LocalDate.of(2026, 12, 7)
    private val model by lazy { GraphModel.load(File("src/main/assets/checksum-reader/graph.bin").readBytes()) }
    private fun rs(r: Long, p: Long = 0) = r * 100 + p
    private fun read(text: String) = rowsOfText(text.trimIndent()).let { rows ->
        val seen = Seen(); val raw = parseReceipt(rows, today, seen)
        reconcile(model.read(seen)?.let { graphRaw(raw, it) } ?: raw, "test", "INR").draft
    }

    @Test fun halfFloats() {
        assertEquals(1f, GraphModel.halfToFloat(0x3C00))
        assertEquals(-2f, GraphModel.halfToFloat(0xC000))
        assertEquals(65504f, GraphModel.halfToFloat(0x7BFF))
        assertEquals(5.9604645e-8f, GraphModel.halfToFloat(0x0001))
        assertEquals(0f, GraphModel.halfToFloat(0x0000))
    }

    @Test fun errorFunctionAsPythons() {
        // math.erf
        for ((x, want) in listOf(0.3 to 0.3286267594591274, 1.0 to 0.8427007929497149, -2.0 to -0.9953222650189527, 5.0 to 0.9999999999984626, 0.49 to 0.511668261188523, 3.9 to 0.9999999652077514))
            assertEquals("erf($x)", want, GraphModel.erf(x), 1e-14)
    }

    @Test fun wordPiecesAsTrained() {
        // the places the trained model looks up (training code's own hashing)
        assertEquals(listOf(4, 62, 63, 81, 131, 202, 270, 324, 421, 765, 1525, 1566, 1657, 1743, 1772, 1785, 2011), GraphModel.pieces("Paneer"))
        assertEquals(listOf(249, 1574, 1726), GraphModel.pieces("x"))
        assertEquals(listOf(3, 65, 153, 174, 196, 408, 560, 662, 725, 1126, 1202, 1327, 1491, 1553, 1712, 1770, 1848, 1975), GraphModel.pieces("CGST@2.5%"))
        assertEquals(listOf(0), GraphModel.pieces("12345"))
    }

    @Test fun matchingAsDifflib() {
        // difflib.SequenceMatcher(None, a, b, autojunk=False).get_opcodes(), as (i1, i2, j1, j2)
        fun ops(a: String, b: String) = GraphModel.opcodes(a, b).map { it.toList() }
        assertEquals(listOf(listOf(0, 0, 0, 1), listOf(0, 21, 1, 22)), ops("GulabJamun179.0079.00", "2GulabJamun179.0079.00"))
        assertEquals(listOf(listOf(0, 5, 0, 5), listOf(5, 6, 5, 6), listOf(6, 12, 6, 12)), ops("Bill:8011740", "Bill:B011740"))
        assertEquals(listOf(listOf(0, 2, 0, 2), listOf(2, 2, 2, 3), listOf(2, 4, 3, 5)), ops("5750", "57.50"))
    }

    @Test fun wordsKeepTheirPlaceWhenTheParserMendedTheText() {
        // the parser read "B011740" as "8011740": the word still covers its piece of the line
        val row = Row(listOf(OcrLine("Bill:B011740", 0f, 0f, 120f, 10f)))
        val w = GraphModel.words(listOf(SeenRow(Kind.META, "Bill:8011740", emptyList(), row)))
        assertEquals(1, w.size)
        assertEquals(0f, w[0].x0); assertEquals(120f, w[0].x1)
    }

    @Test fun nothingToGoOnLeavesTheWordsToIt() {
        assertNull(model.read(Seen()))
    }

    @Test fun readsARestaurantBill() {
        val d = read(
            """
            HOTEL ANNAPURNA VEG
            14 Station Road, Pune 411001
            GSTIN: 27ABCDE1234F1Z5
            Bill No: 88   Date: 10/12/2026
            Item              Qty   Rate    Amount
            Masala Dosa        2    90.00   180.00
            Filter Coffee      3    40.00   120.00
            Veg Pulao          1   150.00   150.00
            Sub Total                       450.00
            CGST 2.5%                        11.25
            SGST 2.5%                        11.25
            Round Off                        -0.50
            Grand Total                     472.00
            Thank you
            """,
        )
        assertEquals(listOf("Masala Dosa", "Filter Coffee", "Veg Pulao"), d.lines.map { it.label })
        assertEquals(listOf(2, 3, 1), d.lines.map { it.quantity })
        assertEquals(rs(450), d.lines.sumOf { it.amount })
        assertEquals(rs(472), d.total)
        assertEquals(d.total, d.computed)
    }

    @Test fun readsAShopBillWithAChargeAndADiscount() {
        val d = read(
            """
            GREEN LEAF MART
            Shop 3, Lake View Complex
            Invoice No: 2207   Date: 02/12/2026
            Description          Qty    Price    Total
            Basmati Rice 5kg      1   640.00   640.00
            Sunflower Oil 1L      2   155.00   310.00
            Toor Dal 1kg          1   168.00   168.00
            Total Items: 4
            Gross Amount                    1118.00
            Discount                         -50.00
            Delivery Charge                   30.00
            Net Payable                     1098.00
            Paid UPI                        1098.00
            """,
        )
        assertNotNull(d.total)
        assertEquals(listOf(1, 2, 1), d.lines.map { it.quantity })
        assertEquals(rs(1098), d.total)
        assertEquals(d.total, d.computed)
    }
}
