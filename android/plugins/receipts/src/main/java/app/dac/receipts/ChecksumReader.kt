package app.dac.receipts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Checksum Reader: the receipt scanner's own text reader, built into the app and run on the
 * phone with ONNX Runtime. Two models: one finds the lines of text (a map of how likely each
 * pixel is to be text), the other reads each line (a character per slice, CTC).
 *
 * The models are derived from PaddleOCR's PP-OCRv6 small (Apache-2.0; see the NOTICE beside
 * them in assets/checksum-reader). The reading model is cut down to the 110 characters bills
 * use, so a smudge can't come back as a Chinese character, and it's 9 MB smaller; on 150
 * photographed receipts it reads exactly what the full model reads. End to end through this
 * plugin's parser that's 88% of bills right, where Google's on-device text recognition gets 71%.
 *
 * The models stay loaded between scans (they start loading the moment Scan is tapped, while
 * the camera is up) and are let go after a couple of idle minutes.
 */
object ChecksumReader {
    private const val DIR = "checksum-reader"
    private const val TAG = "ChecksumReader"
    /** How sure the text map must be, on average over a region's text pixels, for it to be read. */
    private const val BOX_MIN = 0.6f
    /** Tilt (as a slope) from which a page is levelled before it's read: about 1.1 degrees. */
    private const val LEVEL_FROM = 0.02f

    /**
     * Where a read is: [boxes] are the lines found on page [page] (of [pages]), each as
     * left, top, right, bottom fractions of the page, top to bottom; [read] of them are read.
     * No boxes yet means it's still finding them.
     */
    class Step(val page: Int, val pages: Int, val boxes: List<FloatArray>, val read: Int)

    private class Models(val det: OrtSession, val rec: OrtSession, val chars: List<String>, val opts: OrtSession.SessionOptions) {
        fun close() { det.close(); rec.close(); opts.close() }
    }

    private val lock = Mutex()
    private var models: Models? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var letGo: Job? = null

    @Volatile private var graph: GraphModel? = null

    /**
     * The bill-structure model (graph.bin, a few MB, no runtime library): it says what each line
     * of a read bill is. Loaded on first use and kept, as it is small.
     */
    fun graph(context: Context): GraphModel? = graph ?: synchronized(this) {
        graph ?: runCatching { GraphModel.load(context.assets.open("$DIR/graph.bin").use { it.readBytes() }) }
            .onFailure { Log.w(TAG, "no bill-structure model", it) }.getOrNull().also { graph = it }
    }

    /** The models are in this build. */
    fun ready(context: Context): Boolean = runCatching { context.assets.open("$DIR/read.ort").close(); true }.getOrDefault(false)

    /** The licence and attribution notice for the models and the runtime, for an about screen. */
    fun notice(context: Context): String = runCatching {
        fun text(name: String) = context.assets.open("$DIR/$name").bufferedReader().readText()
        // the files are wrapped for a terminal; on a phone each paragraph flows (list items stay on their own lines)
        fun flow(t: String) = t.trim().split(Regex("\\n\\s*\\n")).joinToString("\n\n") { para ->
            para.lines().map { it.trim() }.reduce { acc, l -> acc + (if (l.startsWith("- ")) "\n" else " ") + l }
        }
        flow(text("NOTICE")) + "\n\n\n" + flow(text("LICENSE"))
    }.getOrDefault("")

    /** Starts loading the models now, so they're ready when the photo comes back. */
    fun warm(context: Context) {
        val app = context.applicationContext
        letGo?.cancel()
        scope.launch { runCatching { lock.withLock { open(app) } }; letGoLater() }
        scope.launch { graph(app) }
    }

    /** Idle for two minutes: the memory goes back (they load again on the next scan). */
    private fun letGoLater() {
        letGo?.cancel()
        letGo = scope.launch {
            delay(120_000)
            lock.withLock { models?.close(); models = null }
        }
    }

    /** The models from the app's assets, loaded once and kept (call with [lock] held). */
    private fun open(context: Context): Models {
        models?.let { return it }
        val t0 = SystemClock.elapsedRealtime()
        // the downloaded models of earlier versions are no longer needed
        File(context.filesDir, "paddleocr").takeIf { it.exists() }?.deleteRecursively()
        val env = OrtEnvironment.getEnvironment()
        // Checksum's own build of ONNX Runtime has no telemetry compiled in; this stays as a
        // second lock in case the runtime is ever swapped for a stock one
        runCatching { env.setTelemetry(false) }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            // the models are optimised once, when they're built (tools/make_reader_models.py),
            // so the runtime on the phone carries no optimiser
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
        }
        fun bytes(name: String) = context.assets.open("$DIR/$name").use { it.readBytes() }
        val det = env.createSession(bytes("find.ort"), opts)
        val rec = env.createSession(bytes("read.ort"), opts)
        val chars = listOf("") + rec.metadata.customMetadata["character"]!!.split('\n') + listOf(" ")
        val t1 = SystemClock.elapsedRealtime()
        // a practice run on blank input: the runtime's first pass sets itself up (memory,
        // kernels) and is several times slower than the rest, so it happens here, while the
        // camera is still up, not on the bill
        practice(env, det, 3, 736, 736)
        practice(env, rec, 3, 48, 320)
        Log.i(TAG, "models loaded in ${t1 - t0} ms, warmed up in ${SystemClock.elapsedRealtime() - t1} ms")
        return Models(det, rec, chars, opts).also { models = it }
    }

    private fun practice(env: OrtEnvironment, s: OrtSession, c: Int, h: Int, w: Int) {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(c * h * w)), longArrayOf(1, c.toLong(), h.toLong(), w.toLong())).use { input ->
            s.run(mapOf(s.inputNames.first() to input)).close()
        }
    }


    /**
     * Reads the text on each page, as positioned lines; pages stacked top to bottom like
     * [recogniseText]. [onStep] hears about each page's lines as they're found and read; [starts], if
     * given, gets where each page's lines begin.
     */
    suspend fun recognise(context: Context, pages: List<Uri>, starts: MutableList<Int>? = null, onStep: (Step) -> Unit = {}): List<OcrLine> = withContext(Dispatchers.Default) {
        letGo?.cancel()
        try {
            lock.withLock {
                val m = open(context.applicationContext)
                val env = OrtEnvironment.getEnvironment()
                val out = mutableListOf<OcrLine>()
                var offset = 0f
                pages.forEachIndexed { p, uri ->
                    onStep(Step(p, pages.size, emptyList(), 0))
                    starts?.add(out.size)
                    val bmp = loadUpright(context, uri) ?: return@forEachIndexed
                    val lines = readPage(env, m, bmp) { boxes, read -> onStep(Step(p, pages.size, boxes, read)) }
                    // (levelled and flattened, a page's lines can reach past the photo's own top and foot)
                    offset += max(0f, -(lines.minOfOrNull { it.top } ?: 0f))
                    lines.mapTo(out) { it.copy(top = it.top + offset, bottom = it.bottom + offset) }
                    offset = max(offset + bmp.height, out.maxOfOrNull { it.bottom } ?: 0f) + 100f
                    bmp.recycle()
                    coroutineContext.ensureActive()
                }
                out
            }
        } finally {
            letGoLater()
        }
    }

    /** The photo the right way up (EXIF), no longer than 2000 px on its long side. */
    private fun loadUpright(context: Context, uri: Uri): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 2000) sample *= 2
        val raw = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })
        } ?: return null
        val turn = context.contentResolver.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0
        if (turn == 0) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(turn.toFloat()) }, true).also { raw.recycle() }
    }.getOrNull()

    /** Pixels as the models take them: blue, green, red planes, each scaled to -1..1. */
    private fun planes(bmp: Bitmap, padTo: Int = bmp.width): FloatBuffer {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val a = FloatArray(3 * h * padTo)   // zeros: the padding
        val plane = h * padTo
        for (y in 0 until h) {
            var i = y * padTo
            var s = y * w
            for (x in 0 until w) {
                val c = px[s++]
                a[i] = ((c and 0xFF) / 127.5f) - 1f                       // blue
                a[plane + i] = (((c shr 8) and 0xFF) / 127.5f) - 1f       // green
                a[2 * plane + i] = (((c shr 16) and 0xFF) / 127.5f) - 1f  // red
                i++
            }
        }
        return FloatBuffer.wrap(a)
    }

    /** The lines of text on [src], in its pixels, top to bottom. */
    private fun findLines(env: OrtEnvironment, m: Models, src: Bitmap): List<LineShape> {
        val W = src.width; val H = src.height
        // finding: shortest side at least 736, longest at most 2000, multiples of 32
        var r = max(1f, 736f / min(H, W))
        if (max(H, W) * r > 2000f) r = 2000f / max(H, W)
        val h = max(32, (H * r / 32f).roundToInt() * 32)
        val w = max(32, (W * r / 32f).roundToInt() * 32)
        val scaled = Bitmap.createScaledBitmap(src, w, h, true)
        val prob = OnnxTensor.createTensor(env, planes(scaled), longArrayOf(1, 3, h.toLong(), w.toLong())).use { input ->
            m.det.run(mapOf(m.det.inputNames.first() to input)).use { res ->
                val t = res[0] as OnnxTensor
                FloatArray(h * w).also { t.floatBuffer.get(it) }
            }
        }
        if (scaled != src) scaled.recycle()
        val sx = W.toFloat() / w; val sy = H.toFloat() / h
        val found = mutableListOf<LineShape>()
        val (regions, on) = textRegions(prob, w, h)
        for (region in regions) {
            val b = region.box
            val bw = b[2] - b[0]; val bh = b[3] - b[1]
            if (min(bw, bh) < 3) continue
            // how sure the map is about the region, over the text in its box: over the whole box,
            // a line photographed at a slant is mostly paper and would be dropped
            var sum = 0f; var n = 0
            for (y in b[1] until b[3]) for (x in b[0] until b[2]) { val i = y * w + x; if (on[i]) { sum += prob[i]; n++ } }
            if (n == 0 || sum / n < BOX_MIN) continue
            // the map draws text a little thin: grow the box back out (DB's "unclip")
            val d = bw * bh * 1.6f / (2f * (bw + bh))
            val x0 = max(0, ((b[0] - d) * sx).toInt()); val x1 = min(W, ceil((b[2] + d) * sx).toInt())
            val y0 = max(0, ((b[1] - d) * sy).toInt()); val y1 = min(H, ceil((b[3] + d) * sy).toInt())
            if (x1 - x0 < 4 || y1 - y0 < 4) continue
            found += shapeOf(intArrayOf(x0, y0, x1, y1), b[0], region.count, region.sum, sx, sy)
        }
        // top to bottom, so the reading moves down the bill
        found.sortWith(compareBy<LineShape> { it.top }.thenBy { it.left })
        return found
    }

    /** [src] turned clockwise by [degrees] (a new bitmap; [src] is left as it is). */
    private fun turned(src: Bitmap, degrees: Int): Bitmap =
        Bitmap.createBitmap(src, 0, 0, src.width, src.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)

    /**
     * [src] turned by [degrees] (clockwise; any angle) onto white paper big enough to hold it all,
     * with the matrix that takes [src]'s pixels to the new bitmap's.
     */
    private fun levelled(src: Bitmap, degrees: Float): Pair<Bitmap, Matrix> {
        val m = Matrix().apply { postRotate(degrees) }
        val r = RectF(0f, 0f, src.width.toFloat(), src.height.toFloat()).also { m.mapRect(it) }
        m.postTranslate(-r.left, -r.top)
        val out = Bitmap.createBitmap(ceil(r.width()).toInt(), ceil(r.height()).toInt(), Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(android.graphics.Color.WHITE)
            drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
        return out to m
    }

    /** A box on the page turned by [degrees], as fractions of the photo as it was taken (for the outlines shown over it). */
    private fun unturned(b: FloatArray, degrees: Int): FloatArray = when (degrees) {
        90 -> floatArrayOf(b[1], 1 - b[2], b[3], 1 - b[0])
        180 -> floatArrayOf(1 - b[2], 1 - b[3], 1 - b[0], 1 - b[1])
        270 -> floatArrayOf(1 - b[3], b[0], 1 - b[1], b[2])
        else -> b
    }

    private suspend fun readPage(env: OrtEnvironment, m: Models, src: Bitmap, onStep: (List<FloatArray>, Int) -> Unit): List<OcrLine> {
        val t0 = SystemClock.elapsedRealtime()
        var page = src
        var turn = 0
        var found = findLines(env, m, page)
        // a bill photographed sideways: its lines come out as tall, narrow boxes
        val tall = found.count { (it.bottom - it.top) > 1.5f * (it.right - it.left) }
        val wide = found.count { (it.right - it.left) > 1.5f * (it.bottom - it.top) }
        if (tall >= 5 && tall > 2 * wide) {
            page = turned(src, 90); turn = 90
            found = findLines(env, m, page)
        }
        val tFound = SystemClock.elapsedRealtime()
        // the outlines go up now, while it checks which way up the page is and how it leans
        // (a second or so with nothing moving otherwise); if it's turned or levelled, they're drawn again
        run {
            val w = page.width.toFloat(); val h = page.height.toFloat()
            onStep(found.map { unturned(floatArrayOf(it.left / w, it.top / h, it.right / w, it.bottom / h), turn) }, 0)
        }
        // which way up: a few of the longest lines read as they are and upside down; upside down,
        // the reader is much less sure of what it sees
        val sample = found.sortedByDescending { it.right - it.left }.take(6)
        if (sample.size >= 3) {
            val up = sample.map { readLine(env, m, page, it, flip = false, floor = 0f)?.second ?: 0f }.average()
            val down = sample.map { readLine(env, m, page, it, flip = true, floor = 0f)?.second ?: 0f }.average()
            if (down > up + 0.1) {
                val other = turned(src, turn + 180)
                if (page != src) page.recycle()
                page = other; turn += 180
                found = findLines(env, m, page)
            }
        }
        // a bill photographed at a slant: the tilt, measured from the lines found, is turned out of
        // the page and they're found again, as slanted lines run into each other on the finder's map
        // (what slant and bend is left in each line, [readLine] follows)
        val tUp = SystemClock.elapsedRealtime()
        val upW = page.width; val upH = page.height
        val k = skewOf(found.map { OcrLine("", it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) }, PAGE_SLOPE)
        var back: Matrix? = null
        if (abs(k) >= LEVEL_FROM) {
            val (flat, toFlat) = levelled(page, -Math.toDegrees(atan(k.toDouble())).toFloat())
            if (page != src) page.recycle()
            page = flat
            back = Matrix().also { toFlat.invert(it) }
            found = findLines(env, m, page)
        }
        val t1 = SystemClock.elapsedRealtime()
        val W = page.width; val H = page.height
        // (the outlines over the photo: where each line is on the page before it was levelled)
        val shown = found.map { l ->
            val x0 = l.left.toFloat(); val y0 = l.top.toFloat(); val x1 = l.right.toFloat(); val y1 = l.bottom.toFloat()
            val f = back?.let { inv ->
                val pts = floatArrayOf(x0, y0, x1, y0, x0, y1, x1, y1)
                inv.mapPoints(pts)
                val xs = listOf(pts[0], pts[2], pts[4], pts[6]); val ys = listOf(pts[1], pts[3], pts[5], pts[7])
                floatArrayOf((xs.min() / upW).coerceIn(0f, 1f), (ys.min() / upH).coerceIn(0f, 1f), (xs.max() / upW).coerceIn(0f, 1f), (ys.max() / upH).coerceIn(0f, 1f))
            } ?: floatArrayOf(x0 / W, y0 / H, x1 / W, y1 / H)
            unturned(f, turn)
        }
        onStep(shown, 0)
        val lines = mutableListOf<OcrLine>()
        // each line is read where it is, and takes its place as on flat paper: that's what rows are made from
        val flat = flatMiddles(found, W, H)
        found.forEachIndexed { i, l ->
            coroutineContext.ensureActive()
            readLine(env, m, page, l)?.let { (text, conf) -> lines += OcrLine(text, l.left.toFloat(), flat[i] - l.half, l.right.toFloat(), flat[i] + l.half, conf) }
            onStep(shown, i + 1)
        }
        if (page != src) page.recycle()
        Log.i(TAG, "page ${W}x$H turned $turn${if (back != null) " levelled" else ""}: found ${found.size} lines in ${t1 - t0} ms (finding ${tFound - t0}, which way up ${tUp - tFound}, levelling ${t1 - tUp}), read them in ${SystemClock.elapsedRealtime() - t1} ms")
        return lines
    }

    /**
     * The line [l] cut out of [src] along its own middle, so a slanted or bowed one comes out
     * level, 48 px high. Each pixel comes straight from the page: cutting first and resizing
     * after would blur the small marks twice, and a point comes back as a colon.
     */
    private fun cut(src: Bitmap, l: LineShape): Bitmap {
        val w = l.right - l.left
        val tall = max(2 * l.half, 4f)
        val cw = max(8, ceil(48f * w / tall).toInt())
        val stepX = w / cw.toFloat(); val stepY = tall / 48f
        // a line bigger than 48 px is averaged down, not picked from
        val nx = ceil(stepX).toInt().coerceIn(1, 8); val ny = ceil(stepY).toInt().coerceIn(1, 8)
        val xs = FloatArray(cw * nx) { (it + 0.5f) * stepX / nx - 0.5f }
        val tops = FloatArray(cw * nx) { l.middle(l.left + xs[it] + 0.5f) - tall / 2 - 0.5f }
        // the rows of the page it can touch
        val y0 = floor(tops.min()).toInt().coerceIn(0, src.height - 1)
        val y1 = ceil(tops.max() + tall).toInt().coerceIn(y0, src.height - 1)
        val page = IntArray(w * (y1 - y0 + 1))
        src.getPixels(page, 0, w, l.left, y0, w, y1 - y0 + 1)
        val out = IntArray(cw * 48)
        for (u in 0 until cw) for (v in 0 until 48) {
            var red = 0f; var green = 0f; var blue = 0f
            for (i in u * nx until u * nx + nx) for (j in 0 until ny) {
                val x = xs[i].coerceIn(0f, w - 1f)
                val y = (tops[i] + (v * ny + j + 0.5f) * stepY / ny).coerceIn(y0.toFloat(), y1.toFloat()) - y0
                val xa = x.toInt(); val xb = min(xa + 1, w - 1); val ya = y.toInt(); val yb = min(ya + 1, y1 - y0)
                val fx = x - xa; val fy = y - ya
                fun add(c: Int, f: Float) { red += f * ((c shr 16) and 0xFF); green += f * ((c shr 8) and 0xFF); blue += f * (c and 0xFF) }
                add(page[ya * w + xa], (1 - fx) * (1 - fy)); add(page[ya * w + xb], fx * (1 - fy))
                add(page[yb * w + xa], (1 - fx) * fy); add(page[yb * w + xb], fx * fy)
            }
            val n = (nx * ny).toFloat()
            out[v * cw + u] = (0xFF shl 24) or ((red / n).roundToInt() shl 16) or ((green / n).roundToInt() shl 8) or (blue / n).roundToInt()
        }
        return Bitmap.createBitmap(out, cw, 48, Bitmap.Config.ARGB_8888)
    }

    /**
     * One line of text: cut out, 48 px high, read slice by slice, repeats and blanks dropped.
     * [flip] reads it upside down; [floor] is the confidence below which it counts as not read.
     */
    private fun readLine(env: OrtEnvironment, m: Models, src: Bitmap, l: LineShape, flip: Boolean = false, floor: Float = 0.5f): Pair<String, Float>? {
        val line = cut(src, l).let { c -> if (flip) turned(c, 180).also { c.recycle() } else c }
        val width = max(line.width, 320)   // short lines padded out, as the model was trained
        val (steps, classes, scores) = OnnxTensor.createTensor(env, planes(line, width), longArrayOf(1, 3, 48, width.toLong())).use { input ->
            m.rec.run(mapOf(m.rec.inputNames.first() to input)).use { res ->
                val t = res[0] as OnnxTensor
                val shape = t.info.shape
                Triple(shape[1].toInt(), shape[2].toInt(), FloatArray((shape[1] * shape[2]).toInt()).also { t.floatBuffer.get(it) })
            }
        }
        line.recycle()
        val chars = m.chars
        val sb = StringBuilder()
        var confSum = 0f; var kept = 0
        var last = -1
        for (s in 0 until steps) {
            var best = 0; var bestP = scores[s * classes]
            for (c in 1 until classes) { val p = scores[s * classes + c]; if (p > bestP) { bestP = p; best = c } }
            if (best != last && best != 0 && best < chars.size) { sb.append(chars[best]); confSum += bestP; kept++ }
            last = best
        }
        val text = sb.toString().trim()
        val conf = if (kept == 0) 0f else confSum / kept
        return if (text.isEmpty() || conf < floor) null else text to conf
    }

    /**
     * Boxes around the connected regions of text (8-connected, after a 2×2 dilation), found row
     * by row as runs joined with a union-find; with the mask of text pixels.
     */
    private fun textRegions(prob: FloatArray, w: Int, h: Int): Pair<List<Region>, BooleanArray> {
        val on = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            on[i] = prob[i] > 0.3f || (x > 0 && prob[i - 1] > 0.3f) || (y > 0 && prob[i - w] > 0.3f) || (x > 0 && y > 0 && prob[i - w - 1] > 0.3f)
        }
        val parent = IntArrayList()
        fun find(a0: Int): Int {
            var a = a0
            while (parent[a] != a) { parent[a] = parent[parent[a]]; a = parent[a] }
            return a
        }
        val runY = IntArrayList(); val runX0 = IntArrayList(); val runX1 = IntArrayList()
        var prevStart = 0; var prevEnd = 0   // run ids of the row above: [prevStart, prevEnd)
        for (y in 0 until h) {
            val rowStart = runY.size
            var x = 0
            var j = prevStart
            while (x < w) {
                if (!on[y * w + x]) { x++; continue }
                val s = x
                while (x < w && on[y * w + x]) x++
                val id = parent.size
                parent.add(id); runY.add(y); runX0.add(s); runX1.add(x)
                // touches a run above (diagonals count)
                while (j < prevEnd && runX1[j] < s) j++
                var k = j
                while (k < prevEnd && runX0[k] <= x) {
                    val a = find(id); val b = find(k)
                    if (a != b) parent[b] = a
                    k++
                }
            }
            prevStart = rowStart; prevEnd = runY.size
        }
        val boxes = HashMap<Int, IntArray>()
        for (i in 0 until runY.size) {
            val root = find(i)
            val b = boxes[root]
            if (b == null) boxes[root] = intArrayOf(runX0[i], runY[i], runX1[i], runY[i] + 1)
            else { b[0] = min(b[0], runX0[i]); b[1] = min(b[1], runY[i]); b[2] = max(b[2], runX1[i]); b[3] = max(b[3], runY[i] + 1) }
        }
        // each one's columns, for the line's shape
        val regions = boxes.mapValues { (_, b) -> Region(b, IntArray(b[2] - b[0]), LongArray(b[2] - b[0])) }
        for (i in 0 until runY.size) {
            val r = regions.getValue(find(i))
            for (x in runX0[i] - r.box[0] until runX1[i] - r.box[0]) { r.count[x]++; r.sum[x] += runY[i].toLong() }
        }
        return regions.values.toList() to on
    }

    /** A region of text on the finder's map: its [box], [x0, y0, x1, y1), and in each column its text pixels and the [sum] of their rows. */
    private class Region(val box: IntArray, val count: IntArray, val sum: LongArray)

    /** A growable int list without boxing (a page can have a hundred thousand runs). */
    private class IntArrayList {
        private var a = IntArray(1024)
        var size = 0; private set
        fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        operator fun get(i: Int) = a[i]
        operator fun set(i: Int, v: Int) { a[i] = v }
    }
}
