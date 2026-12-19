package app.dac.ui

import androidx.compose.runtime.derivedStateOf
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.AnimatedVisibility
import app.dac.SoundManager.Sfx
import androidx.compose.material.icons.filled.Settings
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dac.DacApp
import app.dac.plugin.cut
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import uniffi.dac.GroupSummary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupsScreen(start: String? = null, open: (String) -> Unit, openMember: (gid: String, name: String) -> Unit, openSync: () -> Unit, openReceive: () -> Unit, openSource: (String) -> Unit) {
    val repo = rememberRepo()
    val sync = rememberSync()
    val v = repoVersion()
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val sounds = rememberSounds()
    val scope = rememberCoroutineScope()
    val syncState by sync.state.collectAsState()
    var creating by remember { mutableStateOf(false) }
    var dialogError by remember { mutableStateOf<String?>(null) }
    var invite by remember { mutableStateOf<String?>(null) }
    var pasting by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    WorkingHaptics(refreshing)
    var theming by remember { mutableStateOf(false) }
    var overall by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<GroupSummary?>(null) }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    var joining by remember { mutableStateOf(false) }
    var guide by remember { mutableStateOf<ScanHelp?>(null) }
    var solo by remember { mutableStateOf(false) }
    val app = LocalContext.current.applicationContext as DacApp
    // (starts from what was last shown: with nothing to show yet, the list would forget how far down it was)
    val home by produceState(LastHome.data, v) { repo.readOrNull { l -> readHome(l, app::simplified) }?.let { value = it; LastHome.data = it } }
    val groups = home?.groups
    val defaultCurrency by app.currency.collectAsState()
    val swiped by app.swipedGroups.collectAsState()
    val myName by app.myName.collectAsState()
    // straight from onboarding into what they picked
    // (once: coming back to this screen later mustn't start it over)
    var started by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(start) {
        if (started) return@LaunchedEffect
        started = true
        when (start) {
            "group" -> { solo = false; creating = true }
            "solo" -> { solo = true; creating = true }
            "join" -> joining = true
            else -> start?.removePrefix("bring-")?.takeIf { it != start }?.let(openSource)
        }
    }
    // (begun from what was last shown, so a payment made since is seen to leave the slip)
    val slip = remember { Slip(LastHome.data?.let { h -> movesOf(h.groups.filter { !it.archived }, h.glances, app.currency.value) }.orEmpty(), LastHome.data?.glances.orEmpty()) }
    LaunchedEffect(slip) {
        snapshotFlow { home to defaultCurrency }.conflate().collect { (h, c) -> if (h != null) slip.follow(movesOf(h.groups.filter { !it.archived }, h.glances, c), h.glances) }
    }
    val homeList = rememberLazyListState()
    val riffle = rememberRiffle(homeList) { it is String && it.startsWith(FolderKey) }
    // the folder held open, if any
    var peeking by rememberSaveable { mutableStateOf<String?>(null) }
    val pal = Palette
    StatusIconsLike(pal.onCover)
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    fun gotInvite(text: String) {
        val code = extractCode(text, "DAC1:")
        if (code != null) invite = code else scope.launch { haptics.reject(); snack.showSnackbar("That isn't a group invite") }
    }
    val scan = rememberQrScanner("Scan the group invite") { gotInvite(it) }

    Scaffold(
        containerColor = Page,
        contentWindowInsets = WindowInsets.navigationBars,   // the cover runs up under the status bar
        floatingActionButtonPosition = FabPosition.Center,
        floatingActionButton = {
            // (beside the card there's room for it in the bar, where it covers nobody's figures)
            // out of the way while you go down the folders; back as you turn round, and at the end
            val shown by remember { derivedStateOf { !homeList.lastScrolledForward || !homeList.canScrollForward } }
            if (!isWide()) AnimatedVisibility(shown, enter = slideInVertically(spring(dampingRatio = 0.7f, stiffness = 420f)) { it * 2 }, exit = slideOutVertically(tween(200)) { it * 2 }) {
                PhysicalKey("New group", Icons.Default.Add) { creating = true }
            }
        },
        snackbarHost = { DacSnackbarHost(snack) },
    ) { pad ->
        val wide = isWide()
        val head: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // the logo is the way home: here, back to the top of the list
                BrandLockup(onClick = { haptics.tap(); scope.launch { homeList.animateScrollToItem(0) } })
                Spacer(Modifier.weight(1f))
                SettingsButton { haptics.tap(); theming = true }
            }
        }
        val hero: @Composable () -> Unit = {
            OverallCard(groups.orEmpty().filter { !it.archived }, home?.glances.orEmpty(), defaultCurrency) { haptics.tap(); overall = true }
        }
        val actions: @Composable () -> Unit = {
            val nearby = syncState.peers.let { sync.livePeers().size }
            SolidBar(
                listOfNotNull(
                    if (wide) BarAction("New", Icons.Default.Create) { creating = true } else null,
                    BarAction(
                        if (syncState.busy) "Syncing" else if (nearby > 0) "Sync · $nearby" else "Sync", Icons.Default.Refresh,
                        live = syncState.busy || nearby > 0, shorter = "Sync", run = openSync,
                    ),
                    // Scan and paste are one "Join" (it asks which).
                    BarAction("Join", Icons.Default.Add) { joining = true },
                    BarAction("Receive", Icons.Default.KeyboardArrowDown, run = openReceive),
                ),
                stacked = wide,
            )
        }
        Row(Modifier.fillMaxSize()) {
        // with room to spare the card stays put on the left, and the folders run beside it
        if (wide) SidePane(pal.cover) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
            ) { head(); hero() }
        }
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                haptics.tick()
                refreshing = true
                scope.launch {
                    // the cloud files too, for the groups that have one
                    val cloud = if (app.cloud.state.value.isNotEmpty()) app.cloud.run { outcomeAll(syncAll(force = true)) } else null
                    val msg = sync.syncNow()
                    refreshing = false
                    snack.showSnackbar(if (cloud == null) msg else "${msg.trimEnd('.')}. Cloud: $cloud")
                }
            },
            modifier = Modifier.weight(1f).fillMaxHeight(),
        ) {
            LazyColumn(
                Modifier.fillMaxSize().then(if (wide) Modifier.endEdge() else Modifier.cover(homeList, "hero", pal.cover)),
                state = homeList,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = statusBar + 10.dp, bottom = pad.calculateBottomPadding() + 120.dp),
            ) {
                if (!wide) {
                    item(key = "head") { head() }
                    item(key = "hero") { Box(Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) { hero() } }
                }
                item(key = "bar") { Box(Modifier.padding(top = if (wide) 6.dp else 16.dp)) { actions() } }
                val list = groups
                if (list != null && list.isEmpty()) {
                    item { EmptyHome(openSource) }
                } else if (list != null) {
                    val active = list.filter { !it.archived }
                    val archived = list.filter { it.archived }
                    val glances = home?.glances.orEmpty()
                    if (slip.lines.isNotEmpty()) {
                        item(key = "moves") {
                            Column(Modifier.animateItem().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                SectionHead("Next up")
                                NextSlip(slip, openMember = openMember, open = open)
                            }
                        }
                    }
                    item(key = "groups-head") {
                        val unsettled = active.count { isOpen(it, glances[it.id]) }
                        Box(Modifier.padding(top = 14.dp, bottom = 12.dp)) {
                            SectionHead(
                                "Your groups",
                                when {
                                    active.isEmpty() -> null
                                    !swiped -> "Hold one to peek"   // until they've held or swiped one
                                    unsettled > 0 -> "$unsettled open"
                                    else -> "All settled"
                                },
                            )
                        }
                    }
                    itemsIndexed(active, key = { _, g -> FolderKey + g.id }) { i, g ->
                        fun archive() {
                            app.setSwipedGroups()
                            val wasPinned = g.pinned // archiving unpins; Undo puts the pin back
                            scope.launch {
                                repo.write { it.setArchived(g.id, true) }
                                haptics.confirm()
                                snack.currentSnackbarData?.dismiss() // a fresh undo shouldn't queue behind an old toast
                                val r = snack.showSnackbar("Archived ${g.name}", actionLabel = "Undo", duration = SnackbarDuration.Long)
                                if (r == SnackbarResult.ActionPerformed) repo.write { it.setArchived(g.id, false); if (wasPinned) it.setPinned(g.id, true) }
                            }
                        }
                        // pin or unpin it (local to this phone)
                        fun pin() {
                            app.setSwipedGroups()
                            scope.launch {
                                repo.write { it.setPinned(g.id, !g.pinned) }
                                    .onSuccess { haptics.confirm() }
                                    .onFailure { haptics.reject(); snack.currentSnackbarData?.dismiss(); snack.showSnackbar(it.message ?: "Couldn't pin it") }
                            }
                        }
                        Box(Modifier.animateItem().tucked().riffled(homeList, FolderKey + g.id, riffle)) {
                            SwipeCard(
                                archived = false,
                                pinned = g.pinned,
                                onSwipe = { archive() },
                                onRestore = { pin() },
                            ) {
                                GroupFolder(
                                    g, glances[g.id], i, peek = peeking == g.id,
                                    onPeek = { app.setSwipedGroups(); peeking = if (peeking == g.id) null else g.id },
                                    onPin = { peeking = null; pin() }, onArchive = { peeking = null; archive() },
                                ) { open(g.id) }
                            }
                        }
                    }
                    if (archived.isNotEmpty()) {
                        item(key = "archived") {
                            Row(
                                Modifier.animateItem().padding(top = 52.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).bouncyClick { showArchived = !showArchived }.padding(vertical = 12.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Archived · ${archived.size}", style = MaterialTheme.typography.labelLarge, color = Muted, modifier = Modifier.weight(1f))
                                Text(if (showArchived) "Hide" else "Show", style = MaterialTheme.typography.labelLarge, color = Brand)
                            }
                        }
                        if (showArchived) {
                            item(key = "archived-hint") {
                                Text("Swipe right to restore, left to delete from this phone", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.animateItem().padding(start = 4.dp, bottom = 12.dp))
                            }
                            itemsIndexed(archived, key = { _, g -> FolderKey + g.id }) { i, g ->
                                Box(Modifier.animateItem().tucked().riffled(homeList, FolderKey + g.id, riffle)) {
                                    SwipeCard(
                                        archived = true,
                                        onSwipe = { haptics.tap(); deleting = g },
                                        onRestore = { scope.launch { repo.write { it.setArchived(g.id, false) }; haptics.confirm() } },
                                    ) {
                                        GroupFolder(
                                            g, glances[g.id], i, peek = peeking == g.id,
                                            onPeek = { peeking = if (peeking == g.id) null else g.id },
                                            onPin = null, onArchive = { peeking = null; scope.launch { repo.write { it.setArchived(g.id, false) }; haptics.confirm() } },
                                        ) { open(g.id) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // what scrolls goes under the cover's colour, never behind the clock
            Box(Modifier.fillMaxWidth().height(statusBar).background(pal.cover))
        }
        }
    }

    if (theming) SettingsSheet(openSource = { theming = false; openSource(it) }) { theming = false }
    guide?.let { ScanGuideDialog(it, onScan = { scan() }) { guide = null } }
    if (joining) {
        DacDialog(
            onDismissRequest = { joining = false },
            containerColor = Card,
            title = { Text("Join a group", style = MaterialTheme.typography.headlineSmall) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Use the invite someone in the group showed or sent you.", style = MaterialTheme.typography.bodyMedium, color = Muted)
                    BigButton("Scan their invite QR") { joining = false; guide = InviteScan }
                    GhostButton("Paste an invite code") { joining = false; pasting = true }
                }
            },
            confirmButton = { TextButton(onClick = { joining = false }) { Text("Cancel", color = Muted) } },
        )
    }
    if (overall) OverallSheet(groups.orEmpty().filter { !it.archived }, home?.glances.orEmpty(), defaultCurrency, openMember = { gid, name -> overall = false; openMember(gid, name) }) { overall = false }
    deleting?.let { g ->
        DacDialog(
            onDismissRequest = { deleting = null },
            containerColor = Card,
            title = { Text("Delete ${g.name} from this phone?", style = MaterialTheme.typography.headlineSmall) },
            text = {
                Text(
                    "Frees ${kb(g.bytes)} here. " +
                        (if (g.removed) "Everyone else keeps the group. You were removed, so to come back you'd join again with another name. "
                        else if (g.lastSyncMs > 0) "Everyone else keeps the group. Rejoin with any invite and you come back as yourself, with your history. "
                        else "This phone has never synced it, so no one else has a copy: it will be gone for good. ") +
                        (if (g.myNet != 0L) "You still ${if (g.myNet < 0) "owe" else "are owed"} ${rupeesAbs(g.myNet, g.currency)} there. " else if (isOpen(g, home?.glances?.get(g.id))) "You're even there overall, but still have people to pay and collect from. " else ""),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch { leaveGroup(app, repo, g.id).onSuccess { haptics.destructive(); sounds?.play(Sfx.Deleted); snack.showSnackbar("Deleted ${g.name}") }.onFailure { haptics.reject(); snack.showSnackbar(it.message ?: "Couldn't delete") } }
                }) { Text("Delete", color = Owes, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep", color = Muted) } },
        )
    }
    if (creating) {
        var cur by remember { mutableStateOf(defaultCurrency) }
        NamePairDialog(
            title = if (solo) "New solo group" else "New group",
            first = "Group name (e.g. Goa trip)" to "",
            second = "Your name in this group" to myName,
            confirm = "Create",
            error = dialogError,
            onDismiss = { creating = false; dialogError = null },
            extra = {
                Text("Who's in it?", style = MaterialTheme.typography.labelLarge, color = Muted)
                Tabs(if (solo) 1 else 0, listOf("With friends", "Solo")) { haptics.tick(); solo = it == 1 }
                Text(
                    if (solo) "Just you on this phone. Add the others as people without the app; they can still join later."
                    else "Friends join with an invite from the app.",
                    style = MaterialTheme.typography.bodySmall, color = Muted,
                )
                Text("Currency", style = MaterialTheme.typography.labelLarge, color = Muted)
                CurrencyChips(cur) { cur = it }
                GroupSourceLinks { creating = false; dialogError = null; openSource(it) }
            },
        ) { name, me, again ->
            scope.launch {
                repo.write { it.createGroup(name, me, cur) }
                    .onSuccess { gid ->
                        haptics.confirm(); creating = false; dialogError = null
                        if (myName.isEmpty()) app.setMyName(me)
                        if (solo) PendingGhosts.gid = gid      // the group opens straight onto "add people"
                        open(gid)
                    }
                    .onFailure { haptics.reject(); again(); dialogError = it.message ?: "Couldn't create the group" }
            }
        }
    }
    if (pasting) {
        PasteDialog("Paste invite", "Paste the invite someone sent you", onDismiss = { pasting = false }) { text ->
            pasting = false
            gotInvite(text)
        }
    }
    invite?.let { code ->
        NamePairDialog(
            title = "Join group",
            first = null,
            second = "Your name in this group" to myName,
            confirm = "Join",
            error = dialogError,
            onDismiss = { invite = null; dialogError = null },
        ) { _, me, again ->
            scope.launch {
                repo.write { it.joinGroup(code, me) }
                    .onSuccess { haptics.confirm(); invite = null; dialogError = null; if (myName.isEmpty()) app.setMyName(me); open(it) }
                    .onFailure { haptics.reject(); again(); dialogError = it.message ?: "Couldn't join" }
            }
        }
    }
}

/** Home as it was last shown, for coming back to it. */
private object LastHome {
    var data: HomeData? = null
}

/** A group's name as home last showed it, so its folder can open in its own colours before it's read. */
fun lastNameOf(gid: String): String? = LastHome.data?.groups?.firstOrNull { it.id == gid }?.name

/** What a group's folder is called in the list, so the riffle knows which rows are folders. */
private const val FolderKey = "folder/"

@Composable
private fun SettingsButton(onClick: () -> Unit) {
    val p = Palette
    Box(
        Modifier.size(46.dp).clip(CircleShape).background(p.onCover.copy(alpha = 0.14f)).bouncyClick(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.Settings, "Settings", tint = p.onCover, modifier = Modifier.size(22.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SettingsSheet(openSource: (String) -> Unit, close: () -> Unit) {
    val app = LocalContext.current.applicationContext as DacApp
    val haptics = rememberHaptics()
    var styling by remember { mutableStateOf(false) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = close, sheetState = sheet, containerColor = Card) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Settings", style = MaterialTheme.typography.headlineMedium, color = Ink)
            AppearanceRow { haptics.tap(); styling = true }
            if (styling) AppearanceSheet { styling = false }
            Eyebrow("Chat bubbles")
            val chatSize by app.chatSize.collectAsState()
            Tabs(chatSize, listOf("Small", "Medium", "Large")) { haptics.tick(); app.setChatSize(it) }
            Eyebrow("List rows")
            val listSize by app.listSize.collectAsState()
            Tabs(listSize, listOf("Compact", "Comfortable", "Roomy")) { haptics.tick(); app.setListSize(it) }
            Eyebrow("Feedback")
            val hapticsOn by app.hapticsOn.collectAsState()
            SettingSwitch("Vibration", "For taps, saves and errors", hapticsOn) { on ->
                app.setHapticsOn(on); if (on) haptics.confirm()
            }
            val soundsOn by app.soundsOn.collectAsState()
            SettingSwitch("Sounds", "For saves, payments and syncs. Never on silent.", soundsOn) { on ->
                app.setSoundsOn(on)
                if (on) { haptics.confirm(); app.sounds.play(Sfx.Saved) }   // a preview of the sound
            }
            Eyebrow("Effects")
            val foilOn by app.foilOn.collectAsState()
            SettingSwitch("Shiny cards", "Balance cards catch the light and turn as you tilt", foilOn) { on ->
                haptics.tick(); app.setFoilOn(on)
            }
            Eyebrow("Bill photos")
            val sharePhotos by app.sharePhotos.collectAsState()
            SettingSwitch("Share with the group", "Encrypted, and only your group gets them. Off: they stay on this phone.", sharePhotos) { on ->
                haptics.tick(); app.setSharePhotos(on)
            }
            Eyebrow("Plugins")
            val pluginsOn by app.plugins.on.collectAsState()
            var store by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(PanelCorner)).background(CardAlt).bouncyClick { haptics.tap(); store = true }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Plugin store", style = MaterialTheme.typography.titleSmall, color = Ink, fontWeight = FontWeight.Bold)
                    val got = app.plugins.all.filter { it.id in pluginsOn }.map { it.name }
                    Text(
                        if (got.isEmpty()) "Receipt scanner, UPI payments and more" else "Added: " + got.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall, color = Muted,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text("Open", style = MaterialTheme.typography.labelLarge, color = Brand, fontWeight = FontWeight.Bold)
            }
            if (store) PluginStoreSheet { store = false }
            if (rememberGroupSources().isNotEmpty()) {
                Eyebrow("Bring a group over")
                GroupSourceLinks(openSource)
            }
            Eyebrow("Currency for new groups")
            val cur by app.currency.collectAsState()
            CurrencyChips(cur) { haptics.tick(); app.setCurrency(it) }
            Eyebrow("About")
            var licences by remember { mutableStateOf(false) }
            LicencesRow { haptics.tap(); licences = true }
            if (licences) LicencesSheet { licences = false }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** Totals in the default currency (groups in other currencies are listed in the sheet). */
@Composable
private fun OverallCard(all: List<GroupSummary>, glances: Map<String, Glance>, currency: String, onTap: () -> Unit) {
    val groups = all.filter { it.currency == currency }
    val others = all.count { it.currency != currency && isOpen(it, glances[it.id]) }
    Money.active = currency
    // One set for all three figures, so the headline always equals "get" minus "owe".
    // A group you were removed from still counts: its old debts can still be settled.
    val sides = groups.map { sidesOf(it, glances[it.id]) }
    val owe = sides.sumOf { it.first }
    val owed = sides.sumOf { it.second }
    val net = owed - owe
    val open = all.count { isOpen(it, glances[it.id]) }
    val about = when {
        all.isEmpty() -> "No groups yet"
        open == 0 -> "${all.size} ${if (all.size == 1) "group" else "groups"}, nothing open"
        else -> "$open open ${if (open == 1) "group" else "groups"}" + if (others > 0) " · $others in another currency" else ""
    }
    // (made anew when the currency changes: figures that stay the same would keep the old sign)
    key(currency) { BalanceCard(net, owe, owed, about, settled = open == 0, onTap) }
}

/**
 * The balance card itself, in the person's finish: it catches the light as the phone tilts and
 * tips under a finger, its figures cut into the metal or foil.
 */
@Composable
fun BalanceCard(net: Long, owe: Long, owed: Long, about: String, settled: Boolean, onTap: () -> Unit) {
    val p = Palette
    val skin = p.skin
    val holo = rememberHolo()
    val ink = skin.ink
    val soft = ink.copy(alpha = if (skin.metal) 0.92f else 0.78f)
    val cut = Modifier.engraved(holo, skin.lights, skin.shade)
    // the 3D props sit on the card's corner and break out over its top edge; the light sparks off that corner
    Box(Modifier.padding(top = 18.dp).bankCard().holoTilt(holo).holoSpark(holo, dark = luminance(p.cover) < 0.35f), propagateMinConstraints = true) {
        Column(Modifier.cardSkin(holo, skin).bouncyClick(onClick = onTap).padding(horizontal = 22.dp, vertical = 20.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Column {
                // (it shrinks to keep clear of the art in the corner: cut short, it would lose the word that matters)
                FitText(
                    if (net > 0) "Overall, you are owed" else if (net < 0) "Overall, you owe" else if (settled) "Overall" else "Overall, you're even",
                    MaterialTheme.typography.labelLarge, soft,
                    Modifier.padding(end = 96.dp).then(if (skin.metal) cut else Modifier),
                )
                Box(Modifier.padding(end = 96.dp).then(if (skin.metal) Modifier.sheen(holo, skin.ramp[5], spill = true) else Modifier).then(cut)) {
                    if (settled) Text("All settled", color = ink, style = MaterialTheme.typography.displayMedium, maxLines = 1)
                    else AnimatedRupees(net, MaterialTheme.typography.displayMedium, ink)
                }
                Box(Modifier.padding(end = 96.dp).then(if (skin.metal) cut else Modifier)) { FitText("Tap for the breakdown", MaterialTheme.typography.labelMedium, soft) }
            }
            Column(Modifier.padding(top = 10.dp)) {
                // one height for both, also when a large amount shrinks in one of them
                Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MiniStat("To pay", owe, Modifier.weight(1f).fillMaxHeight(), holo, skin)
                    MiniStat("To collect", owed, Modifier.weight(1f).fillMaxHeight(), holo, skin)
                }
                Box(Modifier.padding(top = 10.dp).then(if (skin.metal) cut else Modifier)) { FitText(about, MaterialTheme.typography.labelMedium, soft) }
            }
        }
        Box(contentAlignment = Alignment.TopEnd) { HeroArt(Modifier.offset(x = (-6).dp, y = (-20).dp).size(118.dp)) }
    }
}

/** One person's share of your overall balance, in one currency, and the groups it comes from. */
private class PersonTotal(val name: String, val currency: String) {
    var net = 0L // > 0: they owe you
    val parts = mutableListOf<Triple<String, String, Long>>() // group id, group name, net there
}

/**
 * Where the overall balance comes from, person by person. People are matched by the name
 * they use in each group (that's all the ledger knows); the groups behind each total are
 * listed under them, and each one opens that person's ledger in that group.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun OverallSheet(groups: List<GroupSummary>, glances: Map<String, Glance>, currency: String, openMember: (String, String) -> Unit, close: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val people = remember(groups, glances, currency) {
        val byKey = linkedMapOf<Pair<String, String>, PersonTotal>()
        groups.forEach { g ->
            // (as the group itself shows it: with debts simplified, who you'd actually pay)
            val k = glances[g.id] ?: return@forEach
            (k.owed + k.owe.map { (n, a) -> n to -a }).forEach { (name, amt) ->
                val t = byKey.getOrPut(name to g.currency) { PersonTotal(name, g.currency) }
                t.net += amt
                t.parts += Triple(g.id, g.name, amt)
            }
        }
        byKey.values.sortedWith(compareBy<PersonTotal> { it.currency != currency }.thenByDescending { kotlin.math.abs(it.net) })
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = sheet, containerColor = Card) {
        Column(Modifier.padding(horizontal = 20.dp).navigationBarsPadding().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Who it's with", style = MaterialTheme.typography.headlineSmall)
            if (groups.none { isOpen(it, glances[it.id]) }) Text("You're settled up with everyone.", color = Muted)
            val (owesYou, youOwe) = people.filter { it.net != 0L }.partition { it.net > 0 }
            // these people span groups, so colour them by their place in this list
            val even = people.filter { it.net == 0L }   // they owe you in one group what you owe them in another
            val slots = (owesYou + youOwe + even).map { it.name }.distinct().withIndex().associate { (i, n) -> n to i }
            CompositionLocalProvider(LocalPeople provides slots) {
            if (owesYou.isNotEmpty()) Eyebrow("Owe you")
            owesYou.forEach { PersonTotalCard(it, currency, openMember) }
            if (youOwe.isNotEmpty()) Eyebrow("You owe")
            youOwe.forEach { PersonTotalCard(it, currency, openMember) }
            if (even.isNotEmpty()) Eyebrow("Evens out")
            even.forEach { PersonTotalCard(it, currency, openMember) }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonTotalCard(t: PersonTotal, currency: String, openMember: (String, String) -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(PanelCorner)).background(CardAlt)
            .bouncyClick { t.parts.firstOrNull()?.let { openMember(it.first, t.name) } }.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(t.name, 38.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Name(t.name, MaterialTheme.typography.titleMedium)
                Text(
                    (if (t.net > 0) "owes you" else if (t.net < 0) "you owe them" else "owes you as much as you owe them") + if (t.currency != currency) " · ${t.currency}" else "",
                    style = MaterialTheme.typography.labelSmall, color = Muted, maxLines = 1,
                )
            }
            Box(Modifier.widthIn(max = 150.dp)) {
                FitText(rupeesAbs(t.net, t.currency), MaterialTheme.typography.titleLarge.copy(fontFamily = Display), balanceColor(t.net), end = true)
            }
        }
        // the groups this adds up from; each opens their ledger there
        FlowRow(Modifier.padding(start = 50.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            t.parts.forEach { (gid, gname, amt) ->
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(Card).border(1.dp, Line, RoundedCornerShape(50))
                        .bouncyClick(haptic = false) { openMember(gid, t.name) }.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // (the amount takes its room first, so a long one is never pushed out of sight after its sign)
                    SlideText(gname, MaterialTheme.typography.labelMedium, Ink, Modifier.weight(1f, fill = false).widthIn(max = 140.dp))
                    Text(" " + (if (amt > 0) "+" else "−") + rupeesAbs(amt, t.currency), style = MaterialTheme.typography.labelMedium, color = balanceColor(amt), maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/**
 * A card you can swipe sideways. Left: archive (or, for an archived group, delete).
 * Right: pin or unpin an active group; restore an archived one. The card snaps back; the list does the rest.
 */
@Composable
private fun SwipeCard(archived: Boolean, onSwipe: () -> Unit, onRestore: () -> Unit, pinned: Boolean = false, content: @Composable () -> Unit) {
    // Plain remember, not the saveable default: the list keeps saved state per key, so an
    // archived card brought back by Undo would come back still "dismissed" and archive
    // itself again straight away (SwipeToDismissBox fires onDismiss on the settled value).
    val threshold = SwipeToDismissBoxDefaults.positionalThreshold
    val state = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, threshold) }
    val scope = rememberCoroutineScope()
    // SwipeToDismissBox re-runs onDismiss whenever the callback changes while the card is still
    // settled as dismissed. A fresh lambda each recomposition (the list re-sorting after a pin)
    // would fire the action again and again, so the callback is one stable lambda that reads the
    // latest actions: one swipe, one action.
    val swipe by rememberUpdatedState(onSwipe)
    val restore by rememberUpdatedState(onRestore)
    // a snap the moment letting go would act, and again if the finger backs off past it
    val haptics = rememberHaptics()
    LaunchedEffect(state) {
        var last = state.targetValue
        androidx.compose.runtime.snapshotFlow { state.targetValue }.collect { v ->
            if (v != last && state.dismissDirection != SwipeToDismissBoxValue.Settled) haptics.swipeThreshold()
            last = v
        }
    }
    val dismissed: (SwipeToDismissBoxValue) -> Unit = remember(state) {
        { v ->
            if (v == SwipeToDismissBoxValue.StartToEnd) restore() else if (v == SwipeToDismissBoxValue.EndToStart) swipe()
            scope.launch { state.reset() }
        }
    }
    SwipeToDismissBox(
        state,
        backgroundContent = {
            val dir = state.dismissDirection
            val (bg, fg, label) = when {
                dir == SwipeToDismissBoxValue.StartToEnd && archived -> Triple(OwedTint, Owed, "Restore")
                dir == SwipeToDismissBoxValue.StartToEnd -> Triple(BrandTint, Brand, if (pinned) "Unpin" else "Pin")
                archived -> Triple(OwesTint, Owes, "Delete")
                else -> Triple(BrandTint, Brand, "Archive")
            }
            Box(
                // (behind the folder's front, not its tab, which the folder before shows through)
                Modifier.fillMaxSize().padding(top = FolderTab).clip(RoundedCornerShape(16.dp)).background(if (dir == SwipeToDismissBoxValue.Settled) Color.Transparent else bg).padding(horizontal = 24.dp),
                contentAlignment = if (dir == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                if (dir != SwipeToDismissBoxValue.Settled) Text(label, style = MaterialTheme.typography.titleSmall, color = fg)
            }
        },
        enableDismissFromStartToEnd = true,
        enableDismissFromEndToStart = true,
        onDismiss = dismissed,
    ) { content() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CurrencyChips(selected: String, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Currencies.forEach { c ->
            val on = c.code == selected
            Text(
                if (c.symbol.trim() == c.code) c.code else "${c.symbol.trim()} ${c.code}",
                style = MaterialTheme.typography.labelMedium,
                color = if (on) OnBrand else Ink,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) BrandFill else CardAlt).border(1.dp, if (on) Brand else Line, RoundedCornerShape(50))
                    .bouncyClick(haptic = false) { onPick(c.code) }.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

/** A figure in its own panel, cut into the card: the panel's lips catch the light as it tilts. */
@Composable
private fun MiniStat(label: String, amount: Long, modifier: Modifier, holo: Holo, skin: Skin) {
    val cut = Modifier.engraved(holo, skin.lights, skin.shade)
    Column(modifier.cardPanel(holo, skin).padding(14.dp)) {
        Box(if (skin.metal) cut else Modifier) { FitText(label, MaterialTheme.typography.labelMedium, skin.ink.copy(alpha = if (skin.metal) 0.85f else 0.78f)) }
        Box(cut) { AnimatedRupees(amount, MaterialTheme.typography.titleLarge, skin.ink) }
    }
}

@Composable
private fun EmptyHome(openSource: (String) -> Unit) {
    EmptyState(
        Scene.Wallet,
        "Start your first group",
        "A trip, a flat, a dinner. Everything stays on your phones and syncs directly between them: " +
            "nearby over Wi-Fi or a hotspot, or by sending an updates file on WhatsApp. No account, no server.",
    ) { GroupSourceLinks(openSource) }
}

@Composable
fun dacFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Brand,
    focusedLabelColor = Brand,
    cursorColor = Brand,
    unfocusedBorderColor = Line,
    unfocusedContainerColor = CardAlt,
    focusedContainerColor = CardAlt,
    focusedTextColor = Ink,
    unfocusedTextColor = Ink,
)

/** One or two required text fields; [first] null hides the first field. */
@Composable
fun NamePairDialog(
    title: String,
    first: Pair<String, String>?,
    second: Pair<String, String>,
    confirm: String,
    onDismiss: () -> Unit,
    error: String? = null,
    extra: (@Composable () -> Unit)? = null,
    /** Both names, and what to call to let them try again (the same error twice in a row changes nothing here). */
    onConfirm: (String, String, again: () -> Unit) -> Unit,
) {
    var busy by remember { mutableStateOf(false) }
    var a by remember { mutableStateOf(first?.second ?: "") }
    var b by remember { mutableStateOf(second.second) }
    val ok = (first == null || a.isNotBlank()) && b.isNotBlank()
    DacDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (first != null) OutlinedTextField(a, { a = it.cut(40) }, label = { Text(first.first) }, singleLine = true, colors = dacFieldColors(), textStyle = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(b, { b = it.cut(40) }, label = { Text(second.first) }, singleLine = true, colors = dacFieldColors(), textStyle = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth())
                if (first == null) {
                    Text("This is how the group sees you. It can't be changed later.", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                extra?.invoke()
                error?.let { Text(it, color = Owes, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
            }
        },
        confirmButton = { BigButton(confirm, Modifier.width(140.dp), enabled = ok, busy = busy) { busy = true; onConfirm(a.trim(), b.trim()) { busy = false } } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Muted) } },
    )
}

/** A text box for codes sent over WhatsApp etc., with a paste button. */
@Composable
fun PasteDialog(title: String, hint: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    @Suppress("DEPRECATION")
    val clip = LocalClipboardManager.current
    var text by remember { mutableStateOf("") }
    DacDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(hint, color = Muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Start)
                OutlinedTextField(text, { text = it }, minLines = 3, maxLines = 5, colors = dacFieldColors(), modifier = Modifier.fillMaxWidth())
                // Reading the clipboard needs window focus, which a tap guarantees.
                Text(
                    "Paste from clipboard",
                    color = Brand,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).bouncyClick { text = clip.getText()?.text.orEmpty().take(400_000) }.padding(6.dp),
                )
            }
        },
        confirmButton = { BigButton("Use it", Modifier.width(140.dp), enabled = text.isNotBlank()) { onDone(text) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Muted) } },
    )
}

/** A setting with a title, one line on what it does, and a switch. */
@Composable
private fun SettingSwitch(title: String, detail: String, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.alpha(if (enabled) 1f else 0.55f)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            on, onChange, enabled = enabled,
            thumbContent = { if (on) Icon(Glyphs.Check, null, tint = BrandFill, modifier = Modifier.size(14.dp)) },
            colors = SwitchDefaults.colors(checkedTrackColor = BrandFill, checkedThumbColor = OnBrand, uncheckedThumbColor = Muted, uncheckedTrackColor = CardAlt, uncheckedBorderColor = Muted),
        )
    }
}
