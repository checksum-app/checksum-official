package app.dac.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dac.DacApp
import app.dac.sync.CloudSync
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import uniffi.dac.GroupDetail
import uniffi.dac.SyncStatus

/*
 * Cloud file sync on screen: the "Sync over the internet?" card on a group, the Cloud file
 * panel on its People tab, and the Cloud files section of the Sync screen. The work itself is
 * app.dac.sync.CloudSync; the file is kept by a plugin's SyncCarrier.
 */

@Composable
private fun rememberCloud(): CloudSync {
    val ctx = LocalContext.current
    return remember { (ctx.applicationContext as DacApp).cloud }
}

/** Whether a cloud plugin is on, and its icon. */
@Composable
private fun rememberCloudIcon(): Pair<Boolean, ImageVector?> {
    val app = LocalContext.current.applicationContext as DacApp
    val on by app.plugins.on.collectAsState()
    return remember(on) {
        val p = app.plugins.active(on).firstOrNull { it.syncCarriers.isNotEmpty() }
        (p != null) to p?.icon
    }
}

/** The line an invite gets when its group syncs through a cloud file (empty otherwise). */
fun cloudInviteLine(ctx: Context, gid: String): String {
    val g = (ctx.applicationContext as DacApp).cloud.linkOf(gid) ?: return ""
    val name = g.name?.let { "\"$it\"" } ?: "a shared file"
    return "\n\nThis group also syncs over the internet through $name${g.place?.let { " in $it" } ?: ""}. " +
        "After joining, open the group's People tab, tap Link existing file, and pick it from \"Shared with me\".\n\n"
}

/**
 * Opens the picker to create ([create]) or pick a cloud file, and links it. [gid] null: the
 * picked file decides its group. Null when no cloud plugin is on.
 */
@Composable
private fun rememberCloudLinker(gid: String?, suggested: String, onDone: (ok: Boolean, message: String, created: Boolean) -> Unit): ((create: Boolean) -> Unit)? {
    val app = LocalContext.current.applicationContext as DacApp
    val cloud = rememberCloud()
    val repo = rememberRepo()
    val on by app.plugins.on.collectAsState()
    val carrier = remember(on) { app.plugins.syncCarriers(on).firstOrNull() } ?: return null
    var making by remember { mutableStateOf(false) }
    val launch = carrier.rememberLinker { link ->
        if (link == null) return@rememberLinker
        val created = making
        // not the card's scope: linking makes the card that asked go away
        linkScope.launch {
            cloud.attach(gid, carrier.id, link, created)
                .onSuccess { owner ->
                    val name = repo.readOrNull { l -> l.groups() }?.firstOrNull { it.id == owner }?.name ?: "the group"
                    val msg = when {
                        created -> "Cloud file created. Now share it with the group."
                        gid != null && owner != gid -> "That file is $name's, so it's linked there."
                        else -> "Linked. $name now syncs through this file."
                    }
                    onDone(true, msg, created)
                }
                .onFailure { onDone(false, it.message ?: "Couldn't link the file", created) }
        }
    }
    return { create -> making = create; launch(create, "$suggested.${carrier.extension}") }
}

/** Linking outlives the card that started it (a linked group's setup card disappears). */
private val linkScope = MainScope()

/** The group whose "Share it with the group" steps are showing: outlives the card that asked. */
private val shareFor = mutableStateOf<String?>(null)

/** Hosts the cloud dialogs; placed on screens whose cloud cards come and go (the group screen). */
@Composable
fun CloudDialogs() {
    shareFor.value?.let { gid -> ShareCloudDialog(gid) { shareFor.value = null } }
}

/** How to share the file: shown after creating it, and from Share. */
@Composable
private fun ShareCloudDialog(gid: String, close: () -> Unit) {
    val cloud = rememberCloud()
    val state by cloud.state.collectAsState()
    val g = state[gid] ?: return
    val snack = LocalSnackbar.current
    val where = g.place ?: "your cloud app"
    DacDialog(
        onDismissRequest = close,
        containerColor = Card,
        title = { Text("Share it with the group", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Sharing happens in $where, the same way you'd share any file:", style = MaterialTheme.typography.bodyMedium)
                Step(1, "Find \"${g.name ?: "the group's file"}\" and tap Share.")
                Step(2, "Add everyone in the group.")
                Step(3, "Give them Editor access, so their changes sync too.")
                Text(
                    "Then each of them taps Link existing file in the group's People tab and picks it from \"Shared with me\". " +
                        "Only people in the group can read it; to anyone else it's scrambled bytes.",
                    style = MaterialTheme.typography.bodySmall, color = Muted,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                // (not this dialog's scope: it closes here, and the message would go with it)
                if (!cloud.openForSharing(gid)) linkScope.launch { snack.showSnackbar("Open $where and share the file from there") }
                close()
            }) { Text("Open $where", color = Brand, fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = close) { Text("Later", color = Muted) } },
    )
}

@Composable
private fun Step(n: Int, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(22.dp).clip(RoundedCornerShape(50)).background(BrandTint), contentAlignment = Alignment.Center) {
            Text("$n", style = MaterialTheme.typography.labelMedium, color = Brand, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 1.dp))
    }
}

/** The group screen's invitation to set it up; hidden once linked or after "Not now". */
@Composable
fun CloudPrompt(gid: String, d: GroupDetail) {
    val cloud = rememberCloud()
    val state by cloud.state.collectAsState()
    val (on, _) = rememberCloudIcon()
    var hidden by remember(gid) { mutableStateOf(cloud.promptHidden(gid)) }
    // also for someone not let in yet: their join request can travel through the file (unless the
    // name they asked for is taken, when waiting won't get them in)
    if (!on) return
    // linked: nothing to show while it works, and the trouble when it doesn't
    state[gid]?.let { g -> if (g.error != null && !g.busy) CloudTrouble(gid, g); return }
    if (hidden || d.summary.removed || d.summary.nameTaken != null) return
    CloudSetup(gid, d, prompt = true) { cloud.hidePrompt(gid); hidden = true }
}

/** On the group screen: its cloud file stopped working, and this phone's changes may not be in it. */
@Composable
private fun CloudTrouble(gid: String, g: CloudSync.GroupCloud) {
    val cloud = rememberCloud()
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val (_, icon) = rememberCloudIcon()
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CloudBadge(icon, false)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Cloud sync isn't working", style = MaterialTheme.typography.titleSmall, color = Warn)
                Text(
                    g.error + if (g.pending) " Your latest changes aren't in the file yet." else "",
                    style = MaterialTheme.typography.bodySmall, color = Muted,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Pills {
            Pill("Try again", filled = true) {
                scope.launch {
                    val round = runCatching { cloud.syncGroup(gid) }
                    ensureActive()
                    val now = cloud.linkOf(gid)
                    if (round.isFailure || now?.error != null || now?.offline == true) haptics.reject() else haptics.confirm()
                    snack.showSnackbar(round.fold({ cloud.outcome(gid, it).replaceFirstChar { c -> c.uppercase() } }, { it.message ?: "Couldn't sync" }))
                }
            }
        }
    }
}

/** The People tab's Cloud file panel: set it up, or how it's going. */
@Composable
fun CloudPanel(gid: String, d: GroupDetail) {
    val cloud = rememberCloud()
    val state by cloud.state.collectAsState()
    val (on, icon) = rememberCloudIcon()
    val g = state[gid]
    if (!on) return
    if (g == null) {
        CloudSetup(gid, d, prompt = false, dismiss = null)
        return
    }
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var unlinking by remember { mutableStateOf(false) }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CloudBadge(icon, g.busy)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Cloud file", style = MaterialTheme.typography.titleSmall)
                Text(
                    listOfNotNull(g.name, g.place).joinToString(" · ").ifEmpty { "Linked" },
                    style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        StatusLine(g, d)
        Spacer(Modifier.height(8.dp))
        Pills {
            Pill(if (g.busy) "Syncing…" else "Sync now") {
                if (g.busy) return@Pill
                scope.launch {
                    val round = runCatching { cloud.syncGroup(gid) }
                    ensureActive()   // gone to another page meanwhile: nothing to say about it
                    round
                        .onSuccess { n ->
                            val now = cloud.linkOf(gid)
                            if (now?.offline == true || now?.error != null) haptics.reject() else haptics.confirm()
                            snack.showSnackbar(cloud.outcome(gid, n).replaceFirstChar { it.uppercase() })
                        }
                        .onFailure { haptics.reject(); snack.showSnackbar(it.message ?: "Couldn't sync") }
                }
            }
            Pill("Share") { shareFor.value = gid }
            Pill("Unlink", color = Muted) { unlinking = true }
        }
    }
    if (unlinking) DacDialog(
        onDismissRequest = { unlinking = false },
        containerColor = Card,
        title = { Text("Stop syncing through the cloud?", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Text(
                "This phone stops using the file. The file stays in ${g.place ?: "your cloud storage"}, and everyone else keeps syncing through it. You can link it again any time.",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = { TextButton(onClick = { cloud.unlink(gid); unlinking = false; haptics.confirm() }) { Text("Unlink", color = Warn, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = { unlinking = false }) { Text("Keep", color = Muted) } },
    )
}

/** Not linked yet: create the group's file (usually whoever made the group) or link one shared with you. */
@Composable
private fun CloudSetup(gid: String, d: GroupDetail, prompt: Boolean, dismiss: (() -> Unit)?) {
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val (_, icon) = rememberCloudIcon()
    val link = rememberCloudLinker(gid, d.summary.name) { ok, msg, created ->
        if (ok) haptics.confirm() else haptics.reject()
        if (ok && created) shareFor.value = gid
        // the share steps already say what's next; otherwise say how it went
        else linkScope.launch { snack.showSnackbar(msg) }
    } ?: return
    val creator = d.summary.isCreator
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CloudBadge(icon, false)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (prompt) "Sync over the internet?" else "Cloud file", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (creator) "Keep everyone in sync from anywhere through one shared file in your cloud storage."
                    else "If ${d.creatorName} shared this group's cloud file with you, link it here to sync from anywhere.",
                    style = MaterialTheme.typography.bodySmall, color = Muted,
                )
            }
            if (dismiss != null) {
                Text(
                    "Not now", style = MaterialTheme.typography.labelMedium, color = Muted,
                    modifier = Modifier.align(Alignment.Top).clip(RoundedCornerShape(50)).bouncyClick(onClick = dismiss).padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Pills {
            if (creator) {
                Pill("Create cloud file", filled = true) { link(true) }
                Pill("Link existing file") { link(false) }
            } else {
                Pill("Link existing file", filled = true) { link(false) }
                Pill("Create one") { link(true) }
            }
        }
    }
}

/** The Sync screen's section: every linked group, and linking a file picked from anywhere. */
@Composable
fun CloudSection(groups: List<GroupDetail>) {
    val names = groups.associate { it.summary.id to it.summary.name }
    val cloud = rememberCloud()
    val state by cloud.state.collectAsState()
    val (on, icon) = rememberCloudIcon()
    if (!on) return
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val link = rememberCloudLinker(null, "Group") { ok, msg, _ ->
        if (ok) haptics.confirm() else haptics.reject()
        linkScope.launch { snack.showSnackbar(msg) }
    } ?: return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Eyebrow("Over the internet")
        Panel {
            if (state.isEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CloudBadge(icon, false)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "No group syncs through a cloud file yet. Set one up in a group's People tab, or link a file someone shared with you.",
                        style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.weight(1f),
                    )
                }
            }
            state.entries.sortedBy { names[it.key] ?: "" }.forEachIndexed { i, (gid, g) ->
                if (i > 0) Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CloudBadge(icon, g.busy)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(names[gid] ?: "A group", style = MaterialTheme.typography.titleSmall)
                        StatusLine(g, groups.firstOrNull { it.summary.id == gid })
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Pills {
                Pill("Link a cloud file") { link(false) }
                if (state.isNotEmpty()) Pill("Sync all") {
                    scope.launch {
                        val n = cloud.syncAll(force = true)
                        ensureActive()
                        val now = cloud.state.value.values
                        val failed = now.count { it.error != null }
                        val bad = failed > 0 || now.any { it.offline }
                        if (bad) haptics.reject() else haptics.confirm()
                        snack.showSnackbar(
                            when {
                                now.any { it.offline } -> "No internet right now"
                                failed > 0 -> "Couldn't sync $failed of ${now.size} cloud files"
                                n > 0 -> "Got $n ${if (n == 1) "change" else "changes"}"
                                else -> "Every cloud file is up to date"
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * How a group's cloud file is going: whether this phone's changes are in it (or why not), and,
 * given the group [d], who is up to date with this phone (their receipts come back through the file).
 */
@Composable
private fun StatusLine(g: CloudSync.GroupCloud, d: GroupDetail?) {
    val written = if (g.lastWriteMs > 0) ", saved ${ago(g.lastWriteMs)}" else ""
    val (text, color) = when {
        g.busy -> "Syncing…" to Muted
        g.error != null -> (g.error + if (g.pending) " Your latest changes aren't in the file yet." else "") to Warn
        g.offline && g.pending -> "No internet. Your latest changes go into the file once you're back online" to Warn
        g.offline -> "Waiting for internet${if (g.lastOkMs > 0) ". Last synced ${ago(g.lastOkMs)}" else ""}" to Muted
        g.pending -> "Your latest changes go into the file in a moment" to Muted
        g.lastOkMs > 0 -> "Your changes are in the file$written. Checked ${ago(g.lastOkMs)}" to Muted
        else -> "Not synced yet" to Faint
    }
    Text(text, style = MaterialTheme.typography.bodySmall, color = color)
    if (g.lastFrom != null && g.lastGotMs > 0) Text(
        "Latest in: ${g.lastGot} ${if (g.lastGot == 1) "change" else "changes"} from ${g.lastFrom}, ${ago(g.lastGotMs)}",
        style = MaterialTheme.typography.bodySmall, color = Muted,
    )
    if (d == null || g.lastOkMs == 0L) return
    val gone = d.members.filter { it.removed }.map { it.name }.toSet()
    val (have, behind) = d.peers.filter { it.status != SyncStatus.ME && it.name !in gone }.partition { it.status == SyncStatus.IN_SYNC }
    if (have.isNotEmpty()) Text(
        "Up to date with you: " + have.joinToString { "${it.name} (${ago(it.lastMs)})" },
        style = MaterialTheme.typography.bodySmall, color = Brand, modifier = Modifier.padding(top = 4.dp),
    )
    if (behind.isEmpty()) return
    Text(
        "Not yet: ${behind.joinToString { it.name }}. That changes when their phone next reads the file.",
        style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(top = 4.dp),
    )
    // the file goes up when the cloud app uploads it, and many hold uploads for Wi-Fi
    if (g.metered && !g.pending && g.error == null && !g.offline) Text(
        "On mobile data, ${g.place ?: "your cloud app"} may wait for Wi-Fi before it uploads. If it says so, let it use mobile data in its settings.",
        style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun CloudBadge(icon: ImageVector?, busy: Boolean) {
    val (bg, fg) = BrandTint to Brand
    Box(Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(bg), contentAlignment = Alignment.Center) {
        when {
            busy -> CircularProgressIndicator(Modifier.size(20.dp), color = fg, strokeWidth = 2.dp)
            icon != null -> Icon(icon, null, tint = fg, modifier = Modifier.size(22.dp))
        }
    }
}

/** The actions side by side, on to a second line when large text leaves no room for them in one. */
@Composable
private fun Pills(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

/** A compact action: filled (the main one) or plain text in a soft pill. */
@Composable
private fun Pill(text: String, filled: Boolean = false, color: Color = Color.Unspecified, onClick: () -> Unit) {
    val fg = if (filled) OnBrand else if (color == Color.Unspecified) Brand else color
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = fg,
        maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (filled) BrandFill else BrandTint.copy(alpha = if (color == Color.Unspecified) 1f else 0f))
            .bouncyClick(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
    )
}
