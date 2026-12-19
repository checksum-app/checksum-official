package app.dac.ui

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import app.dac.R
import app.dac.plugin.cut
import uniffi.dac.PersonLedger
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Opens the share sheet with the statement [writeStatement] made. */
fun shareStatement(ctx: Context, file: File, l: PersonLedger, group: String) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).setType("application/pdf")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, "${l.name}'s statement for $group")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, "Share statement"))
}

private const val W = 595f // A4 in points
private const val H = 842f
private const val M = 40f

private class Row(val date: Long, val added: Long, val what: String, val detail: String, val paid: Long, val share: Long)

/**
 * A one-person statement as a PDF: what they paid, their share, settlements, who they owe
 * and who owes them, and every item. Made on the phone, shared like any file; for people
 * who don't have the app, or want a record.
 */
fun writeStatement(ctx: Context, l: PersonLedger, group: String, currency: String): File {
    val money = { v: Long -> rupees(v, currency) }
    val base = ResourcesCompat.getFont(ctx, R.font.inter) ?: Typeface.SANS_SERIF
    val head = ResourcesCompat.getFont(ctx, R.font.jakarta) ?: Typeface.DEFAULT_BOLD
    fun paint(size: Float, color: Int = INK, bold: Boolean = false, face: Typeface = base) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size; this.color = color; typeface = Typeface.create(face, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }
    val dateFmt = SimpleDateFormat("d MMM yyyy", Locale.getDefault())

    // Every item this person is part of, one row each: what they paid and their share.
    val rows = buildList {
        val paid = l.paidItems.groupBy { it.obj }
        val share = l.shareItems.groupBy { it.obj }
        (l.paidItems + l.shareItems).distinctBy { it.obj }.forEach { a ->
            add(Row(happenedMs(a.date, a.timeMs), a.timeMs, a.note ?: "Expense", "of ${money(a.total)}",
                paid[a.obj].orEmpty().sumOf { it.amount }, share[a.obj].orEmpty().sumOf { it.amount }))
        }
        l.sentItems.forEach { add(Row(happenedMs(it.date, it.timeMs), it.timeMs, "Paid ${it.withName}", it.note ?: "settlement", it.amount, 0)) }
        l.receivedItems.forEach { add(Row(happenedMs(it.date, it.timeMs), it.timeMs, "Received from ${it.withName}", it.note ?: "settlement", 0, it.amount)) }
    }.sortedWith(compareBy({ it.date }, { it.added }))   // a day's items in the order they were added

    val doc = PdfDocument()
    var pageNo = 0
    lateinit var page: PdfDocument.Page
    lateinit var c: Canvas
    var y = 0f
    fun footer() {
        val p = paint(8f, MUTED)
        c.drawText("Made with Checksum on ${dateFmt.format(Date())}. A record of the shared ledger, not a tax invoice.", M, H - 24f, p)
        p.textAlign = Paint.Align.RIGHT
        c.drawText("Page $pageNo", W - M, H - 24f, p)
    }
    fun newPage() {
        if (pageNo > 0) { footer(); doc.finishPage(page) }
        pageNo++
        page = doc.startPage(PdfDocument.PageInfo.Builder(W.toInt(), H.toInt(), pageNo).create())
        c = page.canvas
        y = M
    }
    /** Room for [h] more, on a new page if this one's full; [table]: one that goes on with the items. */
    fun need(h: Float, table: Boolean = false) {
        if (y + h <= H - 60f) return
        newPage()
        if (table) { tableHeader(c, y + 8f, paint(8f, MUTED, bold = true)); y += 30f } else y += 12f
    }
    /** Text cut with "…" where its room ends. */
    fun line(t: String, x: Float, at: Float, p: Paint, room: Float) =
        c.drawText(TextUtils.ellipsize(t, TextPaint(p), room, TextUtils.TruncateAt.END).toString(), x, at, p)
    /** A figure is never cut: it gets smaller until it fits its column. */
    fun figure(t: String, x: Float, at: Float, p: Paint, room: Float) {
        while (p.measureText(t) > room && p.textSize > 4f) p.textSize -= 0.25f
        c.drawText(t, x, at, p)
    }

    newPage()
    // Header band.
    c.drawRoundRect(RectF(M, y, W - M, y + 92f), 14f, 14f, Paint().apply { color = BRAND })
    c.drawText("STATEMENT", M + 20f, y + 28f, paint(9f, 0xCCFFFFFF.toInt(), bold = true))
    line(l.name, M + 20f, y + 60f, paint(26f, Color.WHITE, bold = true, face = head), W - 2 * M - 40f)
    line(group, M + 20f, y + 80f, paint(11f, 0xDDFFFFFF.toInt()), W - 2 * M - 190f)
    val right = paint(9f, 0xCCFFFFFF.toInt()).apply { textAlign = Paint.Align.RIGHT }
    c.drawText("Checksum", W - M - 20f, y + 28f, right)
    if (rows.isNotEmpty()) c.drawText("${dateFmt.format(Date(rows.first().date))} – ${dateFmt.format(Date(rows.last().date))}", W - M - 20f, y + 80f, right)
    y += 116f

    // Balance and the four parts of it.
    val owed = l.net > 0
    c.drawText(if (l.net == 0L && l.iOwe.isEmpty()) "All settled" else if (l.net == 0L) "${l.name} is even overall" else if (owed) "${l.name} is owed" else "${l.name} owes", M, y, paint(11f, MUTED))
    figure(money(kotlin.math.abs(l.net)), M, y + 34f, paint(30f, if (l.net == 0L) INK else if (owed) OWED else OWES, bold = true, face = head), W - 2 * M)
    val parts = listOf("Paid for expenses" to l.paid, "Share of expenses" to l.share, "Paid back" to l.sent, "Received back" to l.received)
    val colW = (W - 2 * M) / 4
    parts.forEachIndexed { i, (k, v) ->
        val x = M + i * colW
        c.drawRoundRect(RectF(x + 2f, y + 52f, x + colW - 4f, y + 98f), 10f, 10f, Paint().apply { color = TINT })
        c.drawText(k.uppercase(), x + 12f, y + 68f, paint(7f, MUTED, bold = true))
        figure(money(v), x + 12f, y + 88f, paint(12f, INK, bold = true), colW - 26f)
    }
    y += 124f

    // Who owes whom.
    fun pairBlock(title: String, list: List<uniffi.dac.PairBalance>, color: Int) {
        if (list.isEmpty()) return
        need(34f)
        c.drawText(title, M, y, paint(12f, INK, bold = true, face = head)); y += 16f
        list.forEach { p ->
            need(18f)
            line(p.name, M + 8f, y, paint(10f), W - 2 * M - 160f)
            c.drawText(money(p.amount), W - M, y, paint(10f, color, bold = true).apply { textAlign = Paint.Align.RIGHT })
            y += 18f
        }
        y += 8f
    }
    pairBlock("${l.name} owes", l.iOwe, OWES)
    pairBlock("Owed to ${l.name}", l.owedToMe, OWED)

    // Items.
    need(60f)
    c.drawText("Items", M, y + 6f, paint(12f, INK, bold = true, face = head)); y += 20f
    tableHeader(c, y, paint(8f, MUTED, bold = true)); y += 22f
    rows.forEachIndexed { i, r ->
        need(24f, table = true)
        if (i % 2 == 0) c.drawRect(RectF(M, y - 13f, W - M, y + 9f), Paint().apply { color = STRIPE })
        val p = paint(9f)
        c.drawText(dateFmt.format(Date(r.date)), M + 6f, y, paint(8f, MUTED))
        line(r.what.replace('\n', ' '), M + 72f, y, p, 168f)
        line(r.detail.replace('\n', ' '), M + 246f, y, paint(8f, MUTED), 82f)
        fun num() = paint(9f).apply { textAlign = Paint.Align.RIGHT }
        if (r.paid > 0) figure(money(r.paid), W - M - 128f, y, num(), 54f)
        if (r.share > 0) figure(money(r.share), W - M - 68f, y, num(), 54f)
        val net = r.paid - r.share
        figure((if (net > 0) "+" else "") + money(net), W - M - 6f, y, paint(9f, if (net >= 0) OWED else OWES, bold = true).apply { textAlign = Paint.Align.RIGHT }, 56f)
        y += 22f
    }
    need(40f)
    y += 6f
    c.drawLine(M, y, W - M, y, Paint().apply { color = LINE; strokeWidth = 1f }); y += 18f
    c.drawText("Balance", M + 6f, y, paint(10f, INK, bold = true))
    c.drawText((if (l.net > 0) "+" else "") + money(l.net), W - M - 6f, y, paint(11f, if (l.net >= 0) OWED else OWES, bold = true).apply { textAlign = Paint.Align.RIGHT })

    footer()
    doc.finishPage(page)
    val dir = File(ctx.cacheDir, "statements").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
    val safe = "${l.name}-$group".replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), "-").trim('-').cut(40)
    val file = File(dir, "$safe-statement.pdf")
    file.outputStream().use { doc.writeTo(it) }
    doc.close()
    return file
}

private fun tableHeader(c: Canvas, y: Float, p: Paint) {
    c.drawText("DATE", M + 6f, y, p)
    c.drawText("ITEM", M + 72f, y, p)
    c.drawText("DETAIL", M + 246f, y, p)
    val r = Paint(p).apply { textAlign = Paint.Align.RIGHT }
    c.drawText("PAID", W - M - 128f, y, r)
    c.drawText("SHARE", W - M - 68f, y, r)
    c.drawText("NET", W - M - 6f, y, r)
    c.drawLine(M, y + 8f, W - M, y + 8f, Paint().apply { color = LINE; strokeWidth = 1f })
}

// Print colours: fixed (a PDF has no theme), same hues as the app's owed/owes.
// the brand's own colours, whatever theme the phone is on: navy and emerald
private val INK = 0xFF0D2149.toInt()
private val MUTED = 0xFF56627A.toInt()
private val BRAND = 0xFF0D2149.toInt()
private val OWED = 0xFF00875A.toInt()
private val OWES = 0xFFD9344A.toInt()
private val TINT = 0xFFEAF6F0.toInt()
private val STRIPE = 0xFFF5F7F6.toInt()
private val LINE = 0xFFE2E8E5.toInt()
