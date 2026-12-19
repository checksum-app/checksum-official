package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** Readings that once went wrong, kept right. (Made-up bills.) */
class ReadingFixesTest {
    /** "PUYO 6 (PACKAGE) FULL 8938  x4  245  980": two readings of one figure overlap; the name is built from each part of the text once. */
    @Test fun overlappingFiguresDontBreakAName() {
        val d = readBill(lines, "test", "INR", LocalDate.of(2026, 12, 17)).draft
        assertEquals(195_200L, d.total)
        assertEquals(195_200L, d.computed)
    }

    private val lines = listOf(
        OcrLine("Anda Poboar", 510.0f, 0.0f, 843.0f, 87.0f),
        OcrLine("Tel 98765 43210", 569.0f, 78.0f, 782.0f, 121.0f),
        OcrLine("Ph: 590-98765 43210", 555.0f, 121.0f, 800.0f, 164.0f),
        OcrLine("Pax: 4", 633.0f, 163.0f, 721.0f, 207.0f),
        OcrLine("TAX INVOICE", 594.0f, 204.0f, 760.0f, 249.0f),
        OcrLine("Pax: 3", 632.0f, 249.0f, 724.0f, 290.0f),
        OcrLine("Tax Invoice", 593.0f, 292.0f, 761.0f, 334.0f),
        OcrLine("------------------------------", 252.0f, 331.0f, 708.0f, 378.0f),
        OcrLine("Particulars", 252.0f, 372.0f, 417.0f, 416.0f),
        OcrLine("SAC", 534.0f, 377.0f, 582.0f, 419.0f),
        OcrLine("Quantity", 643.0f, 379.0f, 766.0f, 421.0f),
        OcrLine("MRP", 880.0f, 378.0f, 926.0f, 421.0f),
        OcrLine("Amt", 1056.0f, 381.0f, 1102.0f, 422.0f),
        OcrLine("1009-HONEY PISTACHIO 8938", 253.0f, 418.0f, 596.0f, 463.0f),
        OcrLine("x1", 734.0f, 421.0f, 763.0f, 464.0f),
        OcrLine("109", 880.0f, 422.0f, 927.0f, 466.0f),
        OcrLine("109", 1057.0f, 425.0f, 1103.0f, 467.0f),
        OcrLine("Darkbeer0.3L", 251.0f, 460.0f, 435.0f, 501.0f),
        OcrLine("8938", 534.0f, 463.0f, 594.0f, 502.0f),
        OcrLine("x1", 736.0f, 465.0f, 765.0f, 507.0f),
        OcrLine("40", 894.0f, 467.0f, 924.0f, 509.0f),
        OcrLine("40", 1072.0f, 467.0f, 1103.0f, 507.0f),
        OcrLine("HHNE451", 251.0f, 502.0f, 357.0f, 546.0f),
        OcrLine("50 cake Campur STD 8938", 253.0f, 545.0f, 595.0f, 589.0f),
        OcrLine("x1", 735.0f, 550.0f, 767.0f, 591.0f),
        OcrLine("130", 879.0f, 551.0f, 924.0f, 592.0f),
        OcrLine("130", 1057.0f, 551.0f, 1104.0f, 595.0f),
        OcrLine("PUYO 6 (PACKAGE) FULL 8938", 253.0f, 586.0f, 596.0f, 631.0f),
        OcrLine("x4", 736.0f, 594.0f, 765.0f, 634.0f),
        OcrLine("245", 879.0f, 592.0f, 924.0f, 634.0f),
        OcrLine("980", 1057.0f, 596.0f, 1105.0f, 638.0f),
        OcrLine("GURAME FILLET M", 251.0f, 632.0f, 481.0f, 675.0f),
        OcrLine("8938", 535.0f, 632.0f, 598.0f, 676.0f),
        OcrLine("x5", 734.0f, 635.0f, 765.0f, 676.0f),
        OcrLine("120", 878.0f, 636.0f, 925.0f, 677.0f),
        OcrLine("600", 1056.0f, 636.0f, 1103.0f, 678.0f),
        OcrLine("Items: 12 SubTotal", 491.0f, 676.0f, 765.0f, 719.0f),
        OcrLine("1,859", 1026.0f, 679.0f, 1102.0f, 724.0f),
        OcrLine("Packing Charges", 490.0f, 718.0f, 719.0f, 762.0f),
        OcrLine("93", 1074.0f, 726.0f, 1104.0f, 765.0f),
        OcrLine("Net Total", 490.0f, 760.0f, 628.0f, 803.0f),
        OcrLine("1,952", 1029.0f, 766.0f, 1102.0f, 807.0f),
        OcrLine("Have a nice day", 564.0f, 806.0f, 793.0f, 847.0f),
        OcrLine("Have a nice day", 562.0f, 848.0f, 792.0f, 890.0f),
        OcrLine("Subject to Mive jurisdiction", 466.0f, 889.0f, 890.0f, 934.0f),
    )
}
