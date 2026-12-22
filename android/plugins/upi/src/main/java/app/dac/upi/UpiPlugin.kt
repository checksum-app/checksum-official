package app.dac.upi

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.dac.plugin.DacPlugin
import app.dac.plugin.LocalPluginColors
import app.dac.plugin.PaymentAction
import app.dac.plugin.PaymentRequest
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * UPI payments: settle up through the UPI app already on the phone (Google Pay, PhonePe, Paytm,
 * BHIM, a bank's app). NPCI doesn't let UPI apps take a payment to a person that another app
 * started (UPI Consolidated Circular, 7.9), only to a registered business. So the person starts it
 * there: with the UPI ID copied here, or by scanning a QR code, which has the amount in it. UPI IDs
 * are kept on this phone, except the person's own if they choose to let their groups have it: then
 * the others needn't type it.
 */
object UpiPlugin : DacPlugin {
    override val id = "upi"
    override val name = "UPI payments"
    override val summary = "Settle up in your own UPI app: copy the UPI ID or use a QR code. Your PIN and bank details never touch Checksum."
    override val version = 2
    override val icon: ImageVector get() = UpiIcon
    override val highlights = listOf(
        "Copy a friend's UPI ID and open your UPI app in one tap",
        "Being paid? Show a QR code with the amount in it",
        "Paying from afar? Save that QR code and pick it in your UPI app",
        "Share your UPI ID with your groups if you like, so nobody has to type it",
    )

    override fun unavailableReason(context: Context): String? = null

    override suspend fun status(context: Context): String {
        val apps = upiApps(context)
        val mine = myVpa(context)
        return listOfNotNull(
            if (apps.isEmpty()) "No UPI app found on this phone: you can still be paid by QR" else "UPI apps here: " + apps.joinToString(", ") { it.name },
            if (mine == null) "Add your UPI ID below to be paid by QR" else null,
        ).joinToString("\n")
    }

    @Composable
    override fun Settings() {
        val context = LocalContext.current
        MyVpa(context)
    }

    /** Removed: sharing goes off with it, so adding it again some day doesn't start that by itself. */
    override fun switched(context: Context, on: Boolean) {
        if (on || !Shared.on(context)) return
        prefs(context).edit().putBoolean("share", false).apply()
        Shared.publish(context)
    }

    override val paymentActions: List<PaymentAction> = listOf(UpiPay)
}

private fun prefs(context: Context) = context.getSharedPreferences("upi", Context.MODE_PRIVATE)
private fun myVpa(context: Context) = prefs(context).getString("me", null)

/** What this person's groups get: their own UPI ID, once they've switched that on. */
private object Shared {
    private var state: MutableStateFlow<String?>? = null
    fun on(context: Context) = prefs(context).getBoolean("share", false)
    @Synchronized fun flow(context: Context) = state ?: MutableStateFlow(now(context)).also { state = it }
    private fun now(context: Context) = if (on(context)) myVpa(context) else null
    /** Passes on what's chosen now. Called once the ID is finished: half of one can look whole ("raj@ok"). */
    fun publish(context: Context) { flow(context).value = now(context) }
}

/** The UPI ID kept for the person being paid, in this group. */
private fun vpaOf(context: Context, r: PaymentRequest) = prefs(context).getString("in:${r.groupId}:${r.to}", null)

/**
 * The last one used for that name in any group. Only ever offered, never filled in: the Raj in
 * this group may not be the Raj in that one, and the money would go to the wrong person.
 */
private fun vpaElsewhere(context: Context, r: PaymentRequest) = prefs(context).getString("vpa:${r.to}", null)

private fun saveVpa(context: Context, r: PaymentRequest, vpa: String) {
    save(context, "in:${r.groupId}:${r.to}", vpa)
    if (vpa.isNotEmpty()) save(context, "vpa:${r.to}", vpa)
}

/** Keeps a UPI ID, or forgets it when the field was cleared (""). */
private fun save(context: Context, key: String, vpa: String) {
    prefs(context).edit().apply { if (vpa.isEmpty()) remove(key) else putString(key, vpa) }.apply()
}

private class UpiApp(val name: String, val pkg: String)

/** The UPI apps on the phone, by name. */
private fun upiApps(context: Context): List<UpiApp> = runCatching {
    val pm = context.packageManager
    pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("upi://pay")), 0)
        .map { UpiApp(it.loadLabel(pm).toString(), it.activityInfo.packageName) }.distinctBy { it.pkg }.sortedBy { it.name.lowercase() }
}.getOrDefault(emptyList())

private object UpiPay : PaymentAction {
    override val id = "upi-pay"

    override fun pays(request: PaymentRequest) = request.currency == "INR" && request.from == request.me && request.to != request.me

    override fun receiveLabel(currency: String) = if (currency == "INR") "Show QR code" else null

    override val sharesIn = "INR"
    override fun shared(context: Context) = Shared.flow(context)

    @Composable
    override fun Panel(request: PaymentRequest, onPaid: (note: String) -> Unit) {
        val c = LocalPluginColors.current
        val context = LocalContext.current
        val paid by rememberUpdatedState(onPaid)
        if (request.currency != "INR") {
            Hint("UPI works for groups kept in rupees.")
            return
        }
        val paying = request.from == request.me && request.to != request.me
        val receiving = request.to == request.me && request.from != request.me
        if (!paying && !receiving) {
            Hint("UPI is for when you're the one paying or being paid.")
            return
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.card).border(1.dp, c.line, RoundedCornerShape(24.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(c.brandTint), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.Icon(UpiIcon, null, tint = c.brand, modifier = Modifier.size(19.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(if (paying) "Pay with UPI" else "Get paid by UPI", style = MaterialTheme.typography.titleMedium, color = c.ink, fontWeight = FontWeight.Bold)
                    Text(
                        if (paying) "You pay ${request.to} in your own UPI app, then record it here" else "${request.from} scans this in their UPI app",
                        style = MaterialTheme.typography.bodySmall, color = c.muted,
                    )
                }
            }
            if (paying) PayPart(request, context) { paid(it) } else ReceivePart(request, context) { paid(it) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PayPart(r: PaymentRequest, context: Context, onPaid: (String) -> Unit) {
    val c = LocalPluginColors.current
    // their own word on it comes before what was typed here once
    val shared = r.sharedId?.let(::vpaFrom)
    // what the field holds now: null while it isn't a UPI ID, so Pay never uses an older one
    var vpa by remember(r.to, shared) { mutableStateOf(shared ?: vpaOf(context, r)) }
    var filled by remember(r.to) { mutableStateOf(0) }   // bumped when the offered one is taken
    // Asked once they've been given the means to pay; no UPI app tells Checksum how it went. (Saved:
    // Android may close this app while the other is in front. About the payment they set out to make:
    // with someone else picked, or another amount typed, a Yes would record that one instead.)
    var ask by rememberSaveable(r.to, r.amount) { mutableStateOf(false) }
    var said by remember(r.to, r.amount) { mutableStateOf<String?>(null) }
    key(r.to, shared, filled) {
        VpaField("${r.to}'s UPI ID", shared ?: vpaOf(context, r) ?: "") { v ->
            vpa = v?.takeIf { it.isNotEmpty() }
            // (typed over a shared one: for this payment only)
            if (shared == null) v?.let { saveVpa(context, r, it) }
        }
    }
    if (shared != null) {
        if (vpa == shared) Text("${r.to} shared this with the group.", style = MaterialTheme.typography.bodySmall, color = c.muted)
        else QuietButton("Use the one ${r.to} shared", Modifier.fillMaxWidth()) { vpa = shared; filled++ }
    }
    val elsewhere = remember(r.to) { vpaElsewhere(context, r) }
    if (shared == null && vpa == null && elsewhere == null) {
        Text("If ${r.to} shares theirs in Checksum, it fills in by itself.", style = MaterialTheme.typography.bodySmall, color = c.muted)
    }
    if (shared == null && vpa == null && elsewhere != null) {
        QuietButton("Use $elsewhere", Modifier.fillMaxWidth()) { saveVpa(context, r, elsewhere); vpa = elsewhere; filled++ }
        Text("Last used for someone called ${r.to}. Check it's the same person.", style = MaterialTheme.typography.bodySmall, color = c.muted)
    }
    val amount = r.amount?.takeIf { it > 0 }
    val payee = vpa
    if (amount == null || payee == null) {
        PrimaryButton(if (amount == null) "Enter the amount first" else "Enter their UPI ID first", false) {}
        return
    }
    val apps = remember { upiApps(context) }
    fun copy() {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("UPI ID", payee))
        ask = true
        said = "$payee copied. Paste it in your UPI app and pay ${shown(amount)}."
    }
    if (apps.isEmpty()) PrimaryButton("Copy UPI ID", true) { copy() }
    else {
        Text("Copy the UPI ID and open", style = MaterialTheme.typography.titleSmall, color = c.ink)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            apps.forEach { app ->
                Chip(app.name, filled = true) {
                    copy()
                    runCatching { context.startActivity(context.packageManager.getLaunchIntentForPackage(app.pkg)!!) }
                        .onFailure { said = "$payee copied. ${app.name} didn't open: open it yourself and paste the ID." }
                }
            }
            Chip("Just copy", filled = false) { copy() }
        }
    }
    SaveQr(payLink(payee, amount), "${shown(amount)} to $payee") { ok ->
        if (ok) ask = true
        said = if (ok) "QR code saved to your photos. In your UPI app, open the scanner and pick it from the gallery."
        else "Couldn't save the QR code. Is the phone's storage full?"
    }
    said?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.muted) }
    AnimatedVisibility(ask) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Did the ${shown(amount)} go through?", style = MaterialTheme.typography.bodyMedium, color = c.ink)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton("Yes, record it", true, Modifier.weight(1f)) { onPaid("UPI") }
                QuietButton("No", Modifier.weight(1f)) { ask = false; said = "Nothing was recorded." }
            }
        }
    }
}

/**
 * Saves the payment's QR code as a picture, for a UPI app's scanner to pick from the gallery: the
 * payer can't scan their own screen. From Android 10 it goes straight into the photos; before that
 * an app needs a permission for them, so the person picks the place.
 */
@Composable
private fun SaveQr(link: String, caption: String, onDone: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val done by rememberUpdatedState(onDone)
    fun write(to: () -> Uri?) {
        scope.launch { done(withContext(Dispatchers.IO) { runCatching { writePicture(context, to()!!, qrPicture(link, caption)) }.isSuccess }) }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri -> if (uri != null) write { uri } }
    QuietButton("Save QR code", Modifier.fillMaxWidth()) {
        val name = "checksum-upi-${System.currentTimeMillis()}.png"
        if (Build.VERSION.SDK_INT >= 29) write {
            context.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Checksum")
                },
            )
        } else runCatching { pick.launch(name) }.onFailure { done(false) }
    }
}

/** Writes [picture] to [uri]; one that can't be finished is taken away again. */
private fun writePicture(context: Context, uri: Uri, picture: Bitmap) {
    try {
        context.contentResolver.openOutputStream(uri)!!.use { check(picture.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } catch (e: Exception) {
        runCatching { context.contentResolver.delete(uri, null, null) }
        throw e
    }
}

/** The QR code on white, with the amount and the UPI ID under it, so it can be told apart in the gallery. */
private fun qrPicture(link: String, caption: String): Bitmap {
    val qr = qrBitmap(link, 840)
    val picture = Bitmap.createBitmap(1080, 1200, Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0E1A33.toInt(); textAlign = Paint.Align.CENTER; textSize = 48f }
    // (a long ID shrinks to fit)
    paint.textSize *= minOf(1f, 960f / paint.measureText(caption))
    Canvas(picture).apply {
        drawColor(0xFFFFFFFF.toInt())
        drawBitmap(qr, (picture.width - qr.width) / 2f, 120f, null)
        drawText(caption, picture.width / 2f, 1080f, paint)
    }
    return picture
}

@Composable
private fun ReceivePart(r: PaymentRequest, context: Context, onPaid: (String) -> Unit) {
    val c = LocalPluginColors.current
    var current by remember { mutableStateOf(myVpa(context)) }
    MyVpa(context) { current = it }
    val mine = current ?: return
    val link = payLink(mine, r.amount)
    val qr = remember(link) { qrBitmap(link, 720) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.clip(RoundedCornerShape(18.dp)).background(Color.White).padding(14.dp)) {
            Image(qr.asImageBitmap(), "UPI QR code", Modifier.size(210.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(
            r.amount?.takeIf { it > 0 }?.let { "${shown(it)} to $mine" } ?: "$mine · they type the amount",
            style = MaterialTheme.typography.labelLarge, color = c.muted,
        )
    }
    val known = (r.amount ?: 0L) > 0
    PrimaryButton(if (known) "I've received it" else "Enter the amount to record it", known) { onPaid("UPI") }
}

/** The person's own UPI ID, and whether their groups get it. [onChange]: the ID in the field, null while there's none. */
@Composable
private fun MyVpa(context: Context, onChange: (String?) -> Unit = {}) {
    val c = LocalPluginColors.current
    var mine by remember { mutableStateOf(myVpa(context)) }
    var share by remember { mutableStateOf(Shared.on(context)) }
    // (an ID changed here goes to the groups on leaving, when it's finished)
    DisposableEffect(Unit) { onDispose { Shared.publish(context) } }
    VpaField("Your UPI ID", mine ?: "") { v ->
        mine = v?.takeIf { it.isNotEmpty() }
        v?.let { save(context, "me", it) }
        onChange(mine)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Share it with my groups", style = MaterialTheme.typography.titleSmall, color = c.ink)
            Text(
                if (mine == null) "Add your UPI ID first."
                else "Everyone in your rupee groups can pay you without typing it. Turn this off to take it back.",
                style = MaterialTheme.typography.bodySmall, color = c.muted,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            share && mine != null,
            { on -> share = on; prefs(context).edit().putBoolean("share", on).apply(); Shared.publish(context) },
            enabled = mine != null,
            colors = SwitchDefaults.colors(checkedTrackColor = c.brandFill, checkedThumbColor = c.onBrand, uncheckedTrackColor = c.cardAlt, uncheckedThumbColor = c.muted, uncheckedBorderColor = c.muted),
        )
    }
}

/**
 * A UPI ID field. After every edit [onChange] gets the ID in it (typed, or pasted as a whole UPI
 * link), "" when it was cleared, or null while it's neither.
 */
@Composable
private fun VpaField(label: String, initial: String, onChange: (String?) -> Unit) {
    val c = LocalPluginColors.current
    var text by remember { mutableStateOf(initial) }
    val vpa = vpaFrom(text)
    OutlinedTextField(
        text,
        // (room for a whole shop link: one cut short could end inside its ID and still read as one)
        { t -> text = t.take(2_000); onChange(if (text.isBlank()) "" else vpaFrom(text)) },
        label = { Text(label) },
        placeholder = { Text("name@bank") },
        singleLine = true,
        isError = text.isNotBlank() && vpa == null,
        supportingText = if (text.isNotBlank() && vpa == null) ({ Text("A UPI ID looks like name@bank") }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = c.brand, focusedLabelColor = c.brand, cursorColor = c.brand,
            unfocusedBorderColor = c.line, focusedTextColor = c.ink, unfocusedTextColor = c.ink, unfocusedLabelColor = c.muted,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun PrimaryButton(text: String, enabled: Boolean, modifier: Modifier = Modifier.fillMaxWidth(), onClick: () -> Unit) {
    val c = LocalPluginColors.current
    Box(
        modifier.clip(RoundedCornerShape(16.dp)).background(if (enabled) c.brandFill else c.line)
            .clickable(enabled = enabled, onClick = onClick).padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.titleSmall, color = if (enabled) c.onBrand else c.muted, fontWeight = FontWeight.Bold) }
}

@Composable
private fun QuietButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = LocalPluginColors.current
    Box(
        modifier.clip(RoundedCornerShape(16.dp)).border(1.dp, c.line, RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.titleSmall, color = c.ink) }
}

@Composable
private fun Chip(text: String, filled: Boolean, onClick: () -> Unit) {
    val c = LocalPluginColors.current
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier.heightIn(min = 48.dp).clip(shape).background(if (filled) c.brandFill else Color.Transparent)
            .then(if (filled) Modifier else Modifier.border(1.dp, c.line, shape)).clickable(onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.titleSmall, color = if (filled) c.onBrand else c.ink, fontWeight = FontWeight.Bold) }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = LocalPluginColors.current.muted, modifier = Modifier.padding(horizontal = 4.dp))
}

/** For people: "₹5,818.32", grouped the Indian way. */
private fun shown(paise: Long): String =
    "₹" + java.text.NumberFormat.getNumberInstance(java.util.Locale("en", "IN")).apply { minimumFractionDigits = 2; maximumFractionDigits = 2 }.format(paise / 100.0)

private fun qrBitmap(text: String, size: Int): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 0))
    val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xFF0E1A33.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)
}

/** Two arrows passing each other: money going across. */
private val UpiIcon: ImageVector by lazy {
    ImageVector.Builder("Upi", 24.dp, 24.dp, 24f, 24f).addPath(
        addPathNodes("M16,17.01V10h-2v7.01h-3L15,21l4,-3.99h-3zM9,3L5,6.99h3V14h2V6.99h3L9,3z"),
        fill = SolidColor(Color.Black),
    ).build()
}
