package app.dac.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import app.dac.plugin.SourceState
import app.dac.plugin.DraftLine
import app.dac.plugin.ExpenseDraft
import app.dac.SoundManager.Sfx
import app.dac.plugin.cut
import kotlinx.coroutines.delay
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.spring
import androidx.compose.material3.TextButton
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import uniffi.dac.Share
import uniffi.dac.formatAmount
import uniffi.dac.parseAmount
import uniffi.dac.splitAmount

/** The price pad, open on what someone put in when several people paid. */
private const val PaidPad = "paid:"
/** ... and for someone's share under Exact: plain names would mix "tax" the person with the bill's tax. */
private const val SharePad = "share:"

private enum class Mode(val label: String) { EQUAL("Equally"), SHARES("Shares"), EXACT("Exact"), ITEMS("Subitems") }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExpenseScreen(gid: String, obj: String?, done: () -> Unit) {
    val repo = rememberRepo()
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val sounds = rememberSounds()
    val celebrate = LocalCelebrate.current
    val scope = rememberCoroutineScope()

    var names by remember { mutableStateOf<List<String>>(emptyList()) }
    var me by remember { mutableStateOf("") }
    // (everything filled in is saved: Android may close the app while the camera or a call is in
    // front, and half an expense shouldn't have to be typed again)
    var amountText by rememberSaveable { mutableStateOf("") }
    var item by rememberSaveable { mutableStateOf("") }
    var payer by rememberSaveable { mutableStateOf("") }
    // several people paid: what each put in, as typed. Off: [payer] paid it all
    var several by rememberSaveable { mutableStateOf(false) }
    val paidIn = rememberSaveable(saver = perPersonSaver { it }) { mutableStateMapOf<String, String>() }
    var mode by rememberSaveable(stateSaver = Saver({ it.name }, { Mode.valueOf(it) })) { mutableStateOf(Mode.EQUAL) }
    var saving by remember { mutableStateOf(false) }
    // the group's people, or an edited expense's own figures, are in the fields already
    var loaded by rememberSaveable { mutableStateOf(false) }
    // an edited expense as it was: leaving one that's been changed asks first
    var asLoaded by rememberSaveable { mutableStateOf<String?>(null) }
    var leaving by remember { mutableStateOf(false) }
    val included = rememberSaveable(saver = perPersonSaver { it.toBoolean() }) { mutableStateMapOf<String, Boolean>() }
    val weights = rememberSaveable(saver = perPersonSaver { it.toLong() }) { mutableStateMapOf<String, Long>() }
    // the price pad: null = closed, "" = the price, a name = that person's exact share
    var padFor by remember { mutableStateOf<String?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    fun openPad(target: String) { keyboard?.hide(); focus.clearFocus(); haptics.tap(); padFor = target }
    val exact = rememberSaveable(saver = perPersonSaver { it }) { mutableStateMapOf<String, String>() }
    // Items: sub-items, each with its own price and people; the total is what they add up to
    val drafts = rememberSaveable(saver = DraftsSaver) { mutableStateListOf<ItemDraft>() }
    var nextItem by rememberSaveable { mutableIntStateOf(1) }
    // Tax is one setting, never folded into a price: [tax] is the rate (hundredths of a %) or
    // the amount (paise), and it's worked out on top of the prices as typed, every time. So it
    // applies exactly once, follows price edits, and can be changed or removed.
    var tax by rememberSaveable { mutableStateOf<Long?>(null) }
    var taxPct by rememberSaveable { mutableStateOf(false) }   // the tax typed as a rate, not an amount
    var taxText by remember { mutableStateOf("") }      // the pad's working text while it's open
    // the day it happened, if not the day it was added; and when an edited one was first added
    var date by rememberSaveable { mutableStateOf<String?>(null) }
    var addedMs by remember { mutableStateOf<Long?>(null) }
    fun newItem() = ItemDraft(nextItem++).withEveryone(names)
    // plugins that can start an expense (a receipt scan): what one is doing, and what it filled
    var reading by remember { mutableStateOf<SourceState.Working?>(null) }
    var filled by rememberSaveable(saver = ScanSaver) { mutableStateOf<ExpenseDraft?>(null) }
    // the last status, still shown while its card animates away
    var lastReading by remember { mutableStateOf(SourceState.Working("")) }
    var lastFilled by remember { mutableStateOf<ExpenseDraft?>(null) }
    LaunchedEffect(reading) { reading?.let { lastReading = it } }
    LaunchedEffect(filled) { filled?.let { lastFilled = it } }
    // the wave a finished scan sends down the screen
    val wave = rememberScanWave()
    var groupCurrency by remember { mutableStateOf(Money.active) }
    // a scan in flight; cancelling just stops listening to it (it finishes and is dropped).
    // Saved: the photo can come back after Android closed the app behind the camera
    var live by rememberSaveable { mutableStateOf(false) }
    // the bill's photos, kept with the expense when it's saved (unless switched off)
    var photos by rememberSaveable(stateSaver = listSaver<List<String>, String>({ it }, { it })) { mutableStateOf(emptyList()) }
    var keepPhoto by rememberSaveable { mutableStateOf(true) }
    var groupName by remember { mutableStateOf("") }

    var slots by remember { mutableStateOf(emptyMap<String, Int>()) }
    var ghosts by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(gid, obj) {
        // (a group gone since, deleted or left, leaves the screen empty rather than crashing)
        val d = runCatching { repo.read { it.detail(gid) } }.getOrNull() ?: return@LaunchedEffect
        slots = peopleSlots(d)
        ghosts = ghostsOf(d)
        Money.active = d.summary.currency
        groupCurrency = d.summary.currency
        // someone removed from the group can't be added to new expenses; an edit keeps whoever it already had
        val had = obj?.let { o -> d.activity.firstOrNull { it.obj == o } }?.let { a -> (a.paidBy + a.owedBy).map { it.name }.toSet() } ?: emptySet()
        names = d.members.filter { !it.removed || it.name in had }.map { it.name }
        me = d.summary.myName
        val a = obj?.let { o -> d.activity.firstOrNull { it.obj == o } }
        addedMs = a?.let { it.broughtMs ?: it.createdMs }
        if (loaded) return@LaunchedEffect
        loaded = true
        payer = d.summary.myName
        names.forEach { included[it] = true; weights[it] = 1L }
        if (a == null) return@LaunchedEffect   // the pad waits for a tap on the price
        amountText = formatAmount(a.total).replace(",", "")
        item = a.note ?: ""
        payer = a.paidBy.firstOrNull()?.name ?: payer
        if (a.paidBy.size > 1) { several = true; a.paidBy.forEach { paidIn[it.name] = plainAmount(it.amount) } }
        date = a.date
        if (a.items.isNotEmpty()) {
            mode = Mode.ITEMS
            a.items.forEach { it0 ->
                drafts += newItem().apply {
                    label = it0.label
                    price = plainAmount(it0.owedBy.sumOf { s -> s.amount })
                    names.forEach { n -> who[n] = it0.owedBy.any { s -> s.name == n } }
                    saved = it0.owedBy
                }
            }
            return@LaunchedEffect
        }
        val owed = a.owedBy.associate { it.name to it.amount }
        val equal = splitAmount(a.total, owed.keys.toList(), owed.keys.map { 1L })
        if (equal.associate { it.name to it.amount } == owed) {
            names.forEach { included[it] = it in owed }
        } else {
            mode = Mode.EXACT
            names.forEach { exact[it] = owed[it]?.let { p -> formatAmount(p).replace(",", "") } ?: "" }
        }
    }

    val subtotal = drafts.sumOf { it.paise ?: 0L }
    val taxTotal = tax?.let { t -> if (taxPct) taxOf(subtotal, t) else t } ?: 0L
    // each priced subitem's share of the tax, in proportion to its price (largest remainders,
    // so the shares add up to the tax exactly)
    val taxParts: Map<Int, Long> = run {
        val priced = drafts.filter { it.paise != null }
        if (taxTotal <= 0 || priced.isEmpty()) emptyMap()
        // (by name: the shares come back sorted by name, and a share of nothing is left out)
        else splitAmount(taxTotal, priced.map { "i${it.id}" }, priced.map { it.paise!! }).associate { it.name.removePrefix("i").toInt() to it.amount }
    }
    val items = if (mode == Mode.ITEMS) itemsOf(drafts, names, taxParts) else null to null
    var lastPad by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(padFor) {
        val was = lastPad
        lastPad = padFor
        if (padFor == "tax" && was != "tax") { taxText = tax?.let(::plainAmount) ?: ""; return@LaunchedEffect }
        if (was != "tax" || padFor == "tax") return@LaunchedEffect
        val typed = parseAmount(taxText)?.takeIf { it > 0 }
        val before = tax
        if (typed == null) { if (before != null) { tax = null; haptics.tick() }; return@LaunchedEffect }   // cleared: no tax
        if (typed == before) return@LaunchedEffect
        if (taxPct && typed > 100_00) { haptics.reject(); snack.showSnackbar("A tax rate can't be over 100%"); return@LaunchedEffect }
        val amount = if (taxPct) taxOf(subtotal, typed) else typed
        if (taxPct && subtotal > 0 && amount <= 0) { haptics.reject(); snack.showSnackbar("That rate comes to less than ${rupees(1)}"); return@LaunchedEffect }
        if (subtotal + amount > MaxAmount) { haptics.reject(); snack.showSnackbar("That's more than an expense can be"); return@LaunchedEffect }
        // each price holds its old figure while "+₹x" floats up beside it, then rolls to the new
        // one: a cascade down the list. Held before the tax changes, so no price jumps early.
        val priced = drafts.filter { it.paise != null }
        val oldParts = taxParts
        val parts = if (amount > 0 && priced.isNotEmpty()) splitAmount(amount, priced.map { "i${it.id}" }, priced.map { it.paise!! }).associate { it.name to it.amount } else emptyMap()
        priced.forEach { it.holding = true }
        tax = typed
        haptics.confirm()
        priced.forEachIndexed { i, d ->
            val grew = (parts["i${d.id}"] ?: 0L) - (oldParts[d.id] ?: 0L)
            scope.launch {
                delay(110L * i)
                if (grew > 0) { d.flash = grew; delay(750) }
                d.holding = false
                d.flash = null
            }
        }
    }
    val total = if (mode == Mode.ITEMS) (subtotal + taxTotal).takeIf { subtotal > 0 } else parseAmount(amountText)
    // What each person owes, or why it doesn't add up yet.
    val owed: Pair<List<Share>?, String?> = when {
        mode == Mode.ITEMS -> items.first?.let(::mergeItems) to items.second
        total == null -> null to (if (amountText.isNotBlank()) "That's more than an expense can be" else null)
        mode == Mode.EQUAL -> {
            val who = names.filter { included[it] == true }
            if (who.isEmpty()) null to "Pick at least one person" else splitAmount(total, who, who.map { 1L }) to null
        }
        mode == Mode.SHARES -> {
            val w = names.associateWith { weights[it] ?: 0L }.filterValues { it > 0 }
            if (w.isEmpty()) null to "Give at least one person a share" else splitAmount(total, w.keys.toList(), w.values.toList()) to null
        }
        else -> {
            val parts = names.mapNotNull { n -> exact[n]?.takeIf { it.isNotBlank() }?.let { n to parseAmount(it) } }
            when {
                parts.any { it.second == null } -> null to "Check the amounts"
                parts.isEmpty() -> null to "Enter what each person owes"
                else -> {
                    val sum = parts.sumOf { it.second!! }
                    if (sum != total) null to "Adds up to ${rupees(sum)}: ${if (sum < total) "short" else "over"} by ${rupeesAbs(total - sum)}"
                    else parts.map { Share(it.first, it.second!!) } to null
                }
            }
        }
    }
    val byName = owed.first?.associate { it.name to it.amount }.orEmpty()

    /**
     * Puts a plugin's proposal into the ordinary fields: a receipt with several lines becomes
     * subitems (tax as an amount, a discount taken off the lines in proportion); one with a
     * single amount becomes the price. Nothing is saved: the screen is the review.
     */
    fun applyDraft(dr: ExpenseDraft) {
        padFor = null
        lastPad = null   // (a tax still on the pad was for the subitems this replaces)
        // a new scan replaces the last one whole: its name, its subitems and their tax don't
        // linger under a bill that has none of them
        (filled ?: lastFilled)?.let { prev ->
            if (prev.date != null && date == prev.date) date = null
            if (item == prev.title?.cut(200) || prev.lines.size == 1 && item == prev.lines[0].label.cut(200)) item = ""
        }
        drafts.clear(); tax = null; taxPct = false
        if (item.isBlank()) dr.title?.let { item = it.cut(200) }
        dr.date?.let { iso ->
            val day = runCatching { java.time.LocalDate.parse(iso) }.getOrNull()
            val today = PhoneClock.today
            if (day != null && !day.isAfter(today) && !day.isBefore(today.minusDays(DateBackDays))) date = if (day == today) null else iso
        }
        var lines = dr.lines.filter { it.amount > 0 }
        val sub = lines.sumOf { it.amount }
        if (dr.discount in 1 until sub) {
            // (by name: the shares come back sorted by name, "l10" before "l2", and a line whose
            // share is nothing isn't in them: a few paise of rounding over seven lines)
            val parts = splitAmount(dr.discount, lines.indices.map { "l$it" }, lines.map { it.amount }).associate { it.name to it.amount }
            lines = lines.mapIndexed { i, l -> l.copy(amount = l.amount - (parts["l$i"] ?: 0L)) }
        }
        if (lines.size > ItemsMax) lines = lines.take(ItemsMax - 1) + DraftLine("Other items", lines.drop(ItemsMax - 1).sumOf { it.amount }, confidence = 0.5f)
        if (lines.size >= 2) {
            mode = Mode.ITEMS
            lines.forEach { l ->
                drafts += newItem().apply {
                    label = tidyLabel(l.label).let { if (l.quantity > 1) "$it ×${l.quantity}" else it }.cut(ItemLabelMax)
                    price = plainAmount(l.amount)
                    doubt = l.confidence < 0.6f
                }
            }
            tax = dr.tax.takeIf { it > 0 }
            // the items don't come to what the bill says: the bill's own total is the safer
            // price. The items stay under Subitems, to fix and split by item
            if (usesPrintedTotal(dr)) {
                mode = Mode.EQUAL
                amountText = plainAmount(dr.total!!)
            }
        } else {
            val amount = dr.total?.takeIf { it in 1..MaxAmount } ?: dr.computed.takeIf { it in 1..MaxAmount } ?: return
            if (mode == Mode.ITEMS) mode = Mode.EQUAL
            amountText = plainAmount(amount)
            if (lines.size == 1 && item.isBlank()) item = lines[0].label.cut(200)
        }
        filled = dr
    }
    val onSource: (SourceState) -> Unit = { st ->
        if (live) when (st) {
            is SourceState.Working -> reading = st
            is SourceState.Done -> {
                reading = null; live = false
                val dr = st.draft
                if (dr.lines.none { it.amount > 0 } && (dr.total ?: 0L) <= 0) {
                    haptics.reject(); scope.launch { snack.showSnackbar(dr.notes.firstOrNull() ?: "Couldn't find any prices on it") }
                } else {
                    // (a fault here would otherwise go unseen: the scan's own error report comes
                    // after "done" and isn't listened for, leaving a name and no amounts)
                    val ok = runCatching { applyDraft(dr) }.onFailure { android.util.Log.w("ExpenseScreen", "couldn't apply the scan", it) }.isSuccess
                    if (!ok) {
                        val whole = dr.total?.takeIf { it in 1..MaxAmount } ?: dr.computed.takeIf { it in 1..MaxAmount }
                        drafts.clear(); tax = null
                        if (whole != null) { mode = Mode.EQUAL; amountText = plainAmount(whole) }
                        haptics.reject(); scope.launch { snack.showSnackbar("Couldn't fill in the items from that bill" + if (whole != null) ", so it's one amount" else "") }
                    } else {
                        photos = dr.images; keepPhoto = true
                        // a thud as the wave starts; a confirm at its end if the bill adds up
                        val adds = dr.total != null && dr.total == dr.computed
                        if (st.reveal) scope.launch { wave.play(onBurst = { haptics.burst() }) { if (adds) haptics.confirm() } }
                        else if (adds) haptics.confirm() else haptics.burst()
                    }
                }
            }
            SourceState.Cancelled -> { reading = null; live = false }
            is SourceState.Failed -> { reading = null; live = false; haptics.reject(); scope.launch { snack.showSnackbar(st.message) } }
        }
    }
    val ctx = LocalContext.current
    val app = ctx.applicationContext as app.dac.DacApp
    val pluginsOn by app.plugins.on.collectAsState()
    val sources = remember(pluginsOn) { if (obj == null) app.plugins.expenseSources(pluginsOn) else emptyList() }
    val launchers = sources.map { s ->
        key(s.id) {
            // a source can show its own UI (the scanner's camera-or-photos sheet): in the app's colours
            var go: () -> Unit = {}
            PluginTheme { go = s.rememberLauncher(groupCurrency, onSource) }
            s to { live = true; go() }
        }
    }
    fun cancelScan() { live = false; reading = null; haptics.tick() }
    /** Takes back what a scan filled in, leaving the screen as it was before it. */
    fun clearScan() {
        val dr = filled ?: lastFilled
        if (dr != null && (dr.lines.size >= 2 || mode == Mode.ITEMS)) { drafts.clear(); tax = null; mode = Mode.EQUAL }
        amountText = ""
        // (a bill with one line on it and no name: that line was the name)
        dr?.let { if (item == it.title?.cut(200) || it.lines.size == 1 && item == it.lines[0].label.cut(200)) item = "" }
        if (date == dr?.date) date = null   // (one you set yourself stays)
        photos = emptyList()
        filled = null
    }

    val assigned = names.sumOf { n -> exact[n]?.takeIf { it.isNotBlank() }?.let { parseAmount(it) } ?: 0L }
    // who paid, or null while what they put in doesn't come to the price
    val putIn = names.mapNotNull { n -> paidIn[n]?.let(::parseAmount)?.takeIf { it > 0 }?.let { Share(n, it) } }
    val paidBy = when {
        total == null || payer.isEmpty() -> null
        !several -> listOf(Share(payer, total))
        putIn.sumOf { it.amount } == total -> putIn
        else -> null
    }
    val canSave = total != null && owed.first != null && paidBy != null

    // what Save would write now; an edit that comes to the same thing has nothing to lose
    val outcome = listOf(item.trim(), date, total, paidBy, items.first ?: owed.first).toString()
    LaunchedEffect(loaded) { if (loaded && asLoaded == null) asLoaded = outcome }
    val touched = if (obj != null) asLoaded != null && asLoaded != outcome
    else amountText.isNotBlank() || item.isNotBlank() || photos.isNotEmpty() || drafts.any { it.label.isNotBlank() || it.price.isNotBlank() }
    /** Out without saving; what's been filled in isn't thrown away without asking. */
    fun close() { if (!saving) { if (touched) { keyboard?.hide(); leaving = true } else done() } }
    BackHandler(enabled = touched || saving) { close() }

    CompositionLocalProvider(LocalPeople provides slots, LocalGhosts provides ghosts) {
        Scaffold(
            modifier = Modifier.scanWave(wave, LocalPalette.current.dark, Brand),
            containerColor = Page,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Page),
                    title = { FitText(if (obj == null) "Add expense" else "Edit expense", MaterialTheme.typography.titleLarge, Ink) },
                    navigationIcon = { IconButton(onClick = { haptics.tap(); close() }) { Icon(Icons.Default.Close, "Cancel") } },
                    // plugin sources ("Scan receipt") live in the corner, out of the way of typing
                    actions = { if (launchers.isNotEmpty()) SourceActionsBar(launchers, busy = reading != null, onCancel = ::cancelScan) },
                )
            },
            snackbarHost = { DacSnackbarHost(snack) },
            bottomBar = {
                AnimatedContent(
                    padFor,
                    transitionSpec = {
                        (slideInVertically(spring(dampingRatio = 0.82f, stiffness = 420f)) { it } + fadeIn()) togetherWith
                            (slideOutVertically(tween(200)) { it } + fadeOut(tween(150)))
                    },
                    contentKey = { it != null },
                    label = "pad",
                ) { target ->
                    if (target != null) {
                        key(target) {
                            val draft = target.removePrefix("item:").toIntOrNull()?.takeIf { target.startsWith("item:") }
                                ?.let { id -> drafts.firstOrNull { it.id == id } }
                            CalculatorPad(
                                title = when {
                                    target.isEmpty() -> "Price"
                                    target == "tax" -> if (taxPct) "Tax rate · %" else "Tax on the bill"
                                    target.startsWith(PaidPad) -> target.removePrefix(PaidPad).let { if (it == me) "You paid" else "$it paid" }
                                    draft != null -> draft.labelOr(drafts.indexOf(draft)) + if (taxTotal > 0) " · price before tax" else " · price"
                                    else -> target.removePrefix(SharePad).let { if (it == me) "Your share" else "$it's share" }
                                },
                                initial = when {
                                    target.isEmpty() -> amountText
                                    target == "tax" -> tax?.let(::plainAmount) ?: ""
                                    target.startsWith(PaidPad) -> paidIn[target.removePrefix(PaidPad)].orEmpty()
                                    draft != null -> draft.price
                                    else -> exact[target.removePrefix(SharePad)].orEmpty()
                                },
                                onValue = { v ->
                                    when {
                                        target.isEmpty() -> amountText = v
                                        target == "tax" -> taxText = v
                                        target.startsWith(PaidPad) -> paidIn[target.removePrefix(PaidPad)] = v
                                        draft != null -> { draft.price = v; draft.doubt = false }
                                        else -> exact[target.removePrefix(SharePad)] = v
                                    }
                                },
                                onDone = { padFor = null },
                                unit = if (target == "tax" && taxPct) "%" else null,
                            )
                        }
                    } else {
                        Column(Modifier.background(Page).padding(16.dp).navigationBarsPadding().imePadding()) {
                            BigButton(
                                if (total != null) "Save · ${rupees(total)}" else "Save",
                                enabled = canSave,
                                busy = saving,
                            ) {
                                val paid = paidBy!!
                                val split = owed.first!!
                                val subs = items.first
                                val n = item.trim().ifEmpty { null }
                                saving = true
                                scope.launch {
                                    // one call for every kind: an edit rewrites the whole expense, date included
                                    repo.write { it.saveExpense(gid, obj, n, paid, if (subs != null) emptyList() else split, subs.orEmpty(), date) }
                                        .onSuccess { saved ->
                                            if (keepPhoto && photos.isNotEmpty()) ReceiptPhotos.keep(ctx, saved, photos)
                                            keyboard?.hide(); celebrate(   // the celebration's tick carries the haptic
                                                Celebration(
                                                    if (obj == null) "Expense added" else "Changes saved",
                                                    total,
                                                    detail = listOfNotNull(
                                                        n,
                                                        date?.let { "dated ${shortDay(it)}" },
                                                        "${if (paid.size > 1) "${paid.size} people" else paid[0].name.let { if (it == me) "You" else it }} paid · " +
                                                            (subs?.let { "${it.size} ${if (it.size == 1) "subitem" else "subitems"}" } ?: "split ${split.size} ${if (split.size == 1) "way" else "ways"}"),
                                                    ).joinToString(" · "),
                                                ),
                                            ); done() }
                                        .onFailure { haptics.reject(); saving = false; snack.showSnackbar(it.message ?: "Couldn't save") }
                                }
                            }
                        }
                    }
                }
            },
        ) { pad ->
            Column(
                Modifier.fillMaxSize().padding(pad).scanWaveLift(wave).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (mode == Mode.ITEMS) {
                    // the total is the items' sum: tapping it can't change it, so it just nods
                    AmountHero(total, editing = false, label = "Total · ${drafts.size} ${if (drafts.size == 1) "subitem" else "subitems"}" + (if (taxTotal > 0) " · incl. tax" else ""), onTap = { haptics.tick() })
                } else {
                    AmountHero(total, editing = padFor == "", onTap = { openPad("") }, tooMuch = amountText.isNotBlank())
                }
                // what a plugin is doing, then how what it filled in checks out against the bill
                AnimatedVisibility(reading != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    ReadingCard(lastReading, onCancel = ::cancelScan)
                }
                WorkingHaptics(reading != null)
                AnimatedVisibility(filled != null && reading == null, enter = expandVertically(spring(dampingRatio = 0.85f, stiffness = 380f)) + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    lastFilled?.let {
                        ReceiptCheck(
                            it, photos, keepPhoto, { v -> haptics.tick(); keepPhoto = v },
                            // (what's filled in stays until the new bill is read: backing out of the camera
                            // leaves the last one as it was)
                            onScanAgain = launchers.firstOrNull()?.let { (_, go) -> { haptics.tap(); go() } },
                            onClear = { haptics.tick(); clearScan() },
                            onDismiss = { filled = null },
                        )
                    }
                }

                Panel {
                    OutlinedTextField(
                        item, { item = it.cut(200) },
                        label = { Text("What was it?") },
                        placeholder = { Text("e.g. Dinner at Toit") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleMedium,
                        colors = dacFieldColors(),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) padFor = null },
                    )
                    Spacer(Modifier.height(12.dp))
                    ExpenseDateRow(date, addedMs) { padFor = null; date = it }
                }

                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Paid by", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (names.size > 1) QuickChip(if (several) "One person" else "Several people") {
                            haptics.tick()
                            if (padFor?.startsWith(PaidPad) == true) padFor = null
                            if (several) {
                                // back to one: whoever put in the most
                                putIn.maxByOrNull { it.amount }?.let { payer = it.name }
                                paidIn.clear()
                            } else if (total != null && payer.isNotEmpty()) paidIn[payer] = plainAmount(total)
                            several = !several
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    AnimatedContent(several, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "payers") { many ->
                        if (!many) PeopleRow(names, payer) { n ->
                            PersonTile(n, if (n == me) "You" else n, payer == n, Gold, sub = if (payer == n && total != null) rupeesTile(total) else null) {
                                haptics.tick(); payer = n
                            }
                        } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val sum = putIn.sumOf { it.amount }
                            RemainingMeter(total, sum)
                            Spacer(Modifier.height(4.dp))
                            names.forEach { n ->
                                val v = paidIn[n]?.let(::parseAmount)
                                SplitRow(n, me, null) {
                                    val left = (total ?: 0L) - sum
                                    if (left > 0) Text(
                                        "Rest", style = MaterialTheme.typography.labelLarge, color = Brand,
                                        modifier = Modifier.clip(RoundedCornerShape(50)).bouncyClick {
                                            paidIn[n] = plainAmount((v ?: 0L) + left)
                                            if (padFor == PaidPad + n) padFor = null   // the pad would still show the old figure
                                        }.padding(horizontal = 10.dp, vertical = 8.dp),
                                    )
                                    AmountChip(v, editing = padFor == PaidPad + n) { openPad(PaidPad + n) }
                                }
                            }
                        }
                    }
                }

                Panel(Modifier.animateContentSize(spring(dampingRatio = 0.85f, stiffness = 400f))) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Split", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        AnimatedContent(
                            byName.size,
                            transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut()) },
                            label = "ways",
                        ) { Text(if (it > 0) "$it ${if (it == 1) "way" else "ways"}" else "", style = MaterialTheme.typography.labelLarge, color = Muted) }
                    }
                    Spacer(Modifier.height(10.dp))
                    Tabs(mode.ordinal, Mode.entries.map { it.label }) {
                        haptics.tick()
                        val to = Mode.entries[it]
                        // into Items: start with one item, carrying over a price already typed
                        if (to == Mode.ITEMS && drafts.isEmpty()) drafts += newItem().apply { price = amountText }
                        // out of Items: the price is what the items came to
                        if (mode == Mode.ITEMS && to != Mode.ITEMS) total?.let { t -> amountText = plainAmount(t) }
                        // into Shares from an equal split: whoever was left out of it stays out
                        if (mode == Mode.EQUAL && to == Mode.SHARES) names.forEach { n ->
                            if (included[n] != true) weights[n] = 0L else if ((weights[n] ?: 0L) == 0L) weights[n] = 1L
                        }
                        mode = to
                        if (padFor != null && (padFor!!.isNotEmpty() || to == Mode.ITEMS)) padFor = null
                    }
                    Spacer(Modifier.height(14.dp))
                    // Exact has its own "left to assign" meter instead
                    if (mode != Mode.EXACT && !(mode == Mode.ITEMS && byName.isEmpty())) {
                        SplitBar(names, byName, total)
                        Spacer(Modifier.height(12.dp))
                    }
                    AnimatedContent(
                        mode,
                        transitionSpec = {
                            val right = targetState.ordinal > initialState.ordinal
                            (slideInHorizontally(spring(dampingRatio = 0.85f, stiffness = 380f)) { if (right) it / 3 else -it / 3 } + fadeIn()) togetherWith
                                (slideOutHorizontally { if (right) -it / 3 else it / 3 } + fadeOut())
                        },
                        label = "mode",
                    ) { m ->
                        when (m) {
                            Mode.EQUAL -> Column {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    QuickChip("Everyone") { haptics.tick(); names.forEach { included[it] = true } }
                                    QuickChip("Just me") { haptics.tick(); names.forEach { included[it] = it == me } }
                                    if (!several && payer.isNotEmpty() && payer != me) QuickChip("Me & ${payer.substringBefore(' ').let { if (it.codePointCount(0, it.length) > 12) it.cut(11) + "…" else it }}") { haptics.tick(); names.forEach { included[it] = it == me || it == payer } }
                                }
                                Spacer(Modifier.height(8.dp))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    names.forEach { n ->
                                        PersonTile(
                                            n, if (n == me) "You" else n, included[n] == true, Brand,
                                            sub = byName[n]?.let { rupeesTile(it) } ?: "—", dimWhenOff = true,
                                        ) { haptics.tick(); included[n] = included[n] != true }
                                    }
                                }
                            }
                            Mode.SHARES -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                names.forEach { n ->
                                    SplitRow(n, me, byName[n]) { Stepper(weights[n] ?: 0L) { haptics.tick(); weights[n] = it } }
                                }
                            }
                            Mode.ITEMS -> ItemsEditor(
                                drafts, names, me, padFor,
                                tax = tax,
                                taxPct = taxPct,
                                subtotal = subtotal,
                                taxTotal = taxTotal,
                                taxParts = taxParts,
                                onTaxUnit = { pct ->
                                    // switching keeps the same tax where it can be said exactly the other way
                                    val t = tax
                                    tax = when {
                                        t == null -> null
                                        pct -> if (subtotal <= 0) null else (taxTotal * 10_000 / subtotal).let { r -> listOf(r, r + 1) }
                                            .firstOrNull { r -> r in 1..100_00 && taxOf(subtotal, r) == taxTotal }
                                        else -> taxTotal.takeIf { it > 0 }
                                    }
                                    taxPct = pct
                                    if (padFor == "tax") padFor = null
                                },
                                onClearTax = { haptics.tick(); tax = null; if (padFor == "tax") padFor = null },
                                onPad = { openPad(it) },
                                onFieldFocus = { padFor = null },
                                onAdd = {
                                    // one blank subitem at a time: finish the open one before starting another
                                    val blank = drafts.withIndex().firstOrNull { it.value.paise == null }
                                    when {
                                        blank != null -> {
                                            haptics.reject()
                                            keyboard?.hide(); focus.clearFocus(); padFor = "item:${blank.value.id}"
                                            scope.launch { snack.currentSnackbarData?.dismiss(); snack.showSnackbar("Give ${blank.value.labelOr(blank.index)} a price first") }
                                        }
                                        drafts.size >= ItemsMax -> { haptics.reject(); scope.launch { snack.showSnackbar("An expense can have up to $ItemsMax subitems") } }
                                        else -> { haptics.tap(); drafts += newItem() }
                                    }
                                },
                                onRemove = { d -> drafts.remove(d); if (padFor == "item:${d.id}") padFor = null },
                            )
                            Mode.EXACT -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                RemainingMeter(total, assigned)
                                Spacer(Modifier.height(4.dp))
                                names.forEach { n ->
                                    val v = exact[n]?.takeIf { it.isNotBlank() }?.let { parseAmount(it) }
                                    SplitRow(n, me, null) {
                                        val left = (total ?: 0L) - assigned
                                        if (total != null && left > 0) {
                                            Text(
                                                "Rest", style = MaterialTheme.typography.labelLarge, color = Brand,
                                                modifier = Modifier.clip(RoundedCornerShape(50)).bouncyClick {
                                                    exact[n] = formatAmount((v ?: 0L) + left).replace(",", "")
                                                    if (padFor == SharePad + n) padFor = null
                                                }.padding(horizontal = 10.dp, vertical = 8.dp),
                                            )
                                        }
                                        AmountChip(v, editing = padFor == SharePad + n) { openPad(SharePad + n) }
                                    }
                                }
                            }
                        }
                    }
                    owed.second?.takeIf { mode != Mode.EXACT && !(mode == Mode.ITEMS && drafts.all { it.paise == null }) }?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(it, color = Owes, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (leaving) DacDialog(
            onDismissRequest = { leaving = false },
            containerColor = Card,
            title = { Text(if (obj == null) "Discard this expense?" else "Discard your changes?", style = MaterialTheme.typography.titleLarge) },
            text = { Text(if (obj == null) "What you've filled in won't be saved." else "The expense stays as it was before you opened it.", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = { BigButton("Discard", Modifier.width(130.dp), color = Owes) { leaving = false; done() } },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text("Keep editing", color = Muted) } },
        )
    }
}

/** A person's row in Shares / Exact: avatar, name and their share, then the control. */
@Composable
private fun SplitRow(n: String, me: String, amount: Long?, control: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        CompositionLocalProvider(LocalOpenMember provides null) { Avatar(n, 38.dp) }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Name(n, MaterialTheme.typography.bodyLarge, me)
            AnimatedContent(
                amount,
                transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut()) },
                label = "amt",
            ) { a -> if (a != null) Text(rupees(a), style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1) }
        }
        control()
    }
}

/** An exact share: tap to type it on the price pad. */
@Composable
private fun AmountChip(value: Long?, editing: Boolean, onClick: () -> Unit) {
    val glow by animateFloatAsState(if (editing) 1f else 0f, label = "chip")
    Box(
        Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (value != null) BrandTint else CardAlt)
            .border((1 + glow).dp, if (editing) Brand else Line, RoundedCornerShape(14.dp))
            .bouncyClick(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        FitAmount(value?.let { rupees(it) } ?: "Set", MaterialTheme.typography.titleSmall, if (value != null) Brand else Muted, max = 110.dp)
    }
}

@Composable
private fun QuickChip(label: String, onClick: () -> Unit) {
    Text(
        label, style = MaterialTheme.typography.labelMedium, color = Brand, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(BrandTint).bouncyClick(haptic = false, onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** A selectable person: avatar + name, filled orange when selected. */
@Composable
fun PersonChip(name: String, label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) BrandTint else CardAlt)
            .border(1.5.dp, if (selected) Brand else Line, RoundedCornerShape(50))
            .bouncyClick(enabled = enabled, haptic = false, onClick = onClick)
            .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // a chip is a choice, not a link: tapping its avatar selects it like the rest of the chip
        CompositionLocalProvider(LocalOpenMember provides null) { Avatar(name, 30.dp) }
        Spacer(Modifier.width(8.dp))
        // softWrap off, or a long "Chirag Mehta" drops its second word and looks like a short name
        Text(label, style = MaterialTheme.typography.labelLarge, color = if (selected) BrandDeep else if (enabled) Ink else Faint, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}
