package com.metrolist.innertubex.pages

import com.metrolist.innertubex.InnerTube
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PageParserTest {
    @Test
    fun homeReadsChipsCarouselsAndSectionContinuation() {
        val page = PageParser.browsePage(json(HOME))

        assertEquals(listOf(BrowseLink("FEmusic_home", "Relax", params = "chip-params")), page.chips)
        assertEquals("sections-next", page.continuation)
        val section = page.sections.single()
        assertEquals("Quick picks", section.title)
        assertEquals(BrowseLink("FEmusic_more", "Quick picks"), section.more)

        val song = assertIs<SongItem>(section.items[0])
        assertEquals("song1video", song.id)
        assertEquals(listOf(ArtistRef("Artist One", "UCartist1")), song.artists)
        assertEquals(AlbumRef("Album One", "MPREbalbum1"), song.album)
        assertEquals(225, song.durationSeconds)
        assertTrue(song.explicit)
        assertEquals("MUSIC_VIDEO_TYPE_ATV", song.musicVideoType)
        assertEquals("https://example.invalid/large.jpg", song.thumbnail)

        val album = assertIs<AlbumItem>(section.items[1])
        assertEquals(listOf(ArtistRef("Artist One", "UCartist1")), album.artists)
        assertEquals(2021, album.year)
        assertEquals("OLAK5uy_album1", album.playlistId)

        assertIs<ArtistItem>(section.items[2])
        assertEquals("PLmix", assertIs<PlaylistItem>(section.items[3]).playlistId)
        assertIs<PodcastItem>(section.items[4])
    }

    @Test
    fun moodsAreBrowseLinksWithColor() {
        val mood =
            PageParser
                .browsePage(json(MOODS))
                .sections
                .single()
                .items
                .single()

        assertEquals(BrowseLink("FEmusic_moods_and_genres_category", "Chill", params = "mood-params", color = 4283453520), mood)
    }

    @Test
    fun sectionContinuationReadsNextSections() {
        val page = PageParser.browsePage(json(SECTION_CONTINUATION))

        assertEquals("Quick picks", page.sections.single().title)
        assertEquals("sections-next-2", page.continuation)
    }

    @Test
    fun unknownRenderersAreSkipped() {
        val page = PageParser.browsePage(json("""{"contents":{"unknownRenderer":{"items":[1,"x",null]}}}"""))

        assertEquals(emptyList(), page.sections)
        assertNull(page.continuation)
    }

    @Test
    fun parseClockAcceptsOnlyClockDurations() {
        assertEquals(225, PageParser.parseClock("3:45"))
        assertEquals(3723, PageParser.parseClock("1:02:03"))
        assertNull(PageParser.parseClock("52 min"))
        assertNull(PageParser.parseClock("2021"))
    }

    @Test
    fun homeRequestsWebRemixBrowse() =
        runBlocking {
            var body = ""
            val client =
                HttpClient(
                    MockEngine { request ->
                        body = (request.body as TextContent).text
                        respond(HOME, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                    },
                ) {
                    install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
                }

            val page = InnerTube(client, retryDelay = {}).home()

            assertTrue(body.contains("\"browseId\":\"FEmusic_home\""))
            assertTrue(body.contains("WEB_REMIX"))
            assertEquals("Quick picks", page.sections.single().title)
        }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private companion object {
        const val THUMBNAILS =
            """{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://example.invalid/small.jpg"},{"url":"https://example.invalid/large.jpg"}]}}}"""

        fun browse(
            id: String,
            pageType: String,
        ) =
            """{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"$pageType"}}}}"""

        val SONG_ROW =
            """
            {"musicResponsiveListItemRenderer":{
              "thumbnail":$THUMBNAILS,
              "badges":[{"musicInlineBadgeRenderer":{"icon":{"iconType":"MUSIC_EXPLICIT_BADGE"}}}],
              "flexColumns":[
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Song One","navigationEndpoint":{"watchEndpoint":{"videoId":"song1video","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}}}}]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist One","navigationEndpoint":${browse(
                "UCartist1",
                "MUSIC_PAGE_TYPE_ARTIST",
            )}}]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Album One","navigationEndpoint":${browse(
                "MPREbalbum1",
                "MUSIC_PAGE_TYPE_ALBUM",
            )}}]}}}
              ],
              "fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"3:45"}]}}}],
              "playlistItemData":{"videoId":"song1video"}
            }}
            """.trimIndent()

        val HOME =
            """
            {"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{
              "header":{"chipCloudRenderer":{"chips":[{"chipCloudChipRenderer":{"text":{"runs":[{"text":"Relax"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"FEmusic_home","params":"chip-params"}}}}]}},
              "contents":[{"musicCarouselShelfRenderer":{
                "header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Quick picks"}]},"moreContentButton":{"buttonRenderer":{"navigationEndpoint":{"browseEndpoint":{"browseId":"FEmusic_more"}}}}}},
                "contents":[
                  $SONG_ROW,
                  {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Album One"}]},"thumbnailRenderer":$THUMBNAILS,
                    "subtitle":{"runs":[{"text":"Album"},{"text":" • "},{"text":"Artist One","navigationEndpoint":${browse(
                "UCartist1",
                "MUSIC_PAGE_TYPE_ARTIST",
            )}},{"text":" • "},{"text":"2021"}]},
                    "navigationEndpoint":${browse("MPREbalbum1", "MUSIC_PAGE_TYPE_ALBUM")},
                    "thumbnailOverlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":{"watchPlaylistEndpoint":{"playlistId":"OLAK5uy_album1"}}}}}}}},
                  {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Artist One"}]},"navigationEndpoint":${browse(
                "UCartist1",
                "MUSIC_PAGE_TYPE_ARTIST",
            )}}},
                  {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Mix"}]},"navigationEndpoint":${browse(
                "VLPLmix",
                "MUSIC_PAGE_TYPE_PLAYLIST",
            )}}},
                  {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Show"}]},"navigationEndpoint":${browse(
                "MPSPPLshow",
                "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE",
            )}}}
                ]}}],
              "continuations":[{"nextContinuationData":{"continuation":"sections-next"}}]
            }}}}]}}}
            """.trimIndent()

        val MOODS =
            """
            {"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
              {"gridRenderer":{"header":{"gridHeaderRenderer":{"title":{"runs":[{"text":"Moods"}]}}},"items":[
                {"musicNavigationButtonRenderer":{"buttonText":{"runs":[{"text":"Chill"}]},"solid":{"leftStripeColor":4283453520},
                  "clickCommand":{"browseEndpoint":{"browseId":"FEmusic_moods_and_genres_category","params":"mood-params"}}}}
              ]}}
            ]}}}}]}}}
            """.trimIndent()

        val SECTION_CONTINUATION =
            """
            {"continuationContents":{"sectionListContinuation":{
              "contents":[{"musicCarouselShelfRenderer":{"header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Quick picks"}]}}},"contents":[$SONG_ROW]}}],
              "continuations":[{"nextContinuationData":{"continuation":"sections-next-2"}}]
            }}}
            """.trimIndent()
    }
}
