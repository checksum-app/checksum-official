package app.dac.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dac.plugin.ExpenseDraft
import app.dac.plugin.ExpenseSource
import kotlin.math.abs

/*
 * Where plugins meet the Add expense screen: their actions in the top bar, the "reading…"
 * card while one works, and the check of what it filled in. The screen itself stays the
 * review: whatever a plugin proposes lands in the ordinary fields, to be checked and saved
 * like anything typed.
 */

/** The plugins' ways to start an expense, as compact pills for the top bar's right corner. */
@Composable
fun SourceActionsBar(sources: List<Pair<ExpenseSource, () -> Unit>>, busy: Boolean, onCancel: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(end = 12.dp)) {
        sources.forEach { (s, launch) ->
            // while one reads, the pill turns into its way out
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(if (busy) CardAlt else BrandTint)
                    .border(1.dp, if (busy) Line else Color.Transparent, RoundedCornerShape(50))
                    .bouncyClick(onClick = if (busy) onCancel else launch)
                    .padding(start = 11.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(16.dp), color = Brand, strokeWidth = 2.dp)
                else Icon(s.icon, null, tint = Brand, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(7.dp))
                Text(if (busy) "Cancel" else s.label, style = MaterialTheme.typography.labelLarge, color = if (busy) Ink else Brand, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * Whether a scan's price is the bill's printed total rather than its items: they were read but
 * don't come to the total (more than a rupee apart, and not because a line was missed, which
 * a "Not read clearly" line already covers). A misread item is likelier than a misread total.
 */
fun usesPrintedTotal(draft: ExpenseDraft): Boolean =
    (draft.total ?: 0L) in 1..MaxAmount && draft.lines.size >= 2 && draft.unread == 0L && abs(draft.total!! - draft.computed) > 100

/**
 * What a source filled in, checked the way the bill checks itself: the lines, what was added
 * and taken off, what that adds up to, and what the bill says. When the last two agree the
 * reading is right; when they don't, the gap and the notes say where to look.
 */
@Composable
fun ReceiptCheck(
    draft: ExpenseDraft,
    photos: List<String>,
    keepPhoto: Boolean,
    onKeepPhoto: (Boolean) -> Unit,
    onScanAgain: (() -> Unit)?,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    // a gap filled with a "Not read clearly" line adds up, but isn't a match: it needs a look
    val matches = draft.total != null && abs(draft.total!! - draft.computed) <= 100 && draft.unread == 0L
    val noTotal = draft.total == null
    val accent = when {
        matches -> Owed
        noTotal -> Brand
        else -> Warn
    }
    val tint = when {
        matches -> OwedTint
        noTotal -> BrandTint
        else -> WarnTint
    }
    // the badge settles in once, so a good match feels like a click into place
    val pop = remember { Animatable(0.4f) }
    LaunchedEffect(Unit) { pop.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow)) }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(PanelCorner)).background(Card).border(1.dp, Line, RoundedCornerShape(PanelCorner))
            .padding(start = 16.dp, top = 14.dp, end = 8.dp, bottom = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).scale(pop.value).clip(CircleShape).background(tint), contentAlignment = Alignment.Center) {
                Icon(
                    when { matches -> Icons.Default.Check; noTotal -> Icons.Default.Info; else -> Icons.Default.Warning },
                    null, tint = accent, modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when { matches -> "Matches the bill"; noTotal -> "Filled from the bill"; else -> "Check before saving" },
                    style = MaterialTheme.typography.titleMedium, color = Ink, fontWeight = FontWeight.Bold,
                )
                val count = draft.lines.size
                Text(
                    listOfNotNull(
                        draft.title,
                        if (count > 0) "$count ${if (count == 1) "item" else "items"}" else null,
                    ).joinToString(" · ").ifEmpty { "Check the lines below" },
                    style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) { Icon(Icons.Default.Close, "Dismiss", tint = Muted, modifier = Modifier.size(18.dp)) }
        }

        // the bill's own arithmetic, laid out like the foot of a receipt
        Column(
            Modifier.padding(top = 12.dp, end = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CardAlt)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val items = draft.lines.sumOf { it.amount } - draft.unread
            SumRow("Items read", rupees(items))
            if (draft.unread > 0) SumRow("Not read clearly", "+ ${rupees(draft.unread)}", mark = Warn, gap = "check")
            if (draft.tax > 0) SumRow("Tax and charges", "+ ${rupees(draft.tax)}")
            if (draft.discount > 0) SumRow("Discount and round-off", "− ${rupees(draft.discount)}")
            DashedRule()
            SumRow("Adds up to", rupees(draft.computed), strong = true)
            when {
                draft.total == null -> SumRow("Bill says", "no total printed", muted = true)
                matches || draft.unread > 0 -> SumRow("Bill says", rupees(draft.total!!), mark = accent, strong = true)
                else -> SumRow("Bill says", rupees(draft.total!!), mark = accent, strong = true, gap = rupees(abs(draft.total!! - draft.computed)) + " apart")
            }
        }

        // (said first: it's what the price on the screen is)
        val notes = if (usesPrintedTotal(draft)) listOf("The price is the bill's total. The items read are under Subitems, to fix and split by item.") + draft.notes else draft.notes
        if (notes.isNotEmpty()) {
            Column(Modifier.padding(top = 12.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                notes.forEach { n ->
                    Row(verticalAlignment = Alignment.Top) {
                        Box(Modifier.padding(top = 6.dp).size(6.dp).clip(CircleShape).background(accent))
                        Spacer(Modifier.width(10.dp))
                        Text(n, style = MaterialTheme.typography.bodyMedium, color = Ink)
                    }
                }
            }
        }
        if (photos.isNotEmpty()) {
            // the bill itself, to compare with, and whether it stays with the expense (several pages
            // go above the words: beside them they left no room to read)
            val several = photos.size > 1
            if (several) Box(Modifier.padding(top = 14.dp)) { PhotoStrip(photos, height = 96) }
            Row(Modifier.padding(top = if (several) 10.dp else 14.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!several) {
                    PhotoStrip(photos, height = 72)
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    val shared by (androidx.compose.ui.platform.LocalContext.current.applicationContext as app.dac.DacApp).sharePhotos.collectAsState()
                    Text(if (several) "Keep the photos" else "Keep the photo", style = MaterialTheme.typography.titleSmall, color = Ink)
                    Text(
                        when {
                            !keepPhoto -> "Not kept"
                            shared -> "Saved with the expense, shared with the group"
                            else -> "Saved with the expense, on this phone"
                        },
                        style = MaterialTheme.typography.bodySmall, color = Muted,
                    )
                }
                androidx.compose.material3.Switch(
                    keepPhoto, onKeepPhoto,
                    colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = BrandFill, checkedThumbColor = OnBrand, uncheckedThumbColor = Muted, uncheckedTrackColor = CardAlt, uncheckedBorderColor = Muted),
                )
            }
        }
        Row(Modifier.padding(top = 14.dp, end = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (onScanAgain != null) {
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(BrandTint).bouncyClick(onClick = onScanAgain).padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Refresh, null, tint = Brand, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New scan", style = MaterialTheme.typography.labelLarge, color = Brand, fontWeight = FontWeight.SemiBold)
                }
            }
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).border(1.dp, Line, RoundedCornerShape(16.dp)).bouncyClick(onClick = onClear).padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Close, null, tint = Muted, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                Text("Clear scan", style = MaterialTheme.typography.labelLarge, color = Ink, fontWeight = FontWeight.SemiBold)
            }
        }
        Text(
            (if (draft.engine.contains("Checksum")) "Read by Checksum Reader on this phone" else "Read on this phone") + ". Nothing was uploaded.",
            style = MaterialTheme.typography.labelSmall, color = Faint, modifier = Modifier.padding(top = 12.dp, end = 8.dp),
        )
    }
}

@Composable
private fun SumRow(label: String, value: String, strong: Boolean = false, muted: Boolean = false, mark: Color? = null, gap: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // two long amounts don't fit beside the label: the difference goes under it
        val under = gap != null && gap.length + value.length > 24
        Column(Modifier.weight(1f)) {
            Text(
                label, style = if (strong) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                color = if (strong) Ink else Muted,
            )
            if (gap != null && under) Text(gap, style = MaterialTheme.typography.labelMedium, color = mark ?: Warn, maxLines = 1)
        }
        if (gap != null && !under) {
            Text(gap, style = MaterialTheme.typography.labelMedium, color = mark ?: Warn, maxLines = 1, modifier = Modifier.padding(end = 8.dp))
        }
        Text(
            value, maxLines = 1, style = if (strong) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
            color = if (muted) Muted else Ink, fontWeight = if (strong) FontWeight.Bold else FontWeight.Normal,
        )
        if (mark != null) {
            Spacer(Modifier.width(8.dp))
            Box(Modifier.size(18.dp).clip(CircleShape).background(mark), contentAlignment = Alignment.Center) {
                Icon(if (gap == null) Icons.Default.Check else Icons.Default.Close, null, tint = Card, modifier = Modifier.size(12.dp))
            }
        }
    }
}

/** A torn-paper style dashed rule between the parts of the sum and its result. */
@Composable
private fun DashedRule() {
    val c = Line
    Canvas(Modifier.fillMaxWidth().height(9.dp)) {
        val y = size.height / 2
        drawLine(c, Offset(0f, y), Offset(size.width, y), 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))
    }
}
