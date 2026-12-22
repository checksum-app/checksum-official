package app.dac.sync

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import app.dac.DacApp
import app.dac.Repo
import app.dac.ui.ReceiptPhotos
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
import uniffi.dac.SyncSession

/**
 * A phone running the app nearby, keyed by its random per-launch instance id (sent in the
 * Wi-Fi beacon, the mDNS name and the Bluetooth beacon), so one phone seen several ways is
 * still one peer. It may be reachable over TCP ([host]/[port]), Bluetooth ([bt]/[psm]) or
 * both; Wi-Fi is tried first. [label] is a person's name once we've synced with them.
 */
data class Peer(
    val id: String,
    val host: String?,
    val port: Int,
    val via: String, // "wifi" (beacon / mDNS), "qr" or "bluetooth"
    val lastSeen: Long,
    val label: String? = null,
    /** Every name they've synced under: people choose one per group. */
    val names: Set<String> = emptySet(),
    val lastSync: Long = 0,
    val bt: BluetoothDevice? = null,
    val psm: Int = 0,
    val btSeen: Long = 0,
) {
    val key get() = id
    val hasWifi get() = host != null
    fun hasBt(now: Long) = bt != null && now - btSeen < 30_000
}

data class SyncState(
    val running: Boolean = false,
    val bluetooth: BluetoothLink.Status = BluetoothLink.Status.OFF,
    val port: Int = 0,
    val addresses: List<String> = emptyList(),
    val peers: List<Peer> = emptyList(),
    val busy: Boolean = false,
    val lastRound: Long = 0,
    val log: List<String> = emptyList(),
    /** People whose phones this one isn't syncing with for now (pulled apart on the People map), until when. */
    val paused: Map<String, Long> = emptyMap(),
)

/** How a round with the phones nearby went: the entries that came in, and how many phones answered. */
internal class Round(val got: Int, val answered: Int) {
    val changes get() = "Got $got new ${if (got == 1) "change" else "changes"}"

    /** In words, for a round that tried [phones] of them. */
    fun outcome(phones: Int): String = when {
        // (a phone in none of your groups hangs up, just as one out of reach does)
        answered == 0 -> if (phones == 1) "The phone nearby didn't answer, or isn't in any of your groups"
        else "The phones nearby didn't answer, or aren't in any of your groups"
        got > 0 -> changes
        else -> "Up to date with $answered ${if (answered == 1) "phone" else "phones"}"
    }
}

/**
 * Nearby sync over any shared network (Wi-Fi, or one phone's hotspot; no internet needed).
 *
 * Finding each other, fastest first:
 *  - a UDP broadcast beacon every 2 s ("DACB1:<instance>:<tcp port>"), which works on most
 *    home Wi-Fi and hotspots within a couple of seconds;
 *  - mDNS/NSD (_dac._tcp) as a fallback where broadcast is filtered;
 *  - a scanned QR code with the other phone's address, remembered for 10 minutes.
 *  - Bluetooth (see [BluetoothLink]) for when there's no shared network at all.
 * Then: sync at once with a new phone, again every 15 s with everyone nearby, after every
 * local change, and on pull-to-refresh. All protocol work is Rust's SyncSession; this
 * class only moves length-prefixed frames over a socket (see [runSession]).
 */
class SyncManager(context: Context, private val repo: Repo) {
    private val app = context.applicationContext
    private val nsd = app.getSystemService(NsdManager::class.java)
    private val wifi = app.getSystemService(WifiManager::class.java)
    // (nothing that goes wrong in the background may take the app down with it)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.e("dac-sync", "sync job failed", e) })
    private val round = Mutex()
    /** Phones answered at once, on threads of their own: one that calls over and over can't hold up the screens. */
    private val answering = Dispatchers.IO.limitedParallelism(8)

    private val _state = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = _state

    private val instance = UUID.randomUUID().toString().take(8)
    private var server: ServerSocket? = null
    private var beaconSocket: DatagramSocket? = null
    private var jobs = listOf<Job>()
    private var multicastLock: WifiManager.MulticastLock? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val bluetooth = BluetoothLink(app, instance, ::upsertBt) { ch, address ->
        if (pausedCaller(null, address)) ch.close() else scope.launch(answering) { answer(ch, BT_PHOTOS) }
    }

    init {
        // Push local changes (and anything new we received) to phones nearby.
        scope.launch {
            repo.pushes.drop(1).conflate().collect {
                delay(800)
                if (_state.value.running) syncRound()
            }
        }
    }

    // ---- pausing one person ----

    /**
     * Stop syncing with [name]'s phone for [forMs] (30 minutes): no rounds with it, and its
     * calls are hung up. A sync with it under way stops after the group it's on. Dragging
     * them back onto yourself ([syncWithMember]) undoes it, and so does restarting the app.
     */
    fun pause(name: String, forMs: Long = 30 * 60_000L) {
        _state.update { it.copy(paused = it.paused + (name to System.currentTimeMillis() + forMs)) }
        log("Paused syncing with $name")
    }

    fun resume(name: String) {
        if (name in _state.value.paused) _state.update { it.copy(paused = it.paused - name) }
    }

    private fun isPaused(name: String?): Boolean {
        val until = _state.value.paused[name ?: return false] ?: return false
        if (System.currentTimeMillis() < until) return true
        resume(name)
        return false
    }

    private fun isPaused(p: Peer): Boolean = p.names.any { isPaused(it) }

    /** A phone calling in from a paused person's address or Bluetooth device. */
    private fun pausedCaller(host: String?, btAddress: String?): Boolean =
        _state.value.peers.any { p -> isPaused(p) && ((host != null && p.host == host) || (btAddress != null && p.bt?.address == btAddress)) }

    @Synchronized
    fun start() {
        if (_state.value.running) return
        try {
            val ss = ServerSocket(0)
            server = ss
            _state.update { it.copy(running = true, port = ss.localPort, addresses = localAddresses()) }
            multicastLock = wifi.createMulticastLock("dac-sync").apply { setReferenceCounted(false); acquire() }
            jobs = listOf(
                scope.launch { acceptLoop(ss) },
                scope.launch { beaconLoop(ss.localPort) },
                scope.launch { listenLoop() },
                scope.launch { periodicLoop() },
            )
            register(ss.localPort)
            discover()
            app.registerReceiver(btState, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
            startBluetooth()
        } catch (e: Exception) {
            log("Sync couldn't start: ${e.message}")
            stop()
        }
    }

    /** (Re)start Bluetooth, e.g. after the user granted permission or turned it on. */
    fun startBluetooth() {
        val st = bluetooth.start()
        _state.update { it.copy(bluetooth = st) }
    }

    // Bluetooth switched on/off while the app is open: follow it without a restart.
    private val btState = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> startBluetooth()
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    bluetooth.stop()
                    _state.update { it.copy(bluetooth = BluetoothLink.Status.OFF) }
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        quietly { app.unregisterReceiver(btState) }
        bluetooth.stop()
        registration?.let { quietly { nsd.unregisterService(it) } }
        discovery?.let { quietly { nsd.stopServiceDiscovery(it) } }
        registration = null
        discovery = null
        quietly { server?.close() }
        quietly { beaconSocket?.close() }
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        multicastLock?.let { quietly { it.release() } }
        multicastLock = null
        _state.update { SyncState(log = it.log, peers = it.peers.filter { p -> p.via == "qr" }, lastRound = it.lastRound, paused = it.paused) }
    }

    /**
     * Sync every group with every phone nearby, now. Suspends until done (pull-to-refresh
     * waits on it). Returns a one-line result for the user.
     */
    suspend fun syncNow(): String {
        val peers = livePeers()
        val nobody = "No phones nearby yet. Open the app on the other phone, on the same Wi-Fi or hotspot, or with Bluetooth on."
        if (peers.isEmpty()) return nobody
        val reached = peers.filter { !isPaused(it) }
        if (reached.isEmpty()) return "Syncing with ${peers.mapNotNull { it.label }.distinct().joinToString()} is paused"
        val r = syncRound()
        if (r.answered == 0 && livePeers().isEmpty()) return nobody   // the app had been closed on it
        return r.outcome(reached.size)
    }

    /**
     * From a scanned "DACS1:port:ip,ip" code: find the reachable address, remember it, sync.
     * Returns how it went, in words; null if it isn't such a code.
     */
    suspend fun syncWithCode(code: String): String? {
        val parts = code.trim().split(":")
        if (parts.size != 3 || parts[0] != "DACS1") return null
        val port = parts[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val hosts = parts[2].split(",").filter { it.isNotBlank() }
        if (port == _state.value.port && hosts.any { it in _state.value.addresses }) return "That's this phone's own code. Scan the one on the other phone."
        // (the sync itself goes on if the person leaves the screen meanwhile)
        return scope.async {
            val host = hosts.firstOrNull { h -> runCatching { Socket().use { it.connect(InetSocketAddress(h, port), 1500) } }.isSuccess }
                ?: return@async "Couldn't reach that phone. Are you both on the same Wi-Fi or hotspot?"
            upsertPeer("qr:$host:$port", host, port, "qr")
            val there = livePeers().filter { it.host == host && it.port == port }
            there.flatMap { it.names }.forEach { resume(it) }   // scanning someone's code ends a pause
            val r = syncRound(there)
            when {
                r.answered == 0 -> "Reached that phone, but you have no groups together yet"
                r.got == 0 -> "Connected. You're both up to date"
                else -> "Connected. ${r.changes}"
            }
        }.await()
    }

    fun myCode(): String? {
        val s = _state.value
        if (!s.running || s.addresses.isEmpty()) return null
        return "DACS1:${s.port}:${s.addresses.joinToString(",")}"
    }

    fun livePeers(): List<Peer> {
        val now = System.currentTimeMillis()
        // Alive if its own transport saw it lately, or Bluetooth still hears it.
        return _state.value.peers.filter { now - it.lastSeen < (if (it.via == "qr") 10 * 60_000 else if (it.via == "bluetooth") 30_000 else 20_000) || it.hasBt(now) }
    }

    // ---- rounds ----

    /**
     * Sync with one member's phone (the drag-to-sync gesture). Phones are known by name
     * once they've synced; an unnamed phone nearby is tried too, since it may be theirs.
     */
    suspend fun syncWithMember(name: String): String {
        resume(name)
        val live = livePeers()
        val targets = live.filter { name in it.names }.ifEmpty { live.filter { it.names.isEmpty() } }
        if (targets.isEmpty()) return "$name's phone isn't nearby. Open the app on it (same Wi-Fi, hotspot or Bluetooth), or send them an updates file."
        targets.flatMap { it.names }.forEach { resume(it) }   // (paused under the name they have in another group)
        val r = syncRound(targets)
        return when {
            r.answered == 0 -> "Couldn't reach $name's phone"
            // an unnamed phone was tried and turned out to be someone else's
            _state.value.peers.none { name in it.names } -> "Couldn't find $name's phone nearby"
            r.got == 0 -> "You and $name agree"
            else -> "Synced with $name · ${r.got} new ${if (r.got == 1) "change" else "changes"}"
        }
    }

    /** One pass over live peers (or just [only]) and every group. */
    // Always on IO: callers include UI scopes (pull-to-refresh, drag-to-sync), and sockets
    // on the main thread throw NetworkOnMainThreadException.
    private suspend fun syncRound(only: List<Peer>? = null): Round = withContext(Dispatchers.IO) { roundLocked(only) }

    private suspend fun roundLocked(only: List<Peer>?): Round = round.withLock {
        // the ones it knows first: a stranger's phone that keeps it waiting only holds up the end
        val peers = (only ?: livePeers()).filter { !isPaused(it) }.sortedByDescending { it.lastSync }
        if (peers.isEmpty()) return@withLock Round(0, 0)
        _state.update { it.copy(busy = true) }
        var received = 0
        var answered = 0
        try {
            // (a failed read is for the next round: thrown, it ended the rounds for good)
            val groups = repo.readOrNull { it.groups() }.orEmpty()
            for (p in peers) {
                var spoke = false
                var met = false
                val ways = Ways(wifi = p.host != null, bt = p.hasBt(System.currentTimeMillis()))
                for (g in groups) {
                    if (isPaused(p)) break   // pulled apart while this round ran
                    if (!ways.wifi && !ways.bt) break
                    val r = runCatching { syncGroupWith(p, ways, g.id) }
                    // A phone that isn't in this group just hangs up: expected, not an error.
                    r.onSuccess { sum ->
                        spoke = true
                        met = true
                        received += sum.received.toInt()
                        markSynced(p, sum.peerName)
                        if (sum.received > 0u) {
                            log("${g.name}: got ${sum.received} from ${sum.peerName ?: "a phone"}")
                            repo.changed()
                            met = false
                        }
                    }
                }
                if (spoke) answered++
                // nothing new, but "last synced" is: the screens look again once, not once per group
                if (met) repo.changed(push = false)
            }
        } finally {
            _state.update { it.copy(busy = false, lastRound = System.currentTimeMillis()) }
        }
        Round(received, answered)
    }

    /**
     * The ways to one phone still worth trying in this round. One that can't be reached, or goes
     * quiet, is tried once, not once per group: each try takes up to 15 seconds, and with a phone
     * that has just left they added up to minutes of "Syncing…", with everyone else waiting behind it.
     */
    private class Ways(var wifi: Boolean, var bt: Boolean)

    /** One group with one peer: Wi-Fi first, Bluetooth if that fails or there's no Wi-Fi path. */
    private fun syncGroupWith(p: Peer, ways: Ways, gid: String): uniffi.dac.SyncSummary {
        fun talk(ch: Watched, photos: Long, quiet: () -> Unit) = repo.ledger.syncInitiator(gid).use { s ->
            try { runSession(s, ch.input, ch.output, PhotoLink(app as DacApp, photos), ::isPaused) } catch (e: Exception) {
                if (ch.gaveUp) quiet()
                throw e
            }
            s.summary()
        }
        var wifiError: Throwable? = null
        if (ways.wifi) {
            try {
                val sock = Socket()
                watched(sock).use { ch ->
                    try { sock.connect(InetSocketAddress(p.host, p.port), 3000) } catch (e: Exception) {
                        ways.wifi = false
                        if ((e.cause as? ErrnoException)?.errno == OsConstants.ECONNREFUSED) closed(p)
                        throw e
                    }
                    return talk(ch, WIFI_PHOTOS) { ways.wifi = false }.also { stillThere(p) }
                }
            } catch (e: EOFException) {
                throw e   // it answered and hung up: not in this group, and Bluetooth would hear the same
            } catch (e: Exception) {
                wifiError = e
            }
        }
        val dev = p.bt
        if (ways.bt && dev != null) {
            val link = try { bluetooth.connect(dev, p.psm) } catch (e: Exception) { ways.bt = false; throw e }
            link.use { ch -> return talk(ch, BT_PHOTOS) { ways.bt = false } }
        }
        throw wifiError ?: IllegalStateException("no route to peer")
    }

    private fun watched(sock: Socket) = Watched(sock, { sock.getInputStream() }, { sock.getOutputStream() })

    private suspend fun periodicLoop() {
        while (scope.isActive) {
            delay(15_000)
            pruneStale()
            _state.value.paused.keys.forEach { isPaused(it) }   // lapsed pauses end on their own
            if (livePeers().isNotEmpty()) syncRound()
        }
    }

    // ---- server side ----

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val sock = try { ss.accept() } catch (_: Exception) {
                // (closed: done. Anything else passes, like running out of file handles for a moment)
                if (!ss.isClosed) quietly { Thread.sleep(500) }
                continue
            }
            if (pausedCaller(sock.inetAddress?.hostAddress, null)) { quietly { sock.close() }; continue }
            scope.launch(answering) { answer(watched(sock), WIFI_PHOTOS) }
        }
    }

    /** Answer a peer that connected to us, over any transport. */
    private fun answer(ch: Watched, photoBudget: Long) {
        try {
            repo.ledger.syncResponder().use { s ->
                quietly { runSession(s, ch.input, ch.output, PhotoLink(app as DacApp, photoBudget), ::isPaused) }
                val sum = s.summary()
                if (sum.groupId == null) return // not one of our groups
                if (sum.received > 0u) log("${sum.groupName}: got ${sum.received} from ${sum.peerName ?: "a phone"}")
                // New entries are pushed on; otherwise just refresh (a join request may have arrived).
                repo.changed(push = sum.received > 0u)
            }
        } finally {
            ch.close()
        }
    }

    // ---- discovery: UDP beacon ----

    private suspend fun beaconLoop(tcpPort: Int) {
        DatagramSocket().use { out ->
            out.broadcast = true
            val msg = "DACB1:$instance:$tcpPort".toByteArray()
            while (scope.isActive) {
                for (addr in broadcastAddresses()) {
                    quietly { out.send(DatagramPacket(msg, msg.size, addr, BEACON_PORT)) }
                }
                // another Wi-Fi, or the hotspot just turned on: the "scan my phone" code follows
                val here = localAddresses()
                if (here != _state.value.addresses) _state.update { if (it.running) it.copy(addresses = here) else it }
                delay(2000)
            }
        }
    }

    private fun listenLoop() {
        val sock = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(BEACON_PORT))
            }
        } catch (e: Exception) {
            log("Beacon unavailable (${e.message}); using mDNS only")
            return
        }
        beaconSocket = sock
        val buf = ByteArray(128)
        while (!sock.isClosed) {
            val pkt = DatagramPacket(buf, buf.size)
            if (runCatching { sock.receive(pkt) }.isFailure) {
                // (closed: done. Anything else passes, like a network that just went away)
                if (!sock.isClosed) quietly { Thread.sleep(500) }
                continue
            }
            val parts = String(pkt.data, 0, pkt.length).split(":")
            if (parts.size != 3 || parts[0] != "DACB1" || parts[1] == instance) continue
            val port = parts[2].toIntOrNull() ?: continue
            val host = pkt.address?.hostAddress ?: continue
            if (upsertPeer(parts[1], host, port, "wifi") && instance < parts[1]) {
                // Brand-new phone: the side with the smaller id syncs straight away (the
                // periodic round covers the other side, so a missed beacon costs nothing).
                scope.launch { syncRound() }
            }
        }
    }

    // ---- discovery: mDNS fallback ----

    private fun register(port: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = "dac-$instance"
            serviceType = SERVICE_TYPE
            setPort(port)
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
        }
        registration = l
        quietly { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
    }

    private fun discover() {
        val l = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(i: NsdServiceInfo) {
                if (!i.serviceName.startsWith("dac-") || i.serviceName == "dac-$instance") return
                resolve(i)
            }
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, code: Int) {}
            override fun onStopDiscoveryFailed(t: String, code: Int) {}
        }
        discovery = l
        quietly { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }
    }

    @Suppress("DEPRECATION") // resolveService still works on every API level we support
    private fun resolve(i: NsdServiceInfo, attempt: Int = 0) {
        nsd.resolveService(i, object : NsdManager.ResolveListener {
            override fun onResolveFailed(i: NsdServiceInfo, code: Int) {
                // Before API 34 only one resolve may run at a time; try again shortly.
                if (code == NsdManager.FAILURE_ALREADY_ACTIVE && attempt < 5) {
                    scope.launch { delay(300L * (attempt + 1)); resolve(i, attempt + 1) }
                }
            }
            override fun onServiceResolved(r: NsdServiceInfo) {
                val host = r.host?.hostAddress ?: return
                // this phone, from before the app was last closed: the system remembers the name for
                // two minutes, and the app opened to "1 phone nearby" that was itself
                if (host in localAddresses()) return
                if (upsertPeer(r.serviceName.removePrefix("dac-"), host, r.port, "wifi")) scope.launch { syncRound() }
            }
        })
    }

    // ---- peers ----

    /** A phone seen over Bluetooth: merge with the same phone seen over Wi-Fi, if any. */
    private fun upsertBt(id: String, device: BluetoothDevice, psm: Int) {
        var isNew = false
        val now = System.currentTimeMillis()
        // its beacon is heard many times a second, and the screens needn't look again each time
        if (_state.value.peers.any { it.id == id && it.bt == device && it.psm == psm && now - it.btSeen in 0..2_000 }) return
        _state.update { s ->
            val old = s.peers.firstOrNull { it.id == id }
            isNew = old == null || (!old.hasWifi && !old.hasBt(now))
            val p = old?.copy(bt = device, psm = psm, btSeen = now)
                ?: Peer(id, null, 0, "bluetooth", now, bt = device, psm = psm, btSeen = now)
            s.copy(peers = s.peers.filterNot { it.id == id } + p)
        }
        if (isNew && instance < id) scope.launch { syncRound() }
    }

    /** Add or refresh a peer; true if it's new (or was gone for a while). */
    private fun upsertPeer(id: String, host: String, port: Int, via: String): Boolean {
        val s0 = _state.value
        if (id == instance || (host in s0.addresses && port == s0.port)) return false
        var isNew = false
        val now = System.currentTimeMillis()
        _state.update { s ->
            val (peers, new) = seenPeer(s.peers, id, host, port, via, now)
            isNew = new
            s.copy(peers = peers)
        }
        return isNew
    }

    /**
     * It just answered at its Wi-Fi address, so it's nearby. Without a beacon (networks that
     * filter broadcasts, a phone added by its QR code) nothing else says so: mDNS announces a
     * phone once, and it would drop off the list 20 seconds later, mid-conversation.
     */
    private fun stillThere(p: Peer) =
        _state.update { s -> s.copy(peers = s.peers.map { if (it.id == p.id && it.host == p.host && it.port == p.port) it.copy(lastSeen = System.currentTimeMillis()) else it }) }

    /**
     * The phone is there and nothing is listening at [p]'s address: the app on it was closed, or
     * has been opened again since under another. No need to wait for it to go quiet.
     */
    private fun closed(p: Peer) = _state.update { s ->
        s.copy(peers = s.peers.mapNotNull {
            when {
                it.id != p.id || it.host != p.host || it.port != p.port -> it
                it.hasBt(System.currentTimeMillis()) -> it.copy(host = null, port = 0, via = "bluetooth")
                else -> null
            }
        })
    }

    private fun markSynced(p: Peer, name: String?) {
        _state.update { s ->
            s.copy(peers = s.peers.map { if (it.key == p.key) it.copy(label = name ?: it.label, names = it.names + listOfNotNull(name), lastSync = System.currentTimeMillis()) else it })
        }
    }

    private fun pruneStale() {
        val live = livePeers().map { it.key }.toSet()
        _state.update { s -> s.copy(peers = s.peers.filter { it.key in live }) }
    }

    /** A line for the Sync screen's Recent list from another way of syncing (the cloud file). */
    fun note(msg: String) = log(msg)

    private fun log(msg: String) {
        Log.i("dac-sync", msg)
        _state.update { it.copy(log = (listOf(msg) + it.log).take(20)) }
    }

    private fun interfaces4() = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
    }.getOrDefault(emptyList())

    private fun localAddresses(): List<String> = interfaces4()
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .filter { it.isSiteLocalAddress }
        .map { it.hostAddress!! }

    /** Every IPv4 broadcast address we have (Wi-Fi and a hotspot can both be up) + the global one. */
    private fun broadcastAddresses(): List<InetAddress> =
        (interfaces4().flatMap { i -> i.interfaceAddresses.mapNotNull { it.broadcast } } + InetAddress.getByName("255.255.255.255"))
            .distinctBy { it.hostAddress }

    companion object {
        const val SERVICE_TYPE = "_dac._tcp."
        const val BEACON_PORT = 47231
        /** Most bytes of bill photos one side sends in one session: Wi-Fi, and Bluetooth. */
        const val WIFI_PHOTOS = 24L * 1024 * 1024
        const val BT_PHOTOS = 600L * 1024
    }
}

/**
 * Drive a SyncSession over a byte stream: each frame is a 4-byte big-endian length then
 * the bytes. Returns when both sides said Bye; throws if the link or the peer fails.
 * With [photos], bill photos go both ways too (see [PhotoLink]). Hangs up on anyone [paused].
 */
fun runSession(session: SyncSession, rawIn: InputStream, rawOut: OutputStream, photos: PhotoLink? = null, paused: (String) -> Boolean = { false }) {
    val input = DataInputStream(BufferedInputStream(rawIn))
    val output = DataOutputStream(BufferedOutputStream(rawOut))
    fun send(frames: List<ByteArray>) {
        for (f in frames) {
            output.writeInt(f.size)
            output.write(f)
        }
        output.flush()
    }
    var offered = false
    var known = false
    fun offer() {
        // the initiator knows its group from the start, the responder after the first frame
        if (offered || photos == null) return
        val gid = session.summary().groupId ?: return
        offered = true
        photos.offer(session, gid)
    }
    offer()
    send(session.start())
    while (!session.isDone()) {
        val len = input.readInt()
        require(len in 1..MAX_FRAME) { "bad frame length $len" }
        val buf = ByteArray(len)
        input.readFully(buf)
        val reply = session.onFrame(buf)
        // The other phone says whose it is before anything else. (Its address can't: Bluetooth
        // makes up a new one every few minutes, so a paused person's call looks like a stranger's.)
        if (!known) session.summary().peerName?.let { known = true; if (paused(it)) throw EOFException("Syncing with $it is paused") }
        send(reply)
        offer()
        if (photos != null) {
            photos.store(session)
            session.photoTurn()?.let { theirs -> photos.turn(session, theirs, ::send) }
        }
    }
    photos?.store(session)
}

/**
 * Bill photos in a nearby sync, for one session. [budget]: most bytes of photos this side sends
 * in one session (small over Bluetooth, so a sync stays quick and the link isn't held; what
 * doesn't fit goes on the next round).
 */
class PhotoLink(private val dac: DacApp, private val budget: Long) {
    private var gid: String? = null
    private var objs: Set<String> = emptySet()
    var got = 0
        private set

    /** The group's expenses that stand, read again: entries from this very session count. */
    private fun refresh() {
        objs = gid?.let { g -> runCatching { dac.repo.ledger.photoObjects(g).toSet() }.getOrNull() } ?: objs
    }

    fun offer(session: SyncSession, gid: String) {
        if (!dac.sharePhotos.value) return
        this.gid = gid
        refresh()
        session.setPhotos(ReceiptPhotos.keys(dac, objs))
    }

    fun store(session: SyncSession) {
        val arrived = session.takePhotos()
        if (arrived.any { it.key.substringBefore('~') !in objs }) refresh()
        for (p in arrived) if (ReceiptPhotos.receive(dac, objs, p.key, p.data)) got++
    }

    fun turn(session: SyncSession, theirs: List<String>, send: (List<ByteArray>) -> Unit) {
        refresh()
        for ((key, file) in ReceiptPhotos.lacking(dac, objs, theirs, budget)) {
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
            send(session.sendPhoto(key, bytes))
        }
        send(session.finishPhotos())
    }
}

/**
 * [peers] with the phone just seen at [host]:[port] in it, and whether it's new (or was gone
 * for a while). A phone added by its QR code has no id of its own ("qr:host:port"), so when
 * the same address turns up in a beacon the two become one: it's one phone, not two.
 */
fun seenPeer(peers: List<Peer>, id: String, host: String, port: Int, via: String, now: Long): Pair<List<Peer>, Boolean> {
    val same = { p: Peer -> p.host == host && p.port == port }
    val old = peers.firstOrNull { it.id == id } ?: peers.firstOrNull { same(it) && (via == "qr" || it.via == "qr") }
    if (old != null && via == "qr") return peers.map { if (it.id == old.id) it.copy(lastSeen = now) else it } to (now - old.lastSeen > 20_000)
    // Prefer the address the beacon came from: it's the one that answered on this network.
    val p = old?.copy(id = id, via = via, host = host, port = port, lastSeen = now) ?: Peer(id, host, port, via, now)
    val rest = peers.filterNot { it.id == id || it.id == old?.id || (via == "wifi" && it.via == "qr" && same(it)) }
    return (rest + p) to (old == null || now - old.lastSeen > 20_000)
}

private const val MAX_FRAME = 65535

/** For teardown and best-effort sends, where a failure changes nothing. */
private inline fun quietly(block: () -> Unit) {
    try { block() } catch (_: Exception) {}
}
