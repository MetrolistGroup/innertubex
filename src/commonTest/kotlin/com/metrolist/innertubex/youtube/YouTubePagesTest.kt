package com.metrolist.innertubex.youtube

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeHttpException
import com.metrolist.innertubex.models.YouTubeLocale
import com.metrolist.innertubex.utils.canCloseConnections
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouTubePagesTest {
    private val requests = mutableListOf<HttpRequestData>()

    private fun pages(
        body: String = "{}",
        status: HttpStatusCode = HttpStatusCode.OK,
        cookie: String? = null,
    ): YouTubePages {
        val http =
            HttpClient(
                MockEngine {
                    requests += it
                    respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                },
            ) { install(ContentNegotiation) { json() } }
        val innerTube = InnerTube(http, retryDelay = {})
        innerTube.locale = YouTubeLocale(gl = "", hl = "pl")
        innerTube.replaceSession(
            cookie,
            "visitor",
            null,
            "0",
            useLoginForBrowse = false,
            delegatedSessionId =
                "brand".takeIf {
                    cookie !=
                        null
                },
        )
        return YouTubePages(innerTube)
    }

    /** Answers one request after the other. */
    private fun scriptedPages(vararg answers: Pair<HttpStatusCode, String>): YouTubePages {
        val http =
            HttpClient(
                MockEngine {
                    val (status, body) = answers[requests.size]
                    requests += it
                    respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                },
            ) { install(ContentNegotiation) { json() } }
        return YouTubePages(InnerTube(http, retryDelay = {}))
    }

    private fun HttpRequestData.accepted() = Json.parseToJsonElement((body as TextContent).text).string("contentCheckOk") == "true"

    @Test
    fun playerExtrasNeedOneSmallRequestWithoutAWarning() =
        runTest {
            val extras = scriptedPages(HttpStatusCode.OK to EXTRAS).playerExtras("video")
            assertEquals(listOf("en"), extras.captions.map { it.languageCode })
            assertNull(extras.contentWarning)
            assertEquals(PlayerParser.FIELD_MASK, requests.single().headers["X-Goog-FieldMask"])
            assertFalse(requests.single().accepted())
        }

    @Test
    fun playerExtrasBehindAWarningAreAskedForAgain() =
        runTest {
            val extras = scriptedPages(HttpStatusCode.OK to WARNING, HttpStatusCode.OK to EXTRAS).playerExtras("video")
            assertEquals("Sensitive", extras.contentWarning)
            assertEquals(1, extras.captions.size)
            assertEquals(listOf(false, true), requests.map { it.accepted() })
        }

    @Test
    fun playerExtrasSurviveRefusedConnections() =
        runTest {
            if (!canCloseConnections) return@runTest
            val refused = HttpStatusCode.OK to """{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
            assertEquals(1, scriptedPages(refused, refused, HttpStatusCode.OK to EXTRAS).playerExtras("video").captions.size)
            assertEquals(List(3) { "close" }, requests.map { it.headers[HttpHeaders.Connection] })
        }

    @Test
    fun oneRepeatIsEnoughAfterAnAcceptedRequest() =
        runTest {
            if (!canCloseConnections) return@runTest
            val refused = HttpStatusCode.OK to """{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
            val pages = scriptedPages(HttpStatusCode.OK to EXTRAS, refused, refused)
            assertEquals(1, pages.playerExtras("video").captions.size)
            assertTrue(pages.playerExtras("video").captions.isEmpty())
            assertEquals(3, requests.size)
        }

    @Test
    fun refusedFieldMaskFallsBackToTheWholeAnswerAndStaysOff() =
        runTest {
            val pages =
                scriptedPages(HttpStatusCode.BadRequest to "{}", HttpStatusCode.OK to EXTRAS, HttpStatusCode.OK to EXTRAS)
            repeat(2) { assertEquals(1, pages.playerExtras("video").captions.size) }
            assertEquals(listOf(PlayerParser.FIELD_MASK, null, null), requests.map { it.headers["X-Goog-FieldMask"] })
        }

    private fun sentBody(): JsonElement = Json.parseToJsonElement((requests.single().body as TextContent).text)

    @Test
    fun accountRequestsAreSignedAndNameTheBrandAccount() =
        runTest {
            val unseen = pages("""{"unseenCount":4}""", cookie = "SAPISID=secret").unseenNotifications()
            assertEquals(4, unseen)
            val request = requests.single()
            assertEquals("www.youtube.com", request.url.host)
            assertTrue(request.headers[HttpHeaders.Authorization].orEmpty().startsWith("SAPISIDHASH "))
            assertEquals("brand", request.headers["X-Goog-PageId"])
            assertEquals("pl", sentBody().string("context", "client", "hl"))
            assertNull(sentBody().at("context", "client", "gl"))
        }

    @Test
    fun accountRequestsFailBeforeTheNetworkWhenSignedOut() =
        runTest {
            val error = assertFailsWith<InnerTubeHttpException> { pages().notifications() }
            assertEquals(HttpStatusCode.Unauthorized, error.status)
            assertTrue(requests.isEmpty())
        }

    @Test
    fun publicRequestsLeaveTheAccountOut() =
        runTest {
            val pages = pages("""{"endpoint":{"browseEndpoint":{"browseId":"UC1"}}}""", cookie = "SAPISID=secret")
            assertEquals("UC1", pages.resolveChannel("https://www.youtube.com/@name"))
            assertNull(requests.single().headers[HttpHeaders.Authorization])
            assertNull(requests.single().headers[HttpHeaders.Cookie])
        }

    @Test
    fun watchPagesAndCommentsUseTheLogin() =
        runTest {
            val pages = pages(cookie = "SAPISID=secret")
            pages.watch("dQw4w9WgXcQ")
            pages.comments("token", "dQw4w9WgXcQ")
            assertEquals(2, requests.count { it.headers[HttpHeaders.Authorization] != null })
        }

    @Test
    fun everySignedRequestNamesTheBrandAccountOnce() =
        runTest {
            val pages = pages(cookie = "SAPISID=secret")
            pages.history()
            pages.watch("dQw4w9WgXcQ")
            pages.setLikeStatus("dQw4w9WgXcQ", LikeStatus.LIKE)
            pages.setSubscribed("UCuAXFkgsw1L7xaCfnd5JJOw", true)
            pages.saveToPlaylist("dQw4w9WgXcQ", "WL")
            pages.comment("dQw4w9WgXcQ", "text")
            pages.setNotifications("UCuAXFkgsw1L7xaCfnd5JJOw", NotificationLevel.ALL)
            assertEquals(7, requests.size)
            requests.forEach { assertEquals(listOf("brand"), it.headers.getAll("X-Goog-PageId")) }
        }

    @Test
    fun changesAreNeverRepeated() =
        runTest {
            val pages = pages(status = HttpStatusCode.ServiceUnavailable, cookie = "SAPISID=secret")
            assertFailsWith<InnerTubeHttpException> { pages.setNotifications("UCuAXFkgsw1L7xaCfnd5JJOw", NotificationLevel.ALL) }
            assertEquals(1, requests.size)
        }

    @Test
    fun aRefusedCommentIsAnErrorDespiteTheStatus() =
        runTest {
            val pages = pages("""{"actionResult":{"status":"STATUS_FAILED"}}""", cookie = "SAPISID=secret")
            assertFailsWith<YouTubeActionRejectedException> { pages.comment("dQw4w9WgXcQ", "text") }
        }

    @Test
    fun suggestionsAreUnwrapped() =
        runTest {
            val pages = pages("""window.google.ac.h(["lin",[["linux",0],["linux mint",0]],{"k":1}])""")
            assertEquals(listOf("linux", "linux mint"), pages.suggestions("lin"))
            assertNull(requests.single().url.parameters["gl"])
        }

    @Test
    fun captionsAskForTimedJsonOnce() =
        runTest {
            val pages = pages("""{"events":[{"tStartMs":0,"dDurationMs":10,"segs":[{"utf8":"hi"}]}]}""")
            val track = CaptionTrack("English", "en", false, "https://www.youtube.com/api/timedtext?fmt=srv3&v=x")
            assertEquals(listOf(CaptionCue(0, 10, "hi")), pages.captions(track))
            assertEquals(
                listOf("json3"),
                requests
                    .single()
                    .url.parameters
                    .getAll("fmt"),
            )
        }

    private companion object {
        const val WARNING = """{"playabilityStatus":{"status":"CONTENT_CHECK_REQUIRED","reason":"Sensitive"}}"""
        const val EXTRAS =
            """{"playabilityStatus":{"status":"OK"},"captions":{"playerCaptionsTracklistRenderer":{"captionTracks":[{"name":{"simpleText":"English"},"languageCode":"en","baseUrl":"https://www.youtube.com/api/timedtext?v=video"}]}}}"""
    }
}
