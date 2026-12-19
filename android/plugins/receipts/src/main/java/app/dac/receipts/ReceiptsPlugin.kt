package app.dac.receipts

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import app.dac.plugin.DacPlugin
import app.dac.plugin.ExpenseDraft
import app.dac.plugin.ExpenseSource
import app.dac.plugin.LocalPluginColors
import app.dac.plugin.SourceState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Receipt scanner: photograph a bill, printed or handwritten, and get a proposed expense
 * with its items, tax and total filled in for you to check.
 *
 * Entirely Checksum's own, entirely on the phone: the photo comes from the phone's camera app
 * or photo picker, [ChecksumReader] reads it, and the parser checks the reading against the
 * bill's own sums. No Google Play services, no network, no usage logging.
 */
object ReceiptsPlugin : DacPlugin {
    override val id = "receipts"
    override val name = "Receipt scanner"
    override val summary = "Scan a bill, printed or handwritten, and its items, tax and total fill in. Read on your phone; the photo goes only to your group."
    override val version = 4
    override val icon: ImageVector get() = ReceiptIcon
    override val highlights = listOf(
        "Photograph a bill: items, tax and total fill in",
        "Checks the bill's own arithmetic, and says when it doesn't add up",
        "Keeps the photo with the expense, for the group to see",
        "Reads offline. Nothing is sent away to be read, nothing is logged",
    )
    override val download: String? = null

    override suspend fun status(context: Context): String = listOf(
        "Reads with Checksum Reader, on this phone",
        "Every reading is checked against the bill's own sums",
    ).joinToString("\n")

    @Composable
    override fun Settings() {
        val context = LocalContext.current
        val c = LocalPluginColors.current
        var open by remember { mutableStateOf(false) }
        var reveal by remember { mutableStateOf(revealOn(context)) }
        var crop by remember { mutableStateOf(cropOn(context)) }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Crop before reading", style = MaterialTheme.typography.titleSmall, color = c.ink)
                Text("Fit a frame to the bill, or turn the photo, before it's read.", style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                crop, { on -> crop = on; prefs(context).edit().putBoolean("crop", on).apply() },
                colors = SwitchDefaults.colors(checkedTrackColor = c.brandFill, checkedThumbColor = c.onBrand, uncheckedTrackColor = c.cardAlt, uncheckedThumbColor = c.muted, uncheckedBorderColor = c.muted),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Reveal wave", style = MaterialTheme.typography.titleSmall, color = c.ink)
                Text("A wave runs over the screen as a scanned bill fills in.", style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                reveal, { on -> reveal = on; prefs(context).edit().putBoolean("reveal", on).apply() },
                colors = SwitchDefaults.colors(checkedTrackColor = c.brandFill, checkedThumbColor = c.onBrand, uncheckedTrackColor = c.cardAlt, uncheckedThumbColor = c.muted, uncheckedBorderColor = c.muted),
            )
        }
        Text(
            "Licences and credits", style = MaterialTheme.typography.labelLarge, color = c.brand, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(RoundedCornerShape(50)).clickable { open = true }.padding(vertical = 6.dp),
        )
        if (open) AlertDialog(
            onDismissRequest = { open = false },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Close", color = c.brand) } },
            title = { Text("Licences and credits") },
            text = {
                Text(
                    ChecksumReader.notice(context), style = MaterialTheme.typography.bodySmall, color = c.muted,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            containerColor = c.card,
        )
    }

    override val expenseSources: List<ExpenseSource> = listOf(ScanReceipt)
}

private fun prefs(context: Context) = context.getSharedPreferences("receipts", Context.MODE_PRIVATE)
/** Whether a finished scan asks for the app's reveal wave (Settings, under the scanner). */
private fun revealOn(context: Context) = prefs(context).getBoolean("reveal", true)
/** Whether a photo is shown for cropping before it's read (Settings, under the scanner). */
private fun cropOn(context: Context) = prefs(context).getBoolean("crop", true)

private object ScanReceipt : ExpenseSource {
    override val id = "scan-receipt"
    override val label = "Scan receipt"
    override val icon: ImageVector get() = ReceiptIcon

    @Composable
    override fun rememberLauncher(currency: String, onState: (SourceState) -> Unit): () -> Unit = launcherFor(currency, onState)
}

private fun icon(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    .addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()

/** Material's "receipt": a slip with a torn top and bottom. */
private val ReceiptIcon: ImageVector by lazy {
    icon("Receipt", "M18,17H6v-2h12V17z M18,13H6v-2h12V13z M18,9H6V7h12V9z M3,22l1.5,-1.5L6,22l1.5,-1.5L9,22l1.5,-1.5L12,22l1.5,-1.5L15,22l1.5,-1.5L18,22l1.5,-1.5L21,22V2l-1.5,1.5L18,2l-1.5,1.5L15,2l-1.5,1.5L12,2l-1.5,1.5L9,2L7.5,3.5L6,2L4.5,3.5L3,2V22z")
}

/** Material's "photo camera". */
private val CameraIcon: ImageVector by lazy {
    icon("Camera", "M12,15.2a3.2,3.2 0,1 0,0 -6.4a3.2,3.2 0,1 0,0 6.4z M9,2L7.17,4H4c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V6c0,-1.1 -0.9,-2 -2,-2h-3.17L15,2H9zM12,17c-2.76,0 -5,-2.24 -5,-5s2.24,-5 5,-5 5,2.24 5,5 -2.24,5 -5,5z")
}

/** Material's "photo library". */
private val PhotosIcon: ImageVector by lazy {
    icon("Photos", "M22,16V4c0,-1.1 -0.9,-2 -2,-2H8c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2zM11,12l2.03,2.71L16,11l4,5H8l3,-4zM2,6v14c0,1.1 0.9,2 2,2h14v-2H4V6H2z")
}

@Composable
private fun launcherFor(currency: String, onState: (SourceState) -> Unit): () -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val report by rememberUpdatedState(onState)
    val group by rememberUpdatedState(currency)
    var choosing by remember { mutableStateOf(false) }
    // where the camera app writes the photo (kept across the app being stopped while it's open)
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    // the pages copied and waiting to be cropped (kept the same way)
    var cropping by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }

    // One bill at a time. A scan that was cancelled goes on being read, and the app can't tell
    // its answer from the next one's: starting another stops it, and nothing more is heard from it
    val turn = remember { intArrayOf(0) }
    val reading = remember { arrayOfNulls<Job>(1) }
    fun from(mine: Int, s: SourceState) { if (mine == turn[0]) report(s) }

    suspend fun readKept(mine: Int, kept: List<String>, pages: List<Uri>, photoOf: List<Int>) {
        val toRead = if (kept.isNotEmpty()) kept.map { Uri.fromFile(File(it)) } else pages
        // progress is reported from the reading thread: hop to the screen's thread for each
        val draft = read(context, toRead, kept, if (kept.isNotEmpty()) photoOf else pages.indices.toList(), group) { s -> scope.launch { from(mine, s) } }
        from(mine, SourceState.Done(draft.copy(images = kept), reveal = revealOn(context)))
    }

    fun failed(mine: Int) = from(mine, SourceState.Failed("Couldn't read that receipt. Try again with the whole bill in view, or type it in."))

    fun readPages(pages: List<Uri>) {
        if (pages.isEmpty()) { report(SourceState.Cancelled); return }
        val mine = turn[0]
        reading[0] = scope.launch {
            try {
                // (with cropping on, "working" waits for the crop: its progress and pulses would
                // run behind the crop screen the whole time it's open)
                val crop = cropOn(context)
                if (!crop) from(mine, SourceState.Working("Getting the bill ready…", 0f))
                // the photo goes with the expense: copied now, upright and at most 2000 px, while
                // the picker's file is still there. The reader reads the copy (smaller, so faster).
                val photos = keepPages(context, pages)
                val kept = photos.flatten()
                // (a long screenshot cut into pages has no table around it, and cropping each piece
                // in turn is a chore: it's read as it is)
                if (crop && kept.size == pages.size) cropping = ArrayList(kept)
                else {
                    if (crop) from(mine, SourceState.Working("Getting the bill ready…", 0f))
                    readKept(mine, kept, pages, photos.flatMapIndexed { i, p -> List(p.size) { i } })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(mine)
            }
        }
    }

    cropping?.let { kept ->
        CropPages(
            kept,
            onDone = { crops ->
                // (once: a quick second tap on "Read bill" mustn't read it twice)
                if (cropping !== kept) return@CropPages
                cropping = null
                val mine = turn[0]
                reading[0] = scope.launch {
                    try {
                        from(mine, SourceState.Working("Getting the bill ready…", 0f))
                        val cut = kept.mapIndexed { i, p -> applyCrop(p, crops.getOrNull(i) ?: Crop()) }
                        readKept(mine, cut, cut.map { Uri.fromFile(File(it)) }, cut.indices.toList())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed(mine)
                    }
                }
            },
            onCancel = {
                if (cropping !== kept) return@CropPages
                cropping = null
                kept.forEach { File(it).delete() }
                report(SourceState.Cancelled)
            },
        )
    }

    // the phone's own camera app, writing into this app's cache through its file provider
    val take = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = shot?.let(Uri::parse)
        if (ok && u != null) readPages(listOf(u)) else report(SourceState.Cancelled)
    }
    fun openCamera() {
        val dir = File(context.cacheDir, "receipt-camera").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }   // earlier shots were copied out when they were read
        val u = FileProvider.getUriForFile(context, "${context.packageName}.files", File(dir, "bill-${System.currentTimeMillis()}.jpg"))
        shot = u.toString()
        runCatching { take.launch(u) }.onFailure { report(SourceState.Failed("No camera app on this phone. Choose a photo instead.")) }
    }
    // the app declares the camera permission (for QR codes), so the camera app needs it granted too
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openCamera() else report(SourceState.Failed("Camera access is off for Checksum. Choose a photo instead, or allow it in Settings."))
    }
    // a long bill can be photographed in up to three parts
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(3)) { uris -> readPages(uris) }

    if (choosing) ChooseSource(
        onCamera = {
            choosing = false
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera()
            else askCamera.launch(Manifest.permission.CAMERA)
        },
        onPhotos = { choosing = false; pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        onDismiss = { choosing = false; report(SourceState.Cancelled) },
    )

    return remember {
        {
            // the reader loads while the person chooses, so it's ready when the photo comes back
            turn[0]++
            reading[0]?.cancel()
            ChecksumReader.warm(context)
            choosing = true
        }
    }
}

/** Camera or photos: a small sheet with the two ways in. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChooseSource(onCamera: () -> Unit, onPhotos: () -> Unit, onDismiss: () -> Unit) {
    val c = LocalPluginColors.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = c.card) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 20.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Scan a receipt", style = MaterialTheme.typography.titleLarge, color = c.ink, fontWeight = FontWeight.SemiBold)
            Text("Read on this phone. The photo goes only to your group.", style = MaterialTheme.typography.bodyMedium, color = c.muted)
            Spacer(Modifier.size(4.dp))
            SourceRow(CameraIcon, "Take a photo", "The whole bill in view, flat, in good light", onCamera)
            SourceRow(PhotosIcon, "Choose photos", "One photo, or up to three for a long bill", onPhotos)
        }
    }
}

@Composable
private fun SourceRow(icon: ImageVector, title: String, hint: String, onClick: () -> Unit) {
    val c = LocalPluginColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.cardAlt).clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(c.brandTint), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = c.brand, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = c.ink, fontWeight = FontWeight.SemiBold)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
    }
}

/**
 * Copies the pages into the app's cache as upright JPEGs no larger than 2000 px on a side, so the
 * app can keep them with the expense after the camera or the photo picker lets go of its own copy.
 * A very long picture (a scrolled screenshot of an order) becomes several pages: shrunk to 2000 px
 * tall it would be a few hundred wide, too small to read here or on anyone else's phone.
 * Empty when any of them couldn't be copied, so a bill is never read with a page missing. One list
 * of pages for each picture.
 */
private suspend fun keepPages(context: Context, pages: List<Uri>): List<List<String>> = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "receipt-scans").apply { mkdirs() }
    // last time's leftovers (scans never saved) go
    dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.delete() }
    val stamp = System.currentTimeMillis()
    val copied = pages.mapIndexed { i, uri ->
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            val short = minOf(bounds.outWidth, bounds.outHeight)
            val long = maxOf(bounds.outWidth, bounds.outHeight)
            // (a long one by its width, as long as it fits in memory: 16 million pixels is 64 MB)
            if (long > LongPage * short) while (short / (sample * 2) >= 900 || 1L * (short / sample) * (long / sample) > 16_000_000L) sample *= 2
            else while (long / (sample * 2) >= 2000) sample *= 2
            val raw = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return@runCatching null
            // the copy carries no EXIF, so it's turned upright here
            val turn = runCatching { context.contentResolver.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } }.getOrNull() ?: 0
            val bmp = if (turn == 0) raw
            else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(turn.toFloat()) }, true).also { raw.recycle() }
            val cuts = cutsOf(bmp.width, bmp.height, (MaxPages / pages.size).coerceAtLeast(1)) { from, to -> rowDetail(bmp, from, to) }
            val paths = cuts.zipWithNext().mapIndexed { k, (from, to) ->
                val f = File(dir, "scan-$stamp-$i${if (cuts.size > 2) "-$k" else ""}.jpg")
                val part = if (cuts.size == 2) bmp else Bitmap.createBitmap(bmp, 0, from, bmp.width, to - from)
                f.outputStream().use { part.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                if (part !== bmp) part.recycle()
                f.path
            }
            bmp.recycle()
            paths
        }.getOrNull()
    }
    if (copied.any { it == null }) emptyList<List<String>>().also { copied.filterNotNull().flatten().forEach { File(it).delete() } } else copied.filterNotNull()
}

/** Taller than this many times its width, a picture is cut into pages. */
internal const val LongPage = 2.8f
/** The most pages the app keeps with one expense. */
private const val MaxPages = 8

/**
 * Where to cut a picture [width] by [height] into pages, its top and bottom included (just those
 * two when it isn't long): about twice as tall as wide, at most [most] of them, each cut at the
 * emptiest rows nearby so it falls between two lines and never through one. [detail] says how much
 * there is on each row from one to another.
 */
internal fun cutsOf(width: Int, height: Int, most: Int, detail: (Int, Int) -> FloatArray): List<Int> {
    if (height <= LongPage * width) return listOf(0, height)
    val n = Math.ceil(height / (2.0 * width)).toInt().coerceIn(1, most)
    val step = height / n
    val reach = minOf(width / 4, step / 4)
    val inside = (1 until n).map { k ->
        val from = k * step - reach
        val row = detail(from, k * step + reach)
        // the middle of the widest gap: among rows about as empty as the emptiest, the longest run
        val low = (row.minOrNull() ?: 0f) * 1.5f + 0.5f
        var best = 0; var bestLen = 0; var start = -1
        for (y in 0..row.size) {
            if (y < row.size && row[y] <= low) { if (start < 0) start = y }
            else if (start >= 0) { if (y - start > bestLen) { bestLen = y - start; best = (start + y) / 2 }; start = -1 }
        }
        from + best
    }
    return listOf(0) + inside + height
}

/** How much is on each row of [bmp] in [from, to): the average change in brightness from pixel to pixel. */
private fun rowDetail(bmp: Bitmap, from: Int, to: Int): FloatArray {
    val px = IntArray(bmp.width)
    return FloatArray(to - from) { k ->
        bmp.getPixels(px, 0, bmp.width, 0, from + k, bmp.width, 1)
        var sum = 0L; var last = -1
        for (c in px) {
            val g = (((c shr 16) and 0xFF) + 2 * ((c shr 8) and 0xFF) + (c and 0xFF)) / 4
            if (last >= 0) sum += Math.abs(g - last)
            last = g
        }
        sum.toFloat() / bmp.width
    }
}

/**
 * Reads [pages] (photos [images], for the progress shown) with Checksum Reader, then checks the
 * reading against the receipt's own sums. [photoOf] is each page's picture: pictures that each
 * hold a whole bill of their own are said to be separate bills.
 */
private suspend fun read(context: Context, pages: List<Uri>, images: List<String>, photoOf: List<Int>, currency: String, report: (SourceState) -> Unit): ExpenseDraft =
    withContext(Dispatchers.Default) {
        var image = images.firstOrNull()
        var marks = emptyList<Rect>()
        var marksFrom: List<FloatArray>? = null
        var done = 0
        fun say(message: String, progress: Float) = report(SourceState.Working(message, progress, image, marks, done))

        say("Reading the receipt…", 0.03f)
        val starts = mutableListOf<Int>()
        val lines = ChecksumReader.recognise(context, pages, starts) { st ->
            image = images.getOrNull(st.page) ?: image
            if (st.boxes !== marksFrom) { marksFrom = st.boxes; marks = st.boxes.map { Rect(it[0], it[1], it[2], it[3]) } }
            done = st.read
            val within = if (st.boxes.isEmpty()) 0.06f else 0.12f + 0.88f * st.read / st.boxes.size
            say(if (st.boxes.isEmpty()) "Finding the text…" else "Reading the lines…", 0.04f + 0.86f * (st.page + within) / st.pages)
        }
        say("Checking the sums…", 0.95f)
        val graph = ChecksumReader.graph(context)
        val draft = readBill(lines, "Checksum Reader, on this phone", currency, graph = graph).draft
        // each line's picture, by the page it began on
        val photo = lines.indices.map { i -> photoOf.getOrElse(starts.indexOfLast { it <= i }) { 0 } }
        warnApart(draft, billsApart(lines, photo, draft, currency, graph = graph), currency)
    }
