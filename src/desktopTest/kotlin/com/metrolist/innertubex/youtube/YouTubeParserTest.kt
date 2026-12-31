@file:Suppress("ktlint:standard:max-line-length")

package com.metrolist.innertubex.youtube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Fixtures are signed-out responses captured on 2026-12-24 reduced to what the parsers read.
 * Comment authors and texts are placeholders. */
class YouTubeParserTest {
    private fun fixture(name: String): JsonElement =
        Json.parseToJsonElement(checkNotNull(javaClass.getResource("/youtube/$name.json")).readText())

    @Test
    fun `search returns videos without shorts`() {
        val page = FeedParser.parse(fixture("search"))
        val videos = page.items.filterIsInstance<VideoItem>()
        assertEquals(4, videos.size)
        val first = videos.first { it.id == "JDfo2Lc7iLU" }
        assertEquals("The Linux Kernel: What it is, and how it works!", first.title)
        assertEquals("DenshiVideo", first.channelName)
        assertEquals("UCNwGa76xVVwdEVToRZBIUIg", first.channelId)
        assertEquals("275K views \u00b7 5 years ago", first.details)
        assertEquals(364, first.durationSeconds)
        assertNotNull(first.channelAvatar)
        assertNotNull(page.continuation)
    }

    @Test
    fun `a page without items is empty`() = assertTrue(FeedParser.parse(Json.parseToJsonElement("{}")).items.isEmpty())

    @Test
    fun `watch page carries details, related videos and comments`() {
        val page = WatchParser.parse("dQw4w9WgXcQ", fixture("next"))
        assertEquals("Rick Astley - Never Gonna Give You Up (Official Video) (4K Remaster)", page.title)
        assertEquals("Rick Astley", page.channelName)
        assertEquals("UCuAXFkgsw1L7xaCfnd5JJOw", page.channelId)
        assertEquals("19M", page.likesText)
        assertEquals("2.4M", page.commentsCountText)
        assertEquals("Uj3uJp6DK5k", page.autoplayVideoId)
        assertEquals(listOf(true, false), page.commentSorts.map { it.selected })
        assertEquals(LikeStatus.NONE, page.likeStatus)
        assertNotNull(page.commentsToken)
        assertNotNull(page.related.continuation)
        assertFalse(page.subscribed)
        assertTrue(
            page.related.items
                .filterIsInstance<VideoItem>()
                .size >= 2,
        )
        assertTrue(page.related.items.any { it is PlaylistItem })
        assertTrue(
            page.related.items
                .filterIsInstance<VideoItem>()
                .all { it.channelName != null && it.channelName !in it.details.orEmpty() },
        )
        assertTrue(page.description!!.links.isNotEmpty())
        page.description.links.forEach { assertTrue(it.end <= page.description.text.length) }
    }

    @Test
    fun `channel page parses header and videos`() {
        val page = ChannelParser.channel("UC_x5XG1OV2P6uZZ5FSM9Ttw", ChannelTab.VIDEOS, fixture("channel_videos"))
        assertEquals("Google for Developers", page.name)
        assertEquals("@GoogleDevelopers", page.handle)
        assertEquals("2.69M subscribers \u00b7 6.1K videos", page.details)
        val videos = page.feed.items.filterIsInstance<VideoItem>()
        assertEquals(4, videos.size)
        assertEquals(294, videos.first { it.id == "2wvRG12xP1c" }.durationSeconds)
        assertTrue(videos.all { it.channelId == page.id })
        assertTrue(page.feed.chips.any { it.token != null })
        assertNotNull(page.feed.continuation)
    }

    @Test
    fun `playlist items remember their playlist`() {
        val page = ChannelParser.playlist("PL590L5WQmH8fJ54F369BLDSqIwcs-TCfs", fixture("playlist"))
        assertTrue(page.title.isNotBlank())
        val videos = page.feed.items.filterIsInstance<VideoItem>()
        assertEquals(5, videos.size)
        assertTrue(videos.all { it.playlistId == page.id })
    }

    @Test
    fun `comments join entities to their threads`() {
        val page = CommentParser.parse(fixture("comments"), "dQw4w9WgXcQ")
        assertTrue(page.comments.size >= 4)
        val comment = page.comments.first { it.id == "Ugz00000000000000014AaABAg" }
        assertTrue(comment.author.startsWith("@viewer"))
        assertTrue(comment.body.text.startsWith("Comment number"))
        assertEquals("112K", comment.likesText)
        assertEquals("796 replies", comment.repliesText)
        assertNotNull(comment.repliesToken)
        assertNull(comment.likeAction)
        assertNotNull(page.continuation)
    }

    @Test
    fun `comments keep the latest entity and the first view of each id`() {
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
    fun `player extras expose captions and storyboard`() {
        val extras = PlayerParser.extras(fixture("player_ios"))
        assertTrue(extras.captions.any { it.languageCode == "en" && !it.isAutomatic })
        val board = checkNotNull(extras.storyboard)
        assertTrue(board.frameWidth >= 160)
        val frame = board.frameAt(board.intervalMs * (board.columns * board.rows + 1))
        assertEquals(1, frame.column)
        assertEquals(0, frame.row)
        assertTrue("M1.jpg" in frame.url)
        assertFalse('$' in frame.url.substringBefore('?'))
    }

    @Test
    fun `rolling captions keep one line at a time`() {
        val json = """{"events":[{"tStartMs":0,"dDurationMs":5000,"segs":[{"utf8":"one "},{"utf8":"two"}]},
            {"tStartMs":2000,"dDurationMs":10,"aAppend":1,"segs":[{"utf8":"\n"}]},
            {"tStartMs":2000,"dDurationMs":4000,"segs":[{"utf8":"three"}]},{"tStartMs":9000,"segs":[{"utf8":" "}]}]}"""
        assertEquals(
            listOf(CaptionCue(0, 2000, "one two"), CaptionCue(2000, 6000, "three")),
            PlayerParser.captionCues(Json.parseToJsonElement(json)),
        )
    }

    @Test
    fun `helpers handle clocks and redirects`() {
        assertEquals(3723, parseClock("1:02:03"))
        assertNull(parseClock("LIVE"))
        assertEquals(
            "https://example.com/a?b=c",
            RichTextParser.unwrapRedirect("https://www.youtube.com/redirect?event=x&q=https%3A%2F%2Fexample.com%2Fa%3Fb%3Dc&v=1"),
        )
    }

    @Test
    fun `channel home keeps its rows apart`() {
        val page = ChannelParser.channel("UCbRP3c757lWg9M-U7TyEkXA", ChannelTab.HOME, fixture("channel_home"))
        assertEquals("@theo", page.handle)
        assertEquals("Software dev, AI nerd, creator of T3 Code :)", page.description)
        assertTrue(page.isVerified)
        assertTrue(page.canJoin)
        assertNull(page.banner)
        assertEquals(ChannelTab.entries.toList(), page.tabs)
        val shelves = page.feed.items.filterIsInstance<Shelf>()
        assertEquals(listOf("Popular videos", "Videos"), shelves.take(2).map { it.title })
        assertTrue(shelves[0].leadsToVideos)
        assertTrue(shelves[0].items.filterIsInstance<VideoItem>().all { it.channelId == page.id })
    }

    @Test
    fun `posts carry their text and attachments`() {
        val posts =
            ChannelParser
                .channel(
                    "UCbRP3c757lWg9M-U7TyEkXA",
                    ChannelTab.POSTS,
                    fixture("channel_posts"),
                ).feed.items
                .filterIsInstance<PostItem>()
        val first = posts.first()
        assertTrue(first.body.text.startsWith("GPT-6 Astra is here."))
        assertEquals("j2fG-zH6vgk", first.video?.id)
        assertEquals("3 months ago", first.publishedText)
        assertEquals("13", first.likesText)
    }

    @Test
    fun `bell state comes from the button`() {
        assertEquals(NotificationLevel.PERSONALIZED, WatchParser.parse("dQw4w9WgXcQ", fixture("next")).notifications)
        val sheet = """{"listItems":[{"listItemViewModel":{"isSelected":false,"x":{"modifyChannelNotificationPreferenceEndpoint":{"params":"no"}}}},
            {"listItemViewModel":{"isSelected":true,"x":{"modifyChannelNotificationPreferenceEndpoint":{"params":"${NotificationParser.request(
            "UCuAXFkgsw1L7xaCfnd5JJOw",
            NotificationLevel.ALL,
        )}"}}}}]}"""
        assertEquals(NotificationLevel.ALL, NotificationParser.level(Json.parseToJsonElement(sheet)))
        assertNull(NotificationParser.level(Json.parseToJsonElement("{}")))
    }

    @Test
    fun `bell requests match the ones youtube builds`() {
        // Both taken from the recorded watch page.
        assertEquals(
            NotificationLevel.PERSONALIZED,
            NotificationParser.requestedLevel("ChhVQ3VBWEZrZ3N3MUw3eGFDZm5kNUpKT3cSAggBGAAgBFITCgIIAxILZFF3NHc5V2dYY1EYAA%3D%3D"),
        )
        assertEquals(
            NotificationLevel.NONE,
            NotificationParser.requestedLevel("ChhVQ3VBWEZrZ3N3MUw3eGFDZm5kNUpKT3cSAggDGAAgBFITCgIIAxILZFF3NHc5V2dYY1EYAA%3D%3D"),
        )
        assertTrue(
            NotificationParser
                .request(
                    "UCuAXFkgsw1L7xaCfnd5JJOw",
                    NotificationLevel.NONE,
                ).startsWith("ChhVQ3VBWEZrZ3N3MUw3eGFDZm5kNUpKT3cSAggDGAAgB"),
        )
        NotificationLevel.entries.forEach {
            assertEquals(it, NotificationParser.requestedLevel(NotificationParser.request("UCuAXFkgsw1L7xaCfnd5JJOw", it)))
        }
        assertNull(NotificationParser.requestedLevel("not base64!"))
    }

    @Test
    fun `notifications open what they are about`() {
        val json = """{"actions":[{"openPopupAction":{"popup":{"multiPageMenuRenderer":{"sections":[{"multiPageMenuNotificationSectionRenderer":{"items":[
            {"notificationRenderer":{"notificationId":"1","shortMessage":{"simpleText":"Theo uploaded: Hi"},"sentTimeText":{"simpleText":"2 hours ago"},"read":false,
              "thumbnail":{"thumbnails":[{"url":"a","width":88}]},"videoThumbnail":{"thumbnails":[{"url":"b","width":320}]},"navigationEndpoint":{"watchEndpoint":{"videoId":"vndWIXZtD1A"}}}},
            {"notificationRenderer":{"notificationId":"2","shortMessage":{"simpleText":"Someone replied"},"read":true,"navigationEndpoint":{"getCommentsFromInboxCommand":{"videoId":"dQw4w9WgXcQ"}}}},
            {"continuationItemRenderer":{"continuationEndpoint":{"getNotificationMenuEndpoint":{"ctoken":"next"}}}}]}}]}}}}]}"""
        val page = NotificationParser.page(Json.parseToJsonElement(json))
        assertEquals("next", page.continuation)
        assertEquals(
            listOf(LinkTarget.Video("vndWIXZtD1A", null), LinkTarget.Video("dQw4w9WgXcQ", null)),
            page.notifications.map { it.target },
        )
        assertEquals(listOf(false, true), page.notifications.map { it.read })
        assertEquals("b", page.notifications.first().thumbnail)
        assertEquals(7, NotificationParser.unseen(Json.parseToJsonElement("""{"unseenCount":7}""")))
        assertEquals(
            3,
            NotificationParser.unseen(
                Json.parseToJsonElement("""{"actions":[{"updateNotificationsUnseenCountAction":{"unseenCount":3}}]}"""),
            ),
        )
    }

    @Test
    fun `sidebar lists channels and skips its other links`() {
        fun entry(
            id: String,
            name: String,
            extra: String = "",
        ) =
            """{"guideEntryRenderer":{"navigationEndpoint":{"browseEndpoint":{"browseId":"$id"}},"formattedTitle":{"simpleText":"$name"},"thumbnail":{"thumbnails":[{"url":"//x/$name"}]}$extra}}"""
        val json = """{"items":[${entry("FEwhat_to_watch", "Home")},{"guideSubscriptionsSectionRenderer":{"items":[
            ${entry(
            "UC1",
            "One",
            ""","presentationStyle":"GUIDE_ENTRY_PRESENTATION_STYLE_NEW_CONTENT"""",
        )},{"guideCollapsibleEntryRenderer":{"expandableItems":[
            ${entry("UC2", "Two", ""","badges":{"liveBroadcasting":true}""")},${entry("FEchannels", "All")}]}}]}}]}"""
        val channels = NotificationParser.subscribedChannels(Json.parseToJsonElement(json))
        assertEquals(listOf("UC1", "UC2"), channels.map { it.id })
        assertEquals(listOf(true, false), channels.map { it.hasNew })
        assertEquals(listOf(false, true), channels.map { it.isLive })
        assertEquals("https://x/One", channels.first().avatar)
    }

    @Test
    fun `finished streams are recognized in every language`() {
        val languages = fixture("streamed") as JsonObject
        assertEquals(82, languages.size)
        languages.forEach { (language, ages) ->
            assertTrue(message = language, actual = saysStreamed("40K \u00b7 ${ages.string(0)}"))
            assertFalse(message = language, actual = saysStreamed("40K \u00b7 ${ages.string(1)}"))
        }
        val related =
            WatchParser
                .parse("dQw4w9WgXcQ", fixture("next"))
                .related.items
                .filterIsInstance<VideoItem>()
        assertTrue(related.any { it.wasLive })
        related.forEach { assertEquals("Streamed" in it.details.orEmpty(), it.wasLive, it.details) }
    }

    @Test
    fun `stream prefixes use Unicode case folding at any offset`() {
        assertTrue(saysStreamed("40K · ſTrEaMeD 2 years ago"))
        assertTrue(saysStreamed("40K · ıgorri zen"))
        assertTrue(saysStreamed("40K · Kusakazwe"))
        assertFalse(saysStreamed("40K · ſTrea"))
        assertFalse(saysStreamed("40K · ųtreamed"))
    }

    @Test
    fun `badges tell live and members-only videos apart`() {
        fun lockup(
            id: String,
            badge: String,
            rows: String,
        ) = """{"lockupViewModel":{"contentId":"$id","contentType":"LOCKUP_CONTENT_TYPE_VIDEO",
            "contentImage":{"thumbnailViewModel":{"overlays":[{"thumbnailBadgeViewModel":$badge}]}},
            "metadata":{"lockupMetadataViewModel":{"title":{"content":"T"},"metadata":{"contentMetadataViewModel":{"metadataRows":[$rows]}}}}}}"""
        val length = """{"text":"29:44","badgeStyle":"THUMBNAIL_OVERLAY_BADGE_STYLE_DEFAULT"}"""
        val live = """{"text":"LIVE","badgeStyle":"THUMBNAIL_OVERLAY_BADGE_STYLE_LIVE"}"""
        val members = """{"metadataParts":[{"text":{"content":"2 hours ago"}}]},{"badges":[{"badgeViewModel":{"badgeText":"Members only","badgeStyle":"BADGE_MEMBERS_ONLY"}}]}"""
        val json = """{"items":[${lockup(
            "a",
            length,
            members,
        )},${lockup("b", live, """{"metadataParts":[{"text":{"content":"57 watching"}}]}""")},${lockup("c", length, "")},
            {"videoRenderer":{"videoId":"d","title":{"simpleText":"T"},"badges":[{"metadataBadgeRenderer":{"style":"BADGE_STYLE_TYPE_LIVE_NOW","label":"LIVE"}}]}},
            {"videoRenderer":{"videoId":"e","title":{"simpleText":"T"},"badges":[{"metadataBadgeRenderer":{"style":"BADGE_STYLE_TYPE_MEMBERS_ONLY"}}],"publishedTimeText":{"simpleText":"Streamed 1 day ago"}}}]}"""
        val videos = FeedParser.parse(Json.parseToJsonElement(json)).items.filterIsInstance<VideoItem>()
        assertEquals(listOf("a", "b", "c", "d", "e"), videos.map { it.id })
        assertEquals(listOf("a", "e"), videos.filter { it.membersOnly }.map { it.id })
        assertEquals(listOf("b", "d"), videos.filter { it.isLive }.map { it.id })
        assertEquals(listOf("e"), videos.filter { it.wasLive }.map { it.id })
        assertEquals("LIVE", videos[3].durationText)
    }

    @Test
    fun `a linked channel takes priority over an unlinked row and empty rows do not count`() {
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

    @Test
    fun `hidden videos take their empty rows and headers along`() {
        fun video(id: String) = VideoItem(id, id, null, null, null, "", null, null, null)
        val plain = video("plain")
        val live = video("live").copy(isLive = true)
        val past = video("past").copy(wasLive = true)
        val members = video("members").copy(membersOnly = true)
        val items =
            listOf(
                FeedHeader("Now"),
                live,
                FeedHeader("Rest"),
                plain,
                past,
                Shelf("Members", listOf(members), null, false),
                Shelf("Both", listOf(members, plain), null, false),
            )
        assertEquals(items, FeedFilter.NONE.apply(items))
        assertEquals(listOf(plain, past), FeedFilter(live = true, membersOnly = true).apply(items.take(5)).filterIsInstance<VideoItem>())
        assertEquals(
            listOf(FeedHeader("Rest"), plain, Shelf("Both", listOf(plain), null, false)),
            FeedFilter(membersOnly = true, live = true, pastLive = true).apply(items),
        )
    }

    @Test
    fun `account settings keep the id that changes them`() {
        val json = """{"contents":[{"settingsSwitchRenderer":{"title":{"runs":[{"text":"Subscriptions"}]},"subtitle":{"simpleText":"Notify me"},"enabled":true,
            "enableServiceEndpoint":{"setSettingEndpoint":{"settingItemId":"402","boolValue":true,"settingItemIdForClient":"SUBS"}}}},{"settingsSwitchRenderer":{"title":{"simpleText":"No id"}}}]}"""
        assertEquals(
            listOf(AccountSetting("402", "Subscriptions", "Notify me", true, "SUBS")),
            NotificationParser.settings(Json.parseToJsonElement(json)),
        )
    }

    @Test
    fun `counts include the account's own like`() {
        fun page(state: String) =
            """{"items":[{"commentViewModel":{"commentKey":"c","toolbarStateKey":"s"}}],"frameworkUpdates":{"entityBatchUpdate":{"mutations":[
            {"entityKey":"c","payload":{"commentEntityPayload":{"properties":{"commentId":"1"},"toolbar":{"likeCountLiked":"2","likeCountNotliked":"1"}}}},
            {"entityKey":"s","payload":{"engagementToolbarStateEntityPayload":{"likeState":"$state"}}}]}}}"""

        fun count(state: String) =
            CommentParser
                .parse(Json.parseToJsonElement(page(state)), "v")
                .comments
                .single()
                .likesText
        assertEquals("2", count("TOOLBAR_LIKE_STATE_LIKED"))
        assertEquals("1", count("TOOLBAR_LIKE_STATE_INDIFFERENT"))
    }

    @Test
    fun `the queue points at the playing video past rows it drops`() {
        val json =
            """{"contents":{"twoColumnWatchNextResults":{"playlist":{"playlist":{"playlistId":"PL","contents":[{"playlistPanelVideoRenderer":{"title":{"simpleText":"gone"}}},
            {"playlistPanelVideoRenderer":{"videoId":"a","title":{"simpleText":"A"}}},{"playlistPanelVideoRenderer":{"videoId":"b","title":{"simpleText":"B"},"selected":true}}]}}}}}"""
        val queue = checkNotNull(WatchParser.parse("b", Json.parseToJsonElement(json)).queue)
        assertEquals("b", queue.items[queue.currentIndex].id)
    }

    @Test
    fun `a channel finds its own subscription among several`() {
        val id = "UCuAXFkgsw1L7xaCfnd5JJOw"
        assertEquals("EhhVQ3VBWEZrZ3N3MUw3eGFDZm5kNUpKT3cgMygB", WatchParser.subscriptionKey(id))
        val json =
            """{"frameworkUpdates":{"entityBatchUpdate":{"mutations":[{"payload":{"subscriptionStateEntity":{"key":"other","subscribed":false}}},
            {"payload":{"subscriptionStateEntity":{"key":"${WatchParser.subscriptionKey(id)}","subscribed":true}}}]}}}"""
        assertTrue(ChannelParser.channel(id, ChannelTab.HOME, Json.parseToJsonElement(json)).subscribed)
    }

    @Test
    fun `a commenter without a handle is named by the channel address`() {
        fun name(address: String): String {
            val author = """{"displayName":"","channelCommand":{"innertubeCommand":{"browseEndpoint":{"canonicalBaseUrl":"$address"}}}}"""
            val json =
                """{"items":[{"commentViewModel":{"commentKey":"c"}}],"frameworkUpdates":{"entityBatchUpdate":{"mutations":[
                {"entityKey":"c","payload":{"commentEntityPayload":{"properties":{"commentId":"1"},"author":$author}}}]}}}"""
            return CommentParser
                .parse(Json.parseToJsonElement(json), "v")
                .comments
                .single()
                .author
        }
        assertEquals("viewer1", name("/user/viewer1"))
        assertEquals("", name("/channel/UC0000000000000000000001"))
    }
}
