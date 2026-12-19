package app.dac.splitwise

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import app.dac.plugin.DacPlugin
import app.dac.plugin.GroupFile
import app.dac.plugin.GroupSource
import app.dac.plugin.SourceStep

/**
 * Splitwise import: brings a group over from the spreadsheet Splitwise exports, with its
 * expenses, payments and balances. The file is read on this phone; nothing is sent anywhere.
 */
object SplitwisePlugin : DacPlugin {
    override val id = "splitwise"
    override val name = "Splitwise import"
    override val summary = "Bring a group over from Splitwise, using the spreadsheet it exports. The file is read on this phone and goes nowhere else."
    override val version = 1
    override val icon: ImageVector get() = ImportIcon
    override val highlights = listOf(
        "Every expense and payment, on the day it happened",
        "See the balances, checked against Splitwise's own, before anything is added",
        "Friends who join later pick up their own history",
        "Each currency becomes its own group",
    )

    override suspend fun status(context: Context): String =
        "Start from New group or from Settings, or share the file from Splitwise straight to Checksum."

    override val groupSources: List<GroupSource> = listOf(SplitwiseExport)

    /** Other apps offer Checksum for spreadsheets only while this is on. */
    override fun switched(context: Context, on: Boolean) {
        val want = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val alias = ComponentName(context.packageName, "app.dac.splitwise.OpenExport")
        val pm = context.packageManager
        val now = pm.getComponentEnabledSetting(alias)
        // (untouched, it's as the manifest has it: off)
        if (now == want || !on && now == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) return
        pm.setComponentEnabledSetting(alias, want, PackageManager.DONT_KILL_APP)
    }
}

private object SplitwiseExport : GroupSource {
    override val id = "splitwise"
    override val from = "Splitwise"
    override val icon: ImageVector get() = ImportIcon
    override val steps = listOf(
        SourceStep(
            "Open the group in Splitwise",
            "In the app, swipe the row of buttons to its end and tap Export. On splitwise.com, tap the group's settings icon, then Export as spreadsheet.",
        ),
        SourceStep("Share it to Checksum, or save it", "If it offers to share the file, pick Checksum. Otherwise save it to this phone and choose it below."),
        SourceStep("Check it, then bring it over", "You see the balances first. Nothing is added until you say so, and nothing changes in Splitwise."),
    )

    // any spreadsheet is worth a try: one that isn't Splitwise's is turned away saying so
    override fun recognises(name: String, bytes: ByteArray): Boolean =
        name.substringAfterLast('.', "").lowercase() in setOf("csv", "xls", "xlsx") || isSplitwise(bytes)

    override fun read(name: String, bytes: ByteArray): GroupFile = readSplitwise(name, bytes)
}

/** An arrow going into a box. */
private val ImportIcon: ImageVector by lazy {
    ImageVector.Builder("Import", 24.dp, 24.dp, 24f, 24f).addPath(
        addPathNodes("M21,3.01H3c-1.1,0 -2,0.9 -2,2V9h2V4.99h18v14.03H3V15H1v4.01c0,1.1 0.9,1.98 2,1.98h18c1.1,0 2,-0.88 2,-1.98v-14C23,3.9 22.1,3.01 21,3.01zM11,16l4,-4l-4,-4v3H1v2h10V16z"),
        fill = SolidColor(Color.Black),
    ).build()
}
