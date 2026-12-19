package app.dac.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.Icons
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.dac.DacApp
import app.dac.plugin.cut
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * First run: a short story about three friends that shows what the app does, then the optional
 * plugins, then your name and how you want to start. [done] gets "group", "solo", "join",
 * "skip", or "bring-" and the id of another app to bring a group over from (when a plugin for
 * one was picked); the home screen opens that flow straight away.
 */
@Composable
fun OnboardingScreen(done: (String) -> Unit) {
    var story by rememberSaveable { mutableStateOf(true) }
    var chapter by rememberSaveable { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize()) {
        AnimatedContent(story, transitionSpec = { fadeIn(tween(450)) togetherWith fadeOut(tween(300)) }, label = "onboarding") { s ->
            if (s) StoryIntro(chapter, { chapter = it }) { story = false }
            else SetUp(back = { story = true }, done = done)
        }
        // (a file can be opened with the app before any of this is finished, and what came of it is said here)
        DacSnackbarHost(LocalSnackbar.current, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(bottom = 88.dp))
    }
}

/** The two steps after the story: plugins to get, then your name. Back from the first returns to the story. */
@Composable
private fun SetUp(back: () -> Unit, done: (String) -> Unit) {
    val app = LocalContext.current.applicationContext as DacApp
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState { 2 }
    val last = pager.currentPage == 1
    BackHandler { if (pager.currentPage > 0) scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } else back() }

    // (clear of the bars and the keyboard, and of the camera when the phone's on its side)
    Column(Modifier.fillMaxSize().background(Page).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Back", style = MaterialTheme.typography.labelLarge, color = Muted,
                modifier = Modifier.clip(RoundedCornerShape(50)).bouncyClick { if (pager.currentPage > 0) scope.launch { pager.animateScrollToPage(0) } else back() }.padding(horizontal = 12.dp, vertical = 8.dp),
            )
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(!last, enter = fadeIn()) {
                Text(
                    "Skip", style = MaterialTheme.typography.labelLarge, color = Muted,
                    modifier = Modifier.clip(RoundedCornerShape(50)).bouncyClick { scope.launch { pager.animateScrollToPage(1) } }.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        HorizontalPager(pager, Modifier.weight(1f)) { i ->
            // each page drifts and fades with the swipe, a little slower than the finger
            val off = (pager.currentPage - i) + pager.currentPageOffsetFraction
            Box(
                Modifier.fillMaxSize().graphicsLayer { translationX = off * size.width * 0.35f; alpha = 1f - abs(off).coerceAtMost(1f) * 0.8f },
                contentAlignment = Alignment.TopCenter,
            ) {
                if (i == 0) PluginPicksPage()
                else StartPage(app.myName.collectAsState().value) { name, choice ->
                    app.setMyName(name); app.plugins.chosen = true; haptics.confirm(); done(choice)
                }
            }
        }
        if (!last) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = if (isShort()) 8.dp else 20.dp), verticalAlignment = Alignment.CenterVertically) {
                // dots: the current one stretches into a pill
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                    repeat(2) { d ->
                        val on = d == pager.currentPage
                        val w by animateDpAsState(if (on) 26.dp else 8.dp, spring(dampingRatio = 0.6f, stiffness = 500f), label = "dot")
                        val c by animateColorAsState(if (on) Brand else Faint.copy(alpha = 0.5f), label = "dotc")
                        Box(Modifier.size(width = w, height = 8.dp).clip(RoundedCornerShape(50)).background(c))
                    }
                }
                BigButton("Next", Modifier.width(140.dp)) { haptics.tap(); scope.launch { pager.animateScrollToPage(1) } }
            }
        }
    }
}

/** The last page: your name, then the ways in. */
@Composable
private fun StartPage(saved: String, go: (String, String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(saved) }   // (a look back at the plugins page keeps it)
    val focus = LocalFocusManager.current
    val ok = name.isNotBlank()
    SayThenAsk(side = 24.dp, gap = 14.dp, say = {
        Spacer(Modifier.height(8.dp))
        Text("What do friends\ncall you?", style = MaterialTheme.typography.displaySmall, color = Ink)
        OutlinedTextField(
            name, { name = it.cut(40) },
            placeholder = { Text("Your name") },
            singleLine = true,
            textStyle = MaterialTheme.typography.headlineSmall,
            colors = dacFieldColors(),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth(),
        )
        Text("Groups suggest this name; you can use another in any group.", style = MaterialTheme.typography.bodySmall, color = Muted)
    }) {
        Spacer(Modifier.height(6.dp))
        Eyebrow("How do you want to start?")
        ChoiceCard(Icons.Default.Add, "Start a group", "You and friends who have the app", ok, 0) { go(name, "group") }
        ChoiceCard(Icons.Default.Person, "Solo group", "Just you. Add people without the app and keep track for everyone", ok, 1) { go(name, "solo") }
        ChoiceCard(Icons.Default.MailOutline, "Join with an invite", "Someone sent you a QR code or a code", ok, 2) { go(name, "join") }
        rememberGroupSources().forEachIndexed { i, s ->
            ChoiceCard(s.icon, "Coming from ${s.from}", "Bring a group over, with its balances and history", ok, 3 + i) { go(name, "bring-${s.id}") }
        }
        Text(
            "Just look around",
            style = MaterialTheme.typography.labelLarge, color = Muted,
            modifier = Modifier.align(Alignment.CenterHorizontally).clip(RoundedCornerShape(50)).bouncyClick(enabled = ok) { go(name, "skip") }.padding(12.dp),
        )
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun ChoiceCard(icon: ImageVector, title: String, body: String, enabled: Boolean, index: Int, onClick: () -> Unit) {
    // the cards rise in one after another
    val shown = remember { androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(shown, enter = slideInVertically(spring(dampingRatio = 0.7f, stiffness = 300f)) { it / 2 } + fadeIn(tween(300, delayMillis = 80 * index))) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(Card)
                .border(1.dp, if (enabled) Line else Line.copy(alpha = 0.4f), RoundedCornerShape(22.dp))
                .bouncyClick(enabled = enabled, onClick = onClick)
                .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(BrandTint), contentAlignment = Alignment.Center) { Icon(icon, null, tint = Brand, modifier = Modifier.size(24.dp)) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = Ink)
                Text(body, style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            Text("›", style = MaterialTheme.typography.headlineSmall, color = Faint)
        }
    }
}
