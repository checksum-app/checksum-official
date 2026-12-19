package app.dac

import app.dac.ui.CelebrateState
import app.dac.ui.Celebration
import app.dac.ui.BrandDock
import app.dac.ui.LocalBrandDock
import app.dac.ui.LocalCelebrate
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import app.dac.ui.CelebrateOverlay
import app.dac.ui.LaunchScreen
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import app.dac.ui.AppNav
import app.dac.ui.DacTheme
import app.dac.ui.LocalSnackbar
import app.dac.ui.LocalStatusIcons
import app.dac.ui.PhoneClock
import app.dac.ui.StatusIcons
import app.dac.ui.TroubleScreen
import app.dac.ui.faceFor
import app.dac.ui.rememberPalette
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // only a fresh launch carries a new file: after a rotation or a theme change the
        // activity is made again with the same intent, and from Recents with the old one
        val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromHistory) handle(intent)
        val app = application as DacApp
        // the clock the screens go by: right when the app comes up, then on every minute it's open
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    PhoneClock.read(this@MainActivity)
                    delay(60_000 - System.currentTimeMillis() % 60_000)
                }
            }
        }
        setContent {
            val look by app.look.collectAsState()
            val fontId by app.fonts.collectAsState()
            val palette = rememberPalette(look)
            val statusIcons = remember { StatusIcons() }
            // Status and navigation bar icons follow the theme, not the system setting; where a
            // screen's cover runs under the status bar, its icons follow the cover.
            val paleStatus = statusIcons.pale ?: palette.dark
            // (turning the phone, or the phone going dark or light, puts the system's own back)
            val phone = LocalConfiguration.current.let { it.orientation to it.uiMode }
            DisposableEffect(palette.dark, paleStatus, phone) {
                fun style(pale: Boolean) = if (pale) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style(paleStatus), navigationBarStyle = style(palette.dark))
                onDispose {}
            }
            DacTheme(palette, faceFor(fontId)) {
                CompositionLocalProvider(LocalSnackbar provides remember { SnackbarHostState() }, LocalStatusIcons provides statusIcons) {
                    // The launch animation plays once per cold start, over the app, which loads
                    // underneath; at the end the logo flies into the home header (the dock).
                    var launching by rememberSaveable { mutableStateOf(true) }
                    val dock = remember { BrandDock(handedOver = !launching) }
                    val celebrate = remember { CelebrateState() }
                    val trouble = app.trouble.collectAsState().value
                    if (trouble != null) TroubleScreen(trouble) { app.open().also { if (it) nearby(true) } }
                    else Box(Modifier.fillMaxSize()) {
                        CompositionLocalProvider(
                            LocalCelebrate provides { c: Celebration -> celebrate.show(c) },
                            LocalBrandDock provides dock,
                        ) { AppNav() }
                        // the success screen plays above every screen
                        CelebrateOverlay(celebrate)
                        if (launching) LaunchScreen(dock) { launching = false }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** A file another app opened or shared, passed on by [OpenActivity]: hand it to the UI to import. */
    private fun handle(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) intent.data?.let { (application as DacApp).incoming.value = it }
    }

    // Nearby sync runs while the app is on screen: beacon, discover, answer peers.
    override fun onStart() {
        super.onStart()
        nearby(true)
    }

    override fun onStop() {
        nearby(false)
        super.onStop()
    }

    private fun nearby(on: Boolean) {
        val app = application as DacApp
        if (app.trouble.value != null) return   // nothing to sync: the records aren't open
        if (on) app.sync.start() else app.sync.stop()
        app.cloud.foreground(on)
    }
}
