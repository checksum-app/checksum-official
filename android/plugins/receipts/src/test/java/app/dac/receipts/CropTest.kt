package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The frame on a bill's photo: wherever it's dragged and however the page is turned, it stays a frame. */
class CropTest {
    private val holds = Grab.entries

    private fun check(c: Crop, what: String) {
        assertTrue("$what: $c", c.l >= 0f && c.t >= 0f && c.r <= 1.00001f && c.b <= 1.00001f)
        assertTrue("$what: $c", c.r - c.l > MinSide - 0.001f && c.b - c.t > MinSide - 0.001f)
    }

    /** A strip along the bottom edge as thin as it goes, turned, came out a hair under the least: dragging its side stopped the app. */
    @Test fun theSmallestFrameTurnedCanStillBeHeld() {
        val strip = moved(Crop(), Grab.T, 0f, 2f)
        assertEquals(1f, strip.b, 0f)
        var c = strip
        repeat(4) {
            c = c.turned()
            for (g in holds) for (d in listOf(-2f, -0.01f, 0f, 0.01f, 2f)) check(moved(c, g, d, d), "turned ${it + 1}, $g by $d")
        }
    }

    @Test fun anyDragLeavesAFrame() {
        val rnd = Random(3)
        repeat(400) {
            var c = Crop()
            repeat(60) { step ->
                c = if (rnd.nextInt(6) == 0) c.turned() else {
                    val far = if (rnd.nextInt(3) == 0) 2f else 0.1f
                    moved(c, holds.random(rnd), (rnd.nextFloat() - 0.5f) * far, (rnd.nextFloat() - 0.5f) * far)
                }
                check(c, "step $step")
            }
        }
    }
}
