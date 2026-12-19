package app.dac.ui

import app.dac.SoundManager.Sfx
import app.dac.plugin.cut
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import uniffi.dac.GroupDetail
import uniffi.dac.Note

/**
 * The group's notes board: rent dates, the Wi-Fi password, who's buying milk. Shared and
 * synced like everything else (as NOTE entries); only a note's author can take
 * it down. Notes never touch balances.
 */
@Composable
fun NotesTab(d: GroupDetail, gid: String) {
    val repo = rememberRepo()
    val haptics = rememberHaptics()
    val sounds = rememberSounds()
    val snack = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }   // a half-written note survives a look at another tab
    var posting by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Note?>(null) }
    val canPost = d.summary.isMember

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel {
            Text("Notes board", style = MaterialTheme.typography.headlineSmall)
            Text("Pinned for everyone in the group. Syncs like expenses do.", style = MaterialTheme.typography.bodySmall, color = Muted)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                text, { text = it.cut(1000) },
                placeholder = { Text(if (canPost) "Rent is due on the 5th…" else "Only members can post") },
                enabled = canPost, minLines = 2, maxLines = 6, colors = dacFieldColors(), modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            BigButton("Pin note", enabled = canPost && text.isNotBlank(), busy = posting) {
                posting = true
                val note = text
                scope.launch {
                    val done = repo.write { it.addNote(gid, note) }
                    posting = false   // (before the message: showing it waits until it has gone)
                    done.onSuccess { haptics.send(); if (text == note) text = "" }
                        .onFailure { haptics.reject(); snack.showSnackbar(it.message ?: "Couldn't post") }
                }
            }
        }
        if (d.notes.isEmpty()) {
            EmptyState(Scene.Notes, "No notes yet", "Pin plans, account numbers or reminders where the whole group can see them.")
        } else {
            // Columns filled alternately: a staggered pinboard. One column on narrow phones,
            // three on tablets.
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
                val cols = when {
                    maxWidth < 340.dp -> 1
                    maxWidth > 600.dp -> 3
                    else -> 2
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    (0 until cols).forEach { col ->
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            d.notes.withIndex().filter { it.index % cols == col }.forEach { (i, n) -> NoteCard(n, i) { deleting = n } }
                        }
                    }
                }
            }
        }
    }

    deleting?.let { n ->
        DacDialog(
            onDismissRequest = { deleting = null },
            containerColor = Card,
            title = { Text("Take this note down?", style = MaterialTheme.typography.headlineSmall) },
            text = { Text("It disappears for everyone after the next sync.", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch { repo.write { it.deleteNote(gid, n.obj) }.onSuccess { haptics.destructive(); sounds?.play(Sfx.Deleted) }.onFailure { haptics.reject(); snack.showSnackbar(it.message ?: "") } }
                }) { Text("Take down", color = Owes, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep", color = Muted) } },
        )
    }
}

@Composable
private fun NoteCard(n: Note, i: Int, onDelete: () -> Unit) {
    val (bg, fg) = accent(i)
    // A slight, deterministic tilt: pinned paper, not a spreadsheet.
    val tilt = listOf(-1.2f, 0.8f, -0.4f, 1.1f, -0.9f, 0.5f)[i % 6]
    Box(
        Modifier
            .fillMaxWidth()
            .rotate(tilt)
            .shadow(4.dp, RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .padding(14.dp),
    ) {
        Column {
            Box(Modifier.size(10.dp).clip(CircleShape).background(fg))
            Spacer(Modifier.height(8.dp))
            Text(n.text, style = MaterialTheme.typography.bodyMedium, color = Ink)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(n.author, 22.dp)
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (n.mine) "You" else n.author, style = MaterialTheme.typography.labelSmall, color = fg)
                    Text(ago(n.timeMs), style = MaterialTheme.typography.labelSmall, color = Muted)
                }
                if (n.mine) {
                    Text("✕", color = Muted, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clip(CircleShape).bouncyClick(onClick = onDelete).padding(6.dp))
                }
            }
        }
    }
}
