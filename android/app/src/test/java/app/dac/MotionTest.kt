package app.dac

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.BroadcastFrameClock
import app.dac.ui.untilReplaced
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One animation taking another's place, as a tap on the launch does to skip to its end. */
class MotionTest {
    private val frames = BroadcastFrameClock()

    @Test fun skippingAnAnimationLeavesTheRestToBeDone() = runBlocking(frames) {
        val clock = Animatable(0f)
        var opened = false
        val launch = launch {
            untilReplaced { clock.animateTo(2450f, tween(2450)) }
            opened = true
        }
        yield()
        frames.sendFrame(0L); yield()
        frames.sendFrame(16_000_000L); yield()
        assertFalse(opened)
        clock.snapTo(2450f)   // the tap
        launch.join()
        assertTrue(opened)
        assertEquals(2450f, clock.value, 0f)
    }

    @Test fun leavingTheScreenStillStopsEverything() = runBlocking {
        var after = false
        val job = launch { untilReplaced { awaitCancellation() }; after = true }
        yield()
        job.cancelAndJoin()
        assertFalse(after)
    }
}
