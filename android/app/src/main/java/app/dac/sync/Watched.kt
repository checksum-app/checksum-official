package app.dac.sync

import java.io.Closeable
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

/**
 * A link to another phone with a watchdog. Bluetooth sockets have no time limit at all, and Wi-Fi
 * ones have none for sending: with a phone that walked out of range mid-sync, a read or a write
 * would wait for minutes, or forever, and hold up every later sync round. This closes the link once
 * a single read, write or connect has waited [idleMs], which makes it throw. The time this phone
 * spends on its own work in between doesn't count.
 */
class Watched(
    private val link: Closeable,
    reads: () -> InputStream,
    writes: () -> OutputStream,
    private val idleMs: Long = IDLE_MS,
) : Closeable {
    /** The other phone went quiet for too long, and the link was closed on it. */
    @Volatile var gaveUp = false
        private set
    /** When the call now waiting began, or 0 when none is. */
    @Volatile private var since = 0L
    @Volatile private var done = false

    private fun now() = System.nanoTime() / 1_000_000 or 1L

    /** Runs a call that may wait on the other phone, under the watchdog's eye. */
    fun <T> waiting(block: () -> T): T {
        since = now()
        try { return block() } finally { since = 0L }
    }

    val input: InputStream by lazy {
        object : FilterInputStream(reads()) {
            override fun read(): Int = waiting { `in`.read() }
            override fun read(b: ByteArray, off: Int, len: Int): Int = waiting { `in`.read(b, off, len) }
        }
    }

    val output: OutputStream by lazy {
        object : FilterOutputStream(writes()) {
            override fun write(b: Int) = waiting { out.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) = waiting { out.write(b, off, len) }
        }
    }

    private val watch = thread(start = false, name = "dac-watch", isDaemon = true) {
        while (!done) {
            try { Thread.sleep(minOf(1_000, idleMs)) } catch (_: InterruptedException) {}
            val from = since
            if (!done && from != 0L && now() - from > idleMs) { gaveUp = true; close() }
        }
    }

    init { watch.start() }

    override fun close() {
        done = true
        try { link.close() } catch (_: Exception) {}
        watch.interrupt()
    }

    private companion object { const val IDLE_MS = 15_000L }
}
