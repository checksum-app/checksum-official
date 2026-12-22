package app.dac

import app.dac.ui.Category
import app.dac.ui.Glance
import app.dac.ui.Glyphs
import app.dac.ui.afterDeleting
import app.dac.ui.categoryOf
import app.dac.ui.groupLook
import app.dac.ui.isOpen
import app.dac.ui.latestLine
import app.dac.ui.movesOf
import app.dac.ui.paidOff
import app.dac.ui.settledFraction
import app.dac.ui.sidesOf
import app.dac.ui.speakerOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.dac.Activity
import uniffi.dac.ActivityKind
import uniffi.dac.GroupSummary
import uniffi.dac.Share

/** What the home screen says about each group, and which things it puts first. */
class HomeTest {
    private fun group(id: String, currency: String = "USD", joins: Int = 0, conflicts: Int = 0) = GroupSummary(
        id = id, name = "Group $id", myName = "Me", isCreator = true, isMember = true, members = 3u, myNet = 0,
        conflicts = conflicts.toUInt(), pendingJoins = joins.toUInt(), lastSyncMs = 0, lastSyncWith = null, archived = false,
        currency = currency, removed = false, bytes = 0, people = listOf("Me"), pinned = false, lastActiveMs = 0, needsUpdate = false,
        nameTaken = null,
    )

    private fun glance(owe: List<Pair<String, Long>> = emptyList(), owed: List<Pair<String, Long>> = emptyList()) = Glance(null, null, false, owe, owed)

    private fun item(kind: ActivityKind, note: String?, total: Long, from: String, to: String) = Activity(
        obj = "x", kind = kind, note = note, total = total, paidBy = listOf(Share(from, total)), owedBy = listOf(Share(to, total)),
        author = from, byAgent = false, timeMs = 1, edited = false, voided = false, conflicted = false, flaggedDuplicate = false,
        myDelta = 0, createdBy = from, createdMs = 1, handed = emptyList(), items = emptyList(), date = null, broughtMs = null,
        hasIt = emptyList(), notYet = emptyList(),
    )

    /** Only a payment that clears someone gets the stamp: not a part payment, nor a line gone for another reason. */
    @Test fun onlyWhatWasPaidIsStamped() {
        val before = Glance(null, null, false, owe = listOf("Asha" to 500L, "Bala" to 300L), owed = listOf("Chirag" to 200L), paid = mapOf("Bala" to 100L))
        val lines = movesOf(listOf(group("a")), mapOf("a" to before), "INR")
        fun stamped(now: Glance?) = paidOff(lines, mapOf("a" to before), now?.let { mapOf("a" to it) }.orEmpty()).map { it.person }
        assertEquals(listOf("Asha"), stamped(Glance(null, null, false, listOf("Bala" to 300L), listOf("Chirag" to 200L), mapOf("Bala" to 100L, "Asha" to 500L))))
        assertEquals(listOf("Chirag"), stamped(Glance(null, null, false, before.owe, emptyList(), mapOf("Bala" to 100L, "Chirag" to 200L))))
        // part of it, or the expense deleted
        assertEquals(emptyList<String>(), stamped(Glance(null, null, false, listOf("Asha" to 500L, "Bala" to 100L), before.owed, mapOf("Bala" to 300L))))
        assertEquals(emptyList<String>(), stamped(Glance(null, null, false, listOf("Asha" to 500L), before.owed, before.paid)))
        // paid more than was owed: the line turns round rather than going
        assertEquals(emptyList<String>(), stamped(Glance(null, null, false, listOf("Bala" to 300L), listOf("Chirag" to 200L, "Asha" to 50L), mapOf("Bala" to 100L, "Asha" to 550L))))
        // the group itself is gone
        assertEquals(emptyList<String>(), stamped(null))
    }

    /** Deleting says who still has the group, and only promises what joining again gives. */
    @Test fun deletingSaysWhatBecomesOfIt() {
        val mine = group("a")
        assertTrue("no one else has a copy" in afterDeleting(mine))
        assertTrue("come back as yourself" in afterDeleting(mine.copy(lastSyncMs = 5)))
        // joined and not synced yet: whoever made it still has it
        val joined = mine.copy(isCreator = false, isMember = false)
        assertTrue("Everyone else keeps the group" in afterDeleting(joined))
        // the name they asked under is somebody else's, or they were removed: not as themselves
        for (g in listOf(joined.copy(nameTaken = "Raj", lastSyncMs = 5), joined.copy(removed = true, lastSyncMs = 5))) {
            assertFalse("yourself" in afterDeleting(g))
            assertTrue("another name" in afterDeleting(g))
        }
    }

    /** In the chat a message is from whoever paid, not from whoever typed it in. */
    @Test fun aMessageIsFromWhoeverPaid() {
        val typedByMe = item(ActivityKind.EXPENSE, "Cab", 900, "Bala", "Raj").copy(createdBy = "Raj", author = "Raj")
        assertEquals("Bala", speakerOf(typedByMe, "Raj"))
        assertEquals("Raj", speakerOf(typedByMe.copy(paidBy = listOf(Share("Raj", 900)), createdBy = "Bala"), "Raj"))
        // several paid: me if I'm one of them, else whoever paid most
        val several = typedByMe.copy(paidBy = listOf(Share("Bala", 600), Share("Raj", 100), Share("Chirag", 800)))
        assertEquals("Raj", speakerOf(several, "Raj"))
        assertEquals("Chirag", speakerOf(several, "Divya"))
        // someone without the app who turned out to be me
        assertEquals("Raj", speakerOf(typedByMe, "Raj", mapOf("Bala" to "Raj")))
    }

    @Test fun whatWaitsOnYouComesFirst() {
        val groups = listOf(group("a"), group("b", "EUR"), group("c", joins = 2, conflicts = 1))
        val moves = movesOf(
            groups,
            mapOf("a" to glance(owe = listOf("Vik" to 500L), owed = listOf("Sara" to 90_000L)), "b" to glance(owe = listOf("Tom" to 70_000L)), "c" to glance(owe = listOf("Dev" to 800L))),
            "USD",
        )
        assertEquals(listOf("2 waiting to join", "1 to review", "Dev", "Vik", "Tom", "Sara"), moves.map { it.ask ?: it.person })
        assertEquals(listOf(-800L, -500L, -70_000L, 90_000L), moves.filter { it.person != null }.map { it.net })
    }

    @Test fun owingOnePersonWhatAnotherOwesYouIsNotSettled() {
        val both = glance(owe = listOf("Vik" to 500L), owed = listOf("Sara" to 500L))
        assertTrue(isOpen(group("a"), both))
        assertEquals(500L to 500L, sidesOf(group("a"), both))
        assertFalse(isOpen(group("a"), glance()))
        assertFalse(isOpen(group("a"), null))
        // a balance that arrives before the rest still counts
        assertTrue(isOpen(group("a").copy(myNet = -70), null))
        assertEquals(70L to 0L, sidesOf(group("a").copy(myNet = -70), null))
        assertEquals(0L to 70L, sidesOf(group("a").copy(myNet = 70), null))
    }

    @Test fun theRingIsOnlyFullWhenNothingIsLeft() {
        assertNull(settledFraction(0, 0))
        assertEquals(1f, settledFraction(500, 0)!!, 0f)
        assertEquals(0.5f, settledFraction(500, 500)!!, 0f)
        assertTrue(settledFraction(1_000_000_00, 1)!! < 0.999f)
    }

    @Test fun aNoteIsReadByWholeWords() {
        val want = mapOf(
            "Team dinner" to Category.Food, "Card game" to Category.Fun, "Goal posts" to Category.Other, "Barber" to Category.Other,
            "Business cards" to Category.Other, "Watermelon" to Category.Other, "Tea" to Category.Drinks, "2 teas + snacks" to Category.Drinks,
            "Car rental" to Category.Travel, "Taxis" to Category.Travel, "Movies" to Category.Fun, "House parties" to Category.Home,
            "Parties" to Category.Fun, "Wi-Fi bill" to Category.Bills, "Wi-Fi" to Category.Bills, "Café" to Category.Drinks,
            "ICE CREAM" to Category.Food, "Groceries" to Category.Groceries, "" to Category.Other, "₹₹" to Category.Other,
        )
        want.forEach { (note, c) -> assertEquals(note, c, categoryOf(note)) }
        assertEquals(Category.Other, categoryOf(null))
        assertEquals(Glyphs.Plane, groupLook("g", "Goa 2026").glyph)
        assertEquals(Glyphs.Home, groupLook("g", "Flatmates").glyph)
        assertNull(groupLook("g", "Goals").glyph)
    }

    @Test fun neverMoreThanEightAndNeverWithoutData() {
        val many = List(20) { "P$it" to (it + 1L) }
        assertEquals(8, movesOf(listOf(group("a")), mapOf("a" to glance(owed = many)), "USD").size)
        assertTrue(movesOf(listOf(group("a")), emptyMap(), "USD").isEmpty())
        assertTrue(movesOf(emptyList(), emptyMap(), "USD").isEmpty())
    }

    @Test fun theLatestThingInOneLine() {
        assertEquals("No expenses yet", latestLine(null, "Me", "USD"))
        assertEquals("Dinner · $12.50", latestLine(item(ActivityKind.EXPENSE, "Dinner", 1250, "Me", "Vik"), "Me", "USD"))
        assertEquals("Two lines · $1.00", latestLine(item(ActivityKind.EXPENSE, "Two\nlines", 100, "Me", "Vik"), "Me", "USD"))
        assertEquals("Expense · $1.00", latestLine(item(ActivityKind.EXPENSE, null, 100, "Me", "Vik"), "Me", "USD"))
        assertEquals("You paid Vik $1.00", latestLine(item(ActivityKind.PAYMENT, null, 100, "Me", "Vik"), "Me", "USD"))
        assertEquals("Vik paid you $1.00", latestLine(item(ActivityKind.PAYMENT, null, 100, "Vik", "Me"), "Me", "USD"))
        assertEquals("Vik paid Tom $1.00", latestLine(item(ActivityKind.PAYMENT, null, 100, "Vik", "Tom"), "Me", "USD"))
    }
}
