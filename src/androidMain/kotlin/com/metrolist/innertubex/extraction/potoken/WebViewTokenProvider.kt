package com.metrolist.innertubex.extraction.potoken

import android.content.Context
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.TokenProviderCapabilities
import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import com.metrolist.innertubex.w
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext

/**
 * Mints PO tokens with BotGuard in a WebView that runs in its own process and stops after six idle minutes.
 * Pass one instance to the extractor and keep it for the life of the process.
 */
public class WebViewTokenProvider(
    context: Context,
    private val logger: InnerTubeLogger = InnerTubeLogger.NONE,
    serviceClass: Class<out WebViewPoTokenService> = WebViewPoTokenService::class.java,
) : TokenProvider {
    // Confined to the main thread, like the binder callbacks it waits for.
    private val remote = RemotePoTokenMinter(context.applicationContext, serviceClass)
    private val cache =
        PoTokenMintCache(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            logger = logger,
            mint = { remote.mint(it) },
            reset = { withContext(Dispatchers.Main.immediate) { remote.close() } },
        )

    override val capabilities: TokenProviderCapabilities =
        TokenProviderCapabilities(
            providers = setOf(PoTokenProviderKind.WEB_BOTGUARD, PoTokenProviderKind.WEBPAGE_ATTESTATION),
            usesWebView = true,
        )

    /** Starts the token process ahead of the first mint. */
    override suspend fun prewarm(cookie: String?) {
        withContext(Dispatchers.Main.immediate) {
            try {
                remote.prewarm()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                remote.close()
                logger.w(TAG, "PO token service prewarm failed (${error::class.simpleName})")
            }
        }
    }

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
        const val TAG = "WebViewTokenProvider"
    }
}
