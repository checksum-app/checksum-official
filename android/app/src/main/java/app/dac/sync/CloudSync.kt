package app.dac.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.dac.DacApp
import app.dac.Repo
import app.dac.plugin.SyncCarrier
import app.dac.ui.ReceiptPhotos
import app.dac.userMessage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.dac.DacException

/**
 * Sync over the internet through one shared file per group, kept by a [SyncCarrier] plugin
 * (a file in the members' own cloud storage).
 *
 * Every phone runs the same round: read the file, import it, and write back everything it
 * holds unless the file already holds exactly that. Entries are signed and append-only, so
 * when two phones write at once and one write is lost, nothing is: the loser still has its
 * entries and puts them back on its next round. The file is the ledger's encrypted updates
 * file in a small length-prefixed wrapper; the carrier never sees inside it.
 *
 * Receipts: every phone that reads the file adds its word on what it now holds and writes it
 * back (once), so whoever made a change sees who has it (the People tab's "up to date with you").
 *
 * When: a moment after anything changes here; on opening the app or a group; on "Sync now";
 * while the app is open, a cheap "has the file changed?" check every few seconds (a full read
 * only when it did, or every half a minute regardless); and about every 15 minutes in the
 * background (WorkManager), if the carrier allows it.
 */
class CloudSync(private val app: DacApp, private val repo: Repo) {
    data class Link(val carrier: String, val link: String)

    /** A group's cloud file and how its syncing is going. */
    data class GroupCloud(
        val link: Link,
        val name: String?,
        val place: String?,
        val lastOkMs: Long,
        val error: String?,
        val busy: Boolean = false,
        /** No connection: waiting for one, not failing. */
        val offline: Boolean = false,
        /** The latest changes that came in through the file: how many, from whom, when. */
        val lastGot: Int = 0,
        val lastFrom: String? = null,
        val lastGotMs: Long = 0,
        /** The last round went out over a metered network (mobile data): the cloud app may hold it for Wi-Fi. */
        val metered: Boolean = false,
        /** Something here isn't in the file yet. */
        val pending: Boolean = false,
        /** When this phone last wrote to the file (0: not since it was linked). */
        val lastWriteMs: Long = 0,
    )

    private val prefs = app.getSharedPreferences("cloud", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var foreground: Job? = null

    /** Per group: the file's version stamp as of our last full round, when that was, when we last tried. */
    private val seen = ConcurrentHashMap<String, String>()
    private val lastFull = ConcurrentHashMap<String, Long>()
    private val lastTry = ConcurrentHashMap<String, Long>()
    private val lastUi = ConcurrentHashMap<String, Long>()
    /** Groups with something here the file may not have yet: the next round must be a full one. */
    private val dirty: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val _state = MutableStateFlow(load())
    /** Linked groups (by id) and their status. */
    val state: StateFlow<Map<String, GroupCloud>> = _state

    init {
        pend(_state.value.keys)
        // A moment after anything changes (a local write, or news from a nearby phone), pass it on.
        scope.launch {
            repo.pushes.drop(1).conflate().collect {
                pend(_state.value.keys)
                delay(1_500)
                if (_state.value.isNotEmpty()) syncAll()
            }
        }
        // (with nothing linked there's nothing to start: the last file unlinked called it off)
        if (_state.value.isNotEmpty()) schedule()
    }

    /** The carriers the active plugins offer; empty when no cloud plugin is on. */
    fun carriers(): List<SyncCarrier> = app.plugins.syncCarriers()

    private fun carrier(id: String) = carriers().firstOrNull { it.id == id }

    fun linkOf(gid: String): GroupCloud? = _state.value[gid]

    /** "Not now" on a group's "Sync over the internet?" card. */
    fun promptHidden(gid: String) = prefs.getBoolean("hide:$gid", false)
    fun hidePrompt(gid: String) = prefs.edit().putBoolean("hide:$gid", true).apply()

    /**
     * Links a file just made ([created]) or picked. A picked file decides its own group: a
     * file for another of this phone's groups links there. Returns the group it was linked to.
     */
    suspend fun attach(gid: String?, carrierId: String, link: String, created: Boolean): Result<String> {
        val c = carrier(carrierId) ?: return Result.failure(Exception("Turn on Cloud file sync in Plugins first."))
        return try {
            val raw = if (created) ByteArray(0) else c.read(app, link)
            val bytes = unwrap(raw) ?: throw IllegalStateException("That file is damaged. Pick another, or create a new one.")
            val owner = when {
                bytes.isEmpty() -> gid ?: throw IllegalStateException("That file is empty. Pick a group's cloud file, or create one from inside the group.")
                else -> repo.read { it.updatesFileGroup(bytes) } ?: throw IllegalStateException(
                    if (isUpdates(bytes)) "This file is for a group that isn't on this phone. Join the group first, then link it."
                    else "That isn't a Checksum cloud file.",
                )
            }
            _state.value[owner]?.link?.let { old -> if (old.link != link) carrier(old.carrier)?.release(app, old.link) }
            val info = withContext(Dispatchers.IO) { c.describe(app, link) }
            prefs.edit()
                .putString("g:$owner", "$carrierId\n$link")
                .putString("name:$owner", info.name)
                .putString("place:$owner", info.place)
                .remove("ok:$owner")
                .remove("w:$owner")
                .apply()
            _state.update { it + (owner to GroupCloud(Link(carrierId, link), info.name, info.place, 0, null)) }
            forget(owner)
            pend(listOf(owner))
            schedule()
            runCatching { syncGroup(owner) }
            Result.success(owner)
        } catch (e: Exception) {
            if (_state.value.values.none { it.link.link == link }) c.release(app, link)
            Result.failure(Exception(message(e)))
        }
    }

    /** Stops syncing [gid] through the cloud. The file itself stays where it is. */
    fun unlink(gid: String) {
        val g = _state.value[gid] ?: return
        carrier(g.link.carrier)?.release(app, g.link.link)
        prefs.edit().remove("g:$gid").remove("name:$gid").remove("place:$gid").remove("ok:$gid").remove("w:$gid").apply()
        _state.update { it - gid }
        forget(gid)
        schedule()
    }

    /** Opens the cloud app at the file, to share it. */
    fun openForSharing(gid: String): Boolean {
        val g = _state.value[gid] ?: return false
        return carrier(g.link.carrier)?.openForSharing(app, g.link.link) ?: false
    }

    /** A group was opened on screen: check its file now unless that just happened. */
    fun nudge(gid: String) {
        if (gid !in _state.value) return
        scope.launch { runCatching { syncGroup(gid, force = System.currentTimeMillis() - (lastFull[gid] ?: 0) > 10_000) } }
    }

    /**
     * One round for one group. [force] false: first ask the carrier whether the file changed,
     * and skip the read when it didn't (and nothing here is waiting to go up). Returns how many
     * new entries arrived; throws with a message for the person.
     */
    suspend fun syncGroup(gid: String, force: Boolean = true): Int = lock.withLock {
        val g = _state.value[gid] ?: return 0
        val c = carrier(g.link.carrier) ?: run {
            set(gid) { it.copy(error = "Cloud file sync is off. Turn it on in Plugins.", busy = false, offline = false) }
            return 0
        }
        if (!online()) {
            set(gid) { it.copy(offline = true, busy = false) }
            return 0
        }
        val now = System.currentTimeMillis()
        // after a failure, wait a minute between automatic tries (a failed round leaves the
        // group in [dirty], so this comes before looking there)
        if (!force && g.error != null && now - (lastTry[gid] ?: 0) < 60_000) return 0
        if (!force && gid !in dirty) {
            val v = runCatching { c.version(app, g.link.link) }.getOrNull()
            val since = now - (lastFull[gid] ?: 0)
            val unchanged = since < 30_000 && (v == null || v == seen[gid])
            if (unchanged) {
                // (back online with nothing to do: "no internet" comes off all the same)
                if (g.offline) set(gid) { it.copy(offline = false) }
                return 0
            }
        }
        lastTry[gid] = now
        set(gid) { it.copy(busy = true) }
        // (off the list before reading what's here: a change made while this round runs puts
        // the group back on it, rather than being crossed off with the rest)
        dirty -= gid
        try {
            val raw = c.read(app, g.link.link)
            // null: cut short (a write that didn't finish); our copy replaces it
            val bytes = unwrap(raw)
            var got = 0
            var write = true
            if (bytes != null && bytes.isNotEmpty()) {
                val owner = repo.read { it.updatesFileGroup(bytes) }
                if (owner != gid && isUpdates(bytes)) {
                    throw IllegalStateException("The cloud file now holds a different group. Link this group's own file.")
                }
                if (owner == gid) {
                    // damaged (tampered with): left as null, and our copy replaces it. Anything else
                    // (this phone's storage is full, say) isn't the file's fault: it stays as it is
                    val s = try { repo.read { it.importCloud(bytes) } } catch (_: DacException.Invalid) { null }
                    if (s != null) {
                        got = s.received.toInt()
                        write = !s.same
                        if (got > 0) {
                            repo.changed(push = true)
                            app.sync.note("${s.groupName}: got $got from ${s.fromName} through the cloud")
                            set(gid) { it.copy(lastGot = got, lastFrom = s.fromName, lastGotMs = now) }
                        } else if (s.asked || s.seen > 0u || now - (lastUi[gid] ?: 0) > 60_000) {
                            // a join request or news of who has what to show, or just a fresher "synced" time:
                            // reload screens (for the time alone, at most once a minute)
                            lastUi[gid] = now
                            repo.changed(push = false)
                        }
                    }
                }
                // not an updates file at all: someone emptied or replaced it; put the group back
            }
            // bill photos: take in what the file has, and write if it should hold others
            val section = photoSection(raw)
            var pics = section
            if (app.sharePhotos.value) {
                val objs = runCatching { repo.read { it.photoObjects(gid) }.toSet() }.getOrDefault(emptySet())
                val inFile = section?.let { sec -> repo.read { it.openPhotos(gid, sec) } }.orEmpty()
                val took = inFile.count { ReceiptPhotos.receive(app, objs, it.key, it.data) }
                if (took > 0) app.sync.note("Got $took bill photo${if (took == 1) "" else "s"} through the cloud")
                ReceiptPhotos.forCloud(app, objs, inFile, CLOUD_PHOTOS)?.let { files ->
                    write = true
                    pics = repo.read { it.sealPhotos(gid, files) }
                }
            }
            var wrote = 0L
            if (write) {
                val mine = repo.read { it.exportCloud(gid) }
                // a phone with sharing off passes the group's photos on untouched
                c.write(app, g.link.link, wrap(mine, pics))
                wrote = System.currentTimeMillis()
            }
            lastFull[gid] = System.currentTimeMillis()
            runCatching { c.version(app, g.link.link) }.getOrNull()?.let { seen[gid] = it } ?: seen.remove(gid)
            val done = System.currentTimeMillis()
            prefs.edit().putLong("ok:$gid", done).also { if (wrote > 0) it.putLong("w:$gid", wrote) }.apply()
            // (a change made while this round ran is still to go)
            set(gid) {
                it.copy(
                    lastOkMs = done, error = null, busy = false, offline = false, metered = metered(),
                    pending = gid in dirty, lastWriteMs = if (wrote > 0) wrote else it.lastWriteMs,
                )
            }
            got
        } catch (e: CancellationException) {
            // the app left the screen mid-round: not a failure to show, the next round carries on
            pend(listOf(gid))
            set(gid) { it.copy(busy = false) }
            throw e
        } catch (e: Exception) {
            pend(listOf(gid))
            val m = message(e)
            // a new failure goes in the Sync screen's Recent list too, also when it came up in the background
            if (g.error != m) {
                val group = runCatching { repo.read { l -> l.groups().firstOrNull { it.id == gid }?.name } }.getOrNull()
                app.sync.note("${group ?: "A group"}: couldn't sync through the cloud file. $m")
            }
            set(gid) { it.copy(error = m, busy = false, offline = false) }
            throw Exception(m, e)
        }
    }

    /** How a round someone asked for went, in words: [got] is what [syncGroup] returned. */
    fun outcome(gid: String, got: Int): String {
        val g = linkOf(gid)
        return when {
            g?.offline == true -> "no internet right now"
            g?.error != null -> g.error
            got > 0 -> "got $got ${if (got == 1) "change" else "changes"}"
            else -> "up to date"
        }
    }

    /** The same for a round over every linked group: [got] is what [syncAll] returned. */
    fun outcomeAll(got: Int): String {
        val groups = _state.value.values
        val failed = groups.filter { it.error != null }
        return when {
            groups.isNotEmpty() && groups.all { it.offline } -> "no internet right now"
            failed.size > 1 -> "${failed.size} groups couldn't sync"
            failed.size == 1 -> failed[0].error!!
            got > 0 -> "got $got ${if (got == 1) "change" else "changes"}"
            else -> "up to date"
        }
    }

    /** A round for every linked group; [background]: only those whose carrier allows it. */
    suspend fun syncAll(background: Boolean = false, force: Boolean = false): Int {
        // a group deleted from this phone takes its link with it
        val groups = runCatching { repo.read { l -> l.groups().map { it.id }.toSet() } }.getOrNull()
        if (groups != null) (_state.value.keys - groups).forEach { unlink(it) }
        var got = 0
        for ((gid, g) in _state.value) {
            if (background && carrier(g.link.carrier)?.background(app) != true) continue
            got += runCatching { syncGroup(gid, force) }.getOrDefault(0)
        }
        return got
    }

    /** The app came to the front ([on]) or left it: a full round now, then quick checks while in front. */
    fun foreground(on: Boolean) {
        foreground?.cancel()
        foreground = if (!on) null else scope.launch {
            var first = true
            while (isActive) {
                if (_state.value.isNotEmpty()) syncAll(force = first)
                first = false
                delay(5_000)
            }
        }
    }

    private fun forget(gid: String) {
        seen.remove(gid); lastFull.remove(gid); lastTry.remove(gid); lastUi.remove(gid); dirty.remove(gid)
    }

    /** Something in [gids] isn't in their files yet: the next round must be a full one. */
    private fun pend(gids: Collection<String>) {
        dirty += gids
        _state.update { m -> m.mapValues { (k, v) -> if (k in gids && !v.pending) v.copy(pending = true) else v } }
    }

    private fun set(gid: String, f: (GroupCloud) -> GroupCloud) =
        _state.update { m -> m[gid]?.let { m + (gid to f(it)) } ?: m }

    private fun load(): Map<String, GroupCloud> =
        prefs.all.keys.filter { it.startsWith("g:") }.mapNotNull { k ->
            val gid = k.removePrefix("g:")
            val (carrier, link) = prefs.getString(k, null)?.split("\n", limit = 2)?.takeIf { it.size == 2 } ?: return@mapNotNull null
            gid to GroupCloud(
                Link(carrier, link), prefs.getString("name:$gid", null), prefs.getString("place:$gid", null), prefs.getLong("ok:$gid", 0), null,
                lastWriteMs = prefs.getLong("w:$gid", 0),
            )
        }.toMap()

    private fun online(): Boolean = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)

    private fun metered(): Boolean = runCatching {
        app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
    }.getOrDefault(false)

    private fun isUpdates(b: ByteArray) = b.size >= 5 && String(b, 0, 5, Charsets.US_ASCII).let { it == "DACX2" || it == "DACX1" }

    private fun message(e: Throwable): String = when (e) {
        is DacException -> e.userMessage()
        else -> e.message ?: "Couldn't reach the cloud file"
    }

    /** Background rounds about every 15 minutes, with a connection, while any group is linked. */
    private fun schedule() {
        val wm = runCatching { WorkManager.getInstance(app) }.getOrNull() ?: return
        if (_state.value.isEmpty()) {
            wm.cancelUniqueWork(WORK)
            return
        }
        val req = PeriodicWorkRequestBuilder<CloudWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    companion object {
        private const val WORK = "cloud-sync"
        private val WRAP = "DACC1".toByteArray(Charsets.US_ASCII)

        /** Most bytes of bill photos a group's cloud file carries (the newest bills'). */
        private const val CLOUD_PHOTOS = 4L * 1024 * 1024

        private fun be32(n: Int) = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
        private fun be32(b: ByteArray, at: Int) =
            ((b[at].toInt() and 0xff) shl 24) or ((b[at + 1].toInt() and 0xff) shl 16) or ((b[at + 2].toInt() and 0xff) shl 8) or (b[at + 3].toInt() and 0xff)

        /**
         * The cloud file: "DACC1" | length (4 bytes, big-endian) | the updates file, then
         * optionally length | the group's sealed bill photos ("DACP1", see photos.rs). The
         * lengths make the file safe to write in place: a cloud app that can't truncate leaves
         * the old file's tail behind the new one, and that tail is ignored (or fails to open,
         * being sealed). Phones from before photos read the updates and stop there.
         */
        fun wrap(b: ByteArray, photos: ByteArray? = null): ByteArray {
            val head = WRAP + be32(b.size) + b
            return if (photos == null || photos.isEmpty()) head else head + be32(photos.size) + photos
        }

        /** The sealed photos after the updates, if there seem to be any. */
        fun photoSection(b: ByteArray): ByteArray? {
            if (b.size < 13 || !b.copyOfRange(0, 5).contentEquals(WRAP)) return null
            val n = be32(b, 5)
            if (n < 0 || 13L + n > b.size) return null
            val m = be32(b, 9 + n)
            if (m <= 0 || 13L + n + m > b.size) return null
            return b.copyOfRange(13 + n, 13 + n + m)
        }

        /** The updates file inside; files from before the wrapper are taken as they are. Null: cut short. */
        fun unwrap(b: ByteArray): ByteArray? {
            if (b.size < 5 || !b.copyOfRange(0, 5).contentEquals(WRAP)) return b
            if (b.size < 9) return null
            val n = be32(b, 5)
            if (n < 0 || 9L + n > b.size) return null
            return b.copyOfRange(9, 9 + n)
        }
    }
}

/** The background round: every linked group whose carrier allows it. */
class CloudWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as DacApp
        if (app.trouble.value == null) app.cloud.syncAll(background = true, force = true)
        return Result.success()
    }
}
