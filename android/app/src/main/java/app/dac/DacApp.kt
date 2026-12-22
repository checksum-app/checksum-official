package app.dac

import android.app.Application
import android.util.Log
import androidx.work.Configuration
import app.dac.sync.CloudSync
import app.dac.sync.SyncManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import app.dac.ui.Faces
import app.dac.ui.Look
import app.dac.ui.Looks
import app.dac.ui.faceFor
import app.dac.ui.lookForTheme
import app.dac.ui.troubleFor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.dac.DacException
import uniffi.dac.Ledger
import java.io.File

class DacApp : Application(), Configuration.Provider {
    /**
     * The background rounds' own bookkeeping, started when there are first any to run. It keeps
     * a small database, and left to itself takes the whole app down when that can't be opened,
     * as with the phone's storage full. Without it the groups still sync while the app is open.
     */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setInitializationExceptionHandler { Log.e("dac", "no background sync", it) }.build()

    /**
     * Why the records can't be opened, in words for the person; null when they're open. Until
     * then there's no [repo], [sync] or [cloud], and this is all the app shows.
     */
    val trouble = MutableStateFlow<String?>(null)

    lateinit var repo: Repo
        private set
    lateinit var sync: SyncManager
        private set
    /** Sync over the internet through a shared cloud file, when a cloud plugin is on. */
    lateinit var cloud: CloudSync
        private set

    /** An updates file opened from another app, waiting to be imported by the UI. */
    val incoming = MutableStateFlow<android.net.Uri?>(null)

    /** Theme colour, accent, paper, balance card and folders; remembered across launches. */
    val look = MutableStateFlow(Looks.first().look)

    fun setLook(v: Look) {
        look.value = v
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putString("look", v.save()).apply()
    }

    /** Default currency for new groups (ISO code). */
    val currency = MutableStateFlow("INR")

    fun setCurrency(code: String) {
        currency.value = code
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putString("currency", code).apply()
    }

    /** Per-group "simplify debts" view (local to this phone; never changes the ledger). */
    fun simplified(gid: String) = getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("simplify-$gid", false)

    fun setSimplified(gid: String, on: Boolean) {
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("simplify-$gid", on).apply()
        repo.changed(push = false)
    }

    /** What friends call you: pre-filled wherever a group asks for your name. */
    val myName = MutableStateFlow("")

    fun setMyName(name: String) {
        myName.value = name.trim()
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putString("myName", name.trim()).apply()
    }

    /** Chat bubble size (0 small, 1 medium, 2 large) and list row size (0 compact, 1 comfortable, 2 roomy). */
    val chatSize = MutableStateFlow(1)
    val listSize = MutableStateFlow(1)

    fun setChatSize(v: Int) {
        chatSize.value = v
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putInt("chatSize", v).apply()
    }

    fun setListSize(v: Int) {
        listSize.value = v
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putInt("listSize", v).apply()
    }

    /** Last activity view picked in a group: chat (true) or list (false). */
    val chatView = MutableStateFlow(false)

    fun setChatView(v: Boolean) {
        chatView.value = v
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("chatView", v).apply()
    }

    /** A group card has been swiped once, so the home screen can stop explaining how. */
    val swipedGroups = MutableStateFlow(false)

    fun setSwipedGroups() {
        if (swipedGroups.value) return
        swipedGroups.value = true
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("swipedGroups", true).apply()
    }

    /** Taps and confirmations felt as vibration; the phone's own touch-feedback setting still applies. */
    lateinit var haptics: HapticManager
        private set
    val hapticsOn = MutableStateFlow(true)

    fun setHapticsOn(v: Boolean) {
        hapticsOn.value = v
        haptics.isEnabled = v
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("haptics", v).apply()
    }

    /** The few sounds (saves, payments, syncs, errors, deletes, launch); silent mode still wins. */
    lateinit var sounds: SoundManager
        private set
    val soundsOn = MutableStateFlow(true)

    fun setSoundsOn(v: Boolean) {
        soundsOn.value = v
        sounds.isEnabled = v
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("sounds", v).apply()
    }

    /** The balance cards' foil: catching the light, sparkling on the corner and turning with the phone. */
    val foilOn = MutableStateFlow(true)

    fun setFoilOn(v: Boolean) {
        foilOn.value = v
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("foil", v).apply()
    }

    /**
     * Bill photos kept with expenses go to the rest of the group (nearby sync and the cloud
     * file, encrypted for the group). Off: they stay on this phone, and none are taken in.
     */
    val sharePhotos = MutableStateFlow(true)

    fun setSharePhotos(v: Boolean) {
        sharePhotos.value = v
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("sharePhotos", v).apply()
        if (v) repo.changed(push = true)   // pass on what's here now
    }

    /** Phase 2 features, each a plugin that can be switched off (Settings → Plugins). */
    val plugins: Plugins by lazy { Plugins(this) }

    /** First-run walkthrough seen. */
    var onboarded: Boolean
        get() = getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("onboarded", false)
        set(v) { getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("onboarded", v).apply() }

    /** Typeface id (see Faces). */
    val fonts = MutableStateFlow(Faces.first().id)

    fun setFonts(id: String) {
        fonts.value = id
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putString("fonts", id).apply()
    }

    override fun onCreate() {
        super.onCreate()
        val prefs = getSharedPreferences("prefs", MODE_PRIVATE)
        // ("theme": one of the fixed themes that came before looks)
        look.value = prefs.getString("look", null)?.let { Look.read(it) } ?: lookForTheme(prefs.getString("theme", null))
        fonts.value = faceFor(prefs.getString("fonts", null) ?: "").id
        currency.value = prefs.getString("currency", "INR") ?: "INR"
        myName.value = prefs.getString("myName", "") ?: ""
        chatSize.value = prefs.getInt("chatSize", 1)
        listSize.value = prefs.getInt("listSize", 1)
        chatView.value = prefs.getBoolean("chatView", false)
        swipedGroups.value = prefs.getBoolean("swipedGroups", false)
        foilOn.value = prefs.getBoolean("foil", true)
        sharePhotos.value = prefs.getBoolean("sharePhotos", true)
        hapticsOn.value = prefs.getBoolean("haptics", true)
        haptics = HapticManager(this).apply { isEnabled = hapticsOn.value }
        soundsOn.value = prefs.getBoolean("sounds", true)
        sounds = SoundManager(this).apply { isEnabled = soundsOn.value }
        open()
        plugins   // created now so active plugins can start getting ready in the background
    }

    /** Opens the records: at launch, and again when the person asks, after [trouble]. */
    fun open(): Boolean {
        val ledger = try {
            Ledger.open(File(filesDir, "dac.db").path)
        } catch (e: DacException) {
            Log.e("dac", "couldn't open the records", e)
            trouble.value = troubleFor((e as? DacException.Storage)?.msg.orEmpty())
            return false
        }
        repo = Repo(ledger)
        sync = SyncManager(this, repo)
        cloud = CloudSync(this, repo)
        keepPayIds()
        trouble.value = null
        return true
    }

    /**
     * Gives the groups the payment ID this person chose to share, and takes it back when they stop
     * or remove the plugin. Looked at again on every change: a group just made or joined gets it too.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun keepPayIds() {
        val (repo, plugins) = repo to plugins
        scope.launch {
            plugins.on
                .flatMapLatest { on ->
                    val a = plugins.paymentActions(on).firstOrNull { it.sharesIn != null }
                    a?.shared(this@DacApp)?.map { it.orEmpty() to a.sharesIn.orEmpty() } ?: flowOf("" to "")
                }
                .combine(repo.version) { mine, _ -> mine }
                .collectLatest { (id, currency) ->
                    val changed = repo.readOrNull { it.sharePayId(id, currency) } ?: 0u
                    if (changed > 0u) repo.changed(push = true)
                }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}

/**
 * All ledger access goes through here: calls run off the main thread, and every
 * change bumps [version] so screens reload. Changes that added entries (a local
 * write, or new entries from a sync) also bump [pushes], which sends them on to
 * nearby phones.
 */
class Repo(val ledger: Ledger) {
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version
    private val _pushes = MutableStateFlow(0)
    val pushes: StateFlow<Int> = _pushes

    fun changed(push: Boolean = true) {
        _version.update { it + 1 } // called from IO threads too, so update atomically
        if (push) _pushes.update { it + 1 }
    }

    suspend fun <T> read(block: (Ledger) -> T): T = withContext(Dispatchers.IO) { block(ledger) }

    /**
     * [read], or null if it can't be read. A read that was called off stays called off, rather than
     * coming back as null: with two changes close together, a screen's older read would otherwise
     * finish last and blank out what the newer one had just shown.
     */
    suspend fun <T : Any> readOrNull(block: (Ledger) -> T): T? = try {
        read(block)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("dac", "a read failed", e)
        null
    }

    /**
     * Runs a write; what goes wrong becomes a failure whose message is fit to show the user. That's
     * nearly always the ledger saying no, but anything else mustn't take the app down either.
     */
    suspend fun <T> write(block: (Ledger) -> T): Result<T> = withContext(Dispatchers.IO) {
        try {
            val r = block(ledger)
            changed()
            Result.success(r)
        } catch (e: DacException) {
            Result.failure(Exception(e.userMessage()))
        } catch (e: Exception) {
            Log.e("dac", "a write failed", e)
            Result.failure(Exception("Something went wrong, so that wasn't saved"))
        }
    }
}

/** UniFFI renders the message as "msg=..."; show people just the sentence. */
fun DacException.userMessage(): String = when (this) {
    is DacException.Invalid -> msg
    is DacException.NotAllowed -> msg
    // (SQLite's own words, which are about "the database")
    is DacException.Storage -> if ("full" in msg || "I/O" in msg) "Couldn't save. This phone's storage may be full" else "Couldn't save: $msg"
    is DacException.Sync -> msg
}
