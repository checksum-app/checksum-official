package app.dac.receipts

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * The bill-structure model on the device: it loads from the app's assets, and a long made-up bill
 * (forty items, about three hundred words, as long as real bills get) is made sense of in good time.
 */
@RunWith(AndroidJUnit4::class)
class GraphSpeedTest {
    @Test fun longBillInGoodTime() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val graph = ChecksumReader.graph(ctx)
        assertNotNull("graph.bin is in the assets", graph)
        val names = listOf("Paneer Tikka", "Butter Naan", "Dal Makhani", "Veg Biryani", "Masala Dosa", "Filter Coffee", "Jeera Rice", "Gulab Jamun")
        val items = (1..40).map { i -> Triple("${names[i % names.size]} ${'A' + i % 26}", 1 + i % 3, 40L + 5 * i) }
        val text = buildString {
            appendLine("HOTEL SAMPLE PALACE"); appendLine("21 Market Road, Nagpur 440001"); appendLine("Bill No: 501   Date: 05/12/2026")
            appendLine("Item                    Qty    Rate    Amount")
            for ((n, q, r) in items) appendLine("%-22s  %2d  %6d.00  %7d.00".format(n, q, r, q * r))
            val sub = items.sumOf { it.second * it.third }
            appendLine("Sub Total                              %d.00".format(sub))
            appendLine("Grand Total                            %d.00".format(sub))
        }
        val lines = rowsOfText(text).flatMap { it.parts }
        readBill(lines, "speed", "INR", LocalDate.of(2026, 12, 7), graph)   // (the first pass warms up the code)
        val t0 = System.currentTimeMillis()
        val d = readBill(lines, "speed", "INR", LocalDate.of(2026, 12, 7), graph).draft
        val ms = System.currentTimeMillis() - t0
        Log.i("GraphSpeedTest", "40 items made sense of in $ms ms")
        assertEquals(items.sumOf { it.second * it.third } * 100L, d.total)
        assertTrue("took $ms ms", ms < 8000)
    }
}
