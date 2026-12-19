package app.dac

import app.dac.plugin.DraftItem
import app.dac.plugin.DraftShare
import app.dac.plugin.GroupDraft
import app.dac.ui.DraftTally
import app.dac.ui.guessMe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What's shown of a group from another app before it's brought over. */
class BringTest {
    private fun s(vararg p: Pair<String, Long>) = p.map { DraftShare(it.first, it.second) }
    private val items = listOf(
        DraftItem("Dinner", "2024-05-01", false, s("Asha" to 900), s("Asha" to 300, "Bala" to 300, "Chirag" to 300)),
        DraftItem("Cab", null, false, s("Bala" to 400), s("Chirag" to 400)),
        DraftItem(null, "2024-04-30", true, s("Bala" to 100), s("Asha" to 100)),
    )

    @Test fun theSummaryIsAddedUpFromTheItems() {
        val t = DraftTally(GroupDraft("INR", listOf("Asha", "Bala", "Chirag", "Dev"), items, mapOf("Asha" to 500L, "Bala" to 201L, "Chirag" to -701L)))
        assertEquals(mapOf("Asha" to 500L, "Bala" to 200L, "Chirag" to -700L, "Dev" to 0L), t.net)
        assertEquals(listOf(2, 1, 1), listOf(t.expenses, t.payments, t.undated))
        assertEquals(1300L, t.spent)   // a payment isn't spending
        assertEquals("2024-04-30" to "2024-05-01", t.firstDay to t.lastDay)
        assertEquals(1L, t.offBy)
        // somebody only the other app's totals have still counts
        assertEquals(50L, DraftTally(GroupDraft("INR", listOf("Asha"), emptyList(), mapOf("Ghost" to 50L))).offBy)
        assertNull(DraftTally(GroupDraft("INR", listOf("Asha"), items)).offBy)
    }

    @Test fun youArePickedOnlyWhenItsClear() {
        val names = listOf("Asha Rao", "Bala", "Raj Kumar", "Raj Shah")
        assertEquals("Asha Rao", guessMe(names, "asha"))
        assertEquals("Bala", guessMe(names, " Bala "))
        assertEquals("Raj Shah", guessMe(names, "raj shah"))
        assertNull("two of them", guessMe(names, "Raj"))
        assertNull(guessMe(names, "Chirag"))
        assertNull(guessMe(names, ""))
    }
}
