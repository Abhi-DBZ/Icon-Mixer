package com.iconforge.app

import com.iconforge.app.core.IconNames
import com.iconforge.app.core.IconSearch
import com.iconforge.app.core.LauncherHelp
import com.iconforge.app.core.LoadedPack
import com.iconforge.app.core.Suggest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IconNamesTest {
    @Test
    fun readableNames() {
        assertEquals("aapdfhd pdf reader", IconNames.pretty("com_aapdfhd_pdf_reader"))
        assertEquals("pdf extra", IconNames.pretty("pdf_extra"))
        assertEquals("whatsapp w4b", IconNames.pretty("com_whatsapp_w4b"))
        assertEquals("dgtle", IconNames.pretty("dgtle"))
    }

    @Test
    fun prefersShortHumanName() {
        assertTrue(IconNames.better("dgtle", "com_dgtle_android"))
        assertFalse(IconNames.better("com_dgtle_android", "dgtle"))
        assertTrue(IconNames.better("fyers", "fyers_new"))
    }

    @Test
    fun searchIgnoresSeparators() {
        assertTrue(IconNames.squash("pdf_extra").contains(IconNames.squash("PDF extra")))
        assertTrue(IconNames.squash("pdf_extra").contains(IconNames.squash("pdfextra")))
    }

    private fun sure(label: String, pkg: String, vararg icons: String) =
        Suggest.rankScored(label, pkg, icons.toList()).filter { it.confident }.map { it.name }

    @Test
    fun guessesGoByTheNameYouSee() {
        assertEquals("microsoft_teams", sure("Teams", "com.microsoft.teams", "microsoft_word", "microsoft_excel", "microsoft_teams").first())
        assertEquals(emptyList<String>(), sure("Teams", "com.microsoft.teams", "microsoft_word", "microsoft_excel"))
        assertEquals("threads", sure("Threads", "com.instagram.barcelona", "instagram", "threads").first())
        assertEquals(emptyList<String>(), sure("Threads", "com.instagram.barcelona", "instagram"))
        assertEquals(emptyList<String>(), sure("Amazon Alexa", "com.amazon.dee.app", "amazon", "amazon_music"))
        assertEquals("kindle", sure("Amazon Kindle", "com.amazon.kindle", "amazon", "kindle").first())
        assertEquals(emptyList<String>(), sure("Meta Business Suite", "com.facebook.pages.app", "facebook", "facebook_messenger"))
        assertEquals("facebook", sure("Facebook", "com.facebook.katana", "facebook", "facebook_lite").first())
    }

    @Test
    fun bestSearchHitsComeFirst() {
        val list = listOf("alarm_clock", "clock", "clockwork", "o_clocks", "camera")
            .map { LoadedPack.Entry(it, IconNames.pretty(it), IconNames.squash(it)) }.sortedBy { it.pretty }
        val hits = IconSearch.rank("clock", list)
        assertEquals("clock", hits[0])
        assertEquals("clockwork", hits[1])
        assertEquals(4, hits.size)
        assertEquals(5, IconSearch.rank("  ", list).size)
    }

    @Test
    fun stepsForTheLauncherInUse() {
        assertTrue(LauncherHelp.of("com.android.launcher", "Dark").steps.any { "Dark" in it })
        assertEquals("Nova", LauncherHelp.of("com.teslacoilsw.launcher", "Dark").launcher)
        assertFalse(LauncherHelp.of("com.google.android.apps.nexuslauncher", "Dark").canUse)
        assertEquals(3, LauncherHelp.of(null, "Dark").steps.size)
    }
}
