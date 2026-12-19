package app.dac.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uniffi.dac.ImportSummary

// ---------- copy ----------

/** Copy to the clipboard. Android 13+ shows its own confirmation; older versions get a toast. */
fun copyText(ctx: Context, text: String, what: String) {
    val cm = ctx.getSystemService(ClipboardManager::class.java)
    cm.setPrimaryClip(ClipData.newPlainText(what, text))
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(ctx, "$what copied", Toast.LENGTH_SHORT).show()
}

// ---------- animated QR: a whole ledger, no network ----------

private const val CHUNK = 300

/**
 * Longest updates code passed on as text: WhatsApp cuts a message off at 65,536 characters without
 * a word, and a code with its end missing is no use to anyone.
 */
private const val MaxTextCode = 60_000
/** Longest one shown as QR frames: past this it takes minutes of holding two phones still. A file has no limit. */
private const val MaxQrCode = 200_000
/** For messages that outlive the screen they're about. */
val toastScope = MainScope()

/**
 * Splits an updates code into QR frames: one frame if it fits, else
 * "DACQ1:<id>:<index>:<count>:<piece>" frames shown in a loop. The receiver collects
 * frames in any order until it has them all, then joins the pieces back into the code.
 */
fun qrFrames(code: String): List<String> {
    if (code.length <= CHUNK + 50) return listOf(code)
    val id = Integer.toHexString(code.hashCode() and 0xffff)
    val pieces = code.chunked(CHUNK)
    return pieces.mapIndexed { i, p -> "DACQ1:$id:$i:${pieces.size}:$p" }
}

@Composable
fun AnimatedQr(code: String, size: androidx.compose.ui.unit.Dp = 260.dp) {
    val frames = remember(code) { qrFrames(code) }
    var i by remember(code) { mutableIntStateOf(0) }
    LaunchedEffect(frames) {
        while (frames.size > 1) {
            delay(280)
            i = (i + 1) % frames.size
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        QrImage(frames[i], size)
        if (frames.size > 1) {
            Spacer(Modifier.height(10.dp))
            Text("Frame ${i + 1} of ${frames.size} · keep both phones steady", style = MaterialTheme.typography.labelMedium, color = Muted)
        }
    }
}

// ---------- send sheet ----------

/** How to send this group's updates without being on the same network. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SendUpdatesSheet(gid: String, groupName: String, close: () -> Unit) {
    val repo = rememberRepo()
    val ctx = LocalContext.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val code by produceState<String?>(null, gid) { value = repo.readOrNull { it.exportUpdatesText(gid) }.also { failed = it == null } }
    var showQr by remember { mutableStateOf(false) }
    var fileFailed by remember { mutableStateOf(false) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = close, sheetState = sheet, containerColor = Card) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Send updates", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Everything in \"$groupName\", encrypted for its members only. Pick whatever is easiest; the other phone merges it in one tap.",
                style = MaterialTheme.typography.bodyMedium, color = Muted,
            )
            val c = code
            if (c == null && failed) {
                Text("Couldn't put the updates together. Close this and try again.", color = Owes, style = MaterialTheme.typography.bodyMedium)
            } else if (c == null) {
                CircularProgressIndicator(color = Brand)
            } else {
                val text = c.length <= MaxTextCode
                val qr = c.length <= MaxQrCode
                if (!text) Text(
                    if (qr) "This group has too much history for a message, so show the QR code or send it as a file."
                    else "This group has too much history for a QR code or a message, so send it as a file.",
                    style = MaterialTheme.typography.bodyMedium, color = Warn,
                )
                if (showQr) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { AnimatedQr(c) }
                    ShowQrHint(
                        "On the other phone: Home → Receive, and point the camera here until every frame is in. " +
                            "It brings them up to date with \"$groupName\", with no internet, Wi-Fi or Bluetooth.",
                    )
                }
                if (qr) OptionCard(0, "Show as QR code", "Their camera reads it. No network at all.") { haptics.tick(); showQr = !showQr }
                if (text) OptionCard(1, "Copy as text", "Paste it into any chat: WhatsApp, SMS, email. ${grouped(c.length)} characters.") {
                    copyText(ctx, c, "Updates code"); haptics.confirm()
                }
                if (text) OptionCard(2, "Share as text", "Opens the share sheet with the code.") {
                    shareText(ctx, "Updates for \"$groupName\" on Checksum. Copy this whole message, then tap Receive → Paste in the app:\n$c", "Share updates")
                }
                OptionCard(3, "Send as a file", if (fileFailed) "Couldn't make the file. Is the phone's storage full? Tap to try again." else "A small encrypted file to attach anywhere.") {
                    scope.launch {
                        val bytes = repo.readOrNull { it.exportUpdates(gid) }
                        fileFailed = bytes == null || runCatching { shareUpdatesFile(ctx, bytes, groupName) }.isFailure
                        if (fileFailed) haptics.reject()
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
fun OptionCard(i: Int, title: String, body: String, onClick: () -> Unit) {
    val (bg, fg) = accent(i)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(PanelCorner)).background(CardAlt).border(1.dp, Line, RoundedCornerShape(PanelCorner))
            .bouncyClick(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(bg), contentAlignment = Alignment.Center) {
            Icon(listOf(Icons.Default.Search, Icons.Default.Edit, Icons.Default.Share, Icons.Default.Email)[i % 4], null, tint = fg, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

// ---------- receive screen ----------

/**
 * Receive updates: a continuous camera scanner that collects animated-QR frames (or a
 * single code), plus paste and open-a-file. Imports as soon as the code is complete.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReceiveScreen(back: () -> Unit, opened: (String) -> Unit) {
    val ctx = LocalContext.current
    val repo = rememberRepo()
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var granted by remember { mutableStateOf(ctx.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberPermissionAsker(remember { arrayOf(Manifest.permission.CAMERA) }) { granted = it }
    // (allowed from the settings meanwhile)
    val life = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(life) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) granted = ctx.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED }
        life.addObserver(obs)
        onDispose { life.removeObserver(obs) }
    }
    LaunchedEffect(Unit) { if (!granted) ask(false) }
    var msgId by remember { mutableStateOf("") }
    var total by remember { mutableIntStateOf(0) }
    val parts = remember { mutableStateMapOf<Int, String>() }
    var busy by remember { mutableStateOf(false) }
    var pasting by remember { mutableStateOf(false) }
    // the camera reads the same code many times a second: after one that failed, a pause
    var deafUntil by remember { mutableLongStateOf(0L) }
    val importFile = rememberUpdatesImporter { opened(it.groupId) }

    fun finish(code: String) {
        if (busy) return
        busy = true
        scope.launch {
            repo.write { it.importUpdatesText(code) }
                .onSuccess { s: ImportSummary ->
                    haptics.confirm()
                    opened(s.groupId)
                    // the snackbar outlives this screen, so it shouldn't hold up the navigation
                    toastScope.launch { snack.showSnackbar(importMessage(s)) }
                }
                .onFailure {
                    // start over completely, so scanning the same code again can finish
                    haptics.reject(); deafUntil = System.currentTimeMillis() + 3_000; busy = false; parts.clear(); total = 0; msgId = ""
                    snack.currentSnackbarData?.dismiss()
                    snack.showSnackbar(it.message ?: "Couldn't read that code")
                }
        }
    }

    fun onScan(text: String) {
        if (busy || System.currentTimeMillis() < deafUntil) return
        when {
            text.startsWith("DACU1:") -> finish(text)
            text.startsWith("DACQ1:") -> {
                val f = text.split(":", limit = 5)
                if (f.size != 5) return
                val (id, idx, n) = Triple(f[1], f[2].toIntOrNull() ?: return, f[3].toIntOrNull() ?: return)
                if (n !in 1..10_000 || idx !in 0 until n) return
                if (id != msgId || n != total) { msgId = id; parts.clear(); total = n }
                if (parts.put(idx, f[4]) == null) haptics.tick()
                if (parts.size == total) finish((0 until total).joinToString("") { parts[it] ?: "" })
            }
            text.startsWith("DAC1:") && total == 0 && snack.currentSnackbarData == null -> scope.launch { snack.showSnackbar("That's a group invite, not updates: on the home screen tap Join → Scan their invite QR") }
        }
    }

    Scaffold(
        containerColor = Page,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Page),
                title = { Text("Receive updates", style = MaterialTheme.typography.headlineSmall) },
                navigationIcon = { IconButton(onClick = { haptics.tap(); back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ink) } },
            )
        },
        snackbarHost = { DacSnackbarHost(snack) },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.fillMaxWidth().height(320.dp).clip(RoundedCornerShape(PanelCorner)).background(Color(0xFF111111)), contentAlignment = Alignment.Center) {
                if (granted) ContinuousScanner(::onScan)
                else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("The camera reads the code on their screen", style = MaterialTheme.typography.bodyMedium, color = Color.White)
                    SmallAction("Allow camera", BrandFill, ink = OnBrand) { ask(true) }
                }
            }
            if (total > 1) {
                val progress by animateFloatAsState(parts.size / total.toFloat(), label = "rx")
                Text("${parts.size} of $total frames", style = MaterialTheme.typography.titleSmall)
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = Brand, trackColor = Line)
            }
            if (busy) Text("Merging…", style = MaterialTheme.typography.titleSmall, color = Brand)
            Eyebrow("Or")
            OptionCard(1, "Paste a code", "If they copied the updates as text.") { pasting = true }
            OptionCard(3, "Open a file", "If they sent an updates file.") { importFile() }
            // what this is for, and where the other person finds their QR
            Panel(pad = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Info, "Information", tint = Brand, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("How this works", style = MaterialTheme.typography.titleSmall)
                }
                Spacer(Modifier.height(6.dp))
                Text(UpdatesScan.purpose, style = MaterialTheme.typography.bodySmall, color = Muted)
                Spacer(Modifier.height(8.dp))
                Text("1. Ask ${UpdatesScan.who.replaceFirstChar { it.lowercase() }}", style = MaterialTheme.typography.titleSmall)
                Text(UpdatesScan.path, style = MaterialTheme.typography.bodySmall, color = Muted)
                Spacer(Modifier.height(6.dp))
                Text("2. Point this camera at their screen", style = MaterialTheme.typography.titleSmall)
                Text("It scans by itself; the bar fills as frames arrive.", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            Spacer(Modifier.height(20.dp))
        }
    }
    if (pasting) {
        PasteDialog("Paste updates", "Paste the code they sent you (starts with DACU1:)", onDismiss = { pasting = false }) { pasting = false; finish(it) }
    }
}


/** zxing's view, decoding continuously, paused with the screen. */
@Composable
private fun ContinuousScanner(onText: (String) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ctx = LocalContext.current
    val view = remember {
        DecoratedBarcodeView(ctx).apply {
            barcodeView.decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
            setStatusText("")
        }
    }
    DisposableEffect(lifecycle) {
        view.decodeContinuous { r -> r.text?.let { t -> view.post { onText(t) } } }
        view.resume()
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> view.resume()
                Lifecycle.Event.ON_PAUSE -> view.pause()
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs); view.pause() }
    }
    AndroidView({ view }, Modifier.fillMaxSize())
}
