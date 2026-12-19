package app.dac.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.dac.DacApp
import app.dac.plugin.DacPlugin
import app.dac.plugin.LocalPluginColors
import app.dac.plugin.PluginColors

/*
 * The plugin store: every feature beyond splitting is a plugin a person chooses. Shown once on
 * first run, and any time from Settings. "Get" switches it on and downloads what it needs;
 * "Remove" switches it off (its data stays, so getting it again picks up where it was).
 */

/** The app's colours, handed to a plugin's own bits of screen. */
@Composable
fun pluginColors() = PluginColors(
    brand = Brand, brandTint = BrandTint, ink = Ink, muted = Muted, faint = Faint,
    card = Card, cardAlt = CardAlt, line = Line, good = Owed, goodTint = OwedTint, warn = Warn,
    brandFill = BrandFill, onBrand = OnBrand,
)

/** Wraps a plugin's composable so it draws in the app's theme. */
@Composable
fun PluginTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPluginColors provides pluginColors(), content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginStoreSheet(close: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = close, sheetState = sheet, containerColor = Page) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Plugin store", style = MaterialTheme.typography.headlineSmall, color = Ink, modifier = Modifier.padding(horizontal = 4.dp))
            Text(
                "Add only what you'll use. Each one runs on your phone, and says so if anything leaves it.",
                style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.padding(horizontal = 4.dp),
            )
            PluginList(showSettings = true)
            StoreFootnote()
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** The plugins as store cards. [showSettings]: a got plugin shows its own settings under it. */
@Composable
fun PluginList(showSettings: Boolean) {
    val app = LocalContext.current.applicationContext as DacApp
    val on by app.plugins.on.collectAsState()
    val progress by app.plugins.progress.collectAsState()
    val notReady by app.plugins.notReady.collectAsState()
    PluginTheme {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            app.plugins.all.forEachIndexed { i, p ->
                PluginCard(p, i, p.id in on, progress[p.id], p.id in notReady, showSettings)
            }
        }
    }
}

@Composable
private fun StoreFootnote() {
    Text(
        "Plugins come inside the app, signed with it, and run entirely on this phone. " +
            "Getting one switches it on: no code is downloaded, and nothing is sent anywhere unless the plugin says so.",
        style = MaterialTheme.typography.labelSmall, color = Faint, modifier = Modifier.padding(horizontal = 4.dp),
    )
}

@Composable
private fun PluginCard(p: DacPlugin, index: Int, on: Boolean, working: String?, notReady: Boolean, showSettings: Boolean) {
    val app = LocalContext.current.applicationContext as DacApp
    val ctx = LocalContext.current
    val haptics = rememberHaptics()
    val unavailable = remember(p) { p.unavailableReason(ctx) }
    val status by produceState<String?>(null, p, on, working) {
        value = if (on && working == null && unavailable == null) runCatching { p.status(ctx) }.getOrNull() else null
    }
    // the cards rise in one after another
    val shown = remember { androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(shown, enter = slideInVertically(spring(dampingRatio = 0.75f, stiffness = 320f)) { it / 3 } + fadeIn(tween(280, delayMillis = 70 * index))) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(PanelCorner)).background(Card)
                .border(if (on) 1.5.dp else 1.dp, if (on) Brand.copy(alpha = 0.5f) else Line, RoundedCornerShape(PanelCorner))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(15.dp)).background(BrandTint), contentAlignment = Alignment.Center) {
                    p.icon?.let { Icon(it, null, tint = Brand, modifier = Modifier.size(26.dp)) }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = MaterialTheme.typography.titleMedium, color = Ink, fontWeight = FontWeight.Bold)
                    Text(
                        when {
                            unavailable != null -> unavailable
                            working != null -> working
                            on && notReady -> "Added · finishes downloading when you're online"
                            on -> "Added"
                            else -> p.download ?: "Nothing to download"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = when { unavailable != null -> Warn; on && !notReady -> Owed; else -> Muted },
                    )
                }
                Spacer(Modifier.width(10.dp))
                GetButton(on, working != null, enabled = unavailable == null) {
                    if (on) { haptics.tick(); app.plugins.setOn(p.id, false) } else { haptics.confirm(); app.plugins.install(p.id) }
                }
            }
            Text(p.summary, style = MaterialTheme.typography.bodyMedium, color = Ink)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                p.highlights.forEach { h ->
                    Row(verticalAlignment = Alignment.Top) {
                        Box(Modifier.padding(top = 7.dp).size(5.dp).clip(CircleShape).background(BrandFill))
                        Spacer(Modifier.width(10.dp))
                        Text(h, style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
            }
            AnimatedVisibility(showSettings && on && working == null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CardAlt).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
                    p.Settings()
                }
            }
        }
    }
}

/** Get → a spinner while it downloads → Added (tap to remove). */
@Composable
private fun GetButton(on: Boolean, working: Boolean, enabled: Boolean, onClick: () -> Unit) {
    AnimatedContent(
        when { working -> 1; on -> 2; else -> 0 },
        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
        label = "get",
    ) { st ->
        when (st) {
            1 -> Box(Modifier.size(width = 92.dp, height = 40.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), color = Brand, strokeWidth = 2.5.dp)
            }
            2 -> Box(
                Modifier.size(width = 92.dp, height = 40.dp).clip(RoundedCornerShape(50)).border(1.dp, Line, RoundedCornerShape(50))
                    .bouncyClick(onClick = onClick),
                contentAlignment = Alignment.Center,
            ) { Text("Remove", style = MaterialTheme.typography.labelLarge, color = Muted) }
            else -> Box(
                Modifier.size(width = 92.dp, height = 40.dp).clip(RoundedCornerShape(50)).background(if (enabled) BrandFill else Line)
                    .bouncyClick(enabled = enabled, onClick = onClick),
                contentAlignment = Alignment.Center,
            ) { Text("Get", style = MaterialTheme.typography.labelLarge, color = if (enabled) OnBrand else Muted, fontWeight = FontWeight.Bold) }
        }
    }
}

/** First run: the store as one page of the welcome, before your name. */
@Composable
fun PluginPicksPage() {
    SayThenAsk(side = 20.dp, gap = 12.dp, say = {
        Spacer(Modifier.height(4.dp))
        Text("Add what\nyou'll use.", style = MaterialTheme.typography.displaySmall, color = Ink)
        Text(
            "Optional extras. Get them now or later from Settings, in the plugin store.",
            style = MaterialTheme.typography.bodyLarge, color = Muted,
        )
    }) {
        PluginList(showSettings = false)
        StoreFootnote()
        Spacer(Modifier.height(12.dp))
    }
}
