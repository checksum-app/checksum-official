package app.dac.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The phone's clock as the screens read it. "2 min ago", "Today" and the date on a receipt go out
 * of date by themselves, with nothing else on screen changing. So whatever shows one reads this,
 * which moves on with every minute the app is open and is put right whenever you come back to it.
 */
object PhoneClock {
    /** The minute it is, counted from 1970. */
    var minute by mutableLongStateOf(0L)
        private set
    var today: LocalDate by mutableStateOf(LocalDate.now())
        private set
    /** The phone's own setting: "16:21", not "4:21 pm". */
    var hours24 by mutableStateOf(false)
        private set

    fun read(ctx: Context) {
        minute = System.currentTimeMillis() / 60_000
        today = LocalDate.now()
        hours24 = DateFormat.is24HourFormat(ctx)
    }
}

/** The calendar day a moment fell on, here. */
fun localDay(ms: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

/** "Today", "Yesterday", or the day written as [pattern]; outside this year, "3 Dec 2025". */
fun dayName(day: LocalDate, pattern: String, today: LocalDate = PhoneClock.today): String = when (day) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) pattern else "d MMM yyyy", Locale.getDefault()))
}

/** The time of day the way the phone writes it: "4:21 pm" or "16:21". */
fun clockTime(ms: Long, hours24: Boolean = PhoneClock.hours24): String =
    SimpleDateFormat(if (hours24) "HH:mm" else "h:mm a", Locale.getDefault()).format(ms).lowercase()

/** "Today · 4:21 pm", "Yesterday · 9:05 am", "3 Dec · 8:00 pm", "3 Dec 2025 · ..." */
fun stamp(ms: Long): String = if (ms <= 0) "" else "${dayName(localDay(ms), "d MMM")} · ${clockTime(ms)}"

/** "just now", "2 min ago", "3 hours ago", "never". */
fun ago(ms: Long): String {
    if (ms <= 0) return "never"
    // (the clock's minute is read so that this is said again as time goes by)
    val now = maxOf(System.currentTimeMillis(), PhoneClock.minute * 60_000)
    if (now - ms < 60_000) return "just now"
    return DateUtils.getRelativeTimeSpanString(ms, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
}
