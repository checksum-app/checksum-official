package app.dac.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.dac.DacApp
import app.dac.Repo
import app.dac.sync.SyncManager
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val LocalSnackbar = staticCompositionLocalOf { SnackbarHostState() }

@Composable
fun rememberRepo(): Repo {
    val ctx = LocalContext.current
    return remember { (ctx.applicationContext as DacApp).repo }
}

@Composable
fun rememberSync(): SyncManager {
    val ctx = LocalContext.current
    return remember { (ctx.applicationContext as DacApp).sync }
}

@Composable
fun repoVersion(): Int {
    val repo = rememberRepo()
    val v by repo.version.collectAsState()
    return v
}


/** Pull a code out of a pasted message ("Join Goa trip: DAC1:abc…" -> "DAC1:abc…"). */
fun extractCode(text: String, prefix: String): String? =
    Regex(Regex.escape(prefix) + "[A-Za-z0-9_-]+").find(text)?.value

/** Deletes a group from this phone, and the bill photos kept for it. */
suspend fun leaveGroup(ctx: Context, repo: Repo, gid: String): Result<Unit> {
    val objs = runCatching { repo.read { l -> l.detail(gid).activity.map { it.obj } } }.getOrDefault(emptyList())
    return repo.write { it.leaveGroup(gid) }.onSuccess { withContext(Dispatchers.IO) { ReceiptPhotos.forget(ctx, objs) } }
}

/** A QR code drawn crisp on a white card (scanners need the quiet zone and contrast). */
@Composable
fun QrImage(text: String, size: Dp = 240.dp) {
    val bmp = remember(text) {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
        val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xFF1B1C22.toInt() else -1 }
        Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Box(Modifier.background(Color.White, RoundedCornerShape(PanelCorner)).padding(16.dp)) {
        Image(bmp, contentDescription = "QR code", filterQuality = FilterQuality.None, modifier = Modifier.size(size))
    }
}

/** This app's page in the phone's settings. */
fun openAppSettings(ctx: Context) {
    runCatching { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))) }
}

/**
 * Returns a function that asks for [permissions]; [answer] gets whether they were all allowed.
 * After two refusals Android stops asking and refuses on the spot, and a button that asks would
 * then do nothing. So when a press ([pressed]) gets no question on screen, it goes to the app's
 * settings page instead, the only place left to allow it.
 */
@Composable
fun rememberPermissionAsker(permissions: Array<String>, answer: (Boolean) -> Unit): (pressed: Boolean) -> Unit {
    val ctx = LocalContext.current
    val onAnswer by rememberUpdatedState(answer)
    fun mayAsk() = (ctx as? Activity)?.let { a -> permissions.any { a.shouldShowRequestPermissionRationale(it) } } == true
    var pressedAt by remember { mutableLongStateOf(0L) }
    var askable by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val ok = permissions.all { p -> ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED }
        val unasked = !askable && !mayAsk() && SystemClock.elapsedRealtime() - pressedAt < 1_000
        if (!ok && unasked) openAppSettings(ctx) else onAnswer(ok)
    }
    return { pressed ->
        pressedAt = if (pressed) SystemClock.elapsedRealtime() else 0L
        askable = mayAsk()
        ask.launch(permissions)
    }
}

/** Returns a function that opens the camera scanner and hands back the QR text. */
@Composable
fun rememberQrScanner(prompt: String, onResult: (String) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ScanContract()) { r -> r.contents?.let(onResult) }
    return {
        launcher.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt(prompt)
                .setBeepEnabled(false)
                .setOrientationLocked(false),
        )
    }
}

fun shareText(ctx: Context, text: String, title: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(send, title))
}

/**
 * Write this group's updates file and open the share sheet (WhatsApp, Telegram, email...).
 * The file is encrypted with the group secret; anyone in the group can open it with the app.
 */
fun shareUpdatesFile(ctx: Context, bytes: ByteArray, groupName: String) {
    val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
    dir.listFiles()?.forEach { it.delete() }
    val safe = groupName.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "group" }.take(30)
    val file = File(dir, "$safe.dacsync")
    file.writeBytes(bytes)
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/octet-stream")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_TEXT, "Updates for \"$groupName\". Open this file with Checksum to sync.")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, "Send updates"))
}
