package com.metrolist.innertubex.extraction

import com.metrolist.innertubex.extraction.AudioQuality

public interface StreamExtractor {
    suspend fun prewarm()

    /** Like [prewarm]. Pass false for [mintPoToken] when the first stream needs no PO token, so no browser starts for it. */
    public suspend fun prewarm(mintPoToken: Boolean): Unit = prewarm()

    /**
     * Prepares only what the clients that need no player script or PO token use for [hints]: a visitor ID that YouTube
     * accepts and that gets media. It costs a few kilobytes, so apps can call it at every start.
     */
    public suspend fun prewarm(hints: ContentHints): Unit = prewarm(mintPoToken = false)

    public suspend fun extract(
        videoId: String,
        hints: ContentHints,
        excludedClients: Set<String> = emptySet(),
        audioQuality: AudioQuality = AudioQuality.AUTO,
        clientPlaybackNonce: String = generateClientPlaybackNonce(),
    ): ExtractedStream?
}
