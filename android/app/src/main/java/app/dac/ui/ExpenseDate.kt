package app.dac.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * An expense can say which day the spending happened, when it's added later. It is a
 * label only (balances never read it) and the app always shows the real time it was added
 * next to it, so a date can't pass an expense off as older than it is.
 */

/** How far back a new expense can be dated, in days (the picker's window, not a protocol rule). */
const val DateBackDays = 365L

private fun parseDay(iso: String?): LocalDate? = iso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

/** When something happened, for charts and statements: noon on its [date] if it has one, else when it was added. */
fun happenedMs(date: String?, addedMs: Long): Long =
    parseDay(date)?.atTime(12, 0)?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli() ?: addedMs

/** The calendar day of a moment here, as "2026-12-01". */
fun dayOf(ms: Long): String = localDay(ms).toString()

/** The same in words: "Mon, 1 Dec", or "3 Dec · 8:00 pm" when all there is to say is when it was added. */
fun happened(date: String?, addedMs: Long): String = date?.let(::prettyDay) ?: stamp(addedMs)

/** "Mon, 1 Dec", or "Mon, 1 Dec 2025" outside this year. */
fun prettyDay(iso: String): String {
    val d = parseDay(iso) ?: return iso
    val pattern = if (d.year == PhoneClock.today.year) "EEE, d MMM" else "EEE, d MMM yyyy"
    return d.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
}

/** "1 Dec", or "1 Dec 2025" outside this year: for one-line subtitles. */
fun shortDay(iso: String): String {
    val d = parseDay(iso) ?: return iso
    val pattern = if (d.year == PhoneClock.today.year) "d MMM" else "d MMM yyyy"
    return d.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
}

/** The days an expense can be dated, [first] to [last], and the one the picker opens on. */
class DateWindow(val first: LocalDate, val last: LocalDate, val opens: LocalDate)

/**
 * The last [DateBackDays] days up to [today], and back to the day it's already dated ([current]).
 * A phone whose clock is behind can have entries [added] after its own today: the window stays the
 * right way round and the picker opens inside it, as it has no way to show one that doesn't.
 */
fun dateWindow(current: LocalDate?, added: LocalDate, today: LocalDate): DateWindow {
    val back = minOf(added, today).minusDays(DateBackDays)
    val first = minOf(maxOf(minOf(back, current ?: back), LocalDate.of(2000, 1, 1)), today)
    return DateWindow(first, today, (current ?: added).coerceIn(first, today))
}

/**
 * "When" on the expense form: the day it happened, defaulting to the day it's added.
 * [date] is null for "the day it was added"; [addedMs] is when an edited expense was first
 * added (null for a new one). The picker allows the last [DateBackDays] days up to today,
 * and keeps an older date an expense already has.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpenseDateRow(date: String?, addedMs: Long?, onPick: (String?) -> Unit) {
    val haptics = rememberHaptics()
    var picking by remember { mutableStateOf(false) }
    val today = PhoneClock.today
    val added = addedMs?.let { localDay(it) } ?: today
    val current = parseDay(date)
    val window = dateWindow(current, added, today)
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("When", style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.weight(1f))
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(if (current != null) BrandTint else CardAlt)
                    .border(1.dp, if (current != null) BrandTint else Line, RoundedCornerShape(50))
                    .bouncyClick { picking = true }.padding(start = 12.dp, end = if (current != null) 4.dp else 14.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.DateRange, null, tint = if (current != null) Brand else Muted, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    when {
                        date != null -> prettyDay(date)
                        addedMs == null -> "Today"
                        else -> "Day it was added"
                    },
                    style = MaterialTheme.typography.labelLarge, color = if (current != null) Brand else Ink, fontWeight = FontWeight.SemiBold,
                )
                if (current != null) {
                    Icon(
                        Icons.Default.Close, "Clear the date", tint = Brand,
                        modifier = Modifier.padding(start = 4.dp).clip(CircleShape).bouncyClick(haptic = false) { haptics.tick(); onPick(null) }.padding(4.dp).size(14.dp),
                    )
                }
            }
        }
        // say plainly what others will see, so a date never reads as when it was entered
        AnimatedVisibility(current != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Text(
                "Shows as dated ${date?.let(::shortDay) ?: ""}. Everyone also sees when it was really added" +
                    (if (addedMs != null) " (${stamp(addedMs)})." else ", and by whom."),
                style = MaterialTheme.typography.labelSmall, color = Faint, modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
    if (picking) {
        // the picker speaks UTC midnights; days are compared as plain calendar days
        val toUtc = { d: LocalDate -> d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
        val state = rememberDatePickerState(
            initialSelectedDateMillis = toUtc(window.opens),
            yearRange = window.first.year..window.last.year,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    val d = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate()
                    return d in window.first..window.last
                }
                override fun isSelectableYear(year: Int) = year in window.first.year..window.last.year
            },
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    picking = false
                    val ms = state.selectedDateMillis ?: return@TextButton
                    val d = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                    haptics.confirm()
                    // the day it was added needs no label: that's what the entry already says
                    onPick(if (d == added) null else d.toString())
                }) { Text("Set date", color = Brand, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel", color = Muted) } },
            colors = DatePickerDefaults.colors(containerColor = Card),
        ) {
            DatePicker(
                state,
                title = { Text("When did it happen?", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 24.dp, top = 20.dp)) },
                showModeToggle = false,
                colors = DatePickerDefaults.colors(
                    containerColor = Card,
                    selectedDayContainerColor = BrandFill,
                    selectedDayContentColor = OnBrand,
                    todayDateBorderColor = Brand,
                    todayContentColor = Brand,
                    selectedYearContainerColor = BrandFill,
                    selectedYearContentColor = OnBrand,
                ),
            )
        }
    }
}
