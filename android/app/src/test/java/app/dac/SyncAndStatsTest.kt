package app.dac

import app.dac.sync.Peer
import app.dac.sync.Round
import app.dac.sync.seenPeer
import app.dac.ui.happenedMs
import app.dac.ui.spendBuckets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/** Phones nearby, and the spending chart's bars. */
class SyncAndStatsTest {
    private fun see(peers: List<Peer>, id: String, port: Int, via: String, now: Long, host: String = "192.168.1.7") =
        seenPeer(peers, id, host, port, via, now)

    @Test fun aPhoneScannedAndHeardIsOnePhone() {
        // added by its QR code, synced with, then its beacon is heard
        val (a, new) = see(emptyList(), "qr:192.168.1.7:4000", 4000, "qr", 1_000)
        assertTrue(new)
        val named = a.map { it.copy(label = "Bala", lastSync = 1_500) }
        val (b, again) = see(named, "abcd1234", 4000, "wifi", 2_000)
        assertFalse("already known", again)
        assertEquals(listOf("abcd1234"), b.map { it.id })
        assertEquals("Bala", b[0].label)
        // and scanned again after that
        val (c, _) = see(b, "qr:192.168.1.7:4000", 4000, "qr", 3_000)
        assertEquals(listOf("abcd1234"), c.map { it.id })
        assertEquals(3_000L, c[0].lastSeen)
    }

    @Test fun differentPhonesStayApart() {
        val (a, _) = see(emptyList(), "one", 4000, "wifi", 1_000)
        val (b, new) = see(a, "two", 4000, "wifi", 1_000, host = "192.168.1.8")
        assertTrue(new)
        assertEquals(2, b.size)
        // the same address on another port is another app (a second profile on one phone)
        assertEquals(3, see(b, "three", 4001, "wifi", 1_000).first.size)
        // gone for a while, then back: worth syncing with at once
        assertTrue(see(b, "one", 4000, "wifi", 60_000).second)
    }

    /** "Up to date with 3 phones" is about the phones that answered, not the ones that were tried. */
    @Test fun onlyPhonesThatAnsweredAreCounted() {
        assertEquals("Up to date with 1 phone", Round(got = 0, answered = 1).outcome(phones = 3))
        assertEquals("Up to date with 2 phones", Round(got = 0, answered = 2).outcome(phones = 2))
        assertEquals("Got 1 new change", Round(got = 1, answered = 1).outcome(phones = 3))
        assertTrue("phone nearby didn't answer" in Round(0, 0).outcome(phones = 1))
        assertTrue("phones nearby didn't answer" in Round(0, 0).outcome(phones = 3))
    }

    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(day: LocalDate, hour: Int) = LocalDateTime.of(day.year, day.month, day.dayOfMonth, hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun <T> inBerlin(f: () -> T): T {
        val was = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        try { return f() } finally { TimeZone.setDefault(was) }
    }

    @Test fun everyExpenseLandsInTheChart() = inBerlin {
        val today = LocalDate.of(2026, 4, 5)   // a week after the clocks went forward
        val now = at(today, 18)
        for (back in 0L..80L) for (hour in listOf(0, 12, 23)) {
            if (back == 0L && hour == 23) continue
            val s = spendBuckets(listOf(at(today.minusDays(back), hour) to 500L, now to 100L), now)
            assertEquals("$back days back at $hour", if (back <= 13) "day" else "week", s.unit)
            assertEquals("nothing left out, $back days back at $hour", 600L, s.bars.sumOf { it.second })
            assertFalse(s.cut)
            if (s.unit == "day") assertEquals(if (back == 0L) 600L else 500L, s.bars[13 - back.toInt()].second)
        }
        // a friend's fast clock
        assertEquals(700L, spendBuckets(listOf(now + 3 * 86_400_000L to 700L), now).bars.last().second)
    }

    /** A trip from months ago is drawn over its own days, and a long history isn't cut to 12 weeks. */
    @Test fun oldSpendingIsDrawnToo() = inBerlin {
        val now = at(LocalDate.of(2026, 12, 12), 10)
        val trip = (0L..4L).map { at(LocalDate.of(2026, 3, 27).plusDays(it), 20) to 100L + it }   // over the clock change
        val a = spendBuckets(trip, now)
        assertEquals("day", a.unit)
        assertEquals(listOf(100L, 101L, 102L, 103L, 104L), a.bars.takeLast(5).map { it.second })
        assertTrue(a.bars.last().first, "31" in a.bars.last().first && "EEE" !in a.bars.last().first)
        // ten months of a flat, still going: by month, this one last
        val flat = (0L..9L).map { at(LocalDate.of(2026, 12, 3).minusMonths(it), 9) to 1_000L + it }
        val b = spendBuckets(flat, now)
        assertEquals("month", b.unit)
        assertEquals((11 downTo 0).map { if (it > 9) 0L else 1_000L + it }, b.bars.map { it.second })
        assertFalse(b.cut)
        // two years of it: the latest twelve months, and it says so
        val c = spendBuckets((0L..24L).map { at(LocalDate.of(2026, 12, 3).minusMonths(it), 9) to 1L }, now)
        assertEquals(12L, c.bars.sumOf { it.second })
        assertTrue(c.cut)
        // nothing at all
        assertEquals(0L, spendBuckets(emptyList(), now).bars.sumOf { it.second })
    }

    @Test fun aDatedExpenseCountsOnItsDay() = inBerlin {
        val added = at(LocalDate.of(2026, 4, 5), 18)
        assertEquals(at(LocalDate.of(2026, 4, 1), 12), happenedMs("2026-04-01", added))
        assertEquals(added, happenedMs(null, added))
        assertEquals(added, happenedMs("not a date", added))
    }
}
