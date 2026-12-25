package com.metrolist.innertubex.models

import kotlin.test.Test
import kotlin.test.assertEquals

class YouTubeLanguagesTest {
    private fun sent(vararg tags: String) = youTubeLocale(tags.toList()).let { "${it.hl}/${it.gl}" }

    @Test
    fun tagsYouTubeRefusesBecomeOnesItKnows() {
        assertEquals("en/PL", sent("en-PL"))
        assertEquals("pl/PL", sent("pl-PL-u-fw-mon-mu-celsius"))
        assertEquals("fr/BE", sent("fr-BE"))
        assertEquals("en/", sent("en-150"))
        assertEquals("no/NO", sent("nn-NO"))
        assertEquals("en/US", sent("en_US@calendar=buddhist"))
    }

    @Test
    fun regionalVariantsYouTubeHasAreKept() {
        assertEquals("en-GB/GB", sent("en-GB"))
        assertEquals("pt-PT/PT", sent("pt-PT"))
        assertEquals("pt/BR", sent("pt-BR"))
        assertEquals("es-419/MX", sent("es-MX"))
        assertEquals("es-419/", sent("es-419"))
        assertEquals("zh-TW/TW", sent("zh-Hant-TW"))
        assertEquals("zh-HK/HK", sent("zh-Hant-HK"))
        assertEquals("zh-CN/CN", sent("zh-Hans-CN"))
        assertEquals("zh-CN/TW", sent("zh-Hans-TW"))
        assertEquals("sr-Latn/RS", sent("sr-Latn-RS"))
    }

    @Test
    fun anUnknownLanguageFallsThroughToTheNextOne() {
        assertEquals("pl/PL", sent("szl-PL", "pl-PL"))
        assertEquals("/IE", sent("ga-IE"))
        assertEquals("/", sent())
    }

    @Test
    fun oldCodesMatchTheirReplacements() {
        assertEquals("he/IL", sent("iw-IL"))
        assertEquals("id/ID", sent("in-ID"))
        assertEquals("fil/PH", sent("tl-PH"))
        assertEquals("ro/MD", sent("mo-MD"))
        assertEquals("am/ET", sent("am-ET"))
    }

    @Test
    fun aBlankLanguageStaysAValidHeader() {
        assertEquals("*", YouTubeLocale(gl = "PL", hl = "").acceptLanguageHeader())
    }
}
