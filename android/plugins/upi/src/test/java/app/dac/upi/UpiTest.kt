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
        assertEquals("upi://pay?pa=bala.k@oksbi&pn=bala.k&am=1250.05&cu=INR&tn=Checksum", payLink("bala.k@oksbi", 125005))
        assertEquals("upi://pay?pa=9876543210@ybl&pn=9876543210&cu=INR&tn=Checksum", payLink("9876543210@ybl", null))
    }

    /** Some UPI apps don't decode the link: "name%40bank" was looked up as it stood. */
    @Test fun nothingInTheLinkNeedsDecoding() {
        val link = payLink(vpaFrom("upi://pay?pa=Bala_K-1%40oksbi&pn=Bala")!!, 100)
        assertFalse(link, '%' in link || '+' in link)
        assertEquals("bala_k-1@oksbi", vpaFrom(link))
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
