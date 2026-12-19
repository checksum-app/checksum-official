package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * A bill's own decimal mark: on a bill that writes its decimals with a point, "2.000" is two, not two
 * thousand; and a word holding two numbers ("2.000~180.00") is two columns read as one. (Made-up bills.)
 */
class DecimalMarkTest {
    private val today = LocalDate.of(2026, 12, 17)
    private val model by lazy { GraphModel.load(File("src/main/assets/checksum-reader/graph.bin").readBytes()) }
    private fun onPointBill(text: String): List<Long> {
        decimalPoint.set(true)
        try { return numbersIn(text).map { it.minor } } finally { decimalPoint.set(false) }
    }

    @Test fun whichMarkTheBillUses() {
        assertTrue(pointIsDecimal(listOf("Tea  40.00", "Total  80.50")))
        assertFalse(pointIsDecimal(listOf("Tea  40,00", "Total  80,50")))
        // one amount isn't enough to tell
        assertFalse(pointIsDecimal(listOf("Total  80.50")))
        // points that group thousands
        assertFalse(pointIsDecimal(listOf("Tea  40.00", "Total  80.50", "Points 1.250.000")))
    }

    @Test fun threePlacesOnAPointBill() {
        // a trailing nought: two places
        assertEquals(listOf(200L), onPointBill("2.000"))
        // a weight that multiplies out (1.725 kg at 24.00 is 41.40): not an amount
        assertEquals(listOf(2_400L, 4_140L), onPointBill("1.725  24.00  41.40"))
        // a price with a currency mark and a stray third digit
        assertEquals(listOf(880L), onPointBill("RM8.807"))
        // otherwise as any bill reads it: thousands
        assertEquals(listOf(2_400_800L), onPointBill("24.008"))
    }

    @Test fun otherBillsStillGroupThousands() {
        assertEquals(listOf(200_000L), numbersIn("2.000").map { it.minor })
    }

    /** Counts written "2.000" in their own column, between the rate and the amount; one row's rate and count read as one word. */
    @Test fun countsToThreePlacesAndTwoNumbersInOneWord() {
        val d = readBill(listOf(
            OcrLine("HILL VIEW CAFE", 206f, 181f, 682f, 231f),
            OcrLine("MG ROAD, KOCHI", 227f, 220f, 647f, 255f),
            OcrLine("Name:", 140f, 556f, 213f, 596f), OcrLine("Rate", 451f, 555f, 524f, 597f), OcrLine("Qty", 563f, 553f, 620f, 598f), OcrLine("Amount:", 648f, 553f, 747f, 594f),
            OcrLine("LEMON TEA", 138f, 635f, 290f, 676f), OcrLine("10.00", 442f, 633f, 525f, 675f), OcrLine("2.000", 535f, 633f, 621f, 673f), OcrLine("20.00", 664f, 632f, 750f, 672f),
            OcrLine("WATER", 137f, 674f, 227f, 716f), OcrLine("20.00~1.000", 436f, 672f, 625f, 713f), OcrLine("20.00", 666f, 672f, 751f, 712f),
            OcrLine("IDLI", 136f, 714f, 200f, 756f), OcrLine("80.00", 439f, 714f, 526f, 754f), OcrLine("2.000", 537f, 713f, 624f, 753f), OcrLine("160.00", 655f, 711f, 755f, 752f),
            OcrLine("Qty :5", 133f, 834f, 239f, 879f), OcrLine("200.00", 655f, 830f, 759f, 873f),
            OcrLine("Rs.200.00", 303f, 1121f, 594f, 1195f),
        ), "test", "INR", today, model).draft
        assertEquals(20_000L, d.computed)
        assertEquals(listOf(2, 1, 2), d.lines.map { it.quantity })
    }

    /** "24.00 1.725" then "41.40": a weight at a rate a kilo, one item, not 24 of them. */
    @Test fun aWeightIsOneItem() {
        val d = readBill(listOf(
            OcrLine("FRESH MART", 302f, 129f, 548f, 199f),
            OcrLine("Item Description", 50f, 1392f, 400f, 1428f), OcrLine("Net Price", 451f, 1391f, 588f, 1430f), OcrLine("Qty", 613f, 1390f, 666f, 1428f), OcrLine("Value", 720f, 1390f, 802f, 1429f),
            OcrLine("24.00 1.725", 506f, 1478f, 669f, 1517f), OcrLine("41.40", 724f, 1479f, 803f, 1515f), OcrLine("07031000 EAN: 123456789", 50f, 1480f, 371f, 1516f),
            OcrLine("ONIONS", 47f, 1524f, 160f, 1563f),
            OcrLine("Total Amount", 48f, 1612f, 223f, 1654f), OcrLine("41.40", 727f, 1612f, 808f, 1650f),
            OcrLine("Total Items sold", 48f, 1659f, 279f, 1700f), OcrLine("1", 783f, 1660f, 807f, 1692f),
            OcrLine("Total Amount Paid", 47f, 1707f, 291f, 1745f), OcrLine("41.40", 730f, 1702f, 810f, 1740f),
        ), "test", "INR", today, model).draft
        assertEquals(4_140L, d.total)
        assertEquals(listOf(1), d.lines.map { it.quantity })
    }
}
