package app.dac.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dac.DacApp
import app.dac.plugin.DraftShare
import app.dac.plugin.GroupDraft
import app.dac.plugin.GroupFile
import app.dac.plugin.GroupSource
import app.dac.plugin.cut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.dac.BroughtGroup
import uniffi.dac.BroughtItem
import uniffi.dac.Share
import kotlin.math.abs

/*
 * Bringing a group over from another app. A plugin (its GroupSource) reads the file that app
 * makes; this shows what the group will be, and only then makes it. What's shown is added up
 * here, from the items themselves, so it's what the person gets.
 */

/** A file waiting to be looked at: picked here, or opened or shared from another app. */
class WaitingFile(val source: String, val name: String, val bytes: ByteArray)

object BringInbox {
    val file = MutableStateFlow<WaitingFile?>(null)
}

/** The other apps a group can be brought over from, with the plugins that are on. */
@Composable
fun rememberGroupSources(): List<GroupSource> {
    val app = LocalContext.current.applicationContext as DacApp
    val on by app.plugins.on.collectAsState()
    return remember(on) { app.plugins.groupSources(on) }
}

/** What a draft comes to. */
class DraftTally(g: GroupDraft) {
    val expenses = g.items.count { !it.payment }
    val payments = g.items.size - expenses
    val spent = g.items.filter { !it.payment }.sumOf { i -> i.paidBy.sumOf { it.amount } }
    /** Everyone's balance, in the file's order. */
    val net: Map<String, Long> = g.people.associateWith { 0L }.toMutableMap().also { m ->
        g.items.forEach { i ->
            i.paidBy.forEach { m[it.name] = (m[it.name] ?: 0) + it.amount }
            i.owedBy.forEach { m[it.name] = (m[it.name] ?: 0) - it.amount }
        }
    }
    val firstDay = g.items.mapNotNull { it.day }.minOrNull()
    val lastDay = g.items.mapNotNull { it.day }.maxOrNull()
    val undated = g.items.count { it.day == null }
    /** The furthest anyone is from the balance the other app shows; null if it doesn't say. */
    val offBy: Long? = g.balances?.let { b -> (b.keys + net.keys).maxOfOrNull { abs((b[it] ?: 0) - (net[it] ?: 0)) } }
}

private fun GroupDraft.brought(): BroughtGroup {
    fun List<DraftShare>.shares() = map { Share(it.name, it.amount) }
    return BroughtGroup(currency, people, items.map { BroughtItem(it.note, it.day, it.payment, it.paidBy.shares(), it.owedBy.shares()) })
}

/** Who in the file this phone's owner is, when only one person fits what friends call them. */
fun guessMe(names: List<String>, myName: String): String? {
    val mine = myName.trim().lowercase()
    if (mine.isEmpty()) return null
    names.firstOrNull { it.lowercase() == mine }?.let { return it }
    val first = mine.substringBefore(' ')
    return names.filter { it.lowercase().substringBefore(' ') == first }.singleOrNull()
}

/** The file's own name, when whoever handed it over says. */
fun fileNameOf(ctx: Context, uri: Uri): String = runCatching {
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
}.getOrNull() ?: uri.lastPathSegment.orEmpty()

/** "3 May", "3 May to 9 Jun", or with both years when they differ. */
private fun daySpan(a: String, b: String): String = when {
    a == b -> shortDay(a)
    a.take(4) == b.take(4) -> "${shortDay(a)} to ${shortDay(b)}"
    else -> listOf(a, b).joinToString(" to ") { shortDay(it).removeSuffix(" ${it.take(4)}") + " ${it.take(4)}" }
}

@Composable
fun BringScreen(source: GroupSource, back: () -> Unit, opened: (String) -> Unit) {
    val ctx = LocalContext.current
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val file by BringInbox.file.collectAsState()
    DisposableEffect(Unit) { onDispose { BringInbox.file.value = null } }
    // read off the main thread; a file that isn't one leaves this screen asking for another
    val read by produceState<Pair<WaitingFile, GroupFile>?>(null, file) {
        val f = file
        value = null
        if (f != null) withContext(Dispatchers.Default) { runCatching { f to source.read(f.name, f.bytes).also { require(it.groups.isNotEmpty()) { "There's nothing in that file to bring over" } } } }
            .onSuccess { value = it }
            .onFailure {
                haptics.reject()
                toastScope.launch { snack.showSnackbar((it as? IllegalArgumentException)?.message ?: "Couldn't read that file") }
                BringInbox.file.value = null
            }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            readFile(ctx, uri)
                .onSuccess { BringInbox.file.value = WaitingFile(source.id, fileNameOf(ctx, uri), it) }
                .onFailure { haptics.reject(); snack.showSnackbar(it.message ?: "Couldn't open that file") }
        }
    }
    val choose = { pick.launch(arrayOf("*/*")) }   // (phones disagree on what type a file is)

    AnimatedContent(read, transitionSpec = { (slideInVertically { it / 8 } + fadeIn()) togetherWith fadeOut() }, label = "bring") { r ->
        if (r != null) Review(source, r.first, r.second, back, choose, opened)
        else Scaffold(
            containerColor = Page,
            topBar = { Bar("From ${source.from}", back) },
            snackbarHost = { DacSnackbarHost(snack) },
            bottomBar = { Box(Modifier.background(Page).padding(16.dp).navigationBarsPadding()) { BigButton("Choose the file", busy = file != null) { choose() } } },
        ) { pad -> HowTo(source, Modifier.padding(pad)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Bar(title: String, back: () -> Unit) {
    val haptics = rememberHaptics()
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Page),
        title = { Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 1) },
        navigationIcon = { IconButton(onClick = { haptics.tap(); back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ink) } },
    )
}

@Composable
private fun HowTo(source: GroupSource, modifier: Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Illustration(Scene.Receipt, Modifier.size(150.dp))
            Spacer(Modifier.height(8.dp))
            Text("Bring your group with you", style = MaterialTheme.typography.headlineSmall, color = Ink, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(
                "Every expense, payment and balance, from the file ${source.from} exports. It's read on this phone and goes nowhere else.",
                style = MaterialTheme.typography.bodyMedium, color = Muted, textAlign = TextAlign.Center,
            )
        }
        Panel {
            source.steps.forEachIndexed { i, s ->
                if (i > 0) Spacer(Modifier.height(16.dp))
                Step(i + 1, s.title, s.body)
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Step(n: Int, title: String, body: String) {
    Row {
        Box(Modifier.size(30.dp).clip(CircleShape).background(BrandTint), contentAlignment = Alignment.Center) {
            Text("$n", style = MaterialTheme.typography.labelLarge, color = Brand, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Ink)
            Spacer(Modifier.height(2.dp))
            Text(body, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Review(source: GroupSource, waiting: WaitingFile, file: GroupFile, back: () -> Unit, another: () -> Unit, opened: (String) -> Unit) {
    val app = LocalContext.current.applicationContext as DacApp
    val repo = rememberRepo()
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val celebrate = LocalCelebrate.current
    val scope = rememberCoroutineScope()
    val everyone = file.groups.first().people
    var title by remember(waiting) { mutableStateOf(file.name.orEmpty()) }
    var me by remember(waiting) { mutableStateOf(guessMe(everyone, app.myName.value)) }
    var myName by remember(waiting) { mutableStateOf(me ?: "") }
    var off by remember(waiting) { mutableStateOf(emptySet<String>()) }   // currencies left behind
    var showing by remember(waiting) { mutableStateOf(file.groups.first().currency) }
    var busy by remember(waiting) { mutableStateOf(false) }
    var problem by remember(waiting) { mutableStateOf<String?>(null) }
    val g = file.groups.firstOrNull { it.currency == showing } ?: file.groups.first()
    val picked = file.groups.filter { it.currency !in off }
    val tallies = remember(file) { file.groups.associate { it.currency to DraftTally(it) } }
    val tally = tallies.getValue(g.currency)
    val taken by produceState(emptySet<String>(), repoVersion()) { repo.readOrNull { l -> l.groups() }?.let { all -> value = all.map { it.name.lowercase() }.toSet() } }
    val ready = title.isNotBlank() && me != null && myName.isNotBlank() && picked.isNotEmpty()

    fun bring() {
        val who = me ?: return
        busy = true; problem = null
        scope.launch {
            repo.write { it.bringOver(source.from, title, who, myName, picked.map { p -> p.brought() }) }
                .onSuccess { ids ->
                    if (app.myName.value.isEmpty()) app.setMyName(myName)
                    val e = picked.sumOf { tallies.getValue(it.currency).expenses }
                    val p = picked.sumOf { tallies.getValue(it.currency).payments }
                    celebrate(Celebration("${title.trim()} is here", detail = listOfNotNull(count(e, "expense").takeIf { e > 0 }, count(p, "payment").takeIf { p > 0 }).joinToString(" and ")))
                    opened(ids.first())
                }
                .onFailure { haptics.reject(); busy = false; problem = it.message ?: "Couldn't bring it over" }
        }
    }

    // names here aren't links: there's no group to open them in yet
    CompositionLocalProvider(LocalOpenMember provides null, LocalPeople provides everyone.withIndex().associate { (i, n) -> n to i }) {
        Scaffold(
            containerColor = Page,
            topBar = { Bar("Check it over", back) },
            snackbarHost = { DacSnackbarHost(snack) },
            bottomBar = {
                Column(Modifier.background(Page).padding(16.dp).navigationBarsPadding().imePadding()) {
                    problem?.let { Text(it, color = Owes, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium); Spacer(Modifier.height(8.dp)) }
                    BigButton(
                        when {
                            title.isBlank() -> "Give the group a name"
                            me == null -> "Pick which one is you"
                            myName.isBlank() -> "Say what you're called"
                            picked.isEmpty() -> "Pick a currency"
                            picked.size > 1 -> "Bring over ${picked.size} groups"
                            else -> "Bring it over"
                        },
                        enabled = ready, busy = busy,
                    ) { bring() }
                }
            },
        ) { pad ->
            Column(
                Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Panel {
                    OutlinedTextField(
                        title, { title = it.cut(40) }, label = { Text("Group name") }, singleLine = true, enabled = !busy,
                        colors = dacFieldColors(), textStyle = MaterialTheme.typography.titleMedium,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), modifier = Modifier.fillMaxWidth(),
                    )
                    AnimatedVisibility(title.trim().lowercase() in taken && !busy) {
                        Text("You already have a group called that. This makes another one beside it.", style = MaterialTheme.typography.bodySmall, color = Warn, modifier = Modifier.padding(top = 6.dp))
                    }
                }

                Panel {
                    Text("Which one is you?", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        everyone.forEach { n ->
                            PersonTile(n, n, me == n, Brand) { if (!busy) { haptics.tick(); me = n; myName = n; problem = null } }
                        }
                    }
                    AnimatedVisibility(me != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                        Column {
                            Spacer(Modifier.height(10.dp))
                            OutlinedTextField(
                                myName, { myName = it.cut(40); problem = null }, label = { Text("Your name in this group") }, singleLine = true, enabled = !busy,
                                colors = dacFieldColors(), textStyle = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth(),
                            )
                            Text("This is how the group sees you. It can't be changed later.", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }

                if (file.groups.size > 1) Panel {
                    Text("This group has ${file.groups.size} currencies", style = MaterialTheme.typography.titleMedium)
                    Text("Each becomes its own group, so amounts are never mixed or converted.", style = MaterialTheme.typography.bodySmall, color = Muted)
                    Spacer(Modifier.height(10.dp))
                    file.groups.forEach { c ->
                        CurrencyRow(c, tallies.getValue(c.currency), on = c.currency !in off, shown = c.currency == g.currency, onShow = { haptics.tick(); showing = c.currency }) {
                            if (!busy) { haptics.tick(); off = if (c.currency in off) off - c.currency else off + c.currency; showing = c.currency }
                        }
                    }
                }

                Summary(source.from, g, tally, me, file.leftOut.isNotEmpty())

                if (file.leftOut.isNotEmpty()) LeftOutRows(file)

                Panel {
                    Fact(Glyphs.Info, Brand, "Your friends are added as people without the app. When one of them joins under the same name as here, everything kept for them becomes theirs.")
                    (g.notes + file.notes + listOfNotNull(
                        if (tally.undated > 0) "${count(tally.undated, "item has", "items have")} no date we can use, so ${if (tally.undated == 1) "it shows" else "they show"} as added today." else null,
                    )).forEach {
                        Spacer(Modifier.height(10.dp))
                        Fact(Glyphs.Info, Brand, it)
                    }
                }
                Text(
                    "Choose another file", style = MaterialTheme.typography.labelLarge, color = Muted,
                    modifier = Modifier.align(Alignment.CenterHorizontally).clip(RoundedCornerShape(50)).bouncyClick(enabled = !busy, onClick = another).padding(horizontal = 16.dp, vertical = 10.dp),
                )
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/** One currency of several: tap the row to look at it, the mark to bring it over or not. */
@Composable
private fun CurrencyRow(c: GroupDraft, t: DraftTally, on: Boolean, shown: Boolean, onShow: () -> Unit, toggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(16.dp)).background(if (shown) BrandTint else CardAlt)
            .bouncyClick(haptic = false, onClick = onShow).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(currencyOf(c.currency).name, style = MaterialTheme.typography.titleSmall, color = if (on) Ink else Faint)
            Text("${count(c.items.size, "item")} · ${rupees(t.spent, c.currency)} spent", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Box(Modifier.size(44.dp).clip(CircleShape).bouncyClick(haptic = false, onClick = toggle), contentAlignment = Alignment.Center) {
            Box(Modifier.size(26.dp).clip(CircleShape).background(if (on) BrandFill else Card).border(1.5.dp, if (on) Brand else Line, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Glyphs.Check, if (on) "Brought over" else "Left behind", tint = if (on) OnBrand else Color.Transparent, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** What's in the file, everybody's balance, and whether they agree with the other app's own. */
@Composable
private fun Summary(from: String, g: GroupDraft, t: DraftTally, me: String?, leftOut: Boolean) {
    Panel {
        FitText(rupees(t.spent, g.currency), MaterialTheme.typography.displaySmall, Ink)
        Text(
            listOfNotNull(count(t.expenses, "expense"), count(t.payments, "payment").takeIf { t.payments > 0 }).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium, color = Muted,
        )
        val (a, b) = t.firstDay to t.lastDay
        if (a != null && b != null) Text(daySpan(a, b), style = MaterialTheme.typography.bodyMedium, color = Muted)
        Spacer(Modifier.height(14.dp))
        t.net.entries.sortedByDescending { it.value }.forEach { (name, net) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(name, 34.dp)
                Spacer(Modifier.width(10.dp))
                Text(if (name == me) "You" else name, style = MaterialTheme.typography.bodyLarge, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    val owes = if (name == me) "owe" else "owes"
                    val gets = if (name == me) "get back" else "gets back"
                    Text(if (net == 0L) "settled" else if (net > 0) gets else owes, style = MaterialTheme.typography.labelSmall, color = balanceColor(net))
                    if (net != 0L) Text(rupeesAbs(net, g.currency), style = MaterialTheme.typography.titleMedium, color = balanceColor(net), fontFamily = Display, maxLines = 1)
                }
            }
        }
        val by = t.offBy
        if (by != null) {
            Spacer(Modifier.height(10.dp))
            when {
                by == 0L -> Fact(Glyphs.Check, Owed, "Exactly the balances $from shows.")
                leftOut -> Fact(Glyphs.Warn, Warn, "Up to ${rupees(by, g.currency)} away from the balances $from shows. See the rows left out below.")
                else -> Fact(Glyphs.Check, Owed, "Within ${rupees(by, g.currency)} of the balances $from shows, from how it rounds shares.")
            }
        }
    }
}

@Composable
private fun Fact(icon: ImageVector, tint: Color, text: String) {
    Row {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.weight(1f))
    }
}

/** What couldn't be read, so they can be added by hand: never dropped in silence. */
@Composable
private fun LeftOutRows(file: GroupFile) {
    val haptics = rememberHaptics()
    var open by remember { mutableStateOf(false) }
    Panel {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).bouncyClick(haptic = false) { haptics.tick(); open = !open }, verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Warn, null, tint = Warn, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("${count(file.leftOut.size, "row")} left out", style = MaterialTheme.typography.titleSmall, color = Ink)
                Text("You can add ${if (file.leftOut.size == 1) "it" else "them"} by hand afterwards", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            Text(if (open) "Hide" else "Show", style = MaterialTheme.typography.labelLarge, color = Brand, modifier = Modifier.padding(8.dp))
        }
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column {
                file.leftOut.take(50).forEach { s ->
                    Spacer(Modifier.height(10.dp))
                    Text(s.what.ifBlank { "No description" }, style = MaterialTheme.typography.bodyMedium, color = Ink)
                    Text("${s.where}: ${s.why}", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                val more = file.leftOut.size - 50
                if (more > 0) Text("and $more more", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(top = 10.dp))
            }
        }
    }
}

/**
 * The ways in, where someone would look for them: an empty home, the new-group dialog,
 * settings. Nothing at all when no plugin offers one.
 */
@Composable
fun GroupSourceLinks(open: (String) -> Unit) {
    rememberGroupSources().forEach { s ->
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(BrandTint).bouncyClick { open(s.id) }.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(s.icon, null, tint = Brand, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Coming from ${s.from}?", style = MaterialTheme.typography.titleSmall, color = Ink)
                Text("Bring a group over, balances and all", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            Text("›", style = MaterialTheme.typography.headlineSmall, color = Brand)
        }
    }
}
