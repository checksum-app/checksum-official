package app.dac.upi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpiTest {
    @Test fun upiIds() {
        assertTrue(validVpa("asha.k@okhdfcbank"))
        assertTrue(validVpa("9876543210@ybl"))
        assertFalse(validVpa("asha"))
        assertFalse(validVpa("@ybl"))
        assertFalse(validVpa("a b@ybl"))
        assertEquals("bala@oksbi", vpaFrom("upi://pay?pa=Bala%40oksbi&pn=Bala&cu=INR"))
        assertEquals("bala@oksbi", vpaFrom("  bala@oksbi "))
        assertNull(vpaFrom("hello"))
    }

    @Test fun link() {
        assertEquals(
            "upi://pay?pa=bala%40oksbi&pn=Bala%20K&am=1250.05&cu=INR&tn=Checksum%3A%20Flat%203B",
            payLink("bala@oksbi", "Bala K", 125005, "Checksum: Flat 3B"),
        )
        assertEquals("upi://pay?pa=bala%40oksbi&pn=bala&cu=INR", payLink("bala@oksbi", "", null, null))
    }

    /** Cut through an emoji, a long note would reach the UPI app with a "?" at its end. */
    @Test fun aLongNoteIsCutBetweenLetters() {
        val pizza = "\uD83C\uDF55"
        val link = payLink("bala@oksbi", "Bala", 100, "a".repeat(49) + pizza + pizza)
        assertTrue(link, link.endsWith("&tn=" + "a".repeat(49) + "%F0%9F%8D%95"))
    }

    /** A phone in Marathi writes numbers in Devanagari digits; the link must not. */
    @Test fun amountInAsciiDigitsWhateverTheLanguage() {
        val was = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("mr-IN-u-nu-deva"))
            assertEquals("1250.05", rupeesText(125005))
        } finally {
            java.util.Locale.setDefault(was)
        }
    }

    /** The field reads what's in it after every key, so half a link must be nothing, not a crash. */
    @Test fun aLinkHalfTyped() {
        val link = "upi://pay?pa=bala%40oksbi&pn=Bala"
        for (n in 0..link.length) vpaFrom(link.take(n))
        assertEquals("bala@oksbi", vpaFrom(link))
        assertEquals(null, vpaFrom("upi://pay?pa=bala%4"))
        assertEquals(null, vpaFrom("upi://pay?pa=%zz"))
    }

    @Test fun answers() {
        assertEquals(UpiResult(UpiResult.Status.SUCCESS, "4021"), parseResponse("txnId=AX1&responseCode=00&Status=SUCCESS&ApprovalRefNo=4021"))
        assertEquals(UpiResult.Status.FAILURE, parseResponse("status=Failure&txnId=AX1").status)
        assertEquals(UpiResult.Status.PENDING, parseResponse("Status=SUBMITTED").status)
        assertEquals(UpiResult(UpiResult.Status.UNKNOWN, null), parseResponse(null))
    }
}
