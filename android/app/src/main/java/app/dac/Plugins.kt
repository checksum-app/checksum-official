package app.dac

import android.content.Context
import app.dac.plugin.DacPlugin
import app.dac.plugin.ExpenseSource
import app.dac.plugin.GroupSource
import app.dac.plugin.PaymentAction
import app.dac.receipts.ReceiptsPlugin
import app.dac.cloud.CloudPlugin
import app.dac.plugin.SyncCarrier
import app.dac.splitwise.SplitwisePlugin
import app.dac.upi.UpiPlugin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The plugin store: the plugins this build carries, which ones this person has got, and
 * getting one ready.
 *
 * Adding a plugin is: a Gradle module implementing [DacPlugin], one line in [all], and a
 * dependency in app/build.gradle.kts. The app only ever talks to a plugin through the
 * hooks in app.dac.plugin; a plugin that isn't got contributes nothing at all.
 *
 * Why not download plugins? Code fetched at run time can't be reviewed or signed with the app,
 * and the Play Store forbids it; for an app that holds people's money records, every line that
 * runs ships inside the APK. "Getting" a plugin switches it on and downloads the models and data
 * it needs, which is where the size is.
 */
class Plugins(private val context: Context) {
    val all: List<DacPlugin> = listOf(ReceiptsPlugin, UpiPlugin, CloudPlugin, SplitwisePlugin)

    private val prefs = context.getSharedPreferences("plugins", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        // someone who used the app before the store had the receipt scanner on without choosing
        // it: they keep it
        val prev = context.getSharedPreferences("prefs", Context.MODE_PRIVATE).getBoolean("onboarded", false)
        if (prev && !prefs.contains("chosen")) {
            prefs.edit().apply { if (!prefs.contains(ReceiptsPlugin.id)) putBoolean(ReceiptsPlugin.id, true) }.putBoolean("chosen", true).apply()
        }
    }

    private val _on = MutableStateFlow(all.filter { prefs.getBoolean(it.id, it.onByDefault) }.map { it.id }.toSet())
    /** Ids of the plugins switched on (whether or not they can run here). */
    val on: StateFlow<Set<String>> = _on

    private val _progress = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Plugins being got right now, and what each is doing ("Downloading text recognition…"). */
    val progress: StateFlow<Map<String, String>> = _progress

    private val _notReady = MutableStateFlow<Set<String>>(emptySet())
    /** Got, but their download didn't finish (offline): it carries on in the background. */
    val notReady: StateFlow<Set<String>> = _notReady

    /** Whether this person has been shown the store yet (first run). */
    var chosen: Boolean
        get() = prefs.getBoolean("chosen", false)
        set(v) { prefs.edit().putBoolean("chosen", v).apply() }

    init {
        // let the active ones get ready (fetch models while there's a connection)
        active().forEach { p -> runCatching { p.prepare(context) } }
        all.forEach { tell(it) }
    }

    fun setOn(id: String, value: Boolean) {
        prefs.edit().putBoolean(id, value).apply()
        _on.value = if (value) _on.value + id else _on.value - id
        if (!value) _notReady.update { it - id }
        all.firstOrNull { it.id == id }?.let { tell(it) }
    }

    private fun tell(p: DacPlugin) { runCatching { p.switched(context, p.id in _on.value) } }

    /** Gets [id]: switches it on now and downloads what it needs, reporting through [progress]. */
    fun install(id: String) {
        val p = all.firstOrNull { it.id == id } ?: return
        if (p.unavailableReason(context) != null) return
        setOn(id, true)
        // (switched off and on again meanwhile: the download under way is the one it needs)
        if (id in _progress.value) return
        _progress.update { it + (id to "Getting ready…") }
        scope.launch {
            val ok = runCatching { p.install(context) { msg -> _progress.update { m -> if (id in m) m + (id to msg) else m } } }.getOrDefault(false)
            _notReady.update { if (ok || id !in _on.value) it - id else it + id }
            _progress.update { it - id }
        }
    }

    /** On, and able to run on this phone. */
    fun active(ids: Set<String> = _on.value): List<DacPlugin> =
        all.filter { it.id in ids && it.unavailableReason(context) == null }

    /** Every way to start an expense the active plugins offer. */
    fun expenseSources(ids: Set<String> = _on.value): List<ExpenseSource> = active(ids).flatMap { it.expenseSources }

    /** Every way to make or take a payment the active plugins offer. */
    fun paymentActions(ids: Set<String> = _on.value): List<PaymentAction> = active(ids).flatMap { it.paymentActions }

    /** Every place outside the phone the active plugins can keep a group's updates. */
    fun syncCarriers(ids: Set<String> = _on.value): List<SyncCarrier> = active(ids).flatMap { it.syncCarriers }

    /** Every app the active plugins can bring a group over from. */
    fun groupSources(ids: Set<String> = _on.value): List<GroupSource> = active(ids).flatMap { it.groupSources }
}
