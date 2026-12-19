package app.dac

import app.dac.ui.LicenceBlock
import app.dac.ui.LicenceText
import org.junit.Assert.assertEquals
import org.junit.Test

class LicenceTextTest {
    @Test fun flowedFilesJoinParagraphsButKeepHeadingsAndListItems() {
        val text = "# Notices\nA short\nparagraph in `code`.  Two\n(1) steps.\n\n- one item\n- two\n  continued\n\n  a) First\n  b) Second"
        assertEquals(
            listOf(
                LicenceBlock("Notices", heading = true),
                LicenceBlock("A short paragraph in code. Two (1) steps."),
                LicenceBlock("- one item\n- two continued"),
                LicenceBlock("a) First\nb) Second"),
            ),
            LicenceText.blocks(text, flow = true),
        )
    }

    @Test fun unflowedFilesKeepEveryLine() {
        val text = "crate 1.0 (MIT)\nCopyright 2020 Somebody\n\n\nOne long paragraph."
        assertEquals(
            listOf(LicenceBlock("crate 1.0 (MIT)\nCopyright 2020 Somebody"), LicenceBlock("One long paragraph.")),
            LicenceText.blocks(text, flow = false),
        )
    }
}
