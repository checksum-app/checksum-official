package app.dac.ui

import app.dac.SoundManager.Sfx
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dac.DacApp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uniffi.dac.ActivityKind
import uniffi.dac.GroupDetail
import uniffi.dac.GroupSummary
import uniffi.dac.SyncStatus

/** Stable colour slots: the creator first, then everyone in the order they joined. */
fun peopleSlots(d: GroupDetail): Map<String, Int> {
    val joined = d.activity.filter { it.kind == ActivityKind.MEMBER || it.kind == ActivityKind.GHOST }.sortedBy { it.timeMs }.mapNotNull { it.owedBy.firstOrNull()?.name }
    val order = (listOf(d.creatorName) + joined + d.members.map { it.name }.sorted()).distinct()
    return order.withIndex().associate { (i, n) -> n to i }
}

/** A group that was just made solo: its screen opens straight onto "add people without the app". */
object PendingGhosts {
    var gid: String? = null
}

/** Names that are ghosts right now (not yet handed to a member). */
fun ghostsOf(d: GroupDetail): Set<String> = d.members.filter { it.ghost }.map { it.name }.toSet()

/** Ghost name -> who they are now (handed over, or joined under their own name). */
fun handedOf(d: GroupDetail): Map<String, String> = d.ghosts.mapNotNull { g -> g.assignedTo?.let { g.name to it } }.toMap()

/** Joins, removals and ghost events: shown as one-line notes, never counted or numbered. */
fun ActivityKind.isSystem() = this == ActivityKind.MEMBER || this == ActivityKind.REMOVED || this == ActivityKind.GHOST || this == ActivityKind.ASSIGNED

private val TabNames = listOf("Activity", "You", "People", "Stats", "Notes")

/** The sheets with an index tab of their own; People is reached from the actions above them. */
private val Sheets = listOf(0, 1, 3, 4)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupScreen(
    gid: String,
    back: () -> Unit,
    addExpense: () -> Unit,
    pay: (from: String, to: String, amount: Long?) -> Unit,
    openItem: (String) -> Unit,
    openMember: (String) -> Unit,
    openSync: () -> Unit,
    /** The group was just deleted from this phone. */
    left: () -> Unit,
) {
    val repo = rememberRepo()
    val sync = rememberSync()
    val syncState by sync.state.collectAsState()
    val ctx = LocalContext.current
    val app = ctx.applicationContext as DacApp
    val v = repoVersion()
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val sounds = rememberSounds()
    val scope = rememberCoroutineScope()
    val detail by produceState<GroupDetail?>(null, gid, v) { repo.readOrNull { it.detail(gid) }?.let { value = it } }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showInvite by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    WorkingHaptics(refreshing)
    // (saved: opening an item and coming back keeps what you'd narrowed it down to)
    var filter by rememberSaveable { mutableStateOf(ActivityFilter()) }
    var filtering by remember { mutableStateOf(false) }
    val prefs = LocalContext.current.applicationContext as app.dac.DacApp
    val chat by prefs.chatView.collectAsState()
    var sending by remember { mutableStateOf(false) }
    var breakdown by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) } // "currency", "simplify", "delete", "ghosts"
    LaunchedEffect(gid) { if (PendingGhosts.gid == gid) { PendingGhosts.gid = null; dialog = "ghosts" } }
    // opening a group checks its cloud file (if it has one) straight away
    LaunchedEffect(gid) { prefs.cloud.nudge(gid) }
    val simplified = remember(gid, v) { app.simplified(gid) }
    val listState = rememberLazyListState()
    val d = detail
    MoneyIn(d?.summary?.currency)

    // The key is out of the way while you go down a sheet, and back as you turn round.
    var scrollingDown by remember { mutableStateOf(false) }
    val atTop by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < 40 } }
    val nested = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < -4f) scrollingDown = true else if (available.y > 4f) scrollingDown = false
                return Offset.Zero
            }
        }
    }
    val keyShown = atTop || !scrollingDown

    // Chat opens on the newest, and goes there when something's added. Coming back from an item
    // is neither: the list stays where you left it.
    var chatAt by rememberSaveable { mutableIntStateOf(-1) }
    LaunchedEffect(chat, d?.activity?.size) {
        val n = d?.activity?.size ?: return@LaunchedEffect
        if (!chat) { chatAt = -1; return@LaunchedEffect }
        if (n == chatAt) return@LaunchedEffect
        chatAt = n
        if (tab != 0) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }   // laid out with what's new
        listState.animateScrollToItem((listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
    }

    // Another sheet starts at its own top: from far down one, the next would open part-way through
    // with its title out of sight (the tabs stay in view, so they say where that is). A chat is read
    // from its end. Asked for together with the sheet, so it's never seen in the wrong place first.
    fun go(to: Int) {
        if (to == tab) return
        tab = to
        val tabsAt = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "tabs" }?.index
        if (to == 0 && chat) listState.requestScrollToItem(listState.layoutInfo.totalItemsCount + 2 * (d?.activity?.size ?: 0))   // (past the end: it stops at the last)
        // (past the list's own top margin, where the tabs already are: they'd drop by that much)
        else if (tabsAt != null && listState.firstVisibleItemIndex >= tabsAt) listState.requestScrollToItem(tabsAt, listState.layoutInfo.beforeContentPadding)
    }
    val turn = rememberSheetTurn(tab)
    // (worked out when the group changes, not each time the screen is drawn: a big one has thousands)
    val listed = if (d != null && tab == 0) remember(d, filter, chat) { Listed(d, filter, chat) } else null

    // the folder, opened: its own colour behind the card and the actions, as it is on the home screen
    val pal = Palette
    val cardSkin = d?.let { groupSkin(it) }
    val lastName = remember(gid) { lastNameOf(gid) }
    val cover = folderLook(gid, d?.summary?.name ?: lastName ?: "").solid()
    val wide = isWide()
    val onCover = Color.White
    StatusIconsLike(onCover)

    val slots = remember(d) { d?.let { peopleSlots(it) } ?: emptyMap() }
    val ghosts = remember(d) { d?.let { ghostsOf(it) } ?: emptySet() }
    val handed = remember(d) { d?.let { handedOf(it) } ?: emptyMap() }
    CompositionLocalProvider(LocalPeople provides slots, LocalGhosts provides ghosts, LocalHanded provides handed) {
        val header: @Composable () -> Unit = {
                CenterAlignedTopAppBar(
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = cover, scrolledContainerColor = cover),
                    title = { SlideText(d?.summary?.name ?: lastName ?: "", MaterialTheme.typography.titleLarge, onCover) },
                    navigationIcon = { IconButton(onClick = { haptics.tap(); back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = onCover) } },
                    actions = {
                        if (d != null) {
                            Box {
                                IconButton(onClick = { haptics.tap(); menu = true }) { Icon(Icons.Default.MoreVert, "More", tint = onCover) }
                                DropdownMenu(menu, onDismissRequest = { menu = false }, containerColor = Card) {
                                    if (d.summary.isMember) DropdownMenuItem({ Text("Add people") }, onClick = { menu = false; showInvite = true })
                                    DropdownMenuItem({ Text("Currency · ${d.summary.currency}") }, onClick = { menu = false; dialog = "currency" })
                                    DropdownMenuItem({ Text("Send updates (QR, text, file)") }, onClick = { menu = false; sending = true })
                                    DropdownMenuItem({ Text(if (d.summary.archived) "Unarchive" else "Archive") }, onClick = {
                                        menu = false
                                        scope.launch {
                                            val r = repo.write { it.setArchived(gid, !d.summary.archived) }
                                            snack.showSnackbar(r.exceptionOrNull()?.message ?: if (d.summary.archived) "Back in your groups" else "Archived: find it at the bottom of your groups")
                                        }
                                    })
                                    HorizontalDivider(color = Line)
                                    DropdownMenuItem({ Text("Advanced: simplify debts", color = Muted) }, onClick = { menu = false; dialog = "simplify" })
                                    DropdownMenuItem({ Text("Delete from this phone", color = Owes) }, onClick = { menu = false; dialog = "delete" })
                                }
                            }
                        }
                    },
                )
        }
        Scaffold(
            containerColor = Page,
            topBar = { if (!wide || d == null) header() },
            contentWindowInsets = if (wide && d != null) WindowInsets(0) else ScaffoldDefaults.contentWindowInsets,
            snackbarHost = { DacSnackbarHost(snack, Modifier.padding(bottom = 84.dp)) },
        ) { pad ->
            if (d == null || cardSkin == null) {
                Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.TopCenter) { Box(Modifier.widthIn(max = 640.dp)) { GroupSkeleton() } }
                return@Scaffold
            }
            // (made anew when the currency changes: figures that stay the same would keep the old sign)
            key(d.summary.currency) {
            Row(Modifier.fillMaxSize().padding(top = pad.calculateTopPadding())) {
            if (wide) SidePane(cover) {
                header()
                Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp), contentAlignment = Alignment.TopCenter) {
                    Hero(d, cardSkin, simplified, openSync) { haptics.tap(); breakdown = true }
                }
            }
            val statusBar = if (wide) WindowInsets.statusBars.asPaddingValues().calculateTopPadding() else 0.dp
            Column(Modifier.weight(1f).fillMaxHeight()) {
            // (the clock and battery sit on the cover's colour here too)
            if (wide) Box(Modifier.fillMaxWidth().height(statusBar).background(cover))
            Box(Modifier.weight(1f).fillMaxWidth().then(if (wide) Modifier.endEdge() else Modifier)) {
                PullToRefreshBox(
                    isRefreshing = refreshing,
                    onRefresh = {
                        haptics.tick()
                        refreshing = true
                        scope.launch {
                            // the cloud file too, when the group has one
                            val cloud = if (prefs.cloud.linkOf(gid) != null) runCatching { prefs.cloud.syncGroup(gid) } else null
                            val msg = sync.syncNow()
                            refreshing = false
                            snack.showSnackbar(
                                when {
                                    cloud == null -> msg
                                    cloud.isFailure -> "${msg.trimEnd('.')}. Cloud: ${cloud.exceptionOrNull()?.message ?: "couldn't sync"}"
                                    else -> "${msg.trimEnd('.')}. Cloud: ${prefs.cloud.outcome(gid, cloud.getOrDefault(0))}"
                                },
                            )
                        }
                    },
                    modifier = Modifier.fillMaxSize().nestedScroll(nested),
                ) {
                    LazyColumn(
                        Modifier.fillMaxSize().folderInside(listState, "tabs", cover),
                        state = listState,
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 130.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (!wide) item(key = "hero") {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Hero(d, cardSkin, simplified, openSync) { haptics.tap(); breakdown = true } }
                        }
                        if (d.summary.removed) {
                            item {
                                Notice(
                                    "You were removed from this group",
                                    "${d.creatorName} removed you. You can still see the history, and debts with you can still be settled, but you can't add anything. To come back, delete the group here and join again with another name.",
                                    OwesTint, Owes,
                                )
                            }
                        } else if (d.summary.nameTaken != null) item { NameTaken(d) { dialog = "delete" } }
                        else if (!d.summary.isMember) item { WaitingToJoin(gid, d.creatorName, onSendFile = { sending = true }) }
                        if (d.summary.isMember) {
                            // Adding an expense is the key's; People has no tab, so the four there stay roomy.
                            item(key = "actions") {
                                Box(Modifier.padding(top = 2.dp)) {
                                    FolderActions(
                                        listOf(
                                            BarAction("Settle up", Glyphs.Settle) {
                                                go(1)
                                                // brought up to who owes whom, with nothing over it
                                                val tabsAt = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "tabs" }?.index
                                                scrollingDown = true
                                                if (tabsAt != null) scope.launch { listState.animateScrollToItem(tabsAt, listState.layoutInfo.beforeContentPadding) }
                                            },
                                            BarAction("People", Glyphs.People, on = tab == 2) { go(2) },
                                            BarAction("Send", Glyphs.Send) { sending = true },
                                            BarAction("Invite", Glyphs.Invite) { showInvite = true },
                                        ),
                                        onCover,
                                    )
                                }
                            }
                        }
                        items(d.joinRequests, key = { "jr" + it.key }) { jr ->
                            Notice(
                                "${jr.name} wants to join",
                                if (jr.isGhost) "That's the ${jr.name} you've been keeping track of (without the app). Approve and it becomes them: everything ${jr.name} paid or owes is theirs to see and edit."
                                else "They have the invite. Approve to add them.",
                                BrandTint, Brand,
                            ) {
                                TextButton(onClick = {
                                    scope.launch {
                                        repo.write { it.dismissJoin(gid, jr.key) }
                                            .onSuccess { snack.showSnackbar("Dismissed. To add ${jr.name} after all, scan their code from Invite.") }
                                            .onFailure { snack.showSnackbar(it.message ?: "Couldn't dismiss that") }
                                    }
                                }) { Text("Dismiss", color = Muted) }
                                var letting by remember(jr.key) { mutableStateOf(false) }
                                BigButton("Approve", Modifier.width(130.dp), busy = letting) {
                                    letting = true
                                    scope.launch {
                                        repo.write { it.approveJoin(gid, jr.key) }
                                            .onSuccess { haptics.confirm() }
                                            .onFailure { haptics.reject(); letting = false; snack.showSnackbar(it.message ?: "Couldn't add them") }
                                    }
                                }
                            }
                        }
                        val clash = d.activity.firstOrNull { it.conflicted }
                        if (clash != null && d.summary.conflicts > 0u) {
                            item {
                                Notice(
                                    "${d.summary.conflicts} ${if (d.summary.conflicts == 1u) "item needs" else "items need"} review",
                                    "Two people changed the same thing before syncing. It's left out of everyone's balance until someone picks the right version. Tap to see both.",
                                    OwesTint, Owes, onClick = { openItem(clash.obj) },
                                )
                            }
                        }
                        if (d.newerVersion.isNotEmpty()) {
                            item {
                                val who = d.newerVersion.map { if (it == d.me.name) "your other phone" else it }
                                val list = if (who.size <= 2) who.joinToString(" and ") else who.dropLast(1).joinToString(", ") + " and " + who.last()
                                val subject = list.replaceFirstChar { it.uppercase() }
                                Notice(
                                    "Update Checksum to keep syncing",
                                    "$subject ${if (who.size == 1) "is" else "are"} on a newer version. Their latest changes can't be read here until you update.",
                                    WarnTint, Warn,
                                )
                            }
                        }
                        if (d.waiting > 0u) {
                            item { Notice("Still syncing", if (d.waiting == 1u) "A change arrived before its history; it'll apply after the next sync." else "${grouped(d.waiting.toInt())} changes arrived before their history; they'll apply after the next sync.", WarnTint, Warn) }
                        }
                        stickyHeader(key = "tabs") {
                            IndexTabs(Sheets.map { TabNames[it] }, Sheets.indexOf(tab), cover, pal.page, onTab = { go(Sheets[it]); scrollingDown = false }, Modifier.bleed(16.dp))
                        }
                        if (tab != 0) item(key = "title-$tab") {
                            Column(Modifier.turned(turn), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (tab != 2) CloudPrompt(gid, d)   // (the People sheet has its own Cloud file panel)
                                Text(TabNames[tab], style = MaterialTheme.typography.headlineMedium, color = Ink, modifier = Modifier.padding(top = 4.dp, start = 2.dp))
                            }
                        }
                        when (tab) {
                            0 -> if (listed != null) activityTab(d, listed, filter, chat, handed, Modifier.turned(turn), top = { CloudPrompt(gid, d) }, onChat = { prefs.setChatView(it); haptics.tick() }, onFilter = { filtering = true }, onClear = { filter = ActivityFilter() }, openItem)
                            1 -> item(key = "you") {
                                Box(Modifier.turned(turn)) {
                                    YouTab(d, simplified, openItem, openMember, pay)
                                }
                            }
                            2 -> item(key = "people") {
                                Box(Modifier.turned(turn)) {
                                    MembersTab(
                                        d, gid, openMember,
                                        connect = { sync.syncWithMember(it) },
                                        notify = { m -> scope.launch { snack.showSnackbar(m) } },
                                        addPeople = { showInvite = true },
                                        paused = syncState.paused.keys,
                                        pause = { sync.pause(it) },
                                    )
                                }
                            }
                            3 -> item(key = "stats") { Box(Modifier.turned(turn)) { StatsTab(d, openItem, openMember) } }
                            else -> item(key = "notes") { Box(Modifier.turned(turn)) { NotesTab(d, gid) } }
                        }
                    }
                }
                androidx.compose.animation.AnimatedVisibility(
                    keyShown && d.summary.isMember, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp),
                    enter = slideInVertically(spring(dampingRatio = 0.7f, stiffness = 420f)) { it * 2 }, exit = slideOutVertically(tween(200)) { it * 2 },
                ) { PhysicalKey("Add expense", Icons.Default.Add, onClick = addExpense) }
            }
            }
            }
            }
        }

        if (showInvite && d != null) InviteDialog(gid, d) { showInvite = false }
        CloudDialogs()
        if (sending && d != null) SendUpdatesSheet(gid, d.summary.name) { sending = false }
        if (filtering && d != null) {
            FilterSheet(filter, d.members.map { it.name }, d.summary.myName, d.activity, onApply = { filter = it; filtering = false }, onDismiss = { filtering = false })
        }
        if (breakdown && d != null) BalanceSheet(d, simplified, openMember = { breakdown = false; openMember(it) }, openYou = { breakdown = false; go(1) }) { breakdown = false }
        when (dialog) {
            "ghosts" -> if (d != null) AddGhostsDialog(
                gid, d.members.map { it.name }.toSet(),
                intro = "Who are you splitting with? Add them here; they don't need the app. Anyone can join with the app later, and you can hand them their history.",
            ) { dialog = null }
            "currency" -> if (d != null) CurrencyDialog(d.summary.currency, onPick = { c ->
                dialog = null
                scope.launch { repo.write { it.setCurrency(gid, c) }.onFailure { haptics.reject(); snack.showSnackbar(it.message ?: "Couldn't change the currency") } }
            }) { dialog = null }
            "simplify" -> DacDialog(
                onDismissRequest = { dialog = null },
                containerColor = Card,
                title = { Text("Simplify debts", style = MaterialTheme.typography.headlineSmall) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Instead of who owes whom item by item, show the fewest payments that settle everyone. " +
                                "Bala might end up paying Chirag even though they never split anything, because the totals work out.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text("This only changes what this phone shows. The ledger and everyone's balance stay exactly the same.", style = MaterialTheme.typography.bodySmall, color = Muted)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Simplify for this group", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            Switch(
                                simplified, { on -> haptics.confirm(); app.setSimplified(gid, on) },
                                thumbContent = { if (simplified) Icon(Glyphs.Check, null, tint = BrandFill, modifier = Modifier.size(14.dp)) },
                                colors = SwitchDefaults.colors(checkedTrackColor = BrandFill, checkedThumbColor = OnBrand, uncheckedThumbColor = Muted, uncheckedTrackColor = CardAlt, uncheckedBorderColor = Muted),
                            )
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { dialog = null }) { Text("Done", color = Brand, fontWeight = FontWeight.Bold) } },
            )
            "delete" -> if (d != null) DacDialog(
                onDismissRequest = { dialog = null },
                containerColor = Card,
                title = { Text("Delete ${d.summary.name} from this phone?", style = MaterialTheme.typography.headlineSmall) },
                text = {
                    Text(
                        "Frees ${kb(d.summary.bytes)} here. " +
                            afterDeleting(d.summary) + " " +
                            (if (d.summary.myNet != 0L) "You ${if (d.summary.myNet < 0) "still owe" else "are still owed"} ${rupeesAbs(d.summary.myNet)} here. "
                            else if (!simplified && d.me.iOwe.isNotEmpty()) "You're even here overall, but still have people to pay and collect from. " else "") +
                            "Consider Archive instead if you just want it out of the way.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        dialog = null
                        scope.launch { leaveGroup(app, repo, gid).onSuccess { haptics.destructive(); sounds?.play(Sfx.Deleted); left() }.onFailure { haptics.reject(); snack.showSnackbar(it.message ?: "Couldn't delete") } }
                    }) { Text("Delete", color = Owes, fontWeight = FontWeight.Bold) }
                },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text("Keep", color = Muted) } },
            )
        }
    }
}

/** What becomes of [g] when it's deleted from this phone, and how you'd come back to it. */
fun afterDeleting(g: GroupSummary): String = when {
    g.removed -> "Everyone else keeps the group. You were removed, so to come back you'd join again with another name."
    g.nameTaken != null -> "Everyone else keeps the group. You can join it again with another name."
    // (one you joined is on the phone of whoever made it, synced yet or not)
    g.lastSyncMs > 0 || !g.isCreator -> "Everyone else keeps the group. Rejoin with any invite and you come back as yourself, with your history."
    else -> "This phone has never synced it, so no one else has a copy: it will be gone for good."
}

fun kb(bytes: Long) = if (bytes < 1024) "$bytes bytes" else if (bytes < 1024 * 1024) "${bytes / 1024} KB" else String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)

/** Every payment you've made or received here: what has already moved to settle you up. */
private fun settledByMe(d: GroupDetail): Long {
    val me = d.summary.myName
    return d.activity.filter { it.kind == ActivityKind.PAYMENT && !it.voided && !it.conflicted }
        .sumOf { p -> (p.paidBy + p.owedBy).filter { it.name == me }.sumOf { it.amount } }
}

/** The card in a group: smooth foil in the colours of where you stand there, or in the group's own. */
@Composable
private fun groupSkin(d: GroupDetail): Skin {
    val own = folderLook(d.summary.id, d.summary.name)
    val balance = Palette.groupCard == GroupCard.Balance
    val to = remember(d, own, balance) { if (balance) balanceTint(d.summary.myNet, openPart(d.summary.myNet, settledByMe(d))) else own.top to own.bottom }
    val top by animateColorAsState(to.first, tween(900), label = "top")
    val bottom by animateColorAsState(to.second, tween(900), label = "bottom")
    return remember(top, bottom) { foilSkin(top, bottom) }
}

@Composable
private fun Hero(d: GroupDetail, skin: Skin, simplified: Boolean, openSync: () -> Unit, onTap: () -> Unit) {
    val net = d.summary.myNet
    // even overall, yet with someone to pay and someone to collect from
    val open = net != 0L || (!simplified && (d.me.iOwe.isNotEmpty() || d.me.owedToMe.isNotEmpty()))
    val ink = skin.ink
    val soft = ink.copy(alpha = 0.76f)
    // how much of the group's money has been paid back so far
    val paid = d.activity.filter { it.kind == ActivityKind.PAYMENT && !it.voided && !it.conflicted }.sumOf { it.total }
    val outstanding = d.members.filter { it.net > 0 }.sumOf { it.net }
    val settled = settledFraction(paid, outstanding)
    // foil: it catches the light as the phone tilts, and tips under a finger
    val holo = rememberHolo()
    Column(
        Modifier.bankCard().holoTilt(holo).holoSpark(holo, dark = Palette.dark).cardSkin(holo, skin).bouncyClick(onClick = onTap).padding(horizontal = 24.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FitText(
                        when {
                            !d.summary.isMember && !d.summary.removed -> "Joining"
                            net > 0 -> "You are owed"
                            net < 0 -> "You owe"
                            open -> "You're even overall"
                            else -> "All settled"
                        },
                        MaterialTheme.typography.labelLarge, soft, Modifier.weight(1f, fill = false),
                    )
                    if (simplified) { Spacer(Modifier.width(8.dp)); Pill("Simplified", ink.copy(alpha = 0.15f), ink) }
                }
                Box(Modifier.engraved(holo, skin.lights, skin.shade)) {
                    if (net != 0L) AnimatedRupees(net, MaterialTheme.typography.displayMedium, ink)
                    else Text(rupees(0), color = ink, style = MaterialTheme.typography.displayMedium)
                }
                FitText(if (net != 0L) "Tap for the breakdown" else if (open) "Still to pay and collect · tap to see" else "Nothing to pay or collect", MaterialTheme.typography.labelMedium, soft)
            }
            if (settled != null && d.summary.isMember) {
                Spacer(Modifier.width(12.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    SettleRing(settled, Color.White, Brandmark.Mint, 72.dp)
                    Spacer(Modifier.height(2.dp))
                    Text("settled", style = MaterialTheme.typography.labelMedium, color = soft, maxLines = 1)
                }
            }
        }
        Column(Modifier.padding(top = 14.dp)) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(50)).background(ink.copy(alpha = 0.14f)).bouncyClick(onClick = openSync)
                    .padding(horizontal = 13.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (d.summary.lastSyncMs > 0) Brandmark.Mint else ink.copy(alpha = 0.55f)))
                Spacer(Modifier.width(9.dp))
                SlideText(
                    if (d.summary.lastSyncMs > 0) "Synced ${ago(d.summary.lastSyncMs)} with ${d.summary.lastSyncWith ?: "the group"}"
                    else if (d.peers.none { it.status != SyncStatus.ME }) "Only on this phone so far"
                    else "Not synced with anyone yet",
                    MaterialTheme.typography.labelLarge, ink,
                )
            }
            SlideText(
                "${d.summary.members} ${if (d.summary.members == 1u) "person" else "people"} · " + if (d.summary.nameTaken != null) "you're not in it yet" else "you are ${d.summary.myName}",
                MaterialTheme.typography.bodyMedium, soft, Modifier.padding(top = 10.dp),
            )
        }
    }
}

/** What your balance in this group is made of: tap anyone to open their ledger. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BalanceSheet(d: GroupDetail, simplified: Boolean, openMember: (String) -> Unit, openYou: () -> Unit, close: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val me = d.summary.myName
    val owe = if (simplified) d.suggestions.filter { it.from == me }.map { it.to to it.amount } else d.me.iOwe.map { it.name to it.amount }
    val owed = if (simplified) d.suggestions.filter { it.to == me }.map { it.from to it.amount } else d.me.owedToMe.map { it.name to it.amount }
    ModalBottomSheet(onDismissRequest = close, sheetState = sheet, containerColor = Card) {
        Column(Modifier.padding(horizontal = 20.dp).navigationBarsPadding().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Your balance", style = MaterialTheme.typography.headlineSmall)
            AnimatedRupees(d.me.net, MaterialTheme.typography.displaySmall, balanceColor(d.me.net))
            if (simplified) Text("Simplified: the fewest payments that settle the group.", style = MaterialTheme.typography.bodySmall, color = Muted)
            if (owe.isEmpty() && owed.isEmpty()) Text("Nothing outstanding.", color = Muted)
            if (owe.isNotEmpty()) Eyebrow("You owe")
            owe.forEach { (n, a) -> PersonAmountRow(n, a, Owes) { openMember(n) } }
            if (owed.isNotEmpty()) Eyebrow("Owed to you")
            owed.forEach { (n, a) -> PersonAmountRow(n, a, Owed) { openMember(n) } }
            Spacer(Modifier.height(6.dp))
            BigButton("See how it adds up") { openYou() }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
fun PersonAmountRow(name: String, amount: Long, color: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CardAlt).bouncyClick(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(name, 36.dp)
        Spacer(Modifier.width(12.dp))
        // the name gives way, never the amount
        Box(Modifier.weight(1f)) { Name(name, MaterialTheme.typography.titleSmall) }
        Spacer(Modifier.width(8.dp))
        FitAmount(rupees(amount), MaterialTheme.typography.titleMedium.copy(fontFamily = Display), color, max = 150.dp)
        Text("  ›", style = MaterialTheme.typography.titleMedium, color = Faint)
    }
}

@Composable
fun CurrencyDialog(current: String, onPick: (String) -> Unit, close: () -> Unit) {
    DacDialog(
        onDismissRequest = close,
        containerColor = Card,
        title = { Text("Currency", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column {
                Text("How amounts are shown in this group. Amounts themselves don't change.", style = MaterialTheme.typography.bodySmall, color = Muted)
                Spacer(Modifier.height(8.dp))
                Currencies.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).bouncyClick { onPick(c.code) }.padding(vertical = 10.dp, horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(c.symbol.trim(), style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(48.dp))
                        Text(c.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        if (c.code == current) Box(Modifier.size(10.dp).clip(CircleShape).background(BrandFill))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close", color = Muted) } },
    )
}

/** Pill tabs with a sliding highlight (used for small in-page choices). */
@Composable
fun Tabs(selected: Int, labels: List<String>, onSelect: (Int) -> Unit) {
    val card = Card
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(CardAlt).border(1.dp, Line, RoundedCornerShape(18.dp)).padding(4.dp)) {
        val w = maxWidth / labels.size
        val x by animateDpAsState(w * selected, spring(dampingRatio = 0.75f, stiffness = 500f), label = "tab")
        Box(Modifier.offset(x = x).width(w).height(44.dp).clip(RoundedCornerShape(14.dp)).background(if (Palette.dark) Brand.copy(alpha = 0.22f) else card))
        Row(Modifier.fillMaxWidth().height(44.dp)) {
            labels.forEachIndexed { i, l ->
                Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(14.dp)).bouncyClick(haptic = false) { onSelect(i) }, contentAlignment = Alignment.Center) {
                    FitText(l, MaterialTheme.typography.labelLarge.copy(fontWeight = if (i == selected) FontWeight.ExtraBold else FontWeight.SemiBold), if (i == selected) Ink else Muted, Modifier.padding(horizontal = 4.dp), center = true)
                }
            }
        }
    }
}

/** What the Activity sheet lists. */
private class Listed(d: GroupDetail, filter: ActivityFilter, chat: Boolean) {
    /** S.No: expenses and payments numbered in the order they were made (#1 = first). */
    val serial = d.activity.filter { !it.kind.isSystem() }.sortedBy { it.createdMs }.withIndex().associate { (i, a) -> a.obj to i + 1 }
    private val shown = d.activity.filter { filter.matches(it) }
    private val money = shown.filter { !it.kind.isSystem() }
    val count = money.size
    /** (deleted and disputed ones are listed, but they're worth nothing to anyone's balance) */
    val sum = money.filter { !it.voided && !it.conflicted }.sumOf { it.total }
    val empty = shown.isEmpty()
    val days = if (chat) emptyMap() else timelineDays(shown)
    val messages = if (chat) chatRows(shown, d.summary.myName, handedOf(d)) else emptyList()
}

@OptIn(ExperimentalLayoutApi::class)
private fun LazyListScope.activityTab(
    d: GroupDetail,
    listed: Listed,
    filter: ActivityFilter,
    chat: Boolean,
    handed: Map<String, String>,
    sheet: Modifier,
    top: @Composable () -> Unit,
    onChat: (Boolean) -> Unit,
    onFilter: () -> Unit,
    onClear: () -> Unit,
    openItem: (String) -> Unit,
) {
    item(key = "filterbar") {
        Column(sheet, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            top()
            Row(Modifier.padding(top = 4.dp, start = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                val n = listed.count
                Column(Modifier.weight(1f)) {
                    FitText(TabNames[0], MaterialTheme.typography.headlineMedium, Ink)
                    FitText(if (filter.active) "$n MATCH \u00b7 ${rupees(listed.sum)}" else "$n ${if (n == 1) "ITEM" else "ITEMS"}", SmallPrint, Muted)
                }
                Spacer(Modifier.width(8.dp))
                ViewToggle(chat, onChat)
                Spacer(Modifier.width(8.dp))
                // a round search button: the word "Filter" crowded small screens
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(if (filter.active) BrandFill else CardAlt).border(1.dp, if (filter.active) Brand else Line, CircleShape)
                        .bouncyClick(onClick = onFilter),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.Search, "Filter", tint = if (filter.active) OnBrand else Ink, modifier = Modifier.size(20.dp))
                }
            }
            if (filter.active) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    filter.describe(d.summary.myName).forEach { Pill(it, BrandTint, Brand) }
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).background(CardAlt).bouncyClick(onClick = onClear).padding(horizontal = 10.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Close, null, tint = Muted, modifier = Modifier.size(14.dp))
                        Text(" Clear", style = MaterialTheme.typography.labelSmall, color = Muted)
                    }
                }
            }
        }
    }
    if (listed.serial.isEmpty() && !filter.active) {
        // (people joining is listed below, but it isn't what this sheet is for)
        item(key = "none") {
            Box(sheet) {
                EmptyState(
                    Scene.Receipt, "No expenses yet",
                    if (d.summary.isMember) "Add the first one with the key below. Everyone in the group sees it once your phones sync."
                    else "What the group spends shows up here.",
                )
            }
        }
    } else if (listed.empty) {
        item(key = "none") { Panel(sheet) { Text("Nothing matches this filter.", color = Muted) } }
    }
    if (chat) chatItems(listed.messages, listed.serial, d.summary.myName, handed, sheet, openItem) else timelineItems(listed.days, listed.serial, d.summary.myName, sheet, openItem)
}

/** List / Chat switch for the activity tab. */
@Composable
private fun ViewToggle(chat: Boolean, onChat: (Boolean) -> Unit) {
    // a brand pill that slides between the two, springing slightly as it lands
    val seg = 62.dp
    val x by animateDpAsState(if (chat) seg else 0.dp, spring(dampingRatio = 0.62f, stiffness = 520f), label = "view")
    Box(Modifier.clip(RoundedCornerShape(50)).background(CardAlt).border(1.dp, Line, RoundedCornerShape(50)).padding(3.dp)) {
        Box(Modifier.offset(x = x).width(seg).height(32.dp).clip(RoundedCornerShape(50)).background(BrandFill))
        Row {
            listOf("List" to false, "Chat" to true).forEach { (label, v) ->
                val on = chat == v
                val c by animateColorAsState(if (on) OnBrand else Muted, tween(180), label = "c")
                Box(
                    Modifier.width(seg).height(32.dp).clip(RoundedCornerShape(50)).bouncyClick(haptic = false) { onChat(v) },
                    contentAlignment = Alignment.Center,
                ) { Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, color = c, fontWeight = if (on) FontWeight.ExtraBold else FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
private fun WaitingToJoin(gid: String, creator: String, onSendFile: () -> Unit) {
    val repo = rememberRepo()
    val ctx = LocalContext.current
    val card by produceState<String?>(null, gid) { value = repo.readOrNull { it.memberCard(gid) } }
    Panel {
        Text("Almost in", style = MaterialTheme.typography.headlineSmall)
        Text("$creator (who made the group) needs to add you. Any one of these works:", color = Muted, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(12.dp))
        Text("In person: let $creator scan this", style = MaterialTheme.typography.titleSmall)
        Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) { card?.let { QrImage(it, 210.dp) } }
        ShowQrHint("Ask $creator to open this group → Invite → Scan their code, and point it at this. It lets them add you on the spot, no waiting for a sync.")
        Spacer(Modifier.height(12.dp))
        Text("Far away: send $creator your code or an updates file", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Copy my code", Modifier.weight(1f)) { card?.let { copyText(ctx, it, "Your code") } }
            GhostButton("Share", Modifier.weight(1f)) { card?.let { shareText(ctx, "Add me to the group on Checksum: $it", "Share your code") } }
        }
        Spacer(Modifier.height(8.dp))
        GhostButton("Send updates (QR, text, file)") { onSendFile() }
        Text("Or just open the app near $creator; they'll get a request to approve.", color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
    }
}

/** The name this phone asked to join under is somebody's already, so waiting won't get it in. */
@Composable
private fun NameTaken(d: GroupDetail, delete: () -> Unit) {
    val name = d.summary.nameTaken ?: return
    Notice(
        "The name $name is taken in this group",
        if (name in LocalGhosts.current) "${d.creatorName} has been keeping track of $name, who doesn't have the app. If that's you, delete the group here and join again as \"$name\". If not, join again with another name."
        else "${d.creatorName} can't let in a second $name. Delete the group here and join again with another name. If the first one is you on an older phone, \"$name (new phone)\" would do.",
        OwesTint, Owes,
    ) { TextButton(onClick = delete) { Text("Delete it here", color = Owes, fontWeight = FontWeight.Bold) } }
}

@Composable
fun InviteDialog(gid: String, d: GroupDetail, close: () -> Unit) {
    val repo = rememberRepo()
    val ctx = LocalContext.current
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var pasting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val code by produceState<String?>(null, gid) { value = repo.readOrNull { it.inviteCode(gid) } }
    // Errors are shown inside the dialog: a snackbar would be hidden behind it.
    fun accept(text: String) {
        val card = extractCode(text, "DACM1:")
        scope.launch {
            if (card == null) { haptics.reject(); error = "That isn't a member code"; return@launch }
            repo.write { it.acceptMemberCard(card) }
                // (said from outside this dialog, which closes: its own message would go with it)
                .onSuccess { name -> haptics.confirm(); close(); toastScope.launch { snack.showSnackbar("Added $name") } }
                .onFailure { haptics.reject(); error = it.message ?: "Couldn't add them" }
        }
    }
    val scanCard = rememberQrScanner("Point at the QR on their \"Almost in\" screen") { accept(it) }
    var guide by remember { mutableStateOf(false) }
    DacDialog(
        onDismissRequest = close,
        containerColor = Card,
        title = { Text("Invite to ${d.summary.name}", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (d.summary.isCreator) "1. They scan this (or you share it).\n2. You scan or paste the code their phone then shows."
                    else "They scan or open this invite, then ${d.creatorName} approves them.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                code?.let { QrImage(it, 200.dp) }
                ShowQrHint(
                    "On their phone: install Checksum → Join → Scan their invite QR, and point it here. " +
                        "Scanning this lets them into \"${d.summary.name}\"" + if (d.summary.isCreator) "; then you'll scan the code their phone shows." else ".",
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton("Copy invite", Modifier.weight(1f)) { code?.let { copyText(ctx, it, "Invite"); haptics.confirm() } }
                    GhostButton("Share", Modifier.weight(1f)) {
                        code?.let { shareText(ctx, "Join \"${d.summary.name}\" on Checksum.${cloudInviteLine(ctx, gid).ifEmpty { " " }}Copy this whole message, then tap Paste invite in the app:\n$it", "Share invite") }
                    }
                }
                if (d.summary.isCreator) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GhostButton("Scan their code", Modifier.weight(1f)) { guide = true }
                        GhostButton("Paste code", Modifier.weight(1f)) { pasting = true }
                    }
                }
                error?.let { Text(it, color = Owes, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
                Text(
                    "The invite also lets them read the group's history, so only share it with people you're adding.",
                    style = MaterialTheme.typography.bodySmall, color = Muted,
                )
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Done", color = Brand, fontWeight = FontWeight.Bold) } },
    )
    if (pasting) PasteDialog("Paste their code", "Paste the code they sent you (starts with DACM1:)", onDismiss = { pasting = false }) { pasting = false; accept(it) }
    if (guide) ScanGuideDialog(memberCardScan(d.summary.name), onScan = { scanCard() }) { guide = false }
}

@Composable
fun Notice(title: String, body: String, bg: Color, fg: Color, onClick: (() -> Unit)? = null, actions: (@Composable () -> Unit)? = null) {
    val tap = if (onClick == null) Modifier else Modifier.bouncyClick(onClick = onClick)
    Column(Modifier.fillMaxWidth().then(tap).clip(RoundedCornerShape(PanelCorner)).background(bg).padding(16.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = fg)
        Spacer(Modifier.height(4.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Ink)
        if (actions != null) {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) { actions() }
        }
    }
}
