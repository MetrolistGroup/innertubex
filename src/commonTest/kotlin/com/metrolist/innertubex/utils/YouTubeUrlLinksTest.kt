package com.metrolist.innertubex.utils

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class YouTubeUrlLinksTest {
    private val id = "dQw4w9WgXcQ"

    @Test
    fun readsEveryVideoLinkFormat() {
        for (url in listOf(
            "https://youtu.be/$id?si=abc",
            "https://youtu.be/$id/",
            "https://www.youtube.com/live/$id?feature=share",
            "https://www.youtube.com/embed/$id",
            "https://www.youtube-nocookie.com/embed/$id",
            "https://www.youtube.com/v/$id",
            "https://youtube.com/shorts/$id",
        )) {
            assertEquals(id, YouTubeUrlParser.extractVideoId(url), url)
        }
        assertNull(YouTubeUrlParser.extractVideoId("https://www.youtube.com/live/short"))
    }

    @Test
    fun readsTheStartPosition() {
        fun start(suffix: String) = YouTubeUrlParser.extractStartPositionMs("https://youtu.be/$id$suffix")
        assertEquals(90_000, start("?t=90"))
        assertEquals(90_000, start("?t=90s"))
        assertEquals(3_723_000, start("?t=1h2m3s"))
        assertEquals(143_000, start("?start=143"))
        assertEquals(120_000, start("#t=2m"))
        for (bad in listOf("", "?t=", "?t=-5", "?t=soon", "?t=99999999999999999999")) assertNull(start(bad), bad)
        assertNull(YouTubeUrlParser.extractStartPositionMs("https://example.org/watch?v=$id&t=60"))
    }
}
