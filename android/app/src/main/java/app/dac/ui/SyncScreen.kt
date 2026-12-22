package app.dac.ui

import app.dac.DacApp
import app.dac.SoundManager.Sfx
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.location.LocationManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.dac.sync.BluetoothLink
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import uniffi.dac.GroupDetail

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncScreen(back: () -> Unit, openReceive: () -> Unit) {
    val ctx = LocalContext.current
    val sync = rememberSync()
    val repo = rememberRepo()
    val v = repoVersion()
    val state by sync.state.collectAsState()
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val sounds = rememberSounds()
    val scope = rememberCoroutineScope()
    var showCode by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    WorkingHaptics(refreshing)
    var sendFor by remember { mutableStateOf<GroupDetail?>(null) }
    val details by produceState<List<GroupDetail>?>(null, v) {
        repo.readOrNull { l -> l.groups().mapNotNull { g -> runCatching { l.detail(g.id) }.getOrNull() } }?.let { value = it }
    }
    var guide by remember { mutableStateOf(false) }
    val scan = rememberQrScanner("Point at the QR on their Sync screen") { code ->
        scope.launch {
            val msg = sync.syncWithCode(code)
            if (msg?.startsWith("Connected") == true) haptics.confirm() else haptics.reject()
            snack.showSnackbar(msg ?: "That isn't a sync code")
        }
    }
    val enableBt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { sync.startBluetooth() }
    fun turnOnBt() {
        runCatching { enableBt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            .onFailure { scope.launch { snack.showSnackbar("Turn Bluetooth on in the phone's settings") } }
    }
    val askBt = rememberPermissionAsker(remember { BluetoothLink.permissions() }) { ok ->
        if (ok) {
            sync.startBluetooth()
            if (sync.state.value.bluetooth == BluetoothLink.Status.OFF) turnOnBt()
        } else {
            // (Android 10 and 11 file finding phones by Bluetooth under Location)
            val what = if (Build.VERSION.SDK_INT >= 31) "Nearby devices" else "Location"
            scope.launch { snack.showSnackbar("Bluetooth sync needs the $what permission") }
        }
    }
    // and there they find nobody while the phone's Location is switched off
    var locationOff by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        locationOff = Build.VERSION.SDK_INT in 29..30 && ctx.getSystemService(LocationManager::class.java)?.isLocationEnabled == false
        onPauseOrDispose {}
    }

    val cloud = remember { (ctx.applicationContext as DacApp).cloud }
    fun syncNow() = scope.launch {
        refreshing = true
        // the cloud files too, for the groups that have one, at the same time as the phones nearby
        val linked = cloud.state.value.isNotEmpty()
        val viaCloud = if (linked) async { cloud.outcomeAll(cloud.syncAll(force = true)) } else null
        val near = sync.syncNow()
        val got = viaCloud?.await()
        refreshing = false
        val msg = when {
            got == null -> near
            near.startsWith("No phones nearby") -> "Cloud: ${got.trimEnd('.')}. No phones nearby"
            else -> "${near.trimEnd('.')}. Cloud: ${got.trimEnd('.')}"
        }
        // a sync you asked for: heard when it reached someone, and when it couldn't.
        // "No phones nearby" is just an answer, so it stays quiet.
        when {
            msg.startsWith("Couldn") -> { haptics.reject() }
            msg.startsWith("Up to date") || msg.startsWith("Got ") -> { haptics.confirm(); sounds?.play(Sfx.Synced) }
        }
        snack.showSnackbar(msg)
    }
    val live = state.peers.let { sync.livePeers() }

    Scaffold(
        containerColor = Page,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Page),
                title = { Text("Sync", style = MaterialTheme.typography.headlineSmall) },
                navigationIcon = { IconButton(onClick = { haptics.tap(); back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ink) } },
            )
        },
        snackbarHost = { DacSnackbarHost(snack) },
    ) { pad ->
        if (guide) ScanGuideDialog(SyncCodeScan, onScan = { scan() }) { guide = false }
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = { haptics.tick(); syncNow() }, modifier = Modifier.fillMaxSize().padding(pad)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Status(live.size, state.busy, state.running, state.lastRound) }
                item { BigButton(if (state.busy) "Syncing…" else "Sync now", busy = state.busy || refreshing) { syncNow() } }

                item {
                    val bt = state.bluetooth
                    Panel {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val (bg, fg) = accent(0)
                            Box(Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(bg), contentAlignment = Alignment.Center) {
                                Text("ᛒ", color = fg, style = MaterialTheme.typography.titleLarge)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Bluetooth", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    when (bt) {
                                        BluetoothLink.Status.ON -> if (locationOff) "On, but this Android version finds phones only while Location is switched on"
                                        else "On: syncs with phones within a few metres, no Wi-Fi needed"
                                        BluetoothLink.Status.OFF -> "Bluetooth is off"
                                        BluetoothLink.Status.NO_PERMISSION -> "Needs permission to find nearby phones"
                                        BluetoothLink.Status.UNSUPPORTED -> "Needs Android 10 or newer"
                                    },
                                    style = MaterialTheme.typography.bodySmall, color = Muted,
                                )
                            }
                            if (bt == BluetoothLink.Status.ON) Box(Modifier.size(10.dp).clip(CircleShape).background(Owed))
                        }
                        if (bt == BluetoothLink.Status.NO_PERMISSION || bt == BluetoothLink.Status.OFF) {
                            Spacer(Modifier.height(10.dp))
                            BigButton("Turn on Bluetooth sync") {
                                if (bt == BluetoothLink.Status.NO_PERMISSION) askBt(true) else turnOnBt()
                            }
                        }
                    }
                }

                if (live.isNotEmpty()) {
                    item { Eyebrow("Nearby phones") }
                    items(live, key = { it.key }) { p ->
                        Panel(pad = 14.dp) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Avatar(p.label ?: "?", 42.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(p.label ?: "A phone nearby", style = MaterialTheme.typography.titleSmall, color = p.label?.let { nameColor(it) } ?: Ink)
                                    val ways = listOfNotNull(
                                        (if (p.via == "qr") "QR code" else "Wi-Fi").takeIf { p.hasWifi },
                                        "Bluetooth".takeIf { p.hasBt(System.currentTimeMillis()) },
                                    ).joinToString(" + ")
                                    Text("$ways · ${if (p.lastSync > 0) "synced ${ago(p.lastSync)}" else "not synced yet"}", style = MaterialTheme.typography.bodySmall, color = Muted)
                                }
                            }
                        }
                    }
                }

                val groups = details.orEmpty()
                item { CloudSection(groups) }

                item { Eyebrow("No network at all?") }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OptionCard(0, "Receive by QR, text or file", "Scan a QR code from the other phone, paste a code, or open a file.") { openReceive() }
                        OptionCard(2, "Connect with a QR code", "Same Wi-Fi but can't see each other? Show your code on one phone and scan it on the other.") { showCode = !showCode }
                    }
                }
                if (showCode) {
                    item {
                        Panel {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                val code = sync.myCode()
                                if (code != null) QrImage(code, 220.dp) else Text("Connect to Wi-Fi or turn on your hotspot first.", color = Muted)
                            }
                            Spacer(Modifier.height(10.dp))
                            ShowQrHint("On the other phone: Sync → Connect with a QR code → Scan theirs instead, and point it here. Both phones need the same Wi-Fi (or one's hotspot).")
                            Spacer(Modifier.height(10.dp))
                            BigButton("Scan theirs instead") { guide = true }
                        }
                    }
                }

                item { Eyebrow("Last synced") }
                if (details?.isEmpty() == true) item { Text("No groups yet.", color = Muted) }
                items(groups, key = { "g" + it.summary.id }) { d ->
                    Panel(pad = 14.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(d.summary.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            Text(
                                "Send",
                                style = MaterialTheme.typography.labelLarge,
                                color = Brand,
                                modifier = Modifier.clip(RoundedCornerShape(10.dp)).bouncyClick { sendFor = d }.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                        if (d.syncs.isEmpty()) Text("Never synced", style = MaterialTheme.typography.bodySmall, color = Faint)
                        d.syncs.take(5).forEach { s ->
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Avatar(s.name, 28.dp)
                                Spacer(Modifier.width(10.dp))
                                Box(Modifier.weight(1f)) { Name(s.name, MaterialTheme.typography.bodyMedium, d.summary.myName) }
                                Text("${ago(s.atMs)}${when (s.via) { "file" -> " · file"; "cloud" -> " · cloud"; else -> "" }}", style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                        }
                    }
                }
                if (state.log.isNotEmpty()) {
                    item { Eyebrow("Recent") }
                    items(state.log.take(8)) { Text("• $it", style = MaterialTheme.typography.bodySmall, color = Muted) }
                }
            }
        }
    }
    sendFor?.let { d -> SendUpdatesSheet(d.summary.id, d.summary.name) { sendFor = null } }
}

/** Calm status: a still badge, spinning only while a sync is actually running. */
@Composable
private fun Status(count: Int, busy: Boolean, running: Boolean, lastRound: Long) {
    val spin by rememberInfiniteTransition(label = "spin").animateFloat(0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart), label = "r")
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val (bg, fg) = if (count > 0) OwedTint to Owed else accent(1)
            Box(Modifier.size(56.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
                Text(if (busy) "↻" else if (count > 0) "✓" else "…", color = fg, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.rotate(if (busy) spin else 0f))
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text(
                    when {
                        !running -> "Sync is paused"
                        busy -> "Syncing…"
                        count > 0 -> "$count ${if (count == 1) "phone" else "phones"} nearby"
                        else -> "Looking for phones"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    if (lastRound > 0) "Checked ${ago(lastRound)}. Syncs by itself every few seconds while the app is open."
                    else "Same Wi-Fi, a hotspot, or Bluetooth. No internet needed.",
                    style = MaterialTheme.typography.bodySmall, color = Muted,
                )
            }
        }
    }
}
