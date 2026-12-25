package com.metrolist.innertubex.extraction

import com.metrolist.innertubex.extraction.AudioQuality

public interface StreamExtractor {
    suspend fun prewarm()

    /** Like [prewarm]. Pass false for [mintPoToken] when the first stream needs no PO token, so no browser starts for it. */
    public suspend fun prewarm(mintPoToken: Boolean): Unit = prewarm()

    public suspend fun extract(
        videoId: String,
        hints: ContentHints,
        excludedClients: Set<String> = emptySet(),
        audioQuality: AudioQuality = AudioQuality.AUTO,
        clientPlaybackNonce: String = generateClientPlaybackNonce(),
    ): ExtractedStream?
}
