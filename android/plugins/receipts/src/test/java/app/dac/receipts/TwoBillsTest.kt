package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Photos picked together: separate bills are said to be; pages of one bill aren't. (Made-up bills.) */
class TwoBillsTest {
    private val today = LocalDate.of(2026, 12, 17)

    /** One photo's lines, stacked under [from] like the reader stacks pages: a name on the left, its amount on the right. */
    private fun photo(from: Float, vararg rows: String): List<OcrLine> = rows.flatMapIndexed { i, r ->
        val top = from + i * 50f
        val m = Regex("""^(.*?)\s+([\d,]+\.\d\d)$""").find(r)
        if (m == null) listOf(OcrLine(r, 100f, top, 600f, top + 40f))
        else listOf(OcrLine(m.groupValues[1], 100f, top, 500f, top + 40f), OcrLine(m.groupValues[2], 800f, top, 950f, top + 40f))
    }

    private fun notes(vararg photos: List<OcrLine>): List<String> {
        val lines = photos.flatMap { it }
        val photo = photos.flatMapIndexed { i, p -> List(p.size) { i } }
        val whole = readBill(lines, "test", "INR", today).draft
        return warnApart(whole, billsApart(lines, photo, whole, "INR", today), "INR").notes
    }

    @Test fun twoBillsEachWholeAreSaidToBe() {
        val a = photo(0f, "Green Leaf Cafe", "Masala Tea 40.00", "Samosa 80.00", "Total 120.00")
        val b = photo(400f, "Lakeview Stores", "Rice 5kg 300.00", "Dal 1kg 150.00", "Total 450.00")
        val notes = notes(a, b)
        assertTrue(notes.first(), notes.first().startsWith("These photos look like 2 different bills"))
        assertTrue(notes.first(), "120.00" in notes.first() && "450.00" in notes.first())
    }

    @Test fun pagesOfOneBillAreNot() {
        val a = photo(0f, "Green Leaf Cafe", "Masala Tea 40.00", "Samosa 80.00", "Sub Total 120.00")
        val b = photo(400f, "Paneer Roll 150.00", "Lime Soda 60.00", "Total 330.00")
        assertTrue(notes(a, b).none { "different bills" in it })
    }

    @Test fun onePhotoIsOneBill() {
        val a = photo(0f, "Green Leaf Cafe", "Masala Tea 40.00", "Samosa 80.00", "Total 120.00")
        assertEquals(emptyList<String>(), notes(a).filter { "different bills" in it })
    }
}
