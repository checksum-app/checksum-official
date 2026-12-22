package app.dac.upi


/*
 * UPI without a server: the standard "upi://pay" link (NPCI's deep-link format), shown or saved as
 * a QR code that any UPI app's scanner reads, with the payee and the amount in it. The payer
 * approves it there with their PIN. No bank details, PINs or money ever pass through this app.
 */

/** A UPI ID ("name@bank"): letters, digits, dot, dash or underscore, then @ and the handle. */
private val vpaPattern = Regex("""^[A-Za-z0-9._-]{2,256}@[A-Za-z][A-Za-z0-9.-]{1,64}$""")

fun validVpa(s: String): Boolean = vpaPattern.matches(s.trim())

/**
 * A UPI ID from whatever was pasted: the ID itself, or a whole "upi://pay?pa=…" link (what a
 * shop's or friend's QR code holds). Null when there's none in it.
 */
fun vpaFrom(text: String): String? {
    val t = text.trim()
    if (validVpa(t)) return t.lowercase()
    val pa = Regex("""[?&]pa=([^&\s]+)""").find(t)?.groupValues?.get(1) ?: return null
    // (a link still being typed can end halfway through a "%40", which the decoder throws on)
    return runCatching { java.net.URLDecoder.decode(pa, "UTF-8") }.getOrNull()?.takeIf(::validVpa)?.lowercase()
}

/**
 * Paise as UPI writes rupees: always two decimals, no grouping ("1250.50"), in ASCII digits
 * whatever the phone's language (a Marathi or Bengali phone would otherwise write its own).
 */
fun rupeesText(paise: Long): String = String.format(java.util.Locale.ROOT, "%d.%02d", paise / 100, paise % 100)

/**
 * The payment link: pay [vpa], a valid UPI ID, [paise]. Without an amount the payer types it in
 * their app.
 *
 * Nothing in it is ever percent-encoded: some UPI apps read "%40" as it stands and look for an
 * ID that doesn't exist. The name (a required field) is the ID's own first part, not what the
 * group calls the person: that isn't the name their bank has, which the UPI app looks up itself.
 */
fun payLink(vpa: String, paise: Long?): String = buildString {
    append("upi://pay?pa=").append(vpa).append("&pn=").append(vpa.substringBefore('@'))
    if (paise != null && paise > 0) append("&am=").append(rupeesText(paise))
    append("&cu=INR&tn=Checksum")
}
