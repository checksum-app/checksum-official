package app.dac.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.update
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.dac.PhotoFile
import java.io.File

/*
 * The photo of a bill, kept with its expense. The pages a scan read are copied into the app's
 * own storage under the expense's id when it's saved, and the expense shows them.
 *
 * They also travel to the rest of the group (unless Settings says not to): not in the ledger,
 * which holds only the expense, but beside it, in the nearby sync session and in the group's
 * cloud file, encrypted for the group either way. Each phone passes on what it has, so a
 * photo taken on one phone spreads through the group one sync at a time.
 *
 * On disk: "<obj>-<page>.jpg" per page, and "<obj>.set" with the version ("<stamp> <pages>":
 * when the photos were kept, and how many; 0 pages when they were removed here, so the same
 * photos aren't taken back in). On the way: one key per page, "<obj>~<stamp>~<page>~<pages>"
 * ("<obj>~<stamp>~0~0" for a removed set, so peers know not to send it). A newer stamp (a bill
 * scanned again) replaces an older one everywhere.
 */
object ReceiptPhotos {
    private fun dir(context: Context) = File(context.filesDir, "receipts").apply { mkdirs() }
    private val lock = Any()

    /** Bumped whenever photos arrive from another phone, so screens showing them look again. */
    val arrivals = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** Longest side of the copy that's sent; the kept photo may be larger. */
    private const val ShareSide = 1600
    /** Most pages one expense's photos may have. */
    private const val MaxPages = 8

    private data class Version(val stamp: Long, val pages: Int)
    private data class Key(val obj: String, val stamp: Long, val page: Int, val pages: Int) {
        override fun toString() = "$obj~$stamp~$page~$pages"
    }
    private val newestFirst = compareByDescending<Key> { it.stamp }.thenBy { it.obj }.thenBy { it.page }

    private val objPattern = Regex("[A-Za-z0-9_-]{1,100}")

    private fun parse(key: String): Key? {
        val p = key.split('~')
        if (p.size != 4 || !objPattern.matches(p[0])) return null
        val k = Key(p[0], p[1].toLongOrNull() ?: return null, p[2].toIntOrNull() ?: return null, p[3].toIntOrNull() ?: return null)
        val ok = if (k.pages == 0) k.page == 0 else k.page in 0 until k.pages && k.pages <= MaxPages
        return k.takeIf { ok && it.stamp > 0 }
    }

    /** The photos kept with expense [obj], in page order. */
    fun of(context: Context, obj: String): List<File> =
        dir(context).listFiles { f -> f.name.startsWith("$obj-") && f.name.endsWith(".jpg") }.orEmpty().sortedBy { it.name }

    private fun page(context: Context, obj: String, i: Int) = File(dir(context), "$obj-$i.jpg")
    private fun setFile(context: Context, obj: String) = File(dir(context), "$obj.set")

    private fun version(context: Context, obj: String): Version? {
        setFile(context, obj).takeIf { it.exists() }?.let { f ->
            val p = runCatching { f.readText().trim().split(' ') }.getOrNull()
            val s = p?.getOrNull(0)?.toLongOrNull()
            val n = p?.getOrNull(1)?.toIntOrNull()
            if (s != null && n != null) return Version(s, n)
        }
        // kept before photos were shared: dated by the file
        val pages = of(context, obj)
        if (pages.isEmpty()) return null
        return Version(pages[0].lastModified().coerceAtLeast(1), pages.size).also { setVersion(context, obj, it) }
    }

    private fun setVersion(context: Context, obj: String, v: Version) {
        runCatching { setFile(context, obj).writeText("${v.stamp} ${v.pages}") }
        // the smaller copies made for sending belong to the version before
        File(context.cacheDir, "receipt-share").listFiles { f -> f.name.startsWith("$obj-") }?.forEach { it.delete() }
    }

    /** Keeps [paths] (the scan's copies in the cache) with [obj], replacing any it had. */
    suspend fun keep(context: Context, obj: String, paths: List<String>) = withContext(Dispatchers.IO) {
        // (an id that isn't fit for a file's name is none this app made)
        if (paths.isEmpty() || !objPattern.matches(obj)) return@withContext
        // (the cache can be emptied under a long edit: then the photos it already has stay)
        val taken = paths.map(::File).filter { it.exists() }
        if (taken.isEmpty()) return@withContext
        synchronized(lock) {
            // all of them beside the ones it has, and only then in their place: with the phone's
            // storage full they'd be half copied and the old ones gone
            val fresh = taken.indices.map { File(dir(context), "$obj-$it.new") }
            if (!taken.zip(fresh).all { (src, to) -> whole(to) { src.copyTo(it, overwrite = true); true } }) {
                fresh.forEach { it.delete() }
                return@synchronized
            }
            of(context, obj).forEach { it.delete() }
            fresh.forEachIndexed { i, f -> f.renameTo(page(context, obj, i)) }
            setVersion(context, obj, Version(System.currentTimeMillis(), taken.size))
            taken.forEach { it.delete() }
        }
    }

    /**
     * [to], written whole or not there at all: cut short (full storage), it would open as half a
     * picture, and be passed on to the group as the bill. [write] says whether it managed.
     */
    private fun whole(to: File, write: (File) -> Boolean): Boolean {
        val part = File(to.path + ".part")
        return runCatching { write(part) && part.renameTo(to) }.getOrDefault(false).also { if (!it) part.delete() }
    }

    /** Takes the photos off this phone (not anyone else's), and doesn't take them back in. */
    fun remove(context: Context, obj: String) = synchronized(lock) {
        val v = version(context, obj)
        of(context, obj).forEach { it.delete() }
        if (v != null) setVersion(context, obj, Version(v.stamp, 0))
    }

    /** Every trace of the photos of [objs]: their group was deleted from this phone. */
    fun forget(context: Context, objs: Collection<String>) = synchronized(lock) {
        listOf(dir(context), File(context.cacheDir, "receipt-share")).forEach { d ->
            d.listFiles { f -> objs.any { f.name == "$it.set" || f.name.startsWith("$it-") } }?.forEach { it.delete() }
        }
    }

    /** The keys of the photos this phone holds for [objs] (one group's expenses), removed sets included. */
    fun keys(context: Context, objs: Collection<String>): List<String> = synchronized(lock) {
        // one look at the folder, not one per expense: a group can have hundreds
        val names = dir(context).list().orEmpty().toHashSet()
        objs.filter { objPattern.matches(it) }.flatMap { obj ->
            if ("$obj.set" !in names && "$obj-0.jpg" !in names) return@flatMap emptyList()
            val v = version(context, obj) ?: return@flatMap emptyList()
            if (v.pages == 0) listOf(Key(obj, v.stamp, 0, 0).toString())
            else (0 until v.pages).filter { "$obj-$it.jpg" in names }.map { Key(obj, v.stamp, it, v.pages).toString() }
        }
    }

    /**
     * What a phone holding [theirs] lacks of ours, newest first, as far as [budget] bytes go
     * (the first always goes). Pairs of key and the copy to send.
     */
    fun lacking(context: Context, objs: Collection<String>, theirs: Collection<String>, budget: Long): List<Pair<String, File>> {
        val newest = HashMap<String, Long>()
        theirs.mapNotNull(::parse).forEach { k -> newest[k.obj] = maxOf(newest[k.obj] ?: 0L, k.stamp) }
        val held = theirs.toHashSet()
        val out = mutableListOf<Pair<String, File>>()
        var size = 0L
        val mine = keys(context, objs).mapNotNull(::parse).filter { it.pages > 0 }.sortedWith(newestFirst)
        for (k in mine) {
            if (k.toString() in held || (newest[k.obj] ?: 0L) > k.stamp) continue
            // they removed this very set: don't send it back
            if ("${k.obj}~${k.stamp}~0~0" in held) continue
            val f = shareCopy(context, k) ?: continue
            if (out.isNotEmpty() && size + f.length() > budget) break
            size += f.length()
            out += k.toString() to f
        }
        return out
    }

    /**
     * Takes in a photo from another phone of the group whose live expenses are [objs]. False:
     * not taken (not a photo, not this group's, older than ours, or removed here).
     */
    fun receive(context: Context, objs: Set<String>, key: String, data: ByteArray): Boolean {
        val k = parse(key) ?: return false
        if (k.pages == 0 || k.obj !in objs) return false
        // a JPEG, nothing else
        if (data.size < 4 || data[0] != 0xFF.toByte() || data[1] != 0xD8.toByte()) return false
        synchronized(lock) {
            val v = version(context, k.obj)
            when {
                v != null && v.stamp > k.stamp -> return false
                v != null && v.stamp == k.stamp && (v.pages == 0 || page(context, k.obj, k.page).exists()) -> return false
                v == null || v.stamp < k.stamp -> {
                    of(context, k.obj).forEach { it.delete() }
                    setVersion(context, k.obj, Version(k.stamp, k.pages))
                }
            }
            if (!whole(page(context, k.obj, k.page)) { it.writeBytes(data); true }) return false
        }
        arrivals.update { it + 1 }
        return true
    }

    /**
     * The copy of a page that's sent: the page itself when it's small already, else a smaller
     * one made once and kept beside the others (old ones are swept when their set changes).
     */
    private fun shareCopy(context: Context, k: Key): File? {
        val src = page(context, k.obj, k.page).takeIf { it.exists() } ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.path, o)
        if (o.outWidth <= 0) return null
        if (maxOf(o.outWidth, o.outHeight) <= ShareSide && src.length() <= 450_000) return src
        val out = File(File(context.cacheDir, "receipt-share").apply { mkdirs() }, "${k.obj}-${k.stamp}-${k.page}.jpg")
        if (out.exists()) return out
        val raw = loadScaled(src.path, ShareSide) ?: return null
        val f = ShareSide.toFloat() / maxOf(raw.width, raw.height)
        val bmp = if (f >= 1f) raw
        else Bitmap.createScaledBitmap(raw, (raw.width * f).toInt().coerceAtLeast(1), (raw.height * f).toInt().coerceAtLeast(1), true).also { if (it !== raw) raw.recycle() }
        return out.takeIf { whole(it) { f -> f.outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.JPEG, 72, o) } } }.also { bmp.recycle() }
    }

    /** What one group's cloud file should hold instead of the photos in it now, or null if they're right. */
    fun forCloud(context: Context, objs: Set<String>, inFile: List<PhotoFile>, budget: Long): List<PhotoFile>? {
        val there = inFile.associateBy { it.key }
        fun copy(key: String) = parse(key)?.let { shareCopy(context, it) }
        val keys = pickForCloud(there.mapValues { it.value.data.size.toLong() }, keys(context, objs), objs, budget) { copy(it)?.length() }
        if (there.keys.containsAll(keys)) return null
        return keys.mapNotNull { k -> there[k] ?: runCatching { PhotoFile(k, copy(k)!!.readBytes()) }.getOrNull() }
    }

    /**
     * The newest photos of [objs] among those in the file ([inFile], by key, with their sizes) and
     * those [here], as far as [budget] bytes go (the first always goes).
     *
     * The file's own count whether or not this phone has them: someone may have removed theirs.
     * If each phone went by what it holds itself, two that hold different ones would take turns
     * replacing each other's choice, megabytes at a time, for as long as both were on.
     */
    internal fun pickForCloud(inFile: Map<String, Long>, here: List<String>, objs: Set<String>, budget: Long, size: (String) -> Long?): List<String> {
        val all = (inFile.keys + here).mapNotNull(::parse).filter { it.pages > 0 && it.obj in objs }
        val latest = all.groupBy { it.obj }.mapValues { (_, k) -> k.maxOf { it.stamp } }
        val out = mutableListOf<String>()
        var total = 0L
        for (k in all.filter { it.stamp == latest[it.obj] }.sortedWith(newestFirst)) {
            val key = k.toString()
            val bytes = inFile[key] ?: size(key) ?: continue
            if (out.isNotEmpty() && total + bytes > budget) break
            total += bytes
            out += key
        }
        return out
    }
}

/** A photo from disk, scaled down to about [maxSide] px; null while loading or if unreadable. */
@Composable
fun rememberPhoto(path: String, maxSide: Int): ImageBitmap? {
    // (keyed by the file's time too: a newer version of the bill can arrive under the same name)
    val stamp = remember(path, ReceiptPhotos.arrivals.collectAsState().value) { File(path).lastModified() }
    val bmp by produceState<ImageBitmap?>(null, path, maxSide, stamp) { value = withContext(Dispatchers.IO) { loadScaled(path, maxSide)?.asImageBitmap() } }
    return bmp
}

private fun loadScaled(path: String, maxSide: Int): Bitmap? = runCatching {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, o)
    var s = 1
    while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= maxSide) s *= 2
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })
}.getOrNull()

/** The photos as a row of thumbnails; tapping one opens it full screen. */
@Composable
fun PhotoStrip(paths: List<String>, height: Int = 96) {
    var open by remember { mutableStateOf<Int?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        paths.forEachIndexed { i, p ->
            val img = rememberPhoto(p, 400)
            Box(
                Modifier.size(width = (height * 0.75f).dp, height = height.dp).clip(RoundedCornerShape(12.dp)).background(CardAlt)
                    .border(1.dp, Line, RoundedCornerShape(12.dp)).bouncyClick { open = i },
            ) {
                img?.let { Image(it, "Receipt photo ${i + 1}", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
        }
    }
    open?.let { start -> PhotoViewer(paths, start) { open = null } }
}

/**
 * How far a picture of [size], fitted in [room] and drawn [scale] times as large, can move each way
 * from the middle before its edge comes inside the screen's.
 */
internal fun panRoom(size: IntSize, room: IntSize, scale: Float): Offset {
    if (size.width <= 0 || size.height <= 0) return Offset.Zero
    val fit = minOf(room.width.toFloat() / size.width, room.height.toFloat() / size.height) * scale
    return Offset(((size.width * fit - room.width) / 2).coerceAtLeast(0f), ((size.height * fit - room.height) / 2).coerceAtLeast(0f))
}

/** Full screen, swipe between pages, pinch or double-tap to zoom. */
@Composable
fun PhotoViewer(paths: List<String>, start: Int, close: () -> Unit) {
    // (to the edges of the glass, behind the bars)
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val pager = rememberPagerState(start) { paths.size }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { i ->
                val img = rememberPhoto(paths[i], 2400)
                var scale by remember { mutableFloatStateOf(1f) }
                var pan by remember { mutableStateOf(Offset.Zero) }
                val shown by animateFloatAsState(scale, label = "zoom")
                var room by remember { mutableStateOf(IntSize.Zero) }
                val zoom = rememberTransformableState { z, p, _ ->
                    scale = (scale * z).coerceIn(1f, 5f)
                    // no further than its edges: dragged past them, the page would be gone from the screen
                    val (mx, my) = img?.let { panRoom(IntSize(it.width, it.height), room, scale) } ?: Offset.Zero
                    pan = Offset((pan.x + p.x).coerceIn(-mx, mx), (pan.y + p.y).coerceIn(-my, my))
                }
                img?.let {
                    Image(
                        it, "Receipt photo ${i + 1}",
                        Modifier.fillMaxSize().onSizeChanged { room = it }
                            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { scale = if (scale > 1f) 1f else 2.5f; pan = Offset.Zero }) }
                            .transformable(zoom, canPan = { scale > 1f })
                            .graphicsLayer { scaleX = shown; scaleY = shown; translationX = pan.x; translationY = pan.y },
                        contentScale = ContentScale.Fit,
                    )
                }
            }
            IconButton(close, Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f))) {
                Icon(Icons.Default.Close, "Close", tint = Color.White)
            }
            if (paths.size > 1) {
                Text(
                    "${pager.currentPage + 1} of ${paths.size}", color = Color.White, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(24.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.5f)).padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}
