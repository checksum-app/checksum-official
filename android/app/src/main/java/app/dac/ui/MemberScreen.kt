package app.dac.ui

import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import uniffi.dac.GroupDetail
import uniffi.dac.PersonLedger
import uniffi.dac.SyncStatus

/** Any member's ledger: whom they owe and why, who owes them, and how it adds up. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemberScreen(gid: String, name: String, back: () -> Unit, openItem: (String) -> Unit, pay: (String, String, Long?) -> Unit) {
    val repo = rememberRepo()
    val app = LocalContext.current.applicationContext as app.dac.DacApp
    val v = repoVersion()
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val data by produceState<Pair<GroupDetail, PersonLedger>?>(null, gid, name, v) {
        repo.readOrNull { it.detail(gid) to it.ledger(gid, name) }?.let { value = it }
    }
    val (d, l) = data ?: (null to null)
    d?.let { Money.active = it.summary.currency }
    CompositionLocalProvider(LocalPeople provides (d?.let { peopleSlots(it) } ?: emptyMap()), LocalGhosts provides (d?.let { ghostsOf(it) } ?: emptySet()), LocalHanded provides (d?.let { handedOf(it) } ?: emptyMap())) {
        Scaffold(
            containerColor = Page,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Page),
                    title = { SlideText(if (l?.isMe == true) "Your ledger" else "$name's ledger", MaterialTheme.typography.headlineSmall, Ink) },
                    navigationIcon = { IconButton(onClick = { haptics.tap(); back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ink) } },
                )
            },
            snackbarHost = { DacSnackbarHost(snack) },
        ) { pad ->
            if (d == null || l == null) return@Scaffold
            val sync = d.peers.firstOrNull { it.name == name }
            LazyColumn(
                Modifier.fillMaxSize().padding(pad),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 40.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    val c = personColorOf(name)
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(PanelCorner))
                            .background(Card).background(c.copy(alpha = 0.16f)).padding(22.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                Avatar(name, 60.dp)
                                // sync status as a badge; tap it for the details
                                if (sync != null && sync.status != SyncStatus.ME) {
                                    var info by remember { mutableStateOf(false) }
                                    Box(Modifier.align(Alignment.BottomEnd).clip(CircleShape).clickable { info = true }.padding(2.dp)) { SyncBadge(sync.status, 20.dp) }
                                    DropdownMenu(info, onDismissRequest = { info = false }, containerColor = Card) {
                                        Text(
                                            when (sync.status) {
                                                SyncStatus.IN_SYNC -> "Same data as your phone · ${ago(sync.lastMs)}"
                                                SyncStatus.BEHIND -> "Out of date with your phone · last synced ${ago(sync.lastMs)}"
                                                else -> "Never synced with your phone"
                                            },
                                            style = MaterialTheme.typography.bodySmall, color = Ink,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp).widthIn(max = 240.dp),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                FitText(if (l.isMe) "$name (you)" else name, MaterialTheme.typography.headlineMedium, Ink)
                                Text(
                                    when {
                                        l.net > 0 -> "is owed"
                                        l.net < 0 -> "owes"
                                        l.iOwe.isNotEmpty() -> "even overall, with debts still open"
                                        else -> "is all settled"
                                    },
                                    style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1,
                                )
                                if (l.net != 0L) FitText(rupeesAbs(l.net), MaterialTheme.typography.headlineSmall.copy(fontFamily = Display), balanceColor(l.net))
                            }
                        }
                    }
                }
                // (as the group and home show it: with debts simplified, what you'd actually pay)
                if (!l.isMe) {
                    val k = glanceOf(d, app.simplified(gid))
                    val owe = k.owe.firstOrNull { it.first == name }
                    (owe ?: k.owed.firstOrNull { it.first == name })?.let { (_, amount) ->
                        item(key = "between") { BetweenYou(name, amount, owe != null, d.summary.myName, d.summary.name, pay) }
                    }
                }
                item {
                    Text(
                        if (l.isMe) "What the shared ledger says about you."
                        else "What the shared ledger says about $name. Same on their phone once you sync.",
                        style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                item { LedgerView(l, d.summary.name, openItem, pay.takeIf { l.isMe }) }
                item { StatementButton(if (l.isMe) "Share my statement (PDF)" else "Share $name's statement (PDF)", l, d) }
                item { Spacer(Modifier.height(8.dp)) }
            }
        }
    }
}
