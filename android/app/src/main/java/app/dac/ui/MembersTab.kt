package app.dac.ui

import app.dac.SoundManager.Sfx
import app.dac.plugin.cut
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import uniffi.dac.GroupDetail
import uniffi.dac.MemberSync
import uniffi.dac.SyncStatus
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Who agrees with whom. This phone is the centre; each member floats around it. A solid
 * tether = their phone held exactly the same data as this one at the last sync and nothing
 * has changed since; members tethered that way also agree with each other. Dashed = synced
 * before but out of date. No tether = never synced. Drag a member onto yourself to sync
 * with their phone now; pull them away from you until the tether snaps to stop syncing with
 * them for a while ([paused]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MembersTab(
    d: GroupDetail,
    gid: String,
    openMember: (String) -> Unit,
    connect: suspend (String) -> String,
    notify: (String) -> Unit,
    addPeople: () -> Unit,
    paused: Set<String> = emptySet(),
    pause: (String) -> Unit = {},
) {
    val me = d.summary.myName
    val repo = rememberRepo()
    val haptics = rememberHaptics()
    val sounds = rememberSounds()
    val scope = rememberCoroutineScope()
    var removing by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }          // the "+ Add" menu
    var addingGhosts by remember { mutableStateOf(false) }
    var assigning by remember { mutableStateOf<String?>(null) }
    val gone = d.members.filter { it.removed }.map { it.name }.toSet()
    val others = d.peers.filter { it.status != SyncStatus.ME && it.name !in gone }
    val agree = others.count { it.status == SyncStatus.IN_SYNC }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CloudPanel(gid, d)
        if (others.isEmpty()) {
            // no other phones yet: a short note, not an empty map
            Panel {
                Text("Only your phone so far", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (d.members.any { it.ghost }) "People without the app live here on your phone. Invite someone and your phones will sync."
                    else "Invite someone and your phones will sync here.",
                    style = MaterialTheme.typography.bodySmall, color = Muted,
                )
                if (d.summary.isMember) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Invite with the app ›", style = MaterialTheme.typography.labelLarge, color = Brand,
                        modifier = Modifier.clip(RoundedCornerShape(50)).bouncyClick(onClick = addPeople).padding(vertical = 6.dp),
                    )
                }
            }
        } else Panel(pad = 0.dp) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp)) {
                Text(
                    when {
                        others.isEmpty() -> "Just you so far"
                        agree == others.size -> "Everyone agrees"
                        agree == 0 -> "Not in sync yet"
                        else -> "$agree of ${others.size} agree with you"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text("Drag someone onto yourself to sync with their phone. Pull them away to pause it.", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            BlobField(me, others, connect, notify, paused, pause)
            FlowRow(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Legend(SyncStatus.IN_SYNC, "Same data")
                Legend(SyncStatus.BEHIND, "Out of date")
                Legend(SyncStatus.NEVER, "Never synced")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Star, null, tint = Gold, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Admin", style = MaterialTheme.typography.labelSmall, color = Muted, maxLines = 1)
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Eyebrow("Members", Modifier.weight(1f))
            if (d.summary.isMember) {
                Box {
                    Text(
                        "+ Add people", style = MaterialTheme.typography.labelLarge, color = Brand, maxLines = 1,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(BrandTint)
                            .bouncyClick { if (d.summary.isCreator) adding = true else addPeople() }.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    DropdownMenu(adding, onDismissRequest = { adding = false }, containerColor = Card) {
                        DropdownMenuItem(
                            { Column { Text("Invite someone"); Text("They join with the app", style = MaterialTheme.typography.bodySmall, color = Muted) } },
                            onClick = { adding = false; addPeople() },
                        )
                        DropdownMenuItem(
                            { Column { Text("Add without the app"); Text("You keep their items for them", style = MaterialTheme.typography.bodySmall, color = Muted) } },
                            onClick = { adding = false; addingGhosts = true },
                        )
                    }
                }
            }
        }
        d.peers.sortedBy { if (it.name == me) 0 else if (it.name in gone) 2 else 1 }.forEach { p ->
            val net = d.members.firstOrNull { it.name == p.name }?.net ?: 0
            val isGone = p.name in gone
            MemberRow(
                p, net, me, isGone, isAdmin = p.name == d.creatorName,
                canRemove = d.summary.isCreator && p.name != me && !isGone,
                open = { openMember(p.name) }, remove = { removing = p.name },
            )
        }
        // ghosts: people without the app, run by the creator until handed to a member
        d.members.filter { it.ghost }.forEach { g ->
            GhostRow(g.name, g.net, canManage = d.summary.isCreator, open = { openMember(g.name) }, assign = { assigning = g.name })
        }
        // joined under their own name = not "handed over", they just are that person now
        val handed = d.ghosts.filter { it.assignedTo != null && it.assignedTo != it.name }
        if (handed.isNotEmpty()) {
            Eyebrow("Handed over")
            handed.forEach { g ->
                Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(g.name, style = MaterialTheme.typography.bodyMedium, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Text("  →  ", style = MaterialTheme.typography.bodyMedium, color = Faint)
                    Box(Modifier.weight(1f, fill = false)) { Name(g.assignedTo!!, MaterialTheme.typography.bodyMedium, me) }
                }
            }
        }
    }

    if (addingGhosts) AddGhostsDialog(gid, d.members.map { it.name }.toSet() + d.ghosts.map { it.name }) { addingGhosts = false }
    assigning?.let { ghost ->
        val real = d.members.filter { !it.ghost && !it.removed }.map { it.name }
        DacDialog(
            onDismissRequest = { assigning = null },
            containerColor = Card,
            title = { Text("Hand $ghost to…", style = MaterialTheme.typography.headlineSmall) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Everything $ghost paid or owes becomes theirs, and they can edit those items. Use it when $ghost joins with the app. This can't be undone.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (real.size <= 1) {
                        Text(
                            "$ghost hasn't joined yet? Invite them first (People → Add people → Invite), then hand $ghost to them.",
                            style = MaterialTheme.typography.bodySmall, color = Warn,
                        )
                    }
                    real.forEach { n ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardAlt).bouncyClick {
                                assigning = null
                                scope.launch {
                                    repo.write { it.assignGhost(gid, ghost, n) }
                                        .onSuccess { haptics.confirm(); notify("$ghost is now $n") }
                                        .onFailure { haptics.reject(); notify(it.message ?: "Couldn't do that") }
                                }
                            }.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CompositionLocalProvider(LocalOpenMember provides null) { Avatar(n, 32.dp) }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                // (the whole row picks them: the name doesn't open their ledger here)
                                CompositionLocalProvider(LocalOpenMember provides null) { Name(n, MaterialTheme.typography.titleSmall, me) }
                                Text(
                                    if (n == me) "$ghost was you: anything between you two cancels out" else "$ghost's items become $n's",
                                    style = MaterialTheme.typography.labelSmall, color = Muted,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { assigning = null }) { Text("Cancel", color = Muted) } },
        )
    }

    removing?.let { who ->
        val net = d.members.firstOrNull { it.name == who }?.net ?: 0
        val cloudLink = (LocalContext.current.applicationContext as app.dac.DacApp).cloud.linkOf(gid)
        DacDialog(
            onDismissRequest = { removing = null },
            containerColor = Card,
            title = { Text("Remove $who?", style = MaterialTheme.typography.headlineSmall) },
            text = {
                Text(
                    "$who won't be able to add or change anything, and can't be added to new expenses. " +
                        (if (net != 0L) "Their balance (${if (net < 0) "owes" else "is owed"} ${rupeesAbs(net)}) stays until it's settled; payments with them still work. " else "") +
                        "This can't be undone, and the name stays reserved." +
                        (cloudLink?.let { c ->
                            "\n\nThis group syncs through ${c.name?.let { "\"$it\"" } ?: "a cloud file"}: also stop sharing it with $who in ${c.place ?: "your cloud app"}, so they can't change the file."
                        } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    scope.launch {
                        repo.write { it.removeMember(gid, who) }
                            .onSuccess { haptics.destructive(); sounds?.play(Sfx.Deleted); notify("$who was removed") }
                            .onFailure { haptics.reject(); notify(it.message ?: "Couldn't remove") }
                    }
                }) { Text("Remove", color = Owes, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel", color = Muted) } },
        )
    }
}

/**
 * One member: avatar (its badge is the sync status; tap it for details), name and pills on
 * one line, balance on the right, and a menu for the admin. Everything stays on one line
 * at any width: the name ellipsises, the amount shrinks to fit.
 */
@Composable
private fun MemberRow(p: MemberSync, net: Long, me: String, isGone: Boolean, isAdmin: Boolean, canRemove: Boolean, open: () -> Unit, remove: () -> Unit) {
    var info by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    Panel(Modifier.clip(RoundedCornerShape(PanelCorner)).bouncyClick(onClick = open).alpha(if (isGone) 0.6f else 1f), pad = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box {
                Avatar(p.name, 44.dp)
                if (!isGone) {
                    Box(Modifier.align(Alignment.BottomEnd).offset(x = 3.dp, y = 3.dp).clip(CircleShape).bouncyClick(haptic = false) { info = true }.padding(2.dp)) {
                        if (p.status == SyncStatus.ME) Box(Modifier.size(14.dp)) else SyncBadge(p.status, 16.dp)
                    }
                }
                DropdownMenu(info, onDismissRequest = { info = false }, containerColor = Card) {
                    Text(
                        if (isGone) "Removed: can't add anything; debts can still be settled" else statusLine(p),
                        style = MaterialTheme.typography.bodySmall, color = Ink,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp).widthIn(max = 240.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            // name first; the admin mark is a small star and "removed" a strike, so the name keeps its room
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f, fill = false).struck(isGone)) { Name(p.name, MaterialTheme.typography.titleSmall, me) }
                if (isAdmin) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Default.Star, "Admin", tint = Gold, modifier = Modifier.size(16.dp))
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.widthIn(max = 110.dp), horizontalAlignment = Alignment.End) {
                FitText(
                    (if (isGone) "removed · " else "") + when {
                        net > 0 -> if (p.name == me) "are owed" else "is owed"
                        net < 0 -> if (p.name == me) "owe" else "owes"
                        else -> "even"
                    },
                    MaterialTheme.typography.labelSmall, if (isGone) Owes else Muted, end = true,
                )
                if (net != 0L) FitText(rupeesAbs(net), MaterialTheme.typography.titleSmall, balanceColor(net), end = true)
            }
            if (canRemove) {
                Box {
                    Box(Modifier.size(36.dp).clip(CircleShape).bouncyClick(haptic = false) { menu = true }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.MoreVert, "More", tint = Muted, modifier = Modifier.size(20.dp))
                    }
                    DropdownMenu(menu, onDismissRequest = { menu = false }, containerColor = Card) {
                        DropdownMenuItem({ Text("View ledger") }, onClick = { menu = false; open() })
                        DropdownMenuItem({ Text("Remove from group", color = Owes) }, onClick = { menu = false; remove() })
                    }
                }
            }
        }
    }
}

/** A ghost: no sync badge (no phone), a "no app" note, and for the creator a hand-over action. */
@Composable
private fun GhostRow(name: String, net: Long, canManage: Boolean, open: () -> Unit, assign: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Panel(Modifier.clip(RoundedCornerShape(PanelCorner)).bouncyClick(onClick = open), pad = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(name, 44.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Name(name, MaterialTheme.typography.titleSmall)
                Text("No app yet", style = MaterialTheme.typography.labelSmall, color = Faint, maxLines = 1)
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.widthIn(max = 110.dp), horizontalAlignment = Alignment.End) {
                FitText(when { net > 0 -> "is owed"; net < 0 -> "owes"; else -> "even" }, MaterialTheme.typography.labelSmall, Muted, end = true)
                if (net != 0L) FitText(rupeesAbs(net), MaterialTheme.typography.titleSmall, balanceColor(net), end = true)
            }
            if (canManage) {
                Box {
                    Box(Modifier.size(36.dp).clip(CircleShape).bouncyClick(haptic = false) { menu = true }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.MoreVert, "More", tint = Muted, modifier = Modifier.size(20.dp))
                    }
                    DropdownMenu(menu, onDismissRequest = { menu = false }, containerColor = Card) {
                        DropdownMenuItem({ Text("View ledger") }, onClick = { menu = false; open() })
                        DropdownMenuItem({ Text("Hand to a member…") }, onClick = { menu = false; assign() })
                    }
                }
            }
        }
    }
}

/**
 * Add people without the app, one after another: type a name, Enter (or Add), and it pops
 * into the list. Used from the People tab and right after making a solo group.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddGhostsDialog(gid: String, taken: Set<String>, intro: String? = null, close: () -> Unit) {
    val repo = rememberRepo()
    val haptics = rememberHaptics()
    val sounds = rememberSounds()
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val added = remember { mutableStateListOf<String>() }
    var saving by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    /** [last]: the one still in the box as the dialog is finished with; it closes once they're in. */
    fun add(last: Boolean = false) {
        val n = name.trim()
        if (n.isEmpty() || saving) return
        if (n in taken || n in added) { error = "$n is already in the group"; haptics.reject(); return }
        saving = true
        scope.launch {
            repo.write { it.addGhost(gid, n) }
                .onSuccess { haptics.confirm(); added += n; name = ""; error = null; if (last) close() }
                .onFailure { haptics.reject(); error = it.message }
            saving = false
        }
    }
    DacDialog(
        onDismissRequest = close,
        containerColor = Card,
        title = { Text("Add people without the app", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    intro ?: "They show up like everyone else, and anyone can split with them. You keep their items; when they get the app, hand their history to them from the People tab.",
                    style = MaterialTheme.typography.bodyMedium, color = Muted,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        name, { name = it.cut(40); error = null },
                        placeholder = { Text("Their name") },
                        singleLine = true,
                        colors = dacFieldColors(),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { add() }),
                        modifier = Modifier.weight(1f).focusRequester(focus),
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(if (name.isNotBlank()) BrandFill else Line).bouncyClick(enabled = name.isNotBlank()) { add() },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Default.Add, "Add", tint = if (name.isNotBlank()) OnBrand else Muted) }
                }
                error?.let { Text(it, color = Owes, style = MaterialTheme.typography.bodySmall) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    added.forEach { n ->
                        key(n) {
                            val shown = remember { MutableTransitionState(false).apply { targetState = true } }
                            androidx.compose.animation.AnimatedVisibility(shown, enter = scaleIn(spring(dampingRatio = 0.45f, stiffness = 600f)) + fadeIn()) {
                                Row(
                                    Modifier.clip(RoundedCornerShape(50)).background(BrandTint).padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CompositionLocalProvider(LocalGhosts provides setOf(n), LocalOpenMember provides null) { Avatar(n, 28.dp) }
                                    Spacer(Modifier.width(6.dp))
                                    Text(n, style = MaterialTheme.typography.labelLarge, color = BrandDeep, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        },
        // (a name typed and not added yet goes in too, rather than being dropped without a word)
        confirmButton = {
            TextButton(onClick = { if (name.isBlank()) close() else add(last = true) }) {
                Text(if (added.isNotEmpty()) "Done" else if (name.isBlank()) "Cancel" else "Add", color = Brand, fontWeight = FontWeight.Bold)
            }
        },
    )
}

private fun statusLine(p: MemberSync): String = when (p.status) {
    SyncStatus.ME -> "This phone"
    SyncStatus.IN_SYNC -> "Same data as you · ${ago(p.lastMs)}${when (p.via) { "file" -> " (file)"; "cloud" -> " (cloud)"; else -> "" }}"
    SyncStatus.BEHIND -> "Out of date · last synced ${ago(p.lastMs)}"
    SyncStatus.NEVER -> "Never synced with you"
}

/** A small round badge: tick (same data), arrows (out of date), dot (never). */
@Composable
fun SyncBadge(s: SyncStatus, size: Dp) {
    val (bg, glyph) = when (s) {
        SyncStatus.IN_SYNC -> Owed to "✓"
        SyncStatus.BEHIND -> Warn to "↻"
        else -> Faint to "•"
    }
    Box(
        Modifier.size(size).clip(CircleShape).background(bg).border(2.dp, Card, CircleShape),
        contentAlignment = Alignment.Center,
    ) { with(LocalDensity.current) { Text(glyph, color = Color.White, fontSize = (size * 0.55f).toSp(), fontWeight = FontWeight.Bold, lineHeight = (size * 0.6f).toSp()) } }
}

@Composable
private fun Legend(s: SyncStatus, label: String) {
    val brand = Brand
    val faint = Faint
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.width(22.dp).height(10.dp)) {
            val y = size.height / 2
            when (s) {
                SyncStatus.IN_SYNC -> drawLine(brand, Offset(0f, y), Offset(size.width, y), 3.dp.toPx(), StrokeCap.Round)
                SyncStatus.BEHIND -> drawLine(faint, Offset(0f, y), Offset(size.width, y), 2.dp.toPx(), StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(7f, 7f)))
                else -> drawCircle(faint, 3.dp.toPx(), Offset(size.width / 2, y))
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = Muted)
    }
}

@Composable
private fun BlobField(
    me: String,
    others: List<MemberSync>,
    connect: suspend (String) -> String,
    notify: (String) -> Unit,
    paused: Set<String>,
    pause: (String) -> Unit,
) {
    val haptics = rememberHaptics()
    val sounds = rememberSounds()
    val scope = rememberCoroutineScope()
    val p = Palette
    val card = Card
    // Person colours resolved up front: draw lambdas can't read composition locals.
    val colors = others.associate { it.name to personColorOf(it.name) }
    var busy by remember { mutableStateOf<String?>(null) }
    var busyJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    WorkingHaptics(busy != null)
    // pulled far enough from you that letting go pauses syncing with them
    var pulling by remember { mutableStateOf<String?>(null) }
    var nearMe by remember { mutableStateOf<String?>(null) }
    val ripple = remember { Animatable(0f) }
    val anim = rememberInfiniteTransition(label = "field")
    // A slow, small drift: alive, not busy. The flow only shows while a sync runs.
    val t by anim.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(14000, easing = LinearEasing), RepeatMode.Restart), label = "t")
    val flow by anim.animateFloat(0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "flow")
    val drags = remember(others.map { it.name }) { others.associate { it.name to Animatable(Offset.Zero, Offset.VectorConverter) } }
    val density = LocalDensity.current
    val meR = with(density) { 48.dp.toPx() }
    val blobR = with(density) { 34.dp.toPx() }
    val snapAt = with(density) { 56.dp.toPx() }   // how far past their place the tether snaps
    val meScale by animateFloatAsState(if (nearMe != null) 1.1f else 1f, spring(dampingRatio = 0.5f, stiffness = 400f), label = "magnet")

    BoxWithConstraints(Modifier.fillMaxWidth().height(if (others.size <= 2) 280.dp else 360.dp)) {
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { maxHeight.toPx() }
        val center = Offset(w / 2, h / 2)
        // An ellipse that uses the whole field, leaving room for name labels.
        val rx = w / 2 - blobR - with(density) { 30.dp.toPx() }
        val ry = h / 2 - blobR - with(density) { 46.dp.toPx() }
        val ring = min(rx, ry)
        val drift = with(density) { 4.dp.toPx() }
        // One member sits up and to the right (straight up, the short field would put them on
        // top of you); two on a diagonal; otherwise spread evenly from the top.
        fun angle(i: Int) = when (others.size) {
            1 -> -PI / 6
            2 -> -3 * PI / 4 + PI * i
            else -> 2 * PI * i / others.size - PI / 2
        }.toFloat()
        fun home(i: Int) = Offset(
            center.x + rx * cos(angle(i)) + drift * sin(t + i * 1.7f),
            center.y + ry * sin(angle(i)) + drift * cos(t + i * 1.3f),
        )
        val pos = others.mapIndexed { i, m -> m.name to (home(i) + (drags[m.name]?.value ?: Offset.Zero)) }.toMap()
        val latest by rememberUpdatedState(pos) // the drag handler outlives this frame's positions
        val held by rememberUpdatedState(paused)
        val allAgree = others.isNotEmpty() && others.all { it.status == SyncStatus.IN_SYNC }

        Canvas(Modifier.fillMaxSize()) {
            // Quiet backdrop: a soft pool of the brand colour under this phone.
            drawCircle(Brush.radialGradient(listOf(p.brand.copy(alpha = 0.10f), Color.Transparent), center, ring + blobR * 2), ring + blobR * 2, center)
            val inSync = others.filter { it.status == SyncStatus.IN_SYNC }.mapNotNull { pos[it.name] }
            for (i in inSync.indices) for (j in i + 1 until inSync.size) {
                drawLine(p.brand.copy(alpha = 0.10f), inSync[i], inSync[j], 1.5.dp.toPx())
            }
            others.forEach { m ->
                val q = pos[m.name] ?: return@forEach
                val dist = hypot((q.x - center.x).toDouble(), (q.y - center.y).toDouble()).toFloat()
                if (dist < meR + blobR) return@forEach
                val dir = (q - center) / dist
                val a = center + dir * (meR * meScale + 4.dp.toPx())
                val b = q - dir * (blobR + 4.dp.toPx())
                val person = colors[m.name] ?: p.brand
                when {
                    // being pulled apart: the tether strains, red, thinning as it nears snapping
                    pulling == m.name -> drawLine(p.owes.copy(alpha = 0.8f), a, b, 1.5.dp.toPx(), StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(4f, 8f)))
                    // paused: a snapped tether, a stub at each end
                    m.name in paused -> {
                        val gap = (b - a) * 0.3f
                        drawLine(p.faint, a, a + gap, 2.dp.toPx(), StrokeCap.Round)
                        drawLine(p.faint, b - gap, b, 2.dp.toPx(), StrokeCap.Round)
                    }
                    busy == m.name -> drawLine(
                        Brush.linearGradient(listOf(p.brand, person), a, b), a, b, 3.dp.toPx(), StrokeCap.Round,
                        PathEffect.dashPathEffect(floatArrayOf(14f, 10f), -flow * 24f),
                    )
                    m.status == SyncStatus.IN_SYNC -> {
                        drawLine(p.brand.copy(alpha = 0.12f), a, b, 10.dp.toPx(), StrokeCap.Round)
                        drawLine(Brush.linearGradient(listOf(p.brand, person), a, b), a, b, 3.dp.toPx(), StrokeCap.Round)
                    }
                    m.status == SyncStatus.BEHIND -> drawLine(p.faint, a, b, 2.dp.toPx(), StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(10f, 10f)))
                    else -> {}
                }
            }
            // One ripple when a sync lands.
            if (ripple.value > 0f && ripple.value < 1f) {
                drawCircle(p.owed.copy(alpha = 0.5f * (1f - ripple.value)), meR + ring * ripple.value, center, style = Stroke(3.dp.toPx()))
            }
        }

        // This phone.
        Box(
            Modifier
                .offset { IntOffset((center.x - meR).roundToInt(), (center.y - meR).roundToInt()) }
                .size(with(density) { (meR * 2).toDp() })
                .scale(meScale)
                .shadow(18.dp, CircleShape, ambientColor = p.brand, spotColor = p.brand)
                .clip(CircleShape)
                .background(p.cover)
                .background(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.22f), Color.Transparent), Offset(meR * 0.6f, meR * 0.5f), meR))
                .border(2.dp, if (allAgree) p.gold else Color.White.copy(alpha = 0.25f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("You", color = p.onCover, style = MaterialTheme.typography.titleLarge)
                Text(me, color = p.onCover.copy(alpha = 0.75f), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp))
            }
        }

        others.forEachIndexed { i, m ->
            val q = pos[m.name] ?: return@forEachIndexed
            val drag = drags[m.name] ?: return@forEachIndexed
            val person = colors[m.name] ?: p.brand
            // Name above a blob that sits above the centre, below otherwise: the tether
            // always comes from the other side, so it never crosses the name.
            val above = sin(angle(i)) < -0.3f
            val labelW = with(density) { 110.dp.toPx() }
            val labelH = with(density) { 26.dp.toPx() }
            val labelY = q.y + (if (above) -1 else 1) * (blobR + with(density) { 18.dp.toPx() })
            val labelX = (q.x - labelW / 2).coerceIn(0f, w - labelW)
            Box(
                Modifier.offset { IntOffset(labelX.roundToInt(), (labelY - labelH / 2).roundToInt()) }
                    .width(with(density) { labelW.toDp() }).height(with(density) { labelH.toDp() }),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (m.name in paused) "${m.name} · paused" else m.name, style = MaterialTheme.typography.labelMedium, color = nameColor(m.name), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    modifier = Modifier.shadow(3.dp, RoundedCornerShape(50)).clip(RoundedCornerShape(50)).background(card).padding(horizontal = 10.dp, vertical = 2.dp),
                )
            }
            Box(
                Modifier
                    .offset { IntOffset((q.x - blobR).roundToInt(), (q.y - blobR).roundToInt()) }
                    .size(with(density) { (blobR * 2).toDp() })
                    // (by [drag] and [center] too: they're made anew when someone joins or the field
                    // changes size, and a handler left with the old ones would move nothing)
                    .pointerInput(m.name, drag, center) {
                        detectDragGestures(
                            onDragStart = { haptics.tick() },
                            onDrag = { change, amount ->
                                change.consume()
                                scope.launch { drag.snapTo(drag.value + amount) }
                                val here = latest[m.name] ?: return@detectDragGestures
                                val close = hypot((here.x - center.x).toDouble(), (here.y - center.y).toDouble()) < (meR + blobR) * 1.1
                                if (close && nearMe != m.name) haptics.tick()
                                nearMe = if (close) m.name else null
                                // pulled out past their place: the tether is about to snap
                                val home0 = here - drag.value
                                val stretch = (hypot((here.x - center.x).toDouble(), (here.y - center.y).toDouble()) -
                                    hypot((home0.x - center.x).toDouble(), (home0.y - center.y).toDouble())).toFloat()
                                val snapping = stretch > snapAt && m.name !in held
                                if (snapping && pulling != m.name) haptics.swipeThreshold()
                                pulling = if (snapping) m.name else if (pulling == m.name) null else pulling
                            },
                            onDragEnd = {
                                val now = latest
                                val here = now[m.name] ?: q
                                val hit = nearMe == m.name
                                nearMe = null
                                val snapped = pulling == m.name
                                pulling = null
                                val other = others.firstOrNull { o -> o.name != m.name && now[o.name]?.let { r -> hypot((here.x - r.x).toDouble(), (here.y - r.y).toDouble()) < blobR * 1.6 } == true }
                                scope.launch { drag.animateTo(Offset.Zero, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow)) }
                                when {
                                    snapped -> {
                                        haptics.heavy()
                                        if (busy == m.name) { busyJob?.cancel(); busy = null }
                                        pause(m.name)
                                        notify("Paused syncing with ${m.name} for 30 minutes. Drag them onto yourself to sync again.")
                                    }
                                    hit -> {
                                        haptics.heavy()
                                        busy = m.name
                                        busyJob = scope.launch {
                                            val msg = connect(m.name)
                                            if (busy == m.name) busy = null   // (not someone else's, dragged over meanwhile)
                                            val ok = !(msg.startsWith("Couldn") || msg.contains("isn't nearby"))
                                            if (ok) {
                                                haptics.confirm()
                                                sounds?.play(Sfx.Synced)
                                                // (someone else's can take its place; this one still says how it went)
                                                untilReplaced {
                                                    ripple.snapTo(0f)
                                                    ripple.animateTo(1f, tween(800, easing = FastOutSlowInEasing))
                                                }
                                            } else {
                                                haptics.reject()
                                            }
                                            notify(msg)
                                        }
                                    }
                                    other != null -> notify("Phones sync directly: bring ${m.name}'s and ${other.name}'s phones together, or drag someone onto yourself.")
                                }
                            },
                            onDragCancel = { nearMe = null; pulling = null; scope.launch { drag.animateTo(Offset.Zero) } },
                        )
                    },
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .alpha(if (m.name in paused) 0.45f else 1f)
                        .shadow(if (busy == m.name) 20.dp else 10.dp, CircleShape, ambientColor = person, spotColor = person)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(lerp(person, Color.White, 0.25f), person, lerp(person, Color.Black, 0.25f))))
                        .background(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.30f), Color.Transparent), Offset(blobR * 0.55f, blobR * 0.45f), blobR)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(m.name.trim().firstLetter().uppercase(), color = Color.White, style = MaterialTheme.typography.headlineSmall)
                }
                if (busy == m.name) CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.fillMaxSize().padding(3.dp))
                Box(Modifier.align(Alignment.BottomEnd)) { SyncBadge(m.status, 22.dp) }
            }
        }
    }
}
