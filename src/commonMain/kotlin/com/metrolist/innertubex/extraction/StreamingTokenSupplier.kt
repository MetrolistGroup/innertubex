package com.metrolist.innertubex.extraction

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.extraction.strategy.PlaybackClientCatalog
import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import com.metrolist.innertubex.sabr.MAX_PO_TOKEN_BYTES
import com.metrolist.innertubex.sabr.SabrBootstrap
import com.metrolist.innertubex.sabr.SabrProtocolException
import com.metrolist.innertubex.sabr.decodeBase64Url
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Returns the `tokenSupplier` for the SABR streams of [bootstrap], or null when the session already has a token or
 * [provider] cannot mint one its client accepts.
 *
 * YouTube serves about a minute of media before it demands a PO token. Playback can therefore start at once and the
 * token joins when it is ready. Audio and video should share one supplier, so that they share one mint.
 *
 * [profileId] is [ExtractedStream.profileId]. The supplier stops returning tokens when the session of [innerTube]
 * changes, because a token only counts for the identity that requested the stream.
 */
public fun streamingTokenSupplier(
    bootstrap: SabrBootstrap,
    profileId: String,
    innerTube: InnerTube,
    provider: TokenProvider?,
): (suspend () -> ByteArray?)? {
    if (bootstrap.poToken != null || provider == null) return null
    val manifest = PlaybackClientCatalog.findManifest(profileId.substringBefore("__")) ?: return null
    // Native profiles that need no token declare no provider; page attestation is still worth a try there.
    val kinds =
        manifest.poTokens.gvs.providers
            .ifEmpty { setOf(PoTokenProviderKind.WEBPAGE_ATTESTATION) }
    if (!provider.supportsPoTokenKinds(kinds)) return null
    val session = innerTube.sessionSnapshot()
    val mintMutex = Mutex()

    // Fetching the first visitor data changes the session without changing who it belongs to.
    fun isCurrent(): Boolean {
        val current = innerTube.sessionSnapshot()
        if (current.generation == session.generation) return true
        val visitor = current.visitorData ?: return false
        return session.visitorData.isNullOrBlank() && innerTube.sessionSnapshotWithVisitorData(session, visitor) != null
    }
    return supplier@{
        mintMutex.withLock {
            if (!isCurrent() || !provider.supportsPoTokenKinds(kinds)) return@supplier null
            val visitor =
                bootstrap.tokenVisitorData?.takeIf(String::isNotBlank)
                    ?: innerTube.sessionSnapshot().visitorData?.takeIf(String::isNotBlank)
                    ?: innerTube.fetchFreshVisitorData(session)
                    ?: return@supplier null
            if (!isCurrent()) return@supplier null
            val cookie = session.cookie.takeIf { manifest.request.cookies }
            val result = provider.getPoToken(bootstrap.videoId, visitor, cookie, kinds)
            if (!isCurrent() || result?.visitorData != visitor || result.streamingDataToken.isBlank()) return@supplier null
            try {
                decodeBase64Url(result.streamingDataToken, fieldName = "poToken", maxDecodedBytes = MAX_PO_TOKEN_BYTES)
                    .takeIf { it.isNotEmpty() }
            } catch (_: SabrProtocolException) {
                null
            }
        }
    }
}
