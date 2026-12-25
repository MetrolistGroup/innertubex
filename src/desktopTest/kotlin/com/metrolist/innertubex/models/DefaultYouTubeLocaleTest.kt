package com.metrolist.innertubex.models

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class DefaultYouTubeLocaleTest {
    @Test
    fun keepsTheRegionalVariantsYouTubeHas() {
        val locale =
            Locale
                .Builder()
                .setLanguage("zh")
                .setScript("Hant")
                .setRegion("TW")
                .build()

        assertEquals(YouTubeLocale(gl = "TW", hl = "zh-TW"), systemYouTubeLocale(locale))
    }

    @Test
    fun dropsRegionsAndExtensionsYouTubeAnswers400To() {
        assertEquals(YouTubeLocale(gl = "PL", hl = "en"), systemYouTubeLocale(Locale.forLanguageTag("en-PL")))
        assertEquals(YouTubeLocale(gl = "PL", hl = "pl"), systemYouTubeLocale(Locale.forLanguageTag("pl-PL-u-mu-celsius")))
    }

    @Test
    fun doesNotInventRegionWhenSystemLocaleHasNone() {
        assertEquals(YouTubeLocale(gl = "", hl = "it"), systemYouTubeLocale(Locale.forLanguageTag("it")))
    }
}
