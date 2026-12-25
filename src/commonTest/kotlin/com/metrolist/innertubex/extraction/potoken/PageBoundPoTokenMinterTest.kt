package com.metrolist.innertubex.extraction.potoken

import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PageBoundPoTokenMinterTest {
    /** Settles every promise at once, the way a page would by the first poll. */
    private class FakePage(
        var generation: Long = 0,
    ) : PageBoundPoTokenJavaScriptRuntime {
        val started = mutableListOf<String>()
        override var available = true
        override val pageGeneration: Long get() = generation

        override suspend fun evaluate(script: String): String {
            if (!script.startsWith("JSON.stringify")) {
                started += script
                return "started"
            }
            val value =
                when {
                    "__innertubexSnapshot" in script -> "botguard"
                    "__innertubexToken" in script -> "1,2,3"
                    else -> "ready"
                }
            return """{"state":"ready","value":"$value"}"""
        }

        override suspend fun reset() = Unit
    }

    private val requests = mutableListOf<HttpRequestData>()
    private val challenge =
        """{\"bgChallenge\":{\"interpreterUrl\":{\"privateDoNotAccessOrElseTrustedResourceUrlWrappedValue\":""" +
            """\"//www.google.com/js/th/abcdefghijklmnopqrstuvwxyz.js\"},\"interpreterHash\":\"h\",\"program\":\"p\",\"globalName\":\"g\"}}"""

    private fun client(integrityStatus: HttpStatusCode = HttpStatusCode.OK) =
        HttpClient(
            MockEngine { request ->
                requests += request
                when {
                    request.url.encodedPath == "/watch" -> {
                        respond("""<script>ytcfg.set({"EVENT_ID":"event"});window.ytAtR = "$challenge";</script>""")
                    }

                    request.url.host == "www.google.com" -> {
                        respond("interpreter()")
                    }

                    else -> {
                        respond(
                            """["AQID",43200]""",
                            integrityStatus,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                }
            },
        )

    private fun provider(
        page: FakePage,
        http: HttpClient = client(),
    ) = PageBoundTokenProvider(page, http, userAgent = "engine-agent")

    @Test
    fun mintsBothTokensAndReusesTheAttestation() =
        runTest {
            val page = FakePage()
            val provider = provider(page)
            val first = provider.getPoToken("videoOne111", "visitor", "SID=1")
            provider.getPoToken("videoTwo222", "visitor", "SID=1")

            assertEquals("AQID", first?.streamingDataToken)
            assertEquals("visitor", first?.visitorData)
            assertEquals(3, requests.size)
            assertTrue(requests.all { it.headers[HttpHeaders.UserAgent] == "engine-agent" })
            // The login only goes to the watch page.
            assertEquals(listOf("SID=1; SOCS=CAI", null, null), requests.map { it.headers[HttpHeaders.Cookie] })
            // Snapshot, minter, the player token once, and one token per video.
            assertEquals(5, page.started.size)
        }

    @Test
    fun aReloadedPageNeedsANewAttestation() =
        runTest {
            val page = FakePage()
            val provider = provider(page)
            provider.getPoToken("videoOne111", "visitor", null)
            page.generation++
            provider.getPoToken("videoTwo222", "visitor", null)
            assertEquals(6, requests.size)
        }

    @Test
    fun aRefusedAttestationGivesNoToken() =
        runTest {
            assertNull(provider(FakePage(), client(HttpStatusCode.Forbidden)).getPoToken("videoOne111", "visitor", null))
        }

    @Test
    fun offersWebpageTokensOnlyWhileThePageRuns() {
        val page = FakePage()
        val provider = provider(page)
        assertTrue(provider.supportsPoTokenKinds(setOf(PoTokenProviderKind.WEBPAGE_ATTESTATION)))
        page.available = false
        assertTrue(provider.capabilities.providers.isEmpty())
    }
}
