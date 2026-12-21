package app.dac.ui

import uniffi.dac.formatAmount
import kotlin.math.abs

/** A display currency. Amounts are always integer minor units (paise, cents...). */
data class Currency(val code: String, val symbol: String, val name: String)

val Currencies = listOf(
    Currency("INR", "₹", "Indian rupee"),
    Currency("USD", "$", "US dollar"),
    Currency("EUR", "€", "Euro"),
    Currency("GBP", "£", "British pound"),
    Currency("AED", "AED ", "UAE dirham"),
    Currency("SGD", "S$", "Singapore dollar"),
    Currency("AUD", "A$", "Australian dollar"),
    Currency("CAD", "C$", "Canadian dollar"),
    Currency("JPY", "¥", "Japanese yen"),
    Currency("THB", "฿", "Thai baht"),
)

fun currencyOf(code: String) = Currencies.firstOrNull { it.code == code } ?: Currency(code, "$code ", code)

/**
 * The currency of the group on screen, for amounts there that don't say which ([MoneyIn] sets it).
 * Any other screen says which itself: during a back swipe it's on screen together with a group's.
 * Kept global (not a CompositionLocal) because amounts are also formatted in share texts and PDFs.
 */
object Money {
    @Volatile var active: String = "INR"
}

/** Minor units -> "₹1,23,456.78" (INR grouping) or "$123,456.78" (everything else). */
fun rupees(minor: Long, code: String = Money.active): String {
    val c = currencyOf(code)
    val digits = if (c.code == "INR") formatAmount(abs(minor)) else {
        val a = abs(minor)
        // US grouping always: the decimal point is written by hand, so a locale that groups
        // with points (1.234) would otherwise show "1.234.50"
        val whole = String.format(java.util.Locale.US, "%,d", a / 100)
        // yen has no smaller unit: no ".00" (a share that doesn't divide evenly still shows its part)
        if (c.code == "JPY" && a % 100 == 0L) whole else whole + "." + (a % 100).toString().padStart(2, '0')
    }
    return (if (minor < 0) "−" else "") + c.symbol + digits
}

/** For a narrow spot, under a person's picture: in full if it fits, the short form rather than cut off. */
fun rupeesTile(minor: Long): String = rupees(minor).let { if (it.length <= 13) it else rupeesShort(minor) }

fun rupeesAbs(minor: Long, code: String = Money.active): String = rupees(abs(minor), code)

/**
 * Short money for tight spots (table cells, chart labels), always one glance wide:
 * whole units with grouping up to a lakh (₹32,400; paise kept under ₹1,000 so ₹40.50
 * stays exact), then lakh/crore for INR (₹12.4L, ₹3.05Cr) or K/M/B elsewhere ($240K).
 * The exact figure is always one tap away; this is for reading the shape of the numbers.
 */
fun rupeesShort(minor: Long, code: String = Money.active): String {
    val c = currencyOf(code)
    val a = abs(minor)
    val sign = if (minor < 0) "−" else ""
    val units = a / 100.0
    fun scaled(x: Double, suffix: String): String {
        val digits = if (x >= 100) 0 else if (x >= 10) 1 else 2
        return String.format(java.util.Locale.US, "%.${digits}f", x).let { if ('.' in it) it.trimEnd('0').trimEnd('.') else it } + suffix
    }
    // (the next unit up starts where the one below would round to a whole one of it: $1M, not $1000K)
    val body = when {
        c.code == "INR" && units >= 99.95e5 -> scaled(units / 1e7, "Cr")
        c.code == "INR" && units >= 1e5 -> scaled(units / 1e5, "L")
        c.code != "INR" && units >= 999.5e6 -> scaled(units / 1e9, "B")
        c.code != "INR" && units >= 999.5e3 -> scaled(units / 1e6, "M")
        c.code != "INR" && units >= 1e5 -> scaled(units / 1e3, "K")
        a < 100_000 && a % 100 != 0L -> return rupees(minor, code)
        else -> {
            val whole = (a + 50) / 100
            if (c.code == "INR") formatAmount(whole * 100).substringBefore('.') else String.format(java.util.Locale.US, "%,d", whole)
        }
    }
    return sign + c.symbol + body
}
