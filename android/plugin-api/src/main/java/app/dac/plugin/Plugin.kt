package app.dac.plugin

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/*
 * The plugin contract.
 *
 * A plugin adds a feature without the app knowing how it works, and without the plugin
 * knowing how the app works. Everything crosses this boundary as plain data: a plugin never
 * touches the ledger, the sync layer or the app's screens. It fills "hooks" the app offers
 * (ways to start an expense, to pay, to bring a group over), and the app decides what to do
 * with what comes back: a receipt scan proposes an expense, the person checks it and saves it
 * like any other.
 *
 * Plugins are compiled in as their own Gradle modules, and each person picks the ones they want
 * from the plugin store (first run, and Settings). "Getting" one switches it on and fetches what
 * it needs to work offline (models, through Google Play services); no code ever arrives from
 * outside the APK, which is what keeps a money app safe and within store rules.
 */

/** A plugin: who it is, whether it can run here, and the hooks it fills. */
interface DacPlugin {
    /** Stable id: the key its on/off setting is stored under. Never change it once shipped. */
    val id: String
    val name: String
    /** One line for Settings: what it does, and anything a person should know (e.g. what leaves the phone). */
    val summary: String
    val version: Int
    /** Whether it's on for someone who never touched the switch. */
    val onByDefault: Boolean get() = false

    /** The store's picture of it. */
    val icon: ImageVector? get() = null
    /** A few short lines for the store: what it does for you. */
    val highlights: List<String> get() = emptyList()
    /** What getting it downloads, e.g. "About 4 MB of on-device models". Null when nothing. */
    val download: String? get() = null

    /**
     * Gets it ready now, while the person waits in the store: fetches what it needs and says
     * how it's going through [progress]. True when it's ready; false when it couldn't (offline),
     * and it stays on, to finish in the background later. Default: [prepare], then ready.
     */
    suspend fun install(context: Context, progress: (String) -> Unit): Boolean { prepare(context); return true }

    /** Its own settings, shown under it in the store once it's on. */
    @Composable
    fun Settings() {}

    /** Null if it can run on this phone; otherwise a short reason shown in Settings ("Needs Google Play services"). */
    fun unavailableReason(context: Context): String? = null

    /** A live status line for Settings, e.g. which engine it will use here. Null for none. */
    suspend fun status(context: Context): String? = null

    /**
     * Called when the plugin is on at launch, or just switched on: a chance to get ready in the
     * background (e.g. ask Play services to fetch a model while there's a connection), so the
     * feature works later offline. Must return quickly and never fail.
     */
    fun prepare(context: Context) {}

    /**
     * Called whenever the plugin goes on or off, and at every launch with how it stands: for
     * what it keeps switched on outside the app's own screens (say, being offered for a kind of
     * file in other apps). Must return quickly; calling it again changes nothing.
     */
    fun switched(context: Context, on: Boolean) {}

    /** Ways this plugin can start an expense. */
    val expenseSources: List<ExpenseSource> get() = emptyList()

    /** Ways this plugin can make or take a payment between two people. */
    val paymentActions: List<PaymentAction> get() = emptyList()

    /** Places outside the phone where a group's encrypted updates can be kept, so phones far apart stay in sync. */
    val syncCarriers: List<SyncCarrier> get() = emptyList()

    /** Other apps this plugin can bring a group over from. */
    val groupSources: List<GroupSource> get() = emptyList()
}

/**
 * The app's colours, for a plugin's own bits of screen to match (the theme is the person's
 * choice, so a plugin never hard-codes one).
 */
data class PluginColors(
    val brand: Color, val brandTint: Color, val ink: Color, val muted: Color, val faint: Color,
    val card: Color, val cardAlt: Color, val line: Color, val good: Color, val goodTint: Color, val warn: Color,
    /** Behind a button's words, which are [onBrand]: [brand] is for text, and too pale for that on a dark theme. */
    val brandFill: Color = brand, val onBrand: Color = Color.White,
)

val LocalPluginColors = staticCompositionLocalOf {
    PluginColors(
        Color(0xFF0B8A5A), Color(0xFFE3F4EC), Color(0xFF0E1A33), Color(0xFF5B6578), Color(0xFF8A93A6),
        Color.White, Color(0xFFF5F7F9), Color(0xFFE3E7ED), Color(0xFF0B8A5A), Color(0xFFE3F4EC), Color(0xFFB7791F),
    )
}

/** A payment the person is recording: who pays whom, how much, and who's holding the phone. */
data class PaymentRequest(
    val from: String,
    val to: String,
    /** The person using this phone, by their name in the group. */
    val me: String,
    /** In minor units; null while not typed yet. */
    val amount: Long?,
    /** ISO 4217 code of the group. */
    val currency: String,
    val groupName: String,
    /** The group on this phone: people in different groups can share a name. */
    val groupId: String = "",
    /** Where [to] says they can be paid, if they let the group have it (see [PaymentAction.shared]). */
    val sharedId: String? = null,
)

/**
 * A way to actually move the money a payment records (a UPI app, say). It draws its own panel
 * on the payment screen; when the money has moved, [Panel]'s onPaid records the payment with
 * the note given ("UPI"). Recording is the app's: the plugin never writes.
 */
interface PaymentAction {
    val id: String

    /** Whether the person using this phone can send this payment from here: recording it then comes second. */
    fun pays(request: PaymentRequest): Boolean = false

    /**
     * What the button for being paid says, beside what someone owes in a group kept in [currency]
     * ("Show QR code"): it opens the payment screen with [Panel] on it. Null when there isn't one.
     */
    fun receiveLabel(currency: String): String? = null

    /** The currency (ISO 4217) this pays in, when people can let their groups have an ID to be paid at. */
    val sharesIn: String? get() = null

    /**
     * The ID the person using this phone lets their groups have, now and whenever it changes; null
     * while they don't. The app passes it to the groups kept in [sharesIn], signed as theirs, and
     * takes it back when it's gone or the plugin is off.
     */
    fun shared(context: Context): Flow<String?> = flowOf(null)

    @Composable
    fun Panel(request: PaymentRequest, onPaid: (note: String) -> Unit)
}

/**
 * A way to start an expense other than typing it: scanning a receipt, reading a payment
 * message. The app shows it as an action on the Add expense screen.
 */
interface ExpenseSource {
    val id: String
    /** The action's label, e.g. "Scan receipt". */
    val label: String
    val icon: ImageVector

    /**
     * Sets the source up inside the calling screen (activity results, coroutines) and returns
     * the function that starts it. Progress and the outcome arrive through [onState]; the
     * calling screen owns every decision about what to do with a [SourceState.Done] draft.
     * [currency] is the group's currency code, so a source can notice a receipt in another one.
     */
    @Composable
    fun rememberLauncher(currency: String, onState: (SourceState) -> Unit): () -> Unit
}

/** Where a source is: still working, finished with a proposal, or stopped. */
sealed interface SourceState {
    /**
     * Working on it; [message] says what ("Reading the receipt…"). Optionally: how far along
     * ([progress], 0..1), the picture being worked on ([image], a file path), the places on it
     * being looked at ([marks], as fractions of the picture, in the order they're worked through)
     * and how many of those are done ([done]).
     */
    data class Working(
        val message: String,
        val progress: Float? = null,
        val image: String? = null,
        val marks: List<androidx.compose.ui.geometry.Rect> = emptyList(),
        val done: Int = 0,
    ) : SourceState
    /**
     * A proposed expense for the person to check. [reveal]: whether the app plays its reveal
     * animation as the details fill in (the source's own setting); false fills them in plainly.
     */
    data class Done(val draft: ExpenseDraft, val reveal: Boolean = true) : SourceState
    /** The person backed out. */
    data object Cancelled : SourceState
    /** It couldn't; [message] is for the person. */
    data class Failed(val message: String) : SourceState
}

/**
 * A proposed expense, in the app's units (integer minor units: paise, cents). Plain data, so
 * any source can make one and the app can check it before anything is saved.
 *
 * The lines plus [tax] minus [discount] are what was charged; [total] is what the source
 * read as the total, kept separately so the app can show a mismatch rather than hide it.
 */
data class ExpenseDraft(
    /** What it was, e.g. the shop's name. */
    val title: String?,
    /** ISO date (yyyy-MM-dd) it happened, if the source found one. */
    val date: String?,
    /** ISO 4217 code if the source could tell, e.g. "INR". */
    val currency: String?,
    val lines: List<DraftLine>,
    /** Tax and charges on top of the lines (GST, VAT, service charge, round-off up). */
    val tax: Long,
    /** Taken off the lines (discounts, round-off down). */
    val discount: Long,
    /** The total as printed, if found. */
    val total: Long?,
    /** 0..1: how sure the source is about the whole thing. */
    val confidence: Float,
    /** Things for the person to check, in plain words. */
    val notes: List<String>,
    /** Which engine produced it, for the person ("on-device text recognition"). */
    val engine: String,
    /**
     * The photos it was read from, as files in the app's cache (JPEG, one per page), so the app
     * can keep them with the expense. Empty when there's no picture.
     */
    val images: List<String> = emptyList(),
    /**
     * Part of [total] the source couldn't put on any line it read, given its own line (so the
     * expense comes to what the bill says). 0 when every line was read.
     */
    val unread: Long = 0,
    /**
     * Part of [discount] no line of the bill says, worked out from its sums (the items come to
     * more than its own subtotal), when a misread price could explain it too: worth a look. 0 when
     * the bill prints what it takes off, or its sums leave no doubt.
     */
    val assumed: Long = 0,
) {
    /** What the lines and charges add up to. */
    val computed: Long get() = lines.sumOf { it.amount } + tax - discount
}

/** One line of a draft: a thing bought and what it cost in all (quantity × price). */
data class DraftLine(
    val label: String,
    val amount: Long,
    val quantity: Int = 1,
    /** 0..1: how sure the source is about this line. */
    val confidence: Float = 1f,
)

/**
 * Somewhere a group's updates file can be kept so its phones stay in sync from anywhere: one
 * shared file in the person's own cloud storage, say. A carrier only keeps and fetches bytes.
 * They are encrypted with the group's key before it sees them, and reading, checking and
 * merging them is all the app's: the carrier can't read a group, let alone change one.
 *
 * A "link" is the carrier's own handle for one file (opaque to the app), which the app keeps
 * per group. Links last across restarts until [release]d.
 */
interface SyncCarrier {
    val id: String
    /** What the person calls it, e.g. "Cloud file". */
    val label: String
    /** The extension a new file gets, e.g. "checksum". */
    val extension: String get() = "checksum"

    /**
     * Sets up the file pickers inside the calling screen and returns the function that opens
     * one: `create` true makes a new file called `name`, false picks an existing one. The
     * new link arrives through [onLinked]; null when the person backed out.
     */
    @Composable
    fun rememberLinker(onLinked: (link: String?) -> Unit): (create: Boolean, name: String) -> Unit

    /**
     * The file's bytes (empty for a new file). Throws, with a message fit for the person, when
     * it can't, or when the file is far too big to be a group's (it may hold anything).
     */
    suspend fun read(context: Context, link: String): ByteArray

    /**
     * A cheap stamp of the file's current version (say, last modified + size), read without
     * fetching the file, so the app can check often and only read when it changed. Null when
     * the carrier can't tell; the app then reads on a slower clock.
     */
    suspend fun version(context: Context, link: String): String? = null

    /** Replaces the file's bytes. Throws, with a message fit for the person, when it can't. */
    suspend fun write(context: Context, link: String, bytes: ByteArray)

    /** The file's name and where it lives ("Goa trip.checksum", "Drive"), as far as known. May block: call off the main thread. */
    fun describe(context: Context, link: String): LinkInfo

    /** Opens the app the file lives in, so the person can share it. False when there's none to open. */
    fun openForSharing(context: Context, link: String): Boolean

    /** Forgets a link, giving back the access the phone was keeping to it. */
    fun release(context: Context, link: String)

    /** Whether the person lets it sync while the app is closed (the plugin's own setting). */
    fun background(context: Context): Boolean = true
}

/** A linked file, for showing: its name and the app or service holding it. Either may be unknown. */
data class LinkInfo(val name: String?, val place: String?)

/**
 * Another app a group can be brought over from, by a file that app makes. The plugin only
 * reads the file and says what's in it. Showing it to the person, checking that it adds up and
 * making the group are the app's, so nothing is added that they haven't seen.
 */
interface GroupSource {
    val id: String
    /** The other app, as people know it. */
    val from: String
    val icon: ImageVector
    /** How to get the file out of it, shown before one is picked. */
    val steps: List<SourceStep>

    /** Whether a file opened with the app, or shared to it, is worth [read]ing. Called off the main thread. */
    fun recognises(name: String, bytes: ByteArray): Boolean

    /**
     * Reads the file called [name]. Throws, with a message fit for the person, when it can't.
     * Called off the main thread.
     */
    fun read(name: String, bytes: ByteArray): GroupFile
}

/** One step of getting the file: what to do, and how. */
data class SourceStep(val title: String, val body: String)

/** What a file holds. Anything it couldn't make sense of is in [leftOut], never dropped in silence. */
data class GroupFile(
    /** What to call the group, if the file says. */
    val name: String?,
    /** One for each currency, the main one (which lists everybody) first. At least one. */
    val groups: List<GroupDraft>,
    val leftOut: List<LeftOut> = emptyList(),
    /** Things for the person to know about the file, in plain words. */
    val notes: List<String> = emptyList(),
) {
    companion object {
        // the most a group takes; the app refuses a draft past any of these
        const val MAX_ITEMS = 20_000
        const val MAX_PEOPLE = 200
        /** In characters (code points), like [MAX_NOTE]. */
        const val MAX_NAME = 40
        const val MAX_NOTE = 200
        /** In minor units, for one item. */
        const val MAX_AMOUNT = 1_000_000_000_000L
    }
}

/** A proposed group, in one currency. */
data class GroupDraft(
    /** ISO 4217 code. */
    val currency: String,
    /** No two alike, capitals aside. */
    val people: List<String>,
    /** Oldest first. */
    val items: List<DraftItem>,
    /** What the other app says each person is owed (or owes, negative), for comparing. Null if the file doesn't say. */
    val balances: Map<String, Long>? = null,
    /** Things for the person to know about this group, in plain words. */
    val notes: List<String> = emptyList(),
)

/** An expense, or ([payment]) money handed from the one person in [paidBy] to the one in [owedBy]. Both sides add up to the same. */
data class DraftItem(
    val note: String?,
    /** ISO date (yyyy-MM-dd), from 2000 to today; null when there's none to use. */
    val day: String?,
    val payment: Boolean,
    val paidBy: List<DraftShare>,
    val owedBy: List<DraftShare>,
)

/** One person's part, in minor units; always more than zero. */
data class DraftShare(val name: String, val amount: Long)

/** Something in the file that couldn't be read: [where] ("Row 12"), [what] it seems to be, and [why] ("its cost can't be read"). */
data class LeftOut(val where: String, val what: String, val why: String)
