package app.dac.ui

import androidx.compose.material.icons.outlined.Info
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * What a scan is for and how to get the other person's QR on screen. Every scanner in the
 * app opens through one of these, so nobody points a camera without knowing at what.
 */
data class ScanHelp(
    /** "Join a group", "Add Bala"... */
    val title: String,
    /** One line: why you're scanning. */
    val purpose: String,
    /** Who has the QR. */
    val who: String,
    /** Where they find it, as taps: "Checksum → the group → Invite". */
    val path: String,
)

val InviteScan = ScanHelp(
    "Join a group",
    "Scanning their invite adds this phone to their group.",
    "Anyone already in the group",
    "On their phone: open the group → Invite. A QR code appears.",
)

fun memberCardScan(group: String) = ScanHelp(
    "Add someone to $group",
    "Their code proves it's their phone, so you can add them without waiting for a sync.",
    "The person joining",
    "On their phone: after they've joined with your invite, the group shows \"Almost in\" with a QR code. (Home → the group)",
)

val SyncCodeScan = ScanHelp(
    "Connect two phones",
    "For when both phones are on the same Wi-Fi but can't find each other. They'll sync straight away.",
    "The other phone",
    "On their phone: Home → Sync → Connect with a QR code. A QR code appears.",
)

val UpdatesScan = ScanHelp(
    "Receive updates",
    "Brings their latest expenses onto this phone without Wi-Fi or Bluetooth. Keep both phones steady; it may take a few frames.",
    "Someone in the group",
    "On their phone: open the group → Send → Show as QR code. Big groups flip through frames: keep pointing until it's done.",
)

/** The guide, then the camera. */
@Composable
fun ScanGuideDialog(help: ScanHelp, onScan: () -> Unit, close: () -> Unit) {
    DacDialog(
        onDismissRequest = close,
        containerColor = Card,
        title = { Text(help.title, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                ScanArt()
                Text(help.purpose, style = MaterialTheme.typography.bodyMedium, color = Muted)
                Step(1, "Ask: ${help.who.replaceFirstChar { it.lowercase() }}", help.path)
                Step(2, "Point your camera at their QR", "Hold about a hand's length away; it scans by itself.")
            }
        },
        confirmButton = { BigButton("Open camera", Modifier.width(170.dp)) { close(); onScan() } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel", color = Muted) } },
    )
}

/** The same directions, for the phone that shows a QR: what the other person should do. */
@Composable
fun ShowQrHint(text: String) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(BrandTint).padding(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Info, "Information", tint = Brand, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = Ink)
    }
}

@Composable
private fun Step(n: Int, title: String, body: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(26.dp).clip(CircleShape).background(BrandFill), contentAlignment = Alignment.Center) {
            Text("$n", style = MaterialTheme.typography.labelLarge, color = OnBrand, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Ink)
            Text(body, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

/** A phone outline with a QR on it and a scan line sweeping over. */
@Composable
private fun ScanArt() {
    val t by rememberInfiniteTransition(label = "scan").animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Reverse), label = "t")
    val ink = Ink
    val brand = Brand
    Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(width = 80.dp, height = 120.dp)) {
            val stroke = 3.dp.toPx()
            drawRoundRect(ink, Offset.Zero, size, CornerRadius(14.dp.toPx()), style = Stroke(stroke))
            // a little QR: three finder squares and some dots
            val q = size.width * 0.62f
            val o = Offset((size.width - q) / 2, (size.height - q) / 2)
            val f = q * 0.3f
            for (c in listOf(Offset(0f, 0f), Offset(q - f, 0f), Offset(0f, q - f))) {
                drawRect(ink, o + c, Size(f, f), style = Stroke(stroke * 0.8f))
            }
            for (i in 0 until 9) {
                val x = (i * 37 % 5) / 5f
                val y = (i * 53 % 5) / 5f
                drawRect(ink, o + Offset(q * (0.4f + x * 0.55f), q * (0.4f + y * 0.55f)), Size(q * 0.08f, q * 0.08f))
            }
            val y = o.y + q * t
            drawLine(brand, Offset(o.x - 6.dp.toPx(), y), Offset(o.x + q + 6.dp.toPx(), y), 3.dp.toPx())
        }
    }
}
