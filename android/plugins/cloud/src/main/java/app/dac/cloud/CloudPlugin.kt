package app.dac.cloud

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.dac.plugin.DacPlugin
import app.dac.plugin.LinkInfo
import app.dac.plugin.LocalPluginColors
import app.dac.plugin.SyncCarrier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException

/**
 * Cloud file sync: a group's phones stay in sync from anywhere, through one shared file in
 * the members' own cloud storage (Google Drive, OneDrive, Dropbox, Nextcloud...).
 *
 * There's no account here and no cloud API: the file is made and picked with Android's own
 * file picker, and read and written through the cloud app that's already signed in on the
 * phone. All Checksum ever holds is the permission to that one file. What goes in it is
 * encrypted with the group's key by the app, so the cloud provider stores bytes it can't read.
 */
object CloudPlugin : DacPlugin {
    override val id = "cloud"
    override val name = "Cloud file sync"
    override val summary = "Keep a group in sync over the internet through one shared file in your own cloud storage. " +
        "It's encrypted with the group's key, so your cloud provider can't read it; it can see who the file is shared with and when it changes."
    override val version = 1
    override val icon: ImageVector get() = CloudIcon
    override val highlights = listOf(
        "Stay in sync with friends anywhere, on any network",
        "Uses a file in your own Drive, OneDrive or Dropbox",
        "No account, no sign-up, nothing stored by Checksum",
        "Encrypted with the group's key before it leaves the phone",
    )

    override val syncCarriers: List<SyncCarrier> = listOf(CloudFile)

    @Composable
    override fun Settings() {
        val context = LocalContext.current
        val c = LocalPluginColors.current
        var bg by remember { mutableStateOf(CloudFile.background(context)) }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Sync in the background", style = MaterialTheme.typography.titleSmall, color = c.ink)
                Text(
                    "While Checksum is open it checks every few seconds. Closed, Android lets it check about every 15 minutes; off: only while it's open.",
                    style = MaterialTheme.typography.bodySmall, color = c.muted,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                bg, { on -> bg = on; prefs(context).edit().putBoolean("background", on).apply() },
                colors = SwitchDefaults.colors(checkedTrackColor = c.brandFill, checkedThumbColor = c.onBrand, uncheckedTrackColor = c.cardAlt, uncheckedThumbColor = c.muted, uncheckedBorderColor = c.muted),
            )
        }
        Text(
            "Set it up in a group: People → Cloud file.",
            style = MaterialTheme.typography.bodySmall, color = c.muted,
        )
    }
}

private fun prefs(context: Context) = context.getSharedPreferences("cloud-plugin", Context.MODE_PRIVATE)

/** One file, made or picked through the system file picker; the link is its content URI. */
private object CloudFile : SyncCarrier {
    override val id = "cloud-file"
    override val label = "Cloud file"

    private const val MIME = "application/octet-stream"
    private const val MAX_BYTES = 32L * 1024 * 1024
    private const val TOO_BIG = "That file is far too big to be a Checksum cloud file."
    private const val RW = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    @Composable
    override fun rememberLinker(onLinked: (link: String?) -> Unit): (create: Boolean, name: String) -> Unit {
        val context = LocalContext.current
        val done by rememberUpdatedState(onLinked)
        fun keep(uri: Uri?) {
            if (uri == null) return done(null)
            // keep access across restarts; a provider that won't persist still works until then
            runCatching { context.contentResolver.takePersistableUriPermission(uri, RW) }
            done(uri.toString())
        }
        val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(MIME)) { keep(it) }
        val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { keep(it) }
        return remember {
            { make: Boolean, name: String ->
                try {
                    if (make) create.launch(name) else open.launch(arrayOf("*/*"))
                } catch (_: ActivityNotFoundException) {
                    done(null)
                }
            }
        }
    }

    override suspend fun read(context: Context, link: String): ByteArray = withContext(Dispatchers.IO) {
        val uri = Uri.parse(link)
        io {
            // Anyone the file is shared with can put anything in it: never load more than a
            // group could plausibly need (years of a busy group is a few MB).
            val size = column(context, uri, OpenableColumns.SIZE)?.toLongOrNull()
            if (size != null && size > MAX_BYTES) throw IllegalStateException(TOO_BIG)
            // ask the cloud app for its latest copy first; one that can't refresh on request just says no
            runCatching { context.contentResolver.refresh(uri, null, null) }
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw IllegalStateException(TOO_BIG)
                }
                out.toByteArray()
            } ?: throw IllegalStateException("The cloud app didn't hand over the file")
        }
    }

    override suspend fun version(context: Context, link: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val uri = Uri.parse(link)
            val modified = column(context, uri, DocumentsContract.Document.COLUMN_LAST_MODIFIED)?.toLongOrNull()?.takeIf { it > 0 }
                ?: return@runCatching null
            "$modified:${column(context, uri, OpenableColumns.SIZE) ?: ""}"
        }.getOrNull()
    }

    /** One column of the file's row in its provider, as text. */
    private fun column(context: Context, uri: Uri, name: String): String? =
        context.contentResolver.query(uri, arrayOf(name), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }

    override suspend fun write(context: Context, link: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val uri = Uri.parse(link)
        io {
            // "wt" truncates first; some providers only know "w" (which they treat as a replace)
            val out = runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
                ?: context.contentResolver.openOutputStream(uri, "w")
                ?: throw IllegalStateException("The cloud app didn't open the file for writing")
            out.use { it.write(bytes); it.flush() }
        }
    }

    override fun describe(context: Context, link: String): LinkInfo {
        val uri = Uri.parse(link)
        val name = runCatching { column(context, uri, OpenableColumns.DISPLAY_NAME) }.getOrNull()
        val place = runCatching {
            val pm = context.packageManager
            pm.resolveContentProvider(uri.authority ?: "", 0)?.applicationInfo?.loadLabel(pm)?.toString()
        }.getOrNull()
        return LinkInfo(name, place)
    }

    override fun openForSharing(context: Context, link: String): Boolean {
        val uri = Uri.parse(link)
        val pkg = runCatching { context.packageManager.resolveContentProvider(uri.authority ?: "", 0)?.packageName }.getOrNull()
            ?: return false
        // the file itself first (the cloud app's own preview has Share), else the app's home
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, MIME).setPackage(pkg)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(view) }.isSuccess) return true
        val home = context.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
        return runCatching { context.startActivity(home) }.isSuccess
    }

    override fun release(context: Context, link: String) {
        runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(link), RW) }
    }

    override fun background(context: Context): Boolean = prefs(context).getBoolean("background", true)

    /** Storage errors, in words for the person. */
    private inline fun <T> io(block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        throw IllegalStateException("Checksum no longer has access to the cloud file. Link it again.", e)
    } catch (e: FileNotFoundException) {
        throw IllegalStateException("The cloud file is gone, or the cloud app can't reach it right now.", e)
    } catch (e: IllegalStateException) {
        throw e
    } catch (e: Exception) {
        throw IllegalStateException("Couldn't reach the cloud file: ${e.message ?: "unknown error"}", e)
    }
}

private val CloudIcon: ImageVector by lazy {
    ImageVector.Builder("Cloud", 24.dp, 24.dp, 24f, 24f).addPath(
        addPathNodes(
            "M19.35,10.04C18.67,6.59 15.64,4 12,4 9.11,4 6.6,5.64 5.35,8.04 2.34,8.36 0,10.91 0,14" +
                "c0,3.31 2.69,6 6,6h13c2.76,0 5,-2.24 5,-5 0,-2.64 -2.05,-4.78 -4.65,-4.96z",
        ),
        fill = SolidColor(Color.Black),
    ).build()
}
