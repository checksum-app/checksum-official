package app.dac.receipts

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Reads the photos in build/bench/device (packed into the test's assets) on the device, as a scan
 * does: copied as a JPEG of at most 2000 px, read by Checksum Reader, parsed and checked. Writes
 * the lines read (in the bench's fixture format) and the draft to files/device-read/, for
 * `adb shell run-as app.dac.receipts.test`. Skipped when no photos were packed.
 */
@RunWith(AndroidJUnit4::class)
class DeviceReadTest {
    @Test fun readPhotos() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val names = ctx.assets.list("")?.filter { it.endsWith(".jpg", true) || it.endsWith(".png", true) }.orEmpty().sorted()
        assumeTrue(names.isNotEmpty())
        val out = File(ctx.filesDir, "device-read").apply { deleteRecursively(); mkdirs() }
        val summary = StringBuilder()
        for (name in names) {
            val id = name.substringBeforeLast('.')
            // as keepPages does: decoded, at most 2000 px, saved as JPEG 92
            val tPrep = System.currentTimeMillis()
            val raw = ctx.assets.open(name).use { BitmapFactory.decodeStream(it) }
            var s = 1
            while (maxOf(raw.width, raw.height) / s >= 4000) s *= 2
            val bmp = if (s == 1) raw else Bitmap.createScaledBitmap(raw, raw.width / s, raw.height / s, true)
            val copy = File(ctx.cacheDir, "$id.jpg")
            copy.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            val prep = System.currentTimeMillis() - tPrep
            val t0 = System.currentTimeMillis()
            val lines = ChecksumReader.recognise(ctx, listOf(Uri.fromFile(copy)))
            val ms = System.currentTimeMillis() - t0
            File(out, "$id.txt").writeText(lines.joinToString("\n") {
                "L|${it.text.replace('|', '/')}|${it.left.toInt()}|${it.top.toInt()}|${it.right.toInt()}|${it.bottom.toInt()}|${"%.2f".format(it.confidence)}"
            })
            val t1 = System.currentTimeMillis()
            val d = readBill(lines, "device", "INR", graph = ChecksumReader.graph(ctx)).draft
            val checked = System.currentTimeMillis() - t1
            summary.append("== $id  ${bmp.width}x${bmp.height}  ${lines.size} lines  copied in $prep ms, read in ${ms} ms, made sense of in $checked ms\n")
            summary.append("   title=${d.title} total=${d.total} computed=${d.computed} unread=${d.unread} notes=${d.notes}\n")
            d.lines.forEach { summary.append("   * ${it.label} | ${it.quantity} | ${it.amount}\n") }
        }
        File(out, "summary.txt").writeText(summary.toString())
    }
}
