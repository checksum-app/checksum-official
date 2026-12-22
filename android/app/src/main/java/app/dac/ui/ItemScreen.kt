package app.dac.ui

import app.dac.SoundManager.Sfx
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import uniffi.dac.Activity
import uniffi.dac.ActivityKind
import uniffi.dac.GroupDetail
import uniffi.dac.HistoryItem

/** One expense or payment: what it is now, every version, and how to fix a conflict or duplicate. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemScreen(gid: String, obj: String, back: () -> Unit, editExpense: (String) -> Unit, editPayment: (String) -> Unit) {
    val repo = rememberRepo()
    val v = repoVersion()
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val sounds = rememberSounds()
    val scope = rememberCoroutineScope()
    // (and whether this phone may change it: the ledger takes edits only from someone it names,
    // so Edit and Delete aren't offered to anyone else only to be refused after the work)
    val data by produceState<Triple<GroupDetail, List<HistoryItem>, Boolean>?>(null, gid, obj, v) {
        repo.readOrNull { Triple(it.detail(gid), it.history(gid, obj), it.canChange(gid, obj)) }?.let { value = it }
    }
    var confirmDelete by remember { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var photoGen by remember { mutableStateOf(0) }
    // photos can arrive from another phone while this is open
    val arrived by ReceiptPhotos.arrivals.collectAsState()
    val photos by produceState(emptyList<String>(), obj, photoGen, arrived) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ReceiptPhotos.of(ctx, obj).map { it.path } }
    }
    var confirmPhoto by remember { mutableStateOf(false) }
    val d = data?.first
    val history = data?.second ?: emptyList()
    val mine = data?.third == true
    val a: Activity? = d?.activity?.firstOrNull { it.obj == obj }
    val isPay = a?.kind == ActivityKind.PAYMENT
    val me = d?.summary?.myName ?: ""
    MoneyIn(d?.summary?.currency)

    fun run(what: String, deleting: Boolean = false, block: (uniffi.dac.Ledger) -> Unit) = scope.launch {
        repo.write(block)
            .onSuccess { if (deleting) { haptics.destructive(); sounds?.play(Sfx.Deleted) } else haptics.confirm() }
            .onFailure { haptics.reject(); snack.showSnackbar(it.message ?: "$what failed") }
    }

    CompositionLocalProvider(LocalPeople provides (d?.let { peopleSlots(it) } ?: emptyMap()), LocalGhosts provides (d?.let { ghostsOf(it) } ?: emptySet()), LocalHanded provides (d?.let { handedOf(it) } ?: emptyMap())) {
        Scaffold(
            containerColor = Page,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Page),
                    title = { Text(if (isPay) "Payment" else "Expense", style = MaterialTheme.typography.titleLarge) },
                    navigationIcon = { IconButton(onClick = { haptics.tap(); back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                    actions = {
                        if (a != null && !a.voided && d.summary.isMember && mine) {
                            IconButton(onClick = { haptics.tap(); if (isPay) editPayment(obj) else editExpense(obj) }) { Icon(Icons.Default.Edit, "Edit") }
                            IconButton(onClick = { haptics.tap(); confirmDelete = true }) { Icon(Icons.Default.Delete, "Delete", tint = Owes) }
                        }
                    },
                )
            },
            snackbarHost = { DacSnackbarHost(snack) },
        ) { pad ->
            if (a == null) return@Scaffold
            LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Panel(gold = isPay && !a.voided) {
                        Text(a.note ?: if (isPay) "Payment" else "Expense", style = MaterialTheme.typography.titleLarge, color = if (a.voided) Faint else Ink, modifier = Modifier.struck(a.voided))
                        FitText(rupees(a.total), MaterialTheme.typography.displaySmall, if (a.voided) Faint else Ink, Modifier.struck(a.voided))
                        val dated = a.date
                        val brought = a.broughtMs
                        if (brought != null) {
                            // listed on the day it happened; said here, when it was really added
                            Text("Dated ${prettyDay(dated ?: dayOf(a.createdMs))}", style = MaterialTheme.typography.bodyMedium, color = Ink, fontWeight = FontWeight.Medium)
                            Text(
                                "Brought over from another app by ${if (a.createdBy == me) "you" else a.createdBy}, ${stamp(brought)}" + if (a.edited) " · edited ${stamp(a.timeMs)}" else "",
                                style = MaterialTheme.typography.bodySmall, color = Faint,
                            )
                        } else if (dated != null) {
                            // the day it happened, and, always beside it, when it was really added
                            Text("Dated ${prettyDay(dated)}", style = MaterialTheme.typography.bodyMedium, color = Ink, fontWeight = FontWeight.Medium)
                            Text(
                                "Added ${stamp(a.createdMs)} by ${if (a.createdBy == me) "you" else a.createdBy}" + if (a.edited) " · edited ${stamp(a.timeMs)}" else "",
                                style = MaterialTheme.typography.bodySmall, color = Faint,
                            )
                        } else {
                            // (an old one changed today wasn't added today)
                            val change = if (a.voided) " · deleted ${stamp(a.timeMs)}" else if (a.edited) " · edited ${stamp(a.timeMs)}" else ""
                            Text((if (change.isEmpty()) "" else "Added ") + stamp(a.createdMs) + change, style = MaterialTheme.typography.bodySmall, color = Faint)
                        }
                        Spacer(Modifier.height(12.dp))
                        if (isPay) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Avatar(a.paidBy.first().name, 40.dp)
                                Spacer(Modifier.width(10.dp))
                                // long names share the line, so neither pushes the other off it
                                Box(Modifier.weight(1f, fill = false)) { Name(a.paidBy.first().name, MaterialTheme.typography.bodyLarge, me) }
                                Text(" paid ", color = Muted, style = MaterialTheme.typography.bodyLarge, maxLines = 1, softWrap = false)
                                Box(Modifier.weight(1f, fill = false)) { Name(a.owedBy.first().name, MaterialTheme.typography.bodyLarge, me, midSentence = true) }
                            }
                        } else {
                            a.paidBy.forEach { s ->
                                Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Avatar(s.name, 40.dp)
                                    Spacer(Modifier.width(10.dp))
                                    // the amount goes under a name it doesn't fit beside, so neither is cut
                                    FlowRow(Modifier.weight(1f)) {
                                        Row {
                                            Box(Modifier.weight(1f, fill = false)) { Name(s.name, MaterialTheme.typography.bodyLarge, me) }
                                            Text(" paid ", color = Muted, style = MaterialTheme.typography.bodyLarge, maxLines = 1, softWrap = false)
                                        }
                                        FitText(rupees(s.amount), MaterialTheme.typography.bodyLarge, Muted)
                                    }
                                }
                            }
                            if (a.items.isNotEmpty()) {
                                Spacer(Modifier.height(12.dp))
                                Text("${a.items.size} ${if (a.items.size == 1) "subitem" else "subitems"}", style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.height(4.dp))
                                a.items.forEachIndexed { i, it0 ->
                                    SubItemRow(i, it0, me)
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(if (a.items.isNotEmpty()) "Each person's total" else "Split", style = MaterialTheme.typography.titleSmall)
                            a.owedBy.forEach { s ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Avatar(s.name, 30.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Box(Modifier.weight(1f)) { Name(s.name, MaterialTheme.typography.bodyMedium, me) }
                                    Spacer(Modifier.width(8.dp))
                                    Text(rupees(s.amount), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }
                            }
                        }
                        if (a.voided) Text("Deleted. Not counted in anyone's balance.", color = Owes, modifier = Modifier.padding(top = 10.dp))
                    }
                }
                if (photos.isNotEmpty()) {
                    item {
                        Panel {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("The bill", style = MaterialTheme.typography.titleSmall)
                                    val shared by (ctx.applicationContext as app.dac.DacApp).sharePhotos.collectAsState()
                                    Text(if (shared) "Kept with the expense, shared with the group" else "Kept on this phone with the expense", style = MaterialTheme.typography.bodySmall, color = Muted)
                                }
                                TextButton(onClick = { haptics.tap(); confirmPhoto = true }) { Text("Remove", color = Muted) }
                            }
                            Spacer(Modifier.height(10.dp))
                            PhotoStrip(photos, height = 140)
                        }
                    }
                }
                if (a.conflicted) {
                    item {
                        Notice(
                            "Conflicting edits",
                            "These versions were made at the same time on different phones. Nobody's balance includes this until someone involved picks one. " +
                                "Picking one replaces both, on every phone, after the next sync.",
                            OwesTint, Owes,
                        )
                    }
                    items(history.filter { it.isHead }, key = { "h" + it.id }) { h ->
                        // (only someone it names can pick: everyone else sees the versions)
                        val keep: (@Composable () -> Unit)? = if (!mine) null else {
                            {
                                BigButton(if (h.kind.startsWith("VOID")) "Keep it deleted" else "Keep this version") {
                                    run("Resolving") { l ->
                                        when {
                                            h.kind.startsWith("VOID") -> l.deleteItem(gid, obj)
                                            isPay -> l.editPayment(gid, obj, h.paidBy.first().amount, h.note)
                                            else -> l.saveExpense(gid, obj, h.note, h.paidBy, h.owedBy, h.items, h.date)
                                        }
                                    }
                                }
                            }
                        }
                        VersionCard(h, isPay, me, keep)
                    }
                }
                if (a.flaggedDuplicate && !a.voided) {
                    item {
                        Notice(
                            "Possible duplicate",
                            "Another payment for the same amount between the same people was recorded at the same time on another phone. " +
                                "Both count. " + if (mine) "If it was really paid once, delete one of them; if both are real, leave them."
                                else "If it was really paid once, either of the two people in it can delete one.",
                            WarnTint, Warn,
                            actions = if (!mine) null else { { BigButton("Delete this one", Modifier.width(180.dp), color = Owes) { run("Deleting", deleting = true) { it.deleteItem(gid, obj) } } } },
                        )
                    }
                }
                if (a.hasIt.isNotEmpty() || a.notYet.isNotEmpty()) item { WhoHasThis(a) }
                item { Text("History", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp)) }
                items(history.reversed(), key = { it.id }) { h -> VersionCard(h, isPay, me, null) }
            }
        }

        if (confirmDelete) {
            DacDialog(
                onDismissRequest = { confirmDelete = false },
                containerColor = Card,
                title = { Text("Delete this?", style = MaterialTheme.typography.titleLarge) },
                text = {
                    Text(
                        "It stops counting for everyone. If you were charged for it, this also records that you objected: only you can put your name back on it.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                confirmButton = { BigButton("Delete", Modifier.width(130.dp), color = Owes) { confirmDelete = false; run("Deleting", deleting = true) { it.deleteItem(gid, obj) } } },
                dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel", color = Muted) } },
            )
        }
        if (confirmPhoto) {
            DacDialog(
                onDismissRequest = { confirmPhoto = false },
                containerColor = Card,
                title = { Text("Remove the photo?", style = MaterialTheme.typography.titleLarge) },
                text = { Text("The expense stays as it is. Only the picture of the bill goes, from this phone. Anyone in the group who already has it keeps their copy.", style = MaterialTheme.typography.bodyMedium) },
                confirmButton = {
                    BigButton("Remove", Modifier.width(130.dp), color = Owes) {
                        confirmPhoto = false; ReceiptPhotos.remove(ctx, obj); photoGen++; haptics.destructive()
                    }
                },
                dismissButton = { TextButton(onClick = { confirmPhoto = false }) { Text("Cancel", color = Muted) } },
            )
        }
    }
}

/** Everyone else in the group, by whether their phone has the item as it is now. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WhoHasThis(a: Activity) {
    Panel {
        Text("Who has this", style = MaterialTheme.typography.titleSmall)
        listOf(true to a.hasIt, false to a.notYet).filter { it.second.isNotEmpty() }.forEach { (has, names) ->
            Text(
                if (has) "On their phone" else "Not yet",
                style = MaterialTheme.typography.labelMedium, color = if (has) Brand else Muted, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                names.forEach { n ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.alpha(if (has) 1f else 0.55f)) {
                        Avatar(n, 28.dp)
                        Spacer(Modifier.width(8.dp))
                        Name(n, MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        if (a.notYet.isNotEmpty()) Text(
            if (a.edited || a.voided) "They may still have an earlier version. This changes once their phone has synced and yours hears of it."
            else "This changes once their phone has synced and yours hears of it.",
            style = MaterialTheme.typography.bodySmall, color = Faint, modifier = Modifier.padding(top = 10.dp),
        )
    }
}

/** One version of the item, opening into a tree: who paid, and who it was split between. */
@Composable
private fun VersionCard(h: HistoryItem, isPay: Boolean, me: String, action: (@Composable () -> Unit)?) {
    var open by rememberSaveable(h.id) { mutableStateOf(action != null) }
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "chev")
    val void = h.kind.startsWith("VOID")
    Panel(pad = 14.dp) {
        val what = when (h.kind) {
            "EXPENSE" -> "Added"
            "PAY" -> "Recorded"
            "CORRECT", "CORRECT_PAY" -> "Edited"
            "VOID", "VOID_PAY" -> "Deleted"
            else -> h.kind
        }
        val total = h.paidBy.sumOf { it.amount }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).bouncyClick(enabled = !void) { open = !open },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(h.author, 34.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row {
                    Text("$what by ", style = MaterialTheme.typography.bodyMedium)
                    Name(h.author, MaterialTheme.typography.bodyMedium, me, inRow = true)
                }
                Text(stamp(h.timeMs) + (h.date?.let { " · dated ${shortDay(it)}" } ?: ""), style = MaterialTheme.typography.bodySmall, color = Faint)
            }
            if (!void) {
                Spacer(Modifier.width(8.dp))
                FitAmount(rupees(total), MaterialTheme.typography.titleMedium.copy(fontFamily = Display), Ink, max = 130.dp)
                Icon(Icons.Default.KeyboardArrowDown, null, tint = Muted, modifier = Modifier.rotate(turn))
            }
        }
        h.note?.let { if (!void) Text("“$it”", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(start = 44.dp)) }
        AnimatedVisibility(open && !void, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(Modifier.padding(start = 16.dp, top = 8.dp)) {
                TreeNode(if (isPay) "Paid by" else "Paid by", null, last = false, depth = 0)
                h.paidBy.forEachIndexed { i, sh -> TreeNode(sh.name, sh.amount, last = i == h.paidBy.lastIndex, depth = 1, me = me, parentLast = false) }
                TreeNode(if (isPay) "Received by" else "Split between", null, last = true, depth = 0)
                h.owedBy.forEachIndexed { i, sh -> TreeNode(sh.name, sh.amount, last = i == h.owedBy.lastIndex, depth = 1, me = me, parentLast = true) }
            }
        }
        if (action != null) {
            Spacer(Modifier.height(10.dp))
            action()
        }
    }
}

/**
 * One row of the tree, with drawn connectors: a vertical rule from the parent, an elbow
 * into this row, and (for children of a non-last branch) the parent's rule continuing.
 */
@Composable
private fun TreeNode(label: String, amount: Long?, last: Boolean, depth: Int, me: String? = null, parentLast: Boolean = true) {
    val rule = Line
    val step = 22.dp
    Row(
        Modifier.fillMaxWidth().height(if (depth == 0) 32.dp else 38.dp).drawBehind {
            val s = step.toPx()
            val mid = size.height / 2
            val w = 2.dp.toPx()
            // the parent's rule continues past a child of a branch that isn't last
            if (depth == 1 && !parentLast) drawLine(rule, Offset(s / 2, 0f), Offset(s / 2, size.height), w)
            val x = depth * s + s / 2
            drawLine(rule, Offset(x, 0f), Offset(x, if (last) mid else size.height), w)
            drawLine(rule, Offset(x, mid), Offset(x + s / 2, mid), w)
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(step * (depth + 1) + 4.dp))
        if (amount == null) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = Muted)
        } else {
            Avatar(label, 26.dp)
            Spacer(Modifier.width(8.dp))
            // a ghost handed to someone since: show who it is now, and who it was
            val now = LocalHanded.current[label]?.takeIf { it != label }
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Name(now ?: label, MaterialTheme.typography.bodyMedium, me)
                if (now != null) Text("  was $label", style = MaterialTheme.typography.labelSmall, color = Faint, maxLines = 1)
            }
            Text(rupees(amount), style = MaterialTheme.typography.labelLarge, color = Ink, maxLines = 1)
        }
    }
}

/** One sub-item of an itemised expense: its number and name, who had it, and its price. */
@Composable
private fun SubItemRow(index: Int, item: uniffi.dac.SubItem, me: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(CardAlt).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(22.dp).clip(CircleShape).background(BrandTint), contentAlignment = Alignment.Center) {
            Text("${index + 1}", style = MaterialTheme.typography.labelSmall, color = Brand, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            SlideText(item.label, MaterialTheme.typography.bodyMedium, Ink)
            val who = item.owedBy.map { it.name }
            Text(
                when {
                    who.size == 1 -> if (who[0] == me) "Yours" else who[0]
                    else -> who.joinToString(", ") { if (it == me) "You" else it }
                },
                style = MaterialTheme.typography.labelSmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(rupees(item.owedBy.sumOf { it.amount }), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
