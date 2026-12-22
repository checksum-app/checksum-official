package app.dac.upi


/*
 * UPI without a server: the standard "upi://pay" link (NPCI's deep-link format) that every UPI
 * app on the phone understands. Paying opens the person's own UPI app with the payee and the
 * amount filled in, where they approve it with their PIN; being paid shows the same link as a
 * QR code to scan. No bank details, PINs or money ever pass through this app.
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

/** What a UPI app said when it handed back: how it went, and its reference for the payment. */
data class UpiResult(val status: Status, val ref: String?) {
    enum class Status { SUCCESS, FAILURE, PENDING, UNKNOWN }
}

/**
 * Reads a UPI app's answer ("txnId=…&responseCode=00&Status=SUCCESS&txnRef=…"). Apps differ in
 * the keys' case and in what they send at all; many send nothing, which is UNKNOWN: then only
 * the person knows whether the money went.
 */
fun parseResponse(response: String?): UpiResult {
    if (response.isNullOrBlank()) return UpiResult(UpiResult.Status.UNKNOWN, null)
    val kv = response.split('&').mapNotNull { p ->
        val i = p.indexOf('=')
        if (i <= 0) null else p.substring(0, i).trim().lowercase() to p.substring(i + 1).trim()
    }.toMap()
    val status = when (kv["status"]?.uppercase()) {
        "SUCCESS", "SUCCESSFUL" -> UpiResult.Status.SUCCESS
        "FAILURE", "FAILED", "FAIL" -> UpiResult.Status.FAILURE
        "SUBMITTED", "PENDING" -> UpiResult.Status.PENDING
        else -> UpiResult.Status.UNKNOWN
    }
    val ref = (kv["approvalrefno"] ?: kv["txnref"] ?: kv["txnid"])?.takeIf { it.isNotBlank() && it != "null" }
    return UpiResult(status, ref)
}
