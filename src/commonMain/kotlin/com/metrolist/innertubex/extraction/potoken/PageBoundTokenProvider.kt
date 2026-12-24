package com.metrolist.innertubex.extraction.potoken

import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.TokenProviderCapabilities
import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import com.metrolist.innertubex.w
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

private const val PAGE_BOUND_TOKEN_PROVIDER_TAG = "PageBoundTokenProvider"

/**
 * Mints PO tokens in a browser page the host keeps alive, such as a hidden WKWebView. On Android use
 * `WebViewTokenProvider`, which brings its own WebView.
 *
 * [userAgent] must be the one of the engine behind [runtime]. The caller keeps ownership of [httpClient].
 */
public class PageBoundTokenProvider(
    private val runtime: PageBoundPoTokenJavaScriptRuntime,
    private val httpClient: HttpClient,
    private val userAgent: String,
    private val logger: InnerTubeLogger = InnerTubeLogger.NONE,
) : TokenProvider {
    private var minter: PageBoundPoTokenMinter? = null
    private var playerRequestToken: String? = null

    // The cache serializes both callbacks, which makes it the only writer of the fields above.
    private val cache =
        PoTokenMintCache(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            logger = logger,
            mint = { request ->
                val visitorData = request.identity.visitorData
                val active = minter?.takeUnless { it.isExpired } ?: createMinter(request)
                val playerToken = playerRequestToken ?: active.generate(visitorData).also { playerRequestToken = it }
                MintedPoToken(PoTokenResult(playerToken, active.generate(request.videoId), visitorData), active.expiresAtMs)
            },
            reset = {
                minter = null
                playerRequestToken = null
                resetRuntime()
            },
        )

    /** A page that cannot be reset is reported by the next mint, which needs it. */
    private suspend fun resetRuntime() {
        if (!runtime.available) return
        try {
            runtime.reset()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logger.w(PAGE_BOUND_TOKEN_PROVIDER_TAG, "Page-bound runtime reset failed (${error::class.simpleName})")
        }
    }

    private suspend fun createMinter(request: PoTokenMintCache.Request): PageBoundPoTokenMinter {
        minter = null
        playerRequestToken = null
        return withTimeout(ATTESTATION_TIMEOUT) {
            PageBoundPoTokenMinter.create(
                httpClient = httpClient,
                runtime = runtime,
                visitorData = request.identity.visitorData,
                cookie = request.identity.cookie,
                videoId = request.videoId,
                userAgent = userAgent,
            )
        }.also { minter = it }
    }

    override val capabilities: TokenProviderCapabilities
        get() =
            TokenProviderCapabilities(
                providers = if (runtime.available) setOf(PoTokenProviderKind.WEBPAGE_ATTESTATION) else emptySet(),
                usesWebView = runtime.available,
            )

    override fun supportsPoTokenKinds(kinds: Set<PoTokenProviderKind>): Boolean =
        PoTokenProviderKind.WEBPAGE_ATTESTATION in kinds && runtime.potentiallyAvailable

    override fun peekCachedPoToken(
        videoId: String,
        visitorData: String,
        cookie: String?,
    ): PoTokenResult? = cache.peek(request(videoId, visitorData, cookie))

    override suspend fun getPoToken(
        videoId: String,
        visitorData: String,
        cookie: String?,
    ): PoTokenResult? = cache.get(request(videoId, visitorData, cookie))

    override suspend fun invalidateAttestation(): Unit = cache.invalidate()

    override suspend fun close(): Unit = cache.invalidate()

    private fun request(
        videoId: String,
        visitorData: String,
        cookie: String?,
    ) = PoTokenMintCache.Request(videoId, PoTokenMintCache.Identity(visitorData, cookie))

    private companion object {
        val ATTESTATION_TIMEOUT = 30.seconds
    }
}
