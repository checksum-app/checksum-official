package app.dac.ui

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.dac.DacApp
import app.dac.Repo
import app.dac.plugin.DacPlugin
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.dac.ImportSummary

@Composable
fun AppNav() {
    val nav = rememberNavController()
    val ctx = LocalContext.current
    val app = ctx.applicationContext as DacApp
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val dock = LocalBrandDock.current
    // An updates file opened from WhatsApp/Files: import it and jump to its group. One
    // long-lived collector: keying an effect on the value would cancel the import the
    // moment we clear it.
    LaunchedEffect(Unit) {
        // What became of a file is told beside the collector, or the next file would wait for the
        // message to go; and only once the launch animation is over, which would play on top of it.
        var telling: Job? = null
        fun tell(message: suspend () -> Unit) {
            telling?.cancel()
            snack.currentSnackbarData?.dismiss()
            telling = launch {
                snapshotFlow { dock.handedOver }.first { it }
                message()
            }
        }
        app.incoming.filterNotNull().collect { uri ->
            app.incoming.value = null
            val bytes = readFile(ctx, uri)
            // a group from another app, that a plugin can read: look at it first
            val found = bytes.getOrNull()?.let { fromAnotherApp(app, fileNameOf(ctx, uri), it) }
            if (found != null) {
                BringInbox.file.value = found
                // (already on that screen, it takes the new file itself; going there again would
                // close the one that's open, and that empties the inbox)
                val here = nav.currentBackStackEntry
                if (here?.destination?.route != "bring/{source}" || here.arguments?.getString("source") != found.source) nav.navigate("bring/${found.source}")
                return@collect
            }
            importBytes(app.repo, bytes)
                .onSuccess { s ->
                    // (a group that's on screen takes it in where it is; any other opens over what's
                    // there, as a screen of its own, so Back returns to it)
                    val here = nav.currentBackStackEntry
                    if (here?.destination?.route != "group/{gid}" || here.arguments?.getString("gid") != s.groupId) nav.navigate("group/${s.groupId}")
                    tell { haptics.confirm(); snack.showSnackbar(importMessage(s)) }
                }
                .onFailure { e ->
                    // one that a plugin this person hasn't got would read: offer it, then open the file again
                    val wants = bytes.getOrNull()?.let { b -> pluginFor(app, fileNameOf(ctx, uri), b) }
                    tell {
                        haptics.reject()
                        if (wants == null) snack.showSnackbar(e.message ?: "Couldn't open that file")
                        else if (snack.showSnackbar("That file needs the ${wants.name} plugin", actionLabel = "Add it", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                            app.plugins.install(wants.id)
                            app.incoming.value = uri
                        }
                    }
                }
        }
    }

    // Screens only move on from themselves: the second tap of a double tap lands on a screen
    // that's already leaving (its animation is still running), and would otherwise open the
    // same thing twice, or go back two screens. The same goes for a save that finishes after
    // you've already left.
    fun NavBackStackEntry.go(route: String) { if (nav.currentBackStackEntry?.id == id) nav.navigate(route) }
    fun NavBackStackEntry.back() { if (nav.currentBackStackEntry?.id == id) nav.popBackStack() }
    fun NavBackStackEntry.member(gid: String, name: String) = go("member/$gid/${Uri.encode(name)}")
    // (an item's id is whatever the phone that made it called it)
    fun NavBackStackEntry.item(gid: String, obj: String) = go("item/$gid?obj=${Uri.encode(obj)}")
    // (decided once: finishing the walkthrough mustn't swap the first screen under the app)
    val first = remember { if (app.onboarded) "groups?start={start}" else "welcome" }

    val opt = { name: String -> navArgument(name) { type = NavType.StringType; nullable = true; defaultValue = null } }
    // Screens slide like cards: the new one comes in over the old, which drifts left a little.
    // A back swipe drags the top card off to the right with your finger (predictive back seeks
    // these same transitions), so it's quick and follows you instead of a shrinking snapshot.
    val slide = tween<IntOffset>(300, easing = FastOutSlowInEasing)
    NavHost(
        nav,
        startDestination = first,
        enterTransition = { slideInHorizontally(slide) { it } },
        exitTransition = { slideOutHorizontally(slide) { -it / 4 } + fadeOut(tween(300), targetAlpha = 0.6f) },
        popEnterTransition = { slideInHorizontally(slide) { -it / 4 } + fadeIn(tween(300), initialAlpha = 0.6f) },
        popExitTransition = { slideOutHorizontally(slide) { it } },
        // the back swipe: the same slide, following the finger (the library default shrinks
        // the page into a card, which looked like a slow screenshot)
        predictivePopEnterTransition = { slideInHorizontally(slide) { -it / 4 } + fadeIn(tween(300), initialAlpha = 0.6f) },
        predictivePopExitTransition = { slideOutHorizontally(slide) { it } },
    ) {
        composable("welcome", enterTransition = { fadeIn(tween(400)) }, exitTransition = { fadeOut(tween(300)) }) { e ->
            OnboardingScreen { start ->
                if (nav.currentBackStackEntry?.id != e.id) return@OnboardingScreen
                app.onboarded = true
                nav.navigate("groups?start=$start") { popUpTo("welcome") { inclusive = true } }
            }
        }
        composable("groups?start={start}", listOf(opt("start"))) { e ->
            GroupsScreen(
                start = e.arguments?.getString("start"),
                open = { e.go("group/$it") },
                openMember = { gid, name -> e.member(gid, name) },
                openSync = { e.go("sync") },
                openReceive = { e.go("receive") },
                openSource = { e.go("bring/$it") },
            )
        }
        composable("bring/{source}") { e ->
            val source = remember { app.plugins.groupSources().firstOrNull { it.id == e.arguments?.getString("source") } }
            if (source == null) LaunchedEffect(Unit) { e.back() }   // its plugin was removed since
            else OneColumn { BringScreen(source, back = { e.back() }, opened = { gid ->
                if (nav.currentBackStackEntry?.id == e.id) {
                    if (app.onboarded) nav.navigate("group/$gid") { popUpTo("bring/{source}") { inclusive = true } }
                    else {
                        // opened from another app before the first run was finished: this finishes it
                        app.onboarded = true
                        nav.navigate("groups") { popUpTo("welcome") { inclusive = true } }
                        nav.navigate("group/$gid")
                    }
                }
            }) }
        }
        composable("group/{gid}") { e ->
            val gid = e.arguments?.getString("gid")!!
            CompositionLocalProvider(LocalOpenMember provides { name -> e.member(gid, name) }) {
            GroupScreen(
                gid = gid,
                back = { e.back() },
                addExpense = { e.go("expense/$gid") },
                pay = { from, to, amount -> e.go("payment/$gid?from=${Uri.encode(from)}&to=${Uri.encode(to)}&amount=${amount ?: ""}") },
                openItem = { obj -> e.item(gid, obj) },
                openMember = { name -> e.member(gid, name) },
                openSync = { e.go("sync") },
                // deleted: all the way home, since screens further back may be this group's too
                left = { if (nav.currentBackStackEntry?.id == e.id) nav.popBackStack("groups?start={start}", inclusive = false) },
            )
            }
        }
        composable("member/{gid}/{name}") { e ->
            val gid = e.arguments?.getString("gid")!!
            val shown = e.arguments?.getString("name")!!
            // names on someone's ledger open the other person's; their own name does nothing
            CompositionLocalProvider(LocalOpenMember provides { name -> if (name != shown) e.member(gid, name) }) {
            OneColumn { MemberScreen(
                gid = gid,
                name = shown,
                back = { e.back() },
                openItem = { obj -> e.item(gid, obj) },
                pay = { from, to, amount -> e.go("payment/$gid?from=${Uri.encode(from)}&to=${Uri.encode(to)}&amount=${amount ?: ""}") },
            ) }
            }
        }
        composable("expense/{gid}?obj={obj}", listOf(opt("obj"))) { e ->
            OneColumn { ExpenseScreen(e.arguments?.getString("gid")!!, e.arguments?.getString("obj"), done = { e.back() }) }
        }
        composable("payment/{gid}?obj={obj}&from={from}&to={to}&amount={amount}", listOf(opt("obj"), opt("from"), opt("to"), opt("amount"))) { e ->
            val a = e.arguments!!
            OneColumn { PaymentScreen(a.getString("gid")!!, a.getString("obj"), a.getString("from"), a.getString("to"), a.getString("amount")?.toLongOrNull(), done = { e.back() }) }
        }
        composable("item/{gid}?obj={obj}", listOf(opt("obj"))) { e ->
            val gid = e.arguments?.getString("gid")!!
            CompositionLocalProvider(LocalOpenMember provides { name -> e.member(gid, name) }) {
            OneColumn { ItemScreen(
                gid = gid,
                obj = e.arguments?.getString("obj").orEmpty(),
                back = { e.back() },
                editExpense = { obj -> e.go("expense/$gid?obj=${Uri.encode(obj)}") },
                editPayment = { obj -> e.go("payment/$gid?obj=${Uri.encode(obj)}") },
            ) }
            }
        }
        composable("sync") { e -> OneColumn { SyncScreen(back = { e.back() }, openReceive = { e.go("receive") }) } }
        composable("receive") { e ->
            OneColumn { ReceiveScreen(back = { e.back() }, opened = { gid -> if (nav.currentBackStackEntry?.id == e.id) nav.navigate("group/$gid") { popUpTo("groups?start={start}") } }) }
        }
    }
}

fun importMessage(s: ImportSummary): String = when (s.received) {
    0u -> "${s.groupName}: already up to date with ${s.fromName}"
    1u -> "${s.groupName}: 1 new change from ${s.fromName}"
    else -> "${s.groupName}: ${s.received} new changes from ${s.fromName}"
}

/** Largest updates file taken in. */
private const val MaxUpdatesFile = 32 * 1024 * 1024

/** Why a file couldn't be read, in words for the person. */
private class Unreadable(why: String) : Exception(why)

/**
 * A file someone picked or shared, read no further than the limit: anything can be shared to
 * the app (a long video, say), and reading it whole first would run out of memory before it
 * could be turned away. A failure's message is fit to show: Android's own ("app.dac has no
 * access to content://…") says nothing to anyone.
 */
suspend fun readFile(ctx: Context, uri: Uri): Result<ByteArray> = withContext(Dispatchers.IO) {
    runCatching {
        val input = ctx.contentResolver.openInputStream(uri) ?: throw Unreadable("Couldn't open that file")
        input.use { s ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MaxUpdatesFile) throw Unreadable("That file is too big")
            }
            out.toByteArray()
        }
    }.recoverCatching { e ->
        Log.w("dac", "couldn't read $uri", e)
        throw when (e) {
            is Unreadable -> e
            is FileNotFoundException -> Unreadable("That file isn't there any more")
            else -> Unreadable("Couldn't read that file. Save it on this phone first, then open it from there.")
        }
    }
}

/** A file one of the plugins brings groups over from; null when it's none of theirs. */
private suspend fun fromAnotherApp(app: DacApp, name: String, bytes: ByteArray): WaitingFile? = withContext(Dispatchers.Default) {
    app.plugins.groupSources().firstOrNull { s -> runCatching { s.recognises(name, bytes) }.getOrDefault(false) }?.let { WaitingFile(it.id, name, bytes) }
}

/** A plugin that isn't on, but could read this file. */
private suspend fun pluginFor(app: DacApp, name: String, bytes: ByteArray): DacPlugin? = withContext(Dispatchers.Default) {
    val on = app.plugins.active().map { it.id }
    app.plugins.all.firstOrNull { p -> p.id !in on && p.unavailableReason(app) == null && p.groupSources.any { s -> runCatching { s.recognises(name, bytes) }.getOrDefault(false) } }
}

private suspend fun importBytes(repo: Repo, bytes: Result<ByteArray>): Result<ImportSummary> {
    val b = bytes.getOrElse { return Result.failure(it) }
    return repo.write { it.importUpdates(b) }
}

/** Opens the file picker for an updates file someone sent you, imports it. */
@Composable
fun rememberUpdatesImporter(onDone: (ImportSummary) -> Unit = {}): () -> Unit {
    val ctx = LocalContext.current
    val repo = rememberRepo()
    val snack = LocalSnackbar.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val bytes = readFile(ctx, uri)
            val app = ctx.applicationContext as DacApp
            // another app's file has its own screen, or the plugin that reads it is offered: this is
            // the only way in while that plugin is off, as the phone then doesn't offer Checksum for it
            if (bytes.getOrNull()?.let { b -> fileNameOf(ctx, uri).let { n -> fromAnotherApp(app, n, b) != null || pluginFor(app, n, b) != null } } == true) {
                app.incoming.value = uri
                return@launch
            }
            importBytes(repo, bytes)
                .onSuccess { s ->
                    haptics.confirm(); onDone(s)
                    // (not this screen's scope: opening the group closes it, and the message with it)
                    toastScope.launch { snack.showSnackbar(importMessage(s)) }
                }
                .onFailure { haptics.reject(); snack.showSnackbar(it.message ?: "Couldn't open that file") }
        }
    }
    return { launcher.launch(arrayOf("*/*")) }
}
