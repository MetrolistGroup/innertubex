package com.metrolist.innertubex.extraction

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import com.metrolist.innertubex.sabr.SabrBootstrap
import com.metrolist.innertubex.sabr.SabrFormatId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class YouTubeStreamsTest {
    private val innerTube =
        InnerTube(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })).apply {
            replaceSession("SAPISID=s", "visitor", null, "0", useLoginForBrowse = false)
        }
    private val overrides = mutableListOf<String?>()

    private fun streams(extract: (ContentHints) -> ExtractedStream?) =
        YouTubeStreams(
            innerTube = innerTube,
            extractor =
                object : StreamExtractor {
                    override suspend fun prewarm() = Unit

                    override suspend fun extract(
                        videoId: String,
                        hints: ContentHints,
                        excludedClients: Set<String>,
                        audioQuality: AudioQuality,
                        clientPlaybackNonce: String,
                    ): ExtractedStream? {
                        overrides += hints.playbackClientOverrideId
                        return extract(hints)
                    }
                },
            tokenProvider = null,
            logger = InnerTubeLogger.NONE,
            dispose = {},
        )

    private fun stream(
        mimeType: String = "audio/webm",
        sabr: SabrBootstrap? = null,
    ) = ExtractedStream(
        videoId = VIDEO,
        audioUrl = "https://example.googlevideo.com/videoplayback",
        headers = emptyMap(),
        loudnessDb = null,
        expiresAt = null,
        contentLengthBytes = null,
        itag = 251,
        mimeType = mimeType,
        codecs = null,
        bitrate = null,
        sampleRate = null,
        clientName = "WEB_REMIX",
        profileId = "WEB_REMIX_SABR__nopo",
        requireBoundedRange = false,
        rangeChunkSizeBytes = 0,
        sabrBootstrap = sabr,
    )

    private fun bootstrap(poToken: ByteArray? = null) =
        SabrBootstrap(
            videoId = VIDEO,
            serverAbrStreamingUrl = "https://example.googlevideo.com/videoplayback",
            videoPlaybackUstreamerConfig = byteArrayOf(1),
            clientName = 67,
            clientVersion = "1",
            audioFormat = SabrFormatId(251, 0, null),
            discardVideoFormat = SabrFormatId(160, 0, null),
            discardVideoHeight = 144,
            durationMs = 1_000,
            contentLengthBytes = null,
            mimeType = "audio/webm",
            poToken = poToken,
            tokenVisitorData = "visitor",
        )

    private fun unavailable(reason: StreamResolveException.Reason = StreamResolveException.Reason.UNAVAILABLE): Nothing =
        throw StreamResolveException(reason, "first")

    @Test
    fun namesTheTransport() =
        runTest {
            assertIs<PlayableStream.Direct>(streams { stream() }.resolve(VIDEO))
            assertIs<PlayableStream.Hls>(streams { stream("application/x-mpegURL") }.resolve(VIDEO))
            assertIs<PlayableStream.Sabr>(streams { stream(sabr = bootstrap()) }.resolve(VIDEO))
        }

    @Test
    fun triesTheMobileWebClientWhenTheUsualOnesFail() =
        runTest {
            streams { if (it.playbackClientOverrideId == null) unavailable() else stream(sabr = bootstrap()) }.resolve(VIDEO)
            assertEquals(listOf(null, "MWEB_SABR"), overrides)
        }

    @Test
    fun reportsTheFirstFailure() =
        runTest {
            val error =
                assertFailsWith<StreamResolveException> {
                    streams {
                        if (it.playbackClientOverrideId ==
                            null
                        ) {
                            unavailable()
                        } else {
                            throw StreamResolveException(StreamResolveException.Reason.UNKNOWN, "second")
                        }
                    }.resolve(VIDEO)
                }
            assertEquals("first", error.message)
        }

    @Test
    fun anotherClientIsNotTriedWhereItCannotHelp() =
        runTest {
            for (reason in listOf(StreamResolveException.Reason.NETWORK, StreamResolveException.Reason.AGE_RESTRICTED)) {
                assertFailsWith<StreamResolveException> { streams { unavailable(reason) }.resolve(VIDEO) }
            }
            assertFailsWith<StreamResolveException> {
                streams { unavailable() }.resolve(VIDEO, excludedClients = setOf("MWEB_SABR__nopo"))
            }
            assertFailsWith<StreamResolveException> {
                streams { unavailable() }.resolve(VIDEO, ContentHints(playbackClientOverrideId = "IOS"))
            }
            assertEquals(listOf(null, null, null, "IOS"), overrides)
        }

    private class Tokens(
        private val token: String = "AQID",
        private val visitor: String? = null,
        private val beforeReturn: () -> Unit = {},
    ) : TokenProvider {
        val cookies = mutableListOf<String?>()
        override val capabilities =
            TokenProviderCapabilities(setOf(PoTokenProviderKind.WEB_BOTGUARD, PoTokenProviderKind.WEBPAGE_ATTESTATION))

        override suspend fun getPoToken(
            videoId: String,
            visitorData: String,
            cookie: String?,
        ): PoTokenResult {
            cookies += cookie
            beforeReturn()
            return PoTokenResult("player", token, visitor ?: visitorData)
        }
    }

    private fun supplier(
        tokens: TokenProvider,
        profileId: String = "WEB_REMIX_SABR__nopo",
    ) = streamingTokenSupplier(bootstrap(), profileId, innerTube, tokens)

    @Test
    fun lateTokensAreDecodedAndBoundToTheRequestingIdentity() =
        runTest {
            val signedIn = Tokens()
            assertContentEquals(byteArrayOf(1, 2, 3), assertNotNull(supplier(signedIn)).invoke())
            assertEquals(listOf<String?>("SAPISID=s"), signedIn.cookies)
            // Anonymous clients must not mix the account into the attestation.
            val anonymous = Tokens()
            assertNotNull(supplier(anonymous, "VISIONOS_SABR__nopo")).invoke()
            assertEquals(listOf<String?>(null), anonymous.cookies)
        }

    @Test
    fun lateTokensSurviveTheFirstVisitorData() =
        runTest {
            innerTube.replaceSession("SAPISID=s", null, null, "0", useLoginForBrowse = false)
            val supplier = assertNotNull(streamingTokenSupplier(bootstrap(), "WEB_REMIX_SABR__nopo", innerTube, Tokens()))
            innerTube.visitorData = "visitor"
            assertNotNull(supplier())
            assertNotNull(supplier())
            innerTube.cookie = "SAPISID=other"
            assertNull(supplier())
        }

    @Test
    fun unusableLateTokensAreDropped() =
        runTest {
            assertNull(assertNotNull(supplier(Tokens(token = "not base64!"))).invoke())
            assertNull(assertNotNull(supplier(Tokens(visitor = "someone else"))).invoke())
            assertNull(assertNotNull(supplier(Tokens(beforeReturn = { innerTube.cookie = "SAPISID=new" }))).invoke())
        }

    @Test
    fun noSupplierWhenItCouldNotHelp() {
        assertNull(streamingTokenSupplier(bootstrap(poToken = byteArrayOf(1)), "WEB_REMIX_SABR__po", innerTube, Tokens()))
        assertNull(streamingTokenSupplier(bootstrap(), "WEB_REMIX_SABR__nopo", innerTube, null))
        assertNull(supplier(Tokens(), "UNKNOWN__nopo"))
    }

    private companion object {
        const val VIDEO = "JDfo2Lc7iLU"
    }
}
