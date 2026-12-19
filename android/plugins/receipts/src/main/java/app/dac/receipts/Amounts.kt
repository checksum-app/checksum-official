package app.dac.receipts

/*
 * Numbers on a receipt: which ones are money, and how much.
 *
 * Receipts mix money with quantities, rates in percent, dates, times, phone numbers, bill
 * numbers and weights. A number is money only when it looks like money where it stands:
 * "18%" is a rate, "12:30" a time, "500ml" a size, "9876543210" a phone number. Separators
 * are read the way the receipt writes them: 1,250.50 and 1.250,50 and the Indian 1,25,000
 * all come out right, and "250/-" is ₹250.
 */

/** A number found in a row. [minor] is in hundredths (paise, cents). */
data class Num(
    val minor: Long,
    val start: Int,
    val end: Int,
    /** Written with decimals ("40.00"), which on a receipt almost always means money. */
    val decimals: Boolean,
    /** Had a currency mark next to it (₹, Rs, $, …). */
    val marked: Boolean,
    val negative: Boolean,
) {
    /** A whole number with no money marks: could be a quantity. */
    val plainInt: Boolean get() = !decimals && !marked && minor % 100 == 0L
    val whole: Long get() = minor / 100
    /** A whole number that could be a count, even printed with paise ("2.00" in a Qty column). */
    val isCount: Boolean get() = !marked && !negative && minor % 100 == 0L
}

/**
 * Text recognition confuses letters and digits inside numbers (O/0, l/1, S/5, B/8). Inside
 * a token that's mostly digits, they're turned back into digits; words are left alone, so
 * "SOUP" stays a word and "1O5.OO" becomes 105.00.
 */
fun fixDigits(raw: String): String {
    // a currency mark run into its amount ("INRO.55", "Rs1OO") is split off first
    // (and a smudge read as a letter after the row's last amount, "48.00x", is nothing; not a size, "1.25l")
    val s = raw.replace(Regex("""(?i)\b(inr|rs\.?|rp\.?|rm)(?=[0-9O])"""), "$1 ").replace(Regex("""(?<=\d[.,]\d{2})[X*a-fh-kn-z]\s*$"""), "")
    return Regex("""(?<![A-Za-z])[0-9OoIl|SB.,]{2,}(?![A-Za-z])""").replace(s) { m ->
        val t = m.value
        // "Vitamin B12  120.00", "Galaxy S24 cover  299": part of a name, with the price still to come
        if (nameCode.matches(t) && Regex("""[A-Za-z]{3,}\s+$""").containsMatchIn(s.substring(0, m.range.first.coerceAtMost(s.length))) && Regex("""\d""").containsMatchIn(s.substring((m.range.last + 1).coerceAtMost(s.length)))) return@replace t
        val digits = t.count { it.isDigit() }
        val letters = t.count { it in "OoIl|SB" }
        // mostly digits, or shaped like a price ("S0.OO": two places after the point)
        val priceShape = Regex("""^[0-9OoIl|SB]+[.,][0-9Oo]{2}$""").matches(t)
        if ((digits >= 1 && digits >= letters) || (priceShape && digits >= 1)) {
            t.map { c ->
                when (c) {
                    'O', 'o' -> '0'
                    'I', 'l', '|' -> '1'
                    'S' -> '5'
                    'B' -> '8'
                    else -> c
                }
            }.joinToString("")
        } else t
    }
}

/** A letter and a number or two, as names have them ("B12", "S24"): not a price, which has more to it. */
private val nameCode = Regex("""[BS]\d{1,2}""")

private val currencyMark = """(?:₹|rs\.?|inr|\$|usd|€|eur|£|gbp|rp\.?|idr|rm|myr)"""

// The integer part: grouped (1,250 / 2,352,460 / 1,25,000 / 1.250) or plain digits.
private const val grouped = """\d{1,3}(?:(?:[,.']\d{3})+|(?:[,.']\d{2})+[,.']\d{3})(?!\d)"""

// ...on a bill whose point is its decimal mark, a point never groups thousands: "2.000" and "1.725" are counts and weights
private const val groupedNoPoint = """\d{1,3}(?:(?:[,']\d{3})+|(?:[,']\d{2})+[,']\d{3})(?!\d)"""

/**
 * The bill being read writes its decimals with a point (most of its amounts end ".dd" and none
 * group thousands with points): set by [readBill] for the bill, so a point before three digits
 * is a decimal there.
 */
internal val decimalPoint: ThreadLocal<Boolean> = ThreadLocal.withInitial { false }

/** Whether [texts] write decimals with a point: more ".dd" endings than ",dd" ones, two at least, and no thousands grouped by points ("1.250.000"). */
internal fun pointIsDecimal(texts: List<String>): Boolean {
    val all = texts.joinToString("\n")
    val point = Regex("""(?<![\d.,])\d{1,6}\.\d{2}(?![\d.,])""").findAll(all).count()
    val comma = Regex("""(?<![\d.,])\d{1,6},\d{2}(?![\d.,])""").findAll(all).count()
    return point >= 2 && point > comma && !Regex("""\d\.\d{3}\.\d{3}""").containsMatchIn(all)
}

// A minus counts only when it's stuck to the number at the start of a word ("-0.40"):
// "Chai - 40" is a dash between name and price, not a negative forty. Some tills print it
// after the amount ("Price override  1.84-").
private fun moneyRegex(grouping: String, places: String) = Regex(
    """(?<![\w/:.])($currencyMark\s*)?((?<=^|\s|₹)[-−])?($currencyMark\s*)?($grouping|\d+)(?:([.,])(\d{$places}))?(?!\d)(?![.,]\d)(\s*/-)?((?<=[.,]\d\d)-(?=\s|$))?(?![\w%:/\-])""",
    RegexOption.IGNORE_CASE,
)
private val money = moneyRegex(grouped, "1,2")
private val moneyPoint = moneyRegex(groupedNoPoint, "1,3")

// Units after a number make it a size or a count, not money ("500ml", "2 kg", "3 pcs").
private val unitAfter = Regex("""^\s*(?:kg|kgs|g|gm|gms|gram|grams|ml|l|ltr|litre|liter|lb|lbs|oz|pcs?|nos?|units?|plates?|cups?|glass(?:es)?|bottles?|pieces?|pkts?|packets?|stars?\b|points?\b|pts\b|x\b|×|""" +
    """(?:cms?|mm|inch(?:es)?|ft|feet|mtrs?|gb|tb|mb|mah|watts?|volts?|mgs?|mcg|gsm|hp)\b)""", RegexOption.IGNORE_CASE)

private fun sepUsed0(m: MatchResult) = m.groupValues[5]

/** Whether the number [w] (as written, a point before its decimals) times another number in [text] comes to a third there, to the paisa. */
private fun weighs(w: String, text: String): Boolean {
    val k = w.replace(",", "").toBigDecimalOrNull() ?: return false
    val all = Regex("""(?<![\d.,])\d{1,6}(?:\.\d{1,3})?(?![\d.,])""").findAll(text).mapNotNull { it.value.toBigDecimalOrNull() }.toList()
    val cent = java.math.BigDecimal("0.01")
    return all.any { r -> r.compareTo(k) != 0 && all.any { a -> a.compareTo(k) != 0 && a.compareTo(r) != 0 && (k * r - a).abs() <= cent } }
}

/** All the money-like numbers in [text] (already passed through [fixDigits]), left to right. */
fun numbersIn(text: String): List<Num> = (if (decimalPoint.get()) moneyPoint else money).findAll(text).mapNotNull { m ->
    val intRaw = m.groupValues[4]
    // (three places on a bill that writes its decimals with a point: "4.000" is 4.00; "1.725" is a weight, no amount, when it
    // times another number on the row is a third, "1.725  24.00  41.40"; with a currency mark, a price with a stray digit after
    // it, "RM8.807"; else as any bill reads it: "24.008" grouped, 24,008, and "31801.017" nothing)
    val marked0 = m.groupValues[1].isNotEmpty() || m.groupValues[3].isNotEmpty()
    val d0 = m.groupValues[6]
    if (d0.length == 3 && d0[2] != '0' && !marked0) {
        if (weighs(m.groupValues[4] + "." + d0, text) || m.groupValues[4].length > 3 || sepUsed0(m) == ",") return@mapNotNull null
        val g = (m.groupValues[4] + d0).toLongOrNull() ?: return@mapNotNull null
        return@mapNotNull Num(g * 100, m.range.first, m.range.last + 1, false, false, m.groupValues[2].isNotEmpty() || m.groupValues[8].isNotEmpty())
    }
    val dec = if (d0.length == 3 && (d0[2] == '0' || !weighs(m.groupValues[4] + "." + d0, text))) d0.take(2) else if (d0.length == 3) return@mapNotNull null else d0
    val sepUsed = m.groupValues[5]
    // a bare 7+ digit number is an id or a phone number, not a price
    if (dec.isEmpty() && intRaw.length >= 7 && intRaw.all { it.isDigit() }) return@mapNotNull null
    // a PIN code run onto its town ("Mumbai-400012", "Pin: 147001"): six digits after a place's name
    if (dec.isEmpty() && intRaw.length == 6 && intRaw[0] in '1'..'8' && m.groupValues[1].isEmpty() && m.groupValues[3].isEmpty() &&
        Regex("""[A-Za-z]{3,}\s*[-–]\s*$|(?i)\bpin(?:\s*code)?\W*$""").containsMatchIn(text.substring(0, m.range.first))) return@mapNotNull null
    // "1.5 kg", "2 pcs": a size or count
    if (unitAfter.containsMatchIn(text.substring(m.range.last + 1))) {
        // ...unless it plainly has a money mark ("Rs 40 x 2" still marks 40 as money)
        if (m.groupValues[1].isEmpty() && m.groupValues[3].isEmpty()) return@mapNotNull null
    }
    // inches: '3.5"', 'TV 32"'
    if (dec.length < 2 && m.groupValues[1].isEmpty() && m.groupValues[3].isEmpty() && text.getOrNull(m.range.last + 1) in setOf('"', '”', '″')) return@mapNotNull null
    val whole = intRaw.filter { it.isDigit() }.toLongOrNull() ?: return@mapNotNull null
    if (whole > 99_999_999_99L) return@mapNotNull null
    val cents = if (dec.isEmpty()) 0L else dec.padEnd(2, '0').toLong()
    // "12.5" as a decimal, never "125"
    if (sepUsed.isNotEmpty() && dec.isEmpty()) return@mapNotNull null
    Num(
        minor = whole * 100 + cents,
        start = m.range.first,
        end = m.range.last + 1,
        decimals = dec.isNotEmpty(),
        marked = m.groupValues[1].isNotEmpty() || m.groupValues[3].isNotEmpty() || m.groupValues[7].isNotEmpty(),
        negative = m.groupValues[2].isNotEmpty() || m.groupValues[8].isNotEmpty(),
    )
}.toList()

/** The receipt's currency, from the marks on it: null if it doesn't say. */
fun currencyOf(text: String): String? {
    val t = text.lowercase()
    val votes = mapOf(
        "INR" to Regex("""₹|\brs\.?\s*\d|\binr\b|/-""").findAll(t).count(),
        "USD" to Regex("""(?<![a-z])\$\s*\d|\busd\b""").findAll(t).count(),
        "EUR" to Regex("""€|\beur\b""").findAll(t).count(),
        "GBP" to Regex("""£|\bgbp\b""").findAll(t).count(),
        "MYR" to Regex("""\brm\s*\d|\bmyr\b""").findAll(t).count(),
        "IDR" to Regex("""\brp\.?\s*\d|\bidr\b""").findAll(t).count(),
    )
    return votes.filterValues { it > 0 }.maxByOrNull { it.value }?.key
}
