package com.metrolist.innertubex.youtube

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouTubeParserRegressionTest {
    @Test
    fun commentsKeepTheLatestEntityAndFirstViewOfEachId() {
        fun mutation(
            key: String,
            id: String,
        ) = """{"entityKey":"$key","payload":{"commentEntityPayload":{"properties":{"commentId":"$id"}}}}"""

        val json =
            """{"items":[
                {"commentThreadRenderer":{"commentViewModel":{"commentViewModel":{"commentKey":"a","pinnedText":"Pinned"}},
                    "replies":{"commentRepliesRenderer":{"continuationCommand":{"token":"replies"}}}}},
                {"commentViewModel":{"commentKey":"b"}},
                {"commentViewModel":{"commentKey":"duplicate"}},
                {"commentViewModel":{"commentKey":"removed"}}],
                "frameworkUpdates":{"entityBatchUpdate":{"mutations":[
                    ${mutation("a", "old")},${mutation("a", "2")},${mutation("b", "1")},${mutation("duplicate", "2")},
                    ${mutation("removed", "3")},{"entityKey":"removed"}]}}}"""
        val comments = CommentParser.parse(Json.parseToJsonElement(json), "v").comments
        assertEquals(listOf("2", "1"), comments.map { it.id })
        assertTrue(comments.first().isPinned)
        assertEquals("replies", comments.first().repliesToken)
        assertNull(comments.last().repliesToken)
    }

    @Test
    fun streamPrefixesUseUnicodeCaseFoldingAtAnyOffset() {
        assertTrue(saysStreamed("40K · ſTrEaMeD 2 years ago"))
        assertTrue(saysStreamed("40K · ıgorri zen"))
        assertTrue(saysStreamed("40K · Kusakazwe"))
        assertFalse(saysStreamed("40K · ſTrea"))
        assertFalse(saysStreamed("40K · ųtreamed"))
    }

    @Test
    fun linkedChannelsTakePriorityAndEmptyRowsDoNotCount() {
        fun video(rows: String): VideoItem {
            val json = """{"lockupViewModel":{"contentId":"v","contentType":"LOCKUP_CONTENT_TYPE_VIDEO",
                "metadata":{"lockupMetadataViewModel":{"title":"T","metadata":{"contentMetadataViewModel":{"metadataRows":[$rows]}}}}}}"""
            return FeedParser.parse(Json.parseToJsonElement(json)).items.single() as VideoItem
        }

        val empty = """{"metadataParts":[]},null,{"metadataParts":{}}"""
        val views = """{"metadataParts":[{"text":"42 views"}]}"""
        val name = """{"metadataParts":[{"text":"Channel"}]}"""
        val linked = """{"metadataParts":[{"text":"Linked","browseEndpoint":{"browseId":"UC123"}}]}"""
        val single = video("$empty,$views")
        assertNull(single.channelName)
        assertEquals("42 views", single.details)
        assertEquals("Channel", video("$empty,$name,$views").channelName)
        val preferred = video("$name,$linked,$views")
        assertEquals("Linked", preferred.channelName)
        assertEquals("UC123", preferred.channelId)
        assertEquals("Channel \u00b7 42 views", preferred.details)
    }
}
