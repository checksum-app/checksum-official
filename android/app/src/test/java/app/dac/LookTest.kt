package app.dac

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import app.dac.ui.Brightness
import app.dac.ui.Engraving
import app.dac.ui.Faces
import app.dac.ui.Foils
import app.dac.ui.Folders
import app.dac.ui.GroupCard
import app.dac.ui.Look
import app.dac.ui.Looks
import app.dac.ui.Metals
import app.dac.ui.Paper
import app.dac.ui.apartPlain
import app.dac.ui.apartToAll
import app.dac.ui.balanceTint
import app.dac.ui.colorOf
import app.dac.ui.contrast
import app.dac.ui.customFinish
import app.dac.ui.faceFor
import app.dac.ui.foilSkin
import app.dac.ui.hex
import app.dac.ui.lch
import app.dac.ui.lookForTheme
import app.dac.ui.openPart
import app.dac.ui.paletteOf
import app.dac.ui.skinOf
import app.dac.ui.themeFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Any colours can be picked, so whatever they are, everything that has to be read must be readable. */
class LookTest {
    private val rnd = Random(7)
    private fun anyColour() = when (rnd.nextInt(8)) {
        0 -> Color.White
        1 -> Color.Black
        2 -> Color(0xFF808080)
        else -> Color(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))
    }

    private fun everyLook(): List<Look> = Looks.flatMap { r -> listOf(r.look.copy(mode = Brightness.Light), r.look.copy(mode = Brightness.Dark)) } +
        List(1500) { Look(anyColour(), anyColour(), Paper.entries.random(rnd), if (it % 2 == 0) Brightness.Light else Brightness.Dark, customFinish(anyColour(), it % 3 != 0)) }

    @Test fun textReadsOnEveryLook() {
        for (l in everyLook()) {
            val p = paletteOf(l, false)
            val about = l.save()
            fun reads(what: String, a: Color, b: Color, min: Float) = assertTrue("$what ${contrast(a, b)} on $about", contrast(a, b) >= min - 0.02f)
            for (g in listOf(p.page, p.card, p.cardAlt)) {
                reads("ink", p.ink, g, 7f)
                reads("muted", p.muted, g, 4.5f)
                reads("accent text", p.brand, g, 4.5f)
            }
            reads("accent on its tint", p.brand, p.brandTint, 4.5f)
            reads("button", p.onBrand, p.brandFill, 4.4f)
            reads("bar", p.onBar, p.bar, 7f)
            reads("title on the cover", p.onCover, p.cover, 3f)
            reads("owed", p.owed, p.card, 4f); reads("owes", p.owes, p.card, 4f)
            reads("owed on the page", p.owed, p.page, 4f); reads("owes on the page", p.owes, p.page, 4f)
            reads("payment", p.goldInk, p.goldTint, 4.4f)
            reads("owed on its tint", p.owed, p.owedTint, 3f); reads("owes on its tint", p.owes, p.owesTint, 3f)
        }
    }

    @Test fun aReadyMadeLookKeepsYourOwnSettings() {
        for (mode in Brightness.entries) for (folders in Folders.entries) for (card in GroupCard.entries) {
            val mine = Looks.first().look.copy(mode = mode, folders = folders, groupCard = card)
            for (r in Looks) {
                val l = Look.read(mine.wearing(r).save())
                assertEquals(r.label, mode, l.mode)
                assertEquals(r.label, folders, l.folders)
                assertEquals(r.label, card, l.groupCard)
                assertEquals(r.label, r.look.card, l.card)
                assertEquals(r.label, r.look.cover, l.cover)
                // and no change of card, colour or paper after it moves it either
                for (f in Metals + Foils + customFinish(Color(0xFF336699), true)) assertEquals(mode, Look.read(l.copy(card = f).save()).mode)
            }
        }
    }

    @Test fun chartsCanBeToldApart() {
        for (l in everyLook()) {
            val p = paletteOf(l, false)
            val about = "${hex(p.chartA)} ${hex(p.chartB)} on ${l.save()}"
            assertTrue("chart on paper: $about", contrast(p.chartA, p.card) >= 2.4f && contrast(p.chartB, p.card) >= 2.4f)
            assertTrue("colour blind ${apartToAll(p.chartA, p.chartB)}: $about", apartToAll(p.chartA, p.chartB) >= 8f)
            assertTrue("apart ${apartPlain(p.chartA, p.chartB)}: $about", apartPlain(p.chartA, p.chartB) >= 15f)
        }
    }

    @Test fun figuresReadOnEveryCard() {
        val finishes = Metals + Foils + List(1500) { customFinish(anyColour(), it % 2 == 0) }
        for (f in finishes) {
            val s = skinOf(f, Engraving.Rings)
            val about = "${f.label} ${hex(f.color)} metal ${f.metal}"
            if (s.metal) {
                assertEquals(6, s.ramp.size)
                assertTrue(about, s.ramp.zipWithNext().all { (a, b) -> a.lch().l <= b.lch().l + 0.02f })
                assertTrue("ink ${contrast(s.ink, s.ramp[2])}: $about", contrast(s.ink, lerp(s.ramp[2], s.ramp[3], 0.5f)) >= 3.8f)
            } else assertTrue("ink ${contrast(s.ink, s.top)}: $about", contrast(s.ink, s.top) >= 3.1f && contrast(s.ink, s.bottom) >= 7f)
        }
    }

    @Test fun themeFoldersCarryPaleLettering() {
        repeat(400) {
            val c = anyColour()
            for (slot in 0..7) assertTrue("${hex(c)} $slot", contrast(Color.White, themeFolder(c, slot).first) >= 4.4f)
        }
    }

    @Test fun looksAreKept() {
        for (l in everyLook().take(300) + Looks.map { it.look.copy(folders = Folders.Theme, engraving = Engraving.Waves) }) assertEquals(l, Look.read(l.save()))
        // unreadable or half-written: the standard look, not a crash
        assertEquals(Looks.first().look, Look.read(""))
        assertEquals(Looks.first().look, Look.read("cover=zzz;accent=;card=tin;paper=9;mode"))
        assertEquals(Color(0xFFDF5039), Look.read("cover=DF5039").cover)
    }

    @Test fun olderThemesCarryOver() {
        assertEquals(Brightness.Auto, lookForTheme("system").mode)
        assertEquals(Brightness.Auto, lookForTheme(null).mode)
        assertEquals(Brightness.Dark, lookForTheme("checksum_night").mode)
        assertEquals("gold", lookForTheme("onyx").card.id)
        assertEquals(Brightness.Light, lookForTheme("sage").mode)
        for (old in listOf("fresh", "editorial", "tech", "soft", "")) assertEquals(Faces.first(), faceFor(old))
    }

    @Test fun colourCodes() {
        assertEquals(Color(0xFFDF5039), colorOf("#df5039"))
        assertEquals(Color(0xFFFF5533), colorOf("f53"))
        assertNull(colorOf("red")); assertNull(colorOf("#12345")); assertNull(colorOf(""))
        repeat(500) { val c = anyColour(); assertEquals(c, colorOf(hex(c))); val k = c.lch(); assertTrue(hex(c), apartPlain(c, lch(k.l, k.c, k.h)) < 1f) }
    }

    @Test fun groupCardFollowsTheBalance() {
        assertEquals(1f, openPart(-500, 0)); assertEquals(0.25f, openPart(-500, 1500)); assertEquals(0f, openPart(0, 900)); assertEquals(1f, openPart(700, -20))
        fun hue(net: Long, open: Float) = balanceTint(net, open).first.lch().h
        // owing starts red, being owed starts green, and both arrive at the settled blue
        assertTrue(hue(-1, 1f) in 10f..30f)
        assertTrue(hue(1, 1f) in 145f..175f)
        assertTrue(hue(0, 0f) in 250f..275f)
        for (net in listOf(-1L, 1L)) assertTrue(apartPlain(balanceTint(net, 0f).first, balanceTint(0, 0f).first) < 0.5f)
        for (net in listOf(-1L, 0L, 1L)) for (i in 0..100) {
            val (top, bottom) = balanceTint(net, i / 100f)
            assertTrue("$net $i", contrast(Color.White, top) >= 4.4f && contrast(Color.White, bottom) >= 9f)
            assertTrue(!foilSkin(top, bottom).metal)
        }
        // and the choice is kept
        val l = Looks.first().look.copy(groupCard = GroupCard.Own)
        assertEquals(l, Look.read(l.save()))
        assertEquals(GroupCard.Balance, Look.read("cover=0D2149").groupCard)
    }
}
