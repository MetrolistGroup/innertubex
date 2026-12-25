package com.metrolist.innertubex.extraction

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.extraction.strategy.ContentAwareFallbackStrategy
import com.metrolist.innertubex.models.response.PlayerResponse
import com.metrolist.innertubex.utils.canCloseConnections
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource

class TokenlessVisitorsTest {
    @Test
    fun firstWorkingVisitorReplacesTheRefusedOne() =
        runBlocking {
            val visitors = visitors("first", "second", "third")
            assertEquals("session", visitors.visitorFor("session"))
            assertEquals("played", visitors.replace("session") { visitor -> "played".takeIf { visitor == "second" } })
            assertEquals("second", visitors.visitorFor("session"))
        }

    @Test
    fun refusalOfEveryVisitorPausesReplacement() =
        runBlocking {
            val time = TestTimeSource()
            var fetches = 0
            val visitors = TokenlessVisitors(time) { "visitor-${fetches++}" }
            assertNull(visitors.replace("session") { null })
            assertEquals(3, fetches)
            assertNull(visitors.replace("session") { "played" })
            assertEquals(3, fetches)
            assertEquals("session", visitors.visitorFor("session"))
            time += 6.minutes
            assertEquals("played", visitors.replace("session") { "played" })
        }

    @Test
    fun concurrentRefusalsShareOneReplacement() =
        runBlocking {
            var fetches = 0
            val visitors = TokenlessVisitors { "visitor-${fetches++}" }
            val used = List(4) { async { visitors.replace("session") { it } } }.awaitAll()
            assertEquals(1, fetches)
            assertEquals(List(4) { "visitor-0" }, used)
        }

    @Test
    fun replacementThatAnotherClientRefusesIsReplacedInTurn() =
        runBlocking {
            val visitors = visitors("first", "first", "second")
            assertEquals("first", visitors.replace("session") { it })
            assertEquals("second", visitors.replace("session") { visitor -> visitor.takeIf { it != "first" } })
            assertEquals("second", visitors.visitorFor("session"))
        }

    @Test
    fun missingVisitorsAreNotAttempted() =
        runBlocking {
            val attempts = mutableListOf<String>()
            val visitors = visitors(null, "", "session")
            assertNull(
                visitors.replace("session") {
                    attempts += it
                    "played"
                },
            )
            assertTrue(attempts.isEmpty())
        }

    @Test
    fun visitorAnsweredWithBadRequestIsReplacedAndTheSessionKeepsItsOwn() =
        withYouTube({ if (it.visitor == "session") respond("{}", HttpStatusCode.BadRequest) else json(DIRECT) }) {
            repeat(2) { assertEquals("VISIONOS_0_1__nopo", play().profileId) }
            assertEquals("session", tube.visitorData)
            assertEquals(1, visitorRequests)
            assertEquals("fresh-1", players.last().visitor)
        }

    @Test
    fun visitorAnsweredWithoutStatusIsReplaced() =
        withYouTube({ if (it.visitor == "session") json("{}") else json(DIRECT) }) {
            assertEquals("VISIONOS_0_1__nopo", play().profileId)
            assertEquals(1, visitorRequests)
        }

    @Test
    fun sabrVisitorThatNeedsAPoTokenIsReplacedOnce() =
        withYouTube({ json(sabr(it.visitor)) }, mediaStatus = {
            if ("session" in
                it
            ) {
                HttpStatusCode.Forbidden
            } else {
                HttpStatusCode.PartialContent
            }
        }) {
            repeat(2) { assertEquals("VISIONOS_SABR__nopo", play(ContentHints(sabrFirst = true)).profileId) }
            assertEquals(1, visitorRequests)
            assertEquals(listOf("session", "fresh-1", "fresh-1"), players.map { it.visitor })
            // The visitor that worked is not checked again.
            assertEquals(2, mediaRequests)
        }

    @Test
    fun replacementRefusedOnItsConnectionIsRepeatedToo() =
        withYouTube(
            { json(if (it.number == 2 && canCloseConnections) BOT_CHECK else sabr(it.visitor)) },
            mediaStatus = { if ("session" in it) HttpStatusCode.Forbidden else HttpStatusCode.PartialContent },
        ) {
            assertEquals("VISIONOS_SABR__nopo", play(ContentHints(sabrFirst = true)).profileId)
            assertEquals("fresh-1", players.last().visitor)
            assertEquals(1, visitorRequests)
        }

    @Test
    fun unavailableVideoStillReplacesAVisitorThatGetsNoAnswer() =
        withYouTube({ if (it.visitor == "session") respond("{}", HttpStatusCode.BadRequest) else json(UNPLAYABLE) }) {
            assertFailsWith<StreamResolveException> { play(ContentHints(playbackClientOverrideId = "VISIONOS_0_1")) }
            assertEquals(1, visitorRequests)
        }

    @Test
    fun unansweredMediaCheckKeepsTheStream() =
        withYouTube({ json(sabr(it.visitor)) }, mediaStatus = { HttpStatusCode.ServiceUnavailable }) {
            assertEquals("VISIONOS_SABR__nopo", play(ContentHints(sabrFirst = true)).profileId)
            assertEquals(0, visitorRequests)
        }

    @Test
    fun refusedConnectionIsRepeatedWithTheSameVisitor() =
        withYouTube({ json(if (it.number == 1 && canCloseConnections) BOT_CHECK else DIRECT) }) {
            assertEquals("VISIONOS_0_1__nopo", play().profileId)
            assertEquals(List(if (canCloseConnections) 2 else 1) { "session" }, players.map { it.visitor })
            assertEquals(0, visitorRequests)
        }

    @Test
    fun everyAnonymousRequestAsksForItsOwnConnection() =
        withYouTube({ json(DIRECT) }) {
            play()
            assertEquals("close".takeIf { canCloseConnections }, players.single().connection)
        }

    @Test
    fun unavailableVideoIsRepeatedOnceAndNeverReplacesTheVisitor() =
        withYouTube({ json(UNPLAYABLE) }) {
            assertFailsWith<StreamResolveException> { play(ContentHints(playbackClientOverrideId = "VISIONOS_0_1")) }
            assertEquals(if (canCloseConnections) 2 else 1, players.size)
            assertEquals(0, visitorRequests)
        }

    @Test
    fun ageGateIsNeitherRepeatedNorBlamedOnTheVisitor() =
        withYouTube({ json(AGE_GATE) }) {
            assertFailsWith<StreamResolveException> { play(ContentHints(playbackClientOverrideId = "VISIONOS_0_1")) }
            assertEquals(1, players.size)
            assertEquals(0, visitorRequests)
        }

    @Test
    fun coldStartFetchesAVisitorInsteadOfTheWatchPage() =
        withYouTube({ json(DIRECT) }, sessionVisitor = null) {
            assertEquals("VISIONOS_0_1__nopo", play().profileId)
            assertEquals("fresh-1", players.single().visitor)
            assertEquals(0, watchPages)
        }

    @Test
    fun forcedClientThatNeedsNoPlayerScriptSkipsTheWatchPage() =
        withYouTube({ json(DIRECT) }, sessionVisitor = null) {
            assertEquals("VISIONOS_0_1__nopo", play(ContentHints(playbackClientOverrideId = "VISIONOS_0_1")).profileId)
            assertEquals(0, watchPages)
        }

    @Test
    fun forcedClientTakesTheVisitorFromTheWatchPageWhenNoneCanBeFetched() =
        withYouTube(
            { json(if (it.visitor == "watch-visitor") DIRECT else UNPLAYABLE) },
            sessionVisitor = null,
            fetchedVisitors = false,
            watchVisitor = "watch-visitor",
        ) {
            assertEquals("VISIONOS_0_1__nopo", play(ContentHints(playbackClientOverrideId = "VISIONOS_0_1")).profileId)
            assertEquals(1, watchPages)
        }

    @Test
    fun abandonedVisitorFetchPublishesNothing() =
        runBlocking {
            val asked = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            val client =
                HttpClient(
                    MockEngine {
                        asked.complete(Unit)
                        answer.await()
                        respond(serviceWorker("late"))
                    },
                )
            val tube = InnerTube(client, retryDelay = {})
            try {
                val session = tube.sessionSnapshot()
                val waiter = async { tube.fetchFreshVisitorData(session) }
                asked.await()
                tube.abandonVisitorDataFetch(session)
                answer.complete(Unit)
                assertNull(waiter.await())
                assertNull(tube.visitorData)
            } finally {
                tube.close()
                client.close()
            }
        }

    private fun visitors(vararg fetched: String?): TokenlessVisitors {
        val remaining = fetched.toMutableList()
        return TokenlessVisitors { remaining.removeFirst() }
    }

    private class PlayerRequest(
        val number: Int,
        val visitor: String?,
        val connection: String?,
    )

    private class YouTube(
        player: MockRequestHandleScope.(PlayerRequest) -> HttpResponseData,
        mediaStatus: (url: String) -> HttpStatusCode,
        sessionVisitor: String?,
        fetchedVisitors: Boolean,
        watchVisitor: String?,
    ) {
        val players = mutableListOf<PlayerRequest>()
        var visitorRequests = 0
        var mediaRequests = 0
        var watchPages = 0
        val client =
            HttpClient(
                MockEngine { request ->
                    when {
                        request.url.host.endsWith("googlevideo.com") -> {
                            mediaRequests++
                            respond("x", mediaStatus(request.url.toString()))
                        }

                        request.url.encodedPath.endsWith("/player") -> {
                            players += PlayerRequest(players.size + 1, request.visitor(), request.headers[HttpHeaders.Connection])
                            player(players.last())
                        }

                        !fetchedVisitors -> {
                            respond("", HttpStatusCode.ServiceUnavailable)
                        }

                        else -> {
                            respond(serviceWorker("fresh-${++visitorRequests}"))
                        }
                    }
                },
            ) { install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) } }
        val tube = InnerTube(client, retryDelay = {}).also { it.visitorData = sessionVisitor }
        private val extractor =
            InnerTubeExtractor(
                object : YtConfigParser {
                    override suspend fun fetchConfig(
                        videoId: String,
                        useLoginCookies: Boolean,
                    ): PlayerConfig {
                        watchPages++
                        return PlayerConfig(
                            "https://www.youtube.com/s/player/test/base.js",
                            123,
                            watchVisitor ?: error("Fixture watch page failure"),
                            null,
                        )
                    }
                },
                PlayerClientDirector(tube, ContentAwareFallbackStrategy(), UnavailableTokenProvider),
                NoCipher,
                tube,
            )

        suspend fun play(hints: ContentHints = ContentHints()): ExtractedStream = assertNotNull(extractor.extract("video", hints))

        private fun HttpRequestData.visitor() = headers["X-Goog-Visitor-Id"]
    }

    private object NoCipher : ExtractionCipherService {
        override suspend fun initialize() = Unit

        override suspend fun preloadPlayerCode(playerUrl: String) = Unit

        override suspend fun prewarmEjs() = Unit

        override suspend fun processFormats(
            playerUrl: String,
            formats: List<PlayerResponse.StreamingData.Format>,
        ) = formats
    }

    private fun withYouTube(
        player: MockRequestHandleScope.(PlayerRequest) -> HttpResponseData,
        mediaStatus: (url: String) -> HttpStatusCode = { HttpStatusCode.PartialContent },
        sessionVisitor: String? = "session",
        fetchedVisitors: Boolean = true,
        watchVisitor: String? = null,
        test: suspend YouTube.() -> Unit,
    ) = runBlocking {
        val youTube = YouTube(player, mediaStatus, sessionVisitor, fetchedVisitors, watchVisitor)
        try {
            youTube.test()
        } finally {
            youTube.client.close()
        }
    }

    private companion object {
        fun serviceWorker(visitor: String) = ")]}'\n[[0,0,[[[${"0,".repeat(13)}\"$visitor\"]]]]]"

        const val UNPLAYABLE = """{"playabilityStatus":{"status":"UNPLAYABLE"}}"""
        const val BOT_CHECK = """{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
        const val AGE_GATE = """{"playabilityStatus":{"status":"AGE_VERIFICATION_REQUIRED"}}"""
        const val DIRECT =
            """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"itag":140,"url":"https://r1.googlevideo.com/videoplayback?id=synthetic","mimeType":"audio/mp4","bitrate":128000,"contentLength":"3000000"}]}}"""

        fun sabr(visitor: String?) =
            """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"video","lengthSeconds":"180"},"streamingData":{"serverAbrStreamingUrl":"https://r1.googlevideo.com/videoplayback","adaptiveFormats":[{"itag":140,"url":"https://r1.googlevideo.com/videoplayback?id=$visitor","mimeType":"audio/mp4","bitrate":128000,"contentLength":"3000000","lastModified":"1700000000000000"},{"itag":160,"mimeType":"video/mp4","bitrate":100000,"width":256,"height":144,"lastModified":"1700000000000000"}]},"playerConfig":{"mediaCommonConfig":{"mediaUstreamerRequestConfig":{"videoPlaybackUstreamerConfig":"AQID"}}}}"""

        fun MockRequestHandleScope.json(body: String) = respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
    }
}
