package app.dac.ui

import app.dac.plugin.PaymentRequest
import app.dac.SoundManager.Sfx
import app.dac.plugin.cut
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.AnimatedContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import uniffi.dac.Activity
import uniffi.dac.ActivityKind
import uniffi.dac.formatAmount
import uniffi.dac.parseAmount

/** Longest note a payment takes (NOTE_MAX in the protocol). */
private const val NoteMax = 200

/**
 * What was typed, then what a payment plugin says ("UPI · ref 4021…"), in no more than a note
 * can hold. The money has moved by now, so a long note gives way rather than stop the record.
 */
fun paidNote(typed: String, ref: String): String {
    val end = ref.trim().cut(NoteMax / 2)
    val start = typed.trim().cut(NoteMax - end.length - 3).trim()
    return listOf(start, end).filter { it.isNotEmpty() }.joinToString(" · ")
}

/**
 * This payment as somebody already recorded it today, if they did: either of the two may, so the
 * second to get to it is about to count the money twice.
 */
fun recordedToday(activity: List<Activity>, from: String, to: String, amount: Long): Activity? = activity.firstOrNull {
    it.kind == ActivityKind.PAYMENT && !it.voided && it.total == amount && localDay(it.createdMs) == PhoneClock.today &&
        it.paidBy.firstOrNull()?.name == from && it.owedBy.firstOrNull()?.name == to
}

/** Record a payment (settle up), or edit one: an edit keeps who paid whom, only amount/note change. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PaymentScreen(gid: String, obj: String?, from0: String?, to0: String?, amount0: Long?, done: () -> Unit) {
    val repo = rememberRepo()
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val sounds = rememberSounds()
    val celebrate = LocalCelebrate.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    var names by remember { mutableStateOf<List<String>>(emptyList()) }
    var me by remember { mutableStateOf("") }
    // (saved: Android may close the app while a UPI app is in front, and coming back has to find
    // the payment that was being made)
    var from by rememberSaveable { mutableStateOf(from0 ?: "") }
    var to by rememberSaveable { mutableStateOf(to0 ?: "") }
    var amountText by rememberSaveable { mutableStateOf(amount0?.let { formatAmount(it).replace(",", "") } ?: "") }
    var note by rememberSaveable { mutableStateOf("") }
    var loaded by rememberSaveable { mutableStateOf(false) }   // an edited payment's own figures are in the fields
    // the amount and note it opened with: leaving with others typed asks first
    var opened by rememberSaveable { mutableStateOf("$amountText\n") }
    var leaving by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var again by remember { mutableStateOf<Activity?>(null) }   // the same payment, recorded already
    var groupName by remember { mutableStateOf("") }
    var creator by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf("") }   // (until the group's is known)
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as app.dac.DacApp
    val pluginsOn by app.plugins.on.collectAsState()
    val payActions = remember(pluginsOn) { app.plugins.paymentActions(pluginsOn) }

    var slots by remember { mutableStateOf(emptyMap<String, Int>()) }
    var ghosts by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(gid, obj) {
        // (a group gone since, deleted or left, leaves the screen empty rather than crashing)
        val d = runCatching { repo.read { it.detail(gid) } }.getOrNull() ?: return@LaunchedEffect
        slots = peopleSlots(d)
        ghosts = ghostsOf(d)
        Money.active = d.summary.currency
        names = d.members.map { it.name }
        groupName = d.summary.name
        creator = d.creatorName
        currency = d.summary.currency
        me = d.summary.myName
        if (from.isEmpty()) from = d.summary.myName
        val a = obj?.takeIf { !loaded }?.let { o -> d.activity.firstOrNull { it.obj == o } } ?: return@LaunchedEffect
        loaded = true
        from = a.paidBy.first().name
        to = a.owedBy.first().name
        amountText = formatAmount(a.total).replace(",", "")
        note = a.note ?: ""
        opened = "$amountText\n$note"
    }
    val amount = parseAmount(amountText)
    val editing = obj != null
    val label = { n: String -> if (n == me) "You" else n }
    // Whether the ledger would take it from this phone: a payment only from either of the two
    // (or whoever acts for them), asked as they're picked rather than refused on Save.
    val v = repoVersion()
    val allowed by produceState<Boolean?>(null, gid, obj, from, to, v) {
        value = if (from.isEmpty() || to.isEmpty() || from == to) null
        else repo.readOrNull { if (obj == null) it.canPay(gid, from, to) else it.canChange(gid, obj) }
    }
    var padOpen by remember { mutableStateOf(false) }   // the pad waits for a tap on the amount
    val focus = LocalFocusManager.current
    // (the keyboard goes first: it would cover the pad)
    fun openPad() { keyboard?.hide(); focus.clearFocus(); haptics.tap(); padOpen = true }
    val touched = "$amountText\n$note" != opened
    /** Out without saving; what's been typed isn't thrown away without asking. */
    fun close() { if (!saving) { if (touched) { keyboard?.hide(); leaving = true } else done() } }
    BackHandler(enabled = touched || saving) { close() }

    // where people here let themselves be paid (read again when a sync brings one in)
    val payIds by produceState(emptyMap<String, String>(), gid, v) {
        value = repo.readOrNull { l -> l.payIds(gid).associate { it.name to it.id } } ?: value
    }
    // what the payment plugins are asked about, once it's known that this phone can record it
    val request = if (!editing && allowed == true && currency.isNotEmpty() && from.isNotEmpty() && to.isNotEmpty() && from != to)
        PaymentRequest(from, to, me, amount, currency, groupName, gid, payIds[to]) else null
    val payHere = request != null && payActions.any { it.pays(request) }

    /** Records it; [withNote] is what's typed, with what a plugin says ("UPI"). */
    fun save(withNote: String) {
        val amt = amount ?: return
        if (saving || from.isEmpty() || to.isEmpty() || from == to || allowed != true) return
        val n = withNote.trim().ifEmpty { null }
        saving = true
        scope.launch {
            repo.write { if (obj == null) it.addPayment(gid, from, to, amt, n) else it.editPayment(gid, obj, amt, n) }
                .onSuccess { keyboard?.hide(); celebrate(   // the celebration's tick carries the haptic
                        Celebration(
                            if (obj == null) "Payment recorded" else "Changes saved",
                            amt,
                            detail = listOfNotNull("${label(from)} paid ${if (to == me) "you" else to}", n).joinToString(" · "),
                            // a new payment is money changing hands: it gets the fuller "settled" sound
                            sound = if (obj == null) Sfx.Settled else Sfx.Saved,
                        ),
                    ); done() }
                .onFailure { haptics.reject(); saving = false; snack.showSnackbar(it.message ?: "Couldn't save") }
        }
    }

    /** Saves what was typed in; the same payment twice in a day is asked about first. */
    fun saveTyped() {
        val amt = amount ?: return
        if (editing) return save(note)
        scope.launch {
            val same = repo.readOrNull { it.detail(gid) }?.let { recordedToday(it.activity, from, to, amt) }
            if (same == null) save(note) else { keyboard?.hide(); haptics.reject(); again = same }
        }
    }

    CompositionLocalProvider(LocalPeople provides slots, LocalGhosts provides ghosts) {
        Scaffold(
            containerColor = Page,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Page),
                    title = {
                        Text(
                            if (editing) "Edit payment" else if (me.isEmpty() || from == me) "Record a payment" else "Record $from's payment",
                            style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = { IconButton(onClick = { haptics.tap(); close() }) { Icon(Icons.Default.Close, "Cancel") } },
                )
            },
            snackbarHost = { DacSnackbarHost(snack) },
            bottomBar = {
                AnimatedContent(
                    padOpen,
                    transitionSpec = {
                        (slideInVertically(spring(dampingRatio = 0.82f, stiffness = 420f)) { it } + fadeIn()) togetherWith
                            (slideOutVertically(tween(200)) { it } + fadeOut(tween(150)))
                    },
                    label = "pad",
                ) { open ->
                if (open) {
                    CalculatorPad("Amount", amountText, onValue = { amountText = it }, onDone = { padOpen = false })
                } else
                Column(Modifier.background(Page).padding(16.dp).navigationBarsPadding().imePadding()) {
                    // Paying is the main thing where it can be done from here, so this mustn't look like it
                    if (payHere && amount != null && !saving) GhostButton("Already paid? Record ${rupees(amount)}") { saveTyped() }
                    else BigButton(
                        if (allowed == false) {
                            // (said on the button it would have been refused at)
                            if (from == me || to == me) "You can't record payments here any more"
                            else "Only ${from} or ${to} can record this".takeIf { it.length <= 44 } ?: "Only the two of them can record this"
                        } else if (amount != null && from.isNotEmpty() && to.isNotEmpty()) {
                            // (never "You paid…": it was taken for the button that pays)
                            if (editing) "Save · ${rupees(amount)}" else "Record ${rupees(amount)} as paid"
                        } else if (amount == null) (if (amountText.isBlank()) "Enter the amount" else "That amount is too large") else if (to.isEmpty()) "Choose who received it" else "Save",
                        enabled = amount != null && from.isNotEmpty() && to.isNotEmpty() && from != to && allowed == true,
                        busy = saving,
                        color = Owed,
                    ) { saveTyped() }
                }
                }
            },
        ) { pad ->
            Column(
                Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Plugins that move the money (UPI). They wait until it's known that the payment can be
                // recorded. Where it's known who pays whom, they come before the people: a QR code
                // someone is waiting to scan was below the fold.
                val plugins = @Composable {
                    if (request != null) payActions.forEach { act ->
                        androidx.compose.runtime.key(act.id) {
                            PluginTheme {
                                act.Panel(request) { ref ->
                                    // in the field too: if it can't be saved, it's still there to save again
                                    if (!note.endsWith(ref)) note = paidNote(note, ref)
                                    // (the other person may have recorded it already, from their side)
                                    saveTyped()
                                }
                            }
                        }
                    }
                }
                val known = !from0.isNullOrEmpty() && !to0.isNullOrEmpty()
                AmountHero(amount, editing = padOpen, label = "Amount", onTap = { openPad() }, tooMuch = amountText.isNotBlank())
                if (known) plugins()
                Panel {
                    Text("Who paid", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    PeopleRow(names, from) { n ->
                        PersonTile(n, label(n), from == n, Gold) { if (!editing) { haptics.tick(); from = n; if (to == n) to = "" } }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("Who received it", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    PeopleRow(names.filter { it != from }, to) { n ->
                        PersonTile(n, label(n), to == n, Owed) { if (!editing) { haptics.tick(); to = n } }
                    }
                }
                if (!known) plugins()
                Panel {
                    OutlinedTextField(
                        note, { note = it.cut(NoteMax) },
                        label = { Text("Note (UPI, cash…)") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge,
                        colors = dacFieldColors(),
                        modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) padOpen = false },
                    )
                }
                // (not under a plugin's own way of being paid, a QR code to scan: there money does move)
                if (request != null && !payHere && (to != me || payActions.isEmpty())) Text(
                    (if (from == me) "This records a payment you've already made. No money moves."
                    else "This records a payment $from has already made, on their behalf. No money moves.") +
                        if (from == me && currency == "INR" && payActions.isEmpty()) " To pay from here, add UPI payments in Settings, Plugin store." else "",
                    style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(horizontal = 4.dp),
                )
                if (from.isNotEmpty() && to.isNotEmpty()) {
                    val other = if (from == me) to else from
                    Text(
                        if (allowed == false && (from == me || to == me)) "You can't add to this group any more. Once it's paid, ${if (other in ghosts) creator else other} can record it."
                        else "Only ${if (from == me) "you" else from} or ${if (to == me) "you" else to} can record or change this payment" +
                            if (from in ghosts || to in ghosts) " (the admin does it for people without the app)." else ".",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (allowed == false) Owes else Muted,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
        again?.let { a ->
            DacDialog(
                onDismissRequest = { again = null },
                containerColor = Card,
                title = { Text("Already recorded today", style = MaterialTheme.typography.titleLarge) },
                text = {
                    Text(
                        "This payment is already in the group: ${if (a.createdBy == me) "you" else a.createdBy} added it at ${clockTime(a.createdMs)}. " +
                            "Record another only if ${rupees(a.total)} was paid twice.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                confirmButton = { BigButton("Record another", Modifier.width(180.dp), color = Owed) { again = null; save(note) } },
                dismissButton = { TextButton(onClick = { again = null }) { Text("Cancel", color = Muted) } },
            )
        }
        if (leaving) DacDialog(
            onDismissRequest = { leaving = false },
            containerColor = Card,
            title = { Text(if (editing) "Discard your changes?" else "Discard this payment?", style = MaterialTheme.typography.titleLarge) },
            text = { Text(if (editing) "The payment stays as it was before you opened it." else "It won't be recorded.", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = { BigButton("Discard", Modifier.width(130.dp), color = Owes) { leaving = false; done() } },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text("Keep editing", color = Muted) } },
        )
    }
}
