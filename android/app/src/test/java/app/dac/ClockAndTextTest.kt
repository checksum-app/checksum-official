package app.dac

import app.dac.plugin.cut
import app.dac.ui.recordedToday
import app.dac.ui.Happened
import app.dac.ui.NewDay
import app.dac.ui.Said
import app.dac.ui.chatRows
import app.dac.ui.clockTime
import app.dac.ui.dateWindow
import app.dac.ui.dayName
import app.dac.ui.firstLetter
import app.dac.ui.initialsOf
import app.dac.ui.namesIn
import app.dac.ui.paidNote
import app.dac.ui.shortDay
import app.dac.ui.systemText
import app.dac.ui.timelineDays
import app.dac.ui.whenWritten
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.dac.Activity
import uniffi.dac.ActivityKind
import uniffi.dac.Share

/** Days and times the way the phone says them, and names and notes cut where the ledger allows. */
class ClockAndTextTest {
    private fun <T> inEnglish(f: () -> T): T {
        val was = Locale.getDefault()
        Locale.setDefault(Locale.UK)
        try { return f() } finally { Locale.setDefault(was) }
    }

    // ---- text ----

    private val pizza = "\uD83C\uDF55"   // one emoji, two chars
    private fun whole(s: String) = s.indices.none { i ->
        (s[i].isHighSurrogate() && s.getOrNull(i + 1)?.isLowSurrogate() != true) || (s[i].isLowSurrogate() && s.getOrNull(i - 1)?.isHighSurrogate() != true)
    }

    /** The ledger counts an emoji as one character, and half of one can't be saved at all. */
    @Test fun anEmojiIsNeverCutInHalf() {
        val edge = "a".repeat(39) + pizza
        assertEquals(edge, edge.cut(40))
        assertEquals("a".repeat(39) + pizza, (edge + "b").cut(40))
        assertEquals("a".repeat(40), ("a".repeat(40) + pizza).cut(40))
        assertEquals(pizza.repeat(40), pizza.repeat(60).cut(40))
        for (n in 0..45) assertTrue("cut at $n", whole((edge + pizza).cut(n)))
        assertEquals("", "abc".cut(0))
        assertEquals("", "abc".cut(-3))
        assertEquals("", "".cut(5))
    }

    @Test fun aPaidNoteWithEmojiStaysWhole() {
        for (n in 0..210 step 7) {
            val note = paidNote(pizza.repeat(n), "UPI · ref 402112345678")
            assertTrue(whole(note))
            assertTrue(note.codePointCount(0, note.length) <= 200)
            assertTrue(note.endsWith("UPI · ref 402112345678"))
        }
        assertTrue(whole(paidNote("x", pizza.repeat(300))))
    }

    @Test fun initialsAreWholeLetters() {
        assertEquals("AR", initialsOf("Asha Rao"))
        assertEquals("B", initialsOf("bala"))
        assertEquals("AR", initialsOf("  asha   rao  kumar "))
        assertEquals("?", initialsOf("   "))
        assertEquals(pizza + "N", initialsOf("$pizza night"))
        assertEquals(pizza, "${pizza}party".firstLetter())
        assertEquals("", "".firstLetter())
    }

    // ---- days and times ----

    private val today = LocalDate.of(2026, 12, 13)

    @Test fun daysByName() = inEnglish {
        assertEquals("Today", dayName(today, "EEE, d MMM", today))
        assertEquals("Yesterday", dayName(today.minusDays(1), "EEE, d MMM", today))
        assertEquals("Fri, 11 Dec", dayName(today.minusDays(2), "EEE, d MMM", today))
        assertEquals("31 Dec 2025", dayName(LocalDate.of(2025, 12, 31), "EEE, d MMM", today))
        // the first of the year: yesterday is still yesterday, not a date in another year
        assertEquals("Yesterday", dayName(LocalDate.of(2025, 12, 31), "d MMM", LocalDate.of(2026, 1, 1)))
    }

    @Test fun timesTheWayThePhoneWritesThem() = inEnglish {
        val was = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
            fun at(h: Int, m: Int) = LocalDateTime.of(2026, 12, 13, h, m).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
            assertEquals("16:21", clockTime(at(16, 21), hours24 = true))
            assertEquals("4:21 pm", clockTime(at(16, 21), hours24 = false))
            assertEquals("00:05", clockTime(at(0, 5), hours24 = true))
            assertEquals("12:05 am", clockTime(at(0, 5), hours24 = false))
        } finally {
            TimeZone.setDefault(was)
        }
    }

    /** The date picker stops the app if it's given a window that ends before it begins. */
    @Test fun theDatePickerAlwaysHasDaysToShow() {
        // a new expense: the last year, opening on today
        dateWindow(null, today, today).let {
            assertEquals(today.minusDays(365), it.first); assertEquals(today, it.last); assertEquals(today, it.opens)
        }
        // dated long ago: back to that day, and opening on it
        val old = LocalDate.of(2019, 3, 9)
        dateWindow(old, today, today).let { assertEquals(old, it.first); assertEquals(old, it.opens) }
        // the phone's clock is three years behind the entry
        val behind = LocalDate.of(2023, 6, 1)
        dateWindow(null, today, behind).let { assertEquals(behind, it.last); assertEquals(behind, it.opens) }
        dateWindow(today, today, behind).let { assertEquals(behind, it.opens) }
        // and any mix of the three is a window that opens inside itself
        val days = listOf(LocalDate.of(1970, 1, 1), LocalDate.of(1999, 12, 31), LocalDate.of(2000, 1, 1), behind, today.minusYears(1), today, today.plusDays(1), today.plusYears(5))
        for (now in days) for (added in days) for (current in days + listOf(null)) {
            val w = dateWindow(current, added, now)
            assertFalse("$current $added $now", w.first.isAfter(w.last))
            assertFalse("$current $added $now", w.opens.isBefore(w.first) || w.opens.isAfter(w.last))
            assertFalse("no day after today can be picked", w.last.isAfter(now))
        }
    }

    // ---- the list and the chat ----

    private val zone = ZoneId.systemDefault()
    private fun ms(day: LocalDate, hour: Int) = day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun item(obj: String, at: Long, payer: String, kind: ActivityKind = ActivityKind.EXPENSE, happened: Long = at) = Activity(
        obj = obj, kind = kind, note = null, total = 100, paidBy = listOf(Share(payer, 100)), owedBy = listOf(Share("Me", 100)),
        author = payer, byAgent = false, timeMs = happened, edited = false, voided = false, conflicted = false, flaggedDuplicate = false,
        myDelta = 0, createdBy = payer, createdMs = at, handed = emptyList(), items = emptyList(), date = null, broughtMs = null,
        hasIt = emptyList(), notYet = emptyList(),
    )

    @Test fun theChatIsInOrderWithEachDayAboveItsFirst() {
        val d1 = today.minusDays(1)
        val rows = chatRows(
            listOf(
                item("c", ms(today, 9), "Bala"), item("a", ms(d1, 9), "Asha"), item("b", ms(d1, 10), "Asha"),
                item("joined", ms(today, 10), "Bala", ActivityKind.MEMBER), item("d", ms(today, 11), "Bala"),
            ),
            "Me", emptyMap(),
        )
        assertEquals(
            listOf("day $d1", "a first", "b last", "day $today", "c first last", "joined", "d first last"),
            rows.map { r ->
                when (r) {
                    is NewDay -> "day ${r.day}"
                    is Happened -> r.run.joinToString("+") { it.obj }
                    is Said -> r.a.obj + (if (r.first) " first" else "") + (if (r.last) " last" else "")
                }
            },
        )
        assertEquals(emptyList<Any>(), chatRows(emptyList(), "Me", emptyMap()))
        // a group's whole history, quickly enough to do on the way to the screen
        val many = List(5_000) { item("$it", ms(today.minusDays((it / 10).toLong()), 8 + it % 10), listOf("Asha", "Bala", "Me")[it % 3]) }
        val t0 = System.nanoTime()
        assertEquals(5_000 + 500, chatRows(many, "Me", emptyMap()).size)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 2_000)
    }

    @Test fun theListIsByDay() {
        val shown = listOf(item("b", ms(today, 20), "Asha"), item("a", ms(today, 1), "Asha"), item("z", ms(today.minusDays(3), 12), "Bala"))
        assertEquals(mapOf(today to listOf("b", "a"), today.minusDays(3) to listOf("z")), timelineDays(shown).mapValues { (_, l) -> l.map { it.single().obj } })
    }

    /** The time under an entry is its last change's, so an edit doesn't pass for the day it was added. */
    @Test fun anEntrySaysWhatWasDoneAtItsTime() = inEnglish {
        val at = ms(today, 16)
        val bill = item("a", ms(today.minusDays(9), 9), "Asha", happened = at)
        val time = clockTime(at)
        val day = "dated ${shortDay("$today")}"
        assertEquals(time, whenWritten(bill))
        assertEquals("$day · added $time", whenWritten(bill.copy(date = "$today")))
        assertEquals("$day · edited $time", whenWritten(bill.copy(date = "$today", edited = true)))
        assertEquals("$day · deleted $time", whenWritten(bill.copy(date = "$today", edited = true, voided = true)))
        // one brought over has no time of its own, until somebody changes it here
        assertEquals("brought over", whenWritten(bill.copy(date = "$today", broughtMs = at)))
        assertEquals("$day · edited $time", whenWritten(bill.copy(date = "$today", broughtMs = at, edited = true)))
    }

    /** A group brought over adds everyone in it at once. */
    @Test fun peopleAddedInOneGoAreOneLine() {
        fun added(who: String, at: Long, by: String = "Me") = item("+$who", at, by, ActivityKind.GHOST).copy(paidBy = emptyList(), owedBy = listOf(Share(who, 0)))
        val noon = ms(today, 12)
        val all = listOf(
            added("Asha", noon), added("Bala", noon + 1), added("Chitra", noon + 2), added("Dev", noon + 3),
            item("tea", noon + 4, "Asha"),
            added("Esha", noon + 5), added("Firoz", noon + 6, by = "Asha"), added("Gita", noon + 7, by = "Asha"),
        )
        val chat = chatRows(all.shuffled(), "Me", emptyMap()).filterIsInstance<Happened>().map { it.run }
        assertEquals(
            listOf(
                "Asha, Bala and 2 others were added by Me (no app)", "Esha was added by Me (no app)", "Firoz and Gita were added by Asha (no app)",
            ),
            chat.map { namesIn(it)[0] + systemText(it) },
        )
        // the list: newest first, with the same runs in it
        val list = timelineDays(all.asReversed()).getValue(today)
        assertEquals(listOf("+Gita +Firoz", "+Esha", "tea", "+Dev +Chitra +Bala +Asha"), list.map { r -> r.joinToString(" ") { it.obj } })
        assertEquals(chat.map { systemText(it) }, list.filter { it[0].kind == ActivityKind.GHOST }.asReversed().map { systemText(it) })
        assertEquals(", Bala and Chitra were added by Me (no app)", systemText(all.take(3)))
        // whoever's phone it is reads "you", as on every other screen
        assertEquals(", Bala and Chitra were added by you (no app)", systemText(all.take(3), me = "Me"))
        assertEquals(" was added by Asha (no app)", systemText(all.takeLast(1), me = "Me"))
        // a day beginning between two of them parts them
        assertEquals(2, chatRows(listOf(added("Asha", ms(today.minusDays(1), 23)), added("Bala", ms(today, 1))), "Me", emptyMap()).count { it is Happened })
    }

    /** The same payment twice in a day is asked about; another amount, direction or day isn't, nor one deleted. */
    @Test fun aPaymentRecordedTwiceIsNoticed() {
        val paid = item("p", ms(LocalDate.now(), 12), "Vik", ActivityKind.PAYMENT)
        assertEquals("p", recordedToday(listOf(paid), "Vik", "Me", 100)?.obj)
        assertEquals(null, recordedToday(listOf(paid), "Vik", "Me", 101))
        assertEquals(null, recordedToday(listOf(paid), "Me", "Vik", 100))
        assertEquals(null, recordedToday(listOf(paid.copy(voided = true)), "Vik", "Me", 100))
        assertEquals(null, recordedToday(listOf(item("p", ms(LocalDate.now().minusDays(1), 12), "Vik", ActivityKind.PAYMENT)), "Vik", "Me", 100))
        assertEquals(null, recordedToday(listOf(item("e", ms(LocalDate.now(), 12), "Vik")), "Vik", "Me", 100))
    }
}
