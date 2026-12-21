package app.dac

import app.dac.ui.ReceiptPhotos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which bill photos a group's cloud file holds, when there isn't room for all of them. */
class CloudPhotosTest {
    private fun photo(day: Int, page: Int = 0, pages: Int = 1, stamp: Int = day) = "e$day~$stamp~$page~$pages"
    private val expenses = (1..10).map { "e$it" }.toSet()

    /** The group's cloud file, holding 400 bytes of photos of 100 each unless told otherwise. */
    private inner class CloudFile(var holds: Map<String, Long> = emptyMap(), val budget: Long = 400) {
        /** One phone's round, holding [here]; whether it wrote the file. */
        fun round(here: List<String>, live: Set<String> = expenses, size: Long = 100): Boolean {
            val pick = ReceiptPhotos.pickForCloud(holds, here, live, budget) { if (it in here) size else null }
            if (holds.keys.containsAll(pick)) return false
            holds = pick.associateWith { holds[it] ?: size }
            return true
        }
    }

    /** One removed a photo the other still has: each used to put its own choice back, every round. */
    @Test fun phonesHoldingDifferentPhotosAgreeOnTheFile() {
        val asha = (1..10).map { photo(it) }
        val bala = asha - photo(9)
        val file = CloudFile()
        assertTrue(file.round(asha))
        assertEquals(listOf(10, 9, 8, 7).map { photo(it) }, file.holds.keys.toList())
        assertFalse(file.round(bala))
        assertFalse(file.round(asha))
        // the other one first
        val again = CloudFile()
        again.round(bala)
        assertTrue(again.round(asha))
        repeat(3) { assertFalse(again.round(bala) || again.round(asha)) }
        assertEquals(file.holds.keys, again.holds.keys)
    }

    /** Each phone makes its own smaller copy to send, and they needn't come out the same size. */
    @Test fun phonesWithDifferentCopiesAgreeToo() {
        val both = (1..10).map { photo(it) }
        val file = CloudFile()
        file.round(both, size = 130)
        file.round(both, size = 90)
        assertFalse(file.round(both, size = 130) || file.round(both, size = 90))
    }

    @Test fun aNewBillPushesOutTheOldest() {
        val file = CloudFile()
        file.round((1..4).map { photo(it) })
        assertTrue(file.round(listOf(photo(5))))
        assertEquals(listOf(5, 4, 3, 2).map { photo(it) }, file.holds.keys.toList())
        // nothing newer: an older one waits for room
        assertFalse(file.round(listOf(photo(1))))
    }

    @Test fun onlyWhatTheGroupStillHasIsKept() {
        // scanned again: the new pages replace the old one
        val file = CloudFile(mapOf(photo(3) to 100L, photo(2) to 100L))
        val again = listOf(photo(3, 0, 2, stamp = 9), photo(3, 1, 2, stamp = 9))
        assertTrue(file.round(again))
        assertEquals(again + photo(2), file.holds.keys.toList())
        // its expense was deleted: it makes way for one that wants the room
        assertTrue(file.round(listOf(photo(1)), live = expenses - "e2"))
        assertEquals(again + photo(1), file.holds.keys.toList())
        // photos removed on this phone (no pages) are nothing to send, and stay in the file for the others
        assertFalse(file.round(listOf("e1~1~0~0")))
        assertTrue(photo(1) in file.holds)
        // larger than there's room for: the newest goes all the same
        val small = CloudFile(budget = 50)
        assertTrue(small.round(listOf(photo(1), photo(2))))
        assertEquals(setOf(photo(2)), small.holds.keys)
    }
}
