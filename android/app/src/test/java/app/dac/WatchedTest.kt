package app.dac

import app.dac.sync.Watched
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A phone that walks off mid-sync must not hold this one up. */
class WatchedTest {
    private fun watched(s: Socket, ms: Long) = Watched(s, { s.getInputStream() }, { s.getOutputStream() }, ms)

    private fun <T> pair(f: (here: Socket, there: Socket) -> T): T =
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { ss ->
            Socket(ss.inetAddress, ss.localPort).use { here -> ss.accept().use { there -> f(here, there) } }
        }

    /** Runs [f] with a deadline of its own, so that a watchdog that doesn't bite fails the test rather than hanging it. */
    private fun <T> within(seconds: Long, f: () -> T): T {
        val pool = Executors.newSingleThreadExecutor()
        try { return pool.submit(Callable { f() }).get(seconds, TimeUnit.SECONDS) } finally { pool.shutdownNow() }
    }

    @Test fun sendingToAPhoneThatStoppedListeningGivesUp() = pair { here, _ ->
        here.sendBufferSize = 8 * 1024
        within(20) {
            val link = watched(here, 500)
            try {
                val chunk = ByteArray(64 * 1024)
                repeat(10_000) { link.output.write(chunk) }
                fail("a phone that reads nothing can't have taken 640 MB")
            } catch (_: IOException) {
                assertTrue(here.isClosed)
                assertTrue(link.gaveUp)
            }
        }
    }

    @Test fun waitingForAPhoneThatSaysNothingGivesUp() = pair { here, _ ->
        within(20) {
            val link = watched(here, 500)
            try { link.input.read(); fail("nothing was sent") } catch (_: IOException) {}
            assertTrue(here.isClosed)
            assertTrue(link.gaveUp)
        }
    }

    /** One that hangs up answered: it's only not in this group, and is asked about the next one. */
    @Test fun hangingUpIsNotGoingQuiet() = pair { here, there ->
        within(20) {
            val link = watched(here, 500)
            there.close()
            assertEquals(-1, link.input.read())
            link.close()
            assertFalse(link.gaveUp)
        }
    }

    /** This phone's own work, between one message and the next, can take as long as it takes. */
    @Test fun workingIsNotWaiting() = pair { here, there ->
        within(20) {
            watched(here, 300).use { link ->
                val said = byteArrayOf(1, 2, 3)
                link.output.write(said)
                Thread.sleep(1_500)
                there.getOutputStream().write(said)
                val got = ByteArray(3)
                assertEquals(3, link.input.read(got))
                assertArrayEquals(said, got)
            }
            assertTrue(here.isClosed)
        }
    }
}
