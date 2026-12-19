package app.dac.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where Checksum's source code is published, as the GPL asks the app to say. */
const val SOURCE_URL = "https://github.com/Anshveer-Singh/checksum-official"

/**
 * The licence files the build copies into assets/licences/ (see LicenceAssetsTask). [flow]: the
 * file is wrapped for a terminal, so its paragraphs are joined up to wrap on the phone instead.
 */
private enum class LicenceDoc(val tab: String, val file: String, val flow: Boolean) {
    App("Checksum", "LICENSE", flow = true),
    Notices("Notices", "THIRD_PARTY_NOTICES.md", flow = true),
    Crates("Libraries", "rust-crates.txt", flow = false),
}

/** One block of a licence file: a heading or a paragraph. */
data class LicenceBlock(val text: String, val heading: Boolean = false)

object LicenceText {
    private val spaces = Regex(" {2,}")
    private val item = Regex("^(- |\\* |\\w{1,3}[.)] )")

    /** Splits a licence file into paragraphs; markdown "#" lines become headings. With [flow],
     *  each paragraph's lines are joined, except list items, which keep their own lines. */
    fun blocks(text: String, flow: Boolean): List<LicenceBlock> =
        text.replace("\r", "").split(Regex("\\n\\s*\\n")).flatMap { para ->
            val lines = para.lines().filter { it.isNotBlank() }
            val heading = lines.firstOrNull()?.takeIf { it.startsWith("#") }
            val body = if (heading == null) lines else lines.drop(1)
            listOfNotNull(
                heading?.let { LicenceBlock(it.trimStart('#').trim(), heading = true) },
                body.takeIf { it.isNotEmpty() }?.let { LicenceBlock(if (flow) joined(it) else it.joinToString("\n")) },
            )
        }

    private fun joined(lines: List<String>): String =
        lines.map { it.trim().replace(spaces, " ") }.reduce { acc, l -> acc + (if (item.containsMatchIn(l)) "\n" else " ") + l }.replace("`", "")
}

private suspend fun readLicence(context: Context, doc: LicenceDoc): List<LicenceBlock> = withContext(Dispatchers.IO) {
    runCatching {
        val text = context.assets.open("licences/${doc.file}").bufferedReader().use { it.readText() }
        LicenceText.blocks(text, doc.flow)
    }.getOrElse { listOf(LicenceBlock("This notice is missing from this build.")) }
}

/** Settings row that opens the licences. */
@Composable
fun LicencesRow(onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(PanelCorner)).background(CardAlt).bouncyClick(onClick = onOpen).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Licences and credits", style = MaterialTheme.typography.titleSmall, color = Ink, fontWeight = FontWeight.Bold)
            Text("Checksum's licence, fonts, emoji and libraries", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Spacer(Modifier.width(12.dp))
        Text("Open", style = MaterialTheme.typography.labelLarge, color = Brand, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicencesSheet(close: () -> Unit) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val doc = LicenceDoc.entries[tab]
    val blocks by produceState<List<LicenceBlock>?>(null, doc) { value = readLicence(context, doc) }
    val list = rememberLazyListState()
    LaunchedEffect(doc) { list.scrollToItem(0) }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Card) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Licences and credits", style = MaterialTheme.typography.titleLarge, color = Ink, fontWeight = FontWeight.Bold)
            Text(
                "Checksum is free software under the GNU General Public License, version 3 or later. " +
                    "You may share and change it under those terms. Its source code is at",
                style = MaterialTheme.typography.bodySmall, color = Muted,
            )
            Text(
                SOURCE_URL.removePrefix("https://"), style = MaterialTheme.typography.labelLarge, color = Brand, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable { runCatching { uri.openUri(SOURCE_URL) } }.padding(vertical = 4.dp),
            )
            Tabs(tab, LicenceDoc.entries.map { it.tab }) { tab = it }
            Box(Modifier.weight(1f)) {
                LazyColumn(state = list, contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(blocks.orEmpty()) { b ->
                        if (b.heading) {
                            Text(b.text, style = MaterialTheme.typography.titleSmall, color = Ink, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                        } else {
                            Text(b.text, style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                    }
                }
            }
        }
    }
}
