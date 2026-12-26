package com.metrolist.innertubex.extraction

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.i
import com.metrolist.innertubex.sabr.ExperimentalSabrApi
import com.metrolist.innertubex.sabr.SabrAudioStream
import com.metrolist.innertubex.sabr.SabrBootstrap
import com.metrolist.innertubex.sabr.SabrChunk
import com.metrolist.innertubex.sabr.SabrResponseDiagnostics
import com.metrolist.innertubex.sabr.SabrVideoStream
import com.metrolist.innertubex.sabr.SabrVideoVariant
import kotlinx.coroutines.flow.Flow

private const val YOUTUBE_STREAMS_TAG = "YouTubeStreams"
private const val LAST_RESORT_CLIENT = "MWEB_SABR"
private val HLS_TYPES = listOf("application/x-mpegURL", "application/vnd.apple.mpegurl")

/** Something a player can open. [stream] has the formats, loudness, expiry and tracking addresses behind it. */
public sealed interface PlayableStream {
    public val stream: ExtractedStream

    /** Plain files. Send [ExtractedStream.headers] with every request. [videoUrl] is null for audio and muxed files. */
    public class Direct internal constructor(
        override val stream: ExtractedStream,
    ) : PlayableStream {
        public val audioUrl: String get() = stream.audioUrl
        public val videoUrl: String? get() = stream.videoUrl
    }

    /** An HLS playlist, which is how live videos arrive. */
    public class Hls internal constructor(
        override val stream: ExtractedStream,
    ) : PlayableStream {
        public val url: String get() = stream.audioUrl
    }

    /**
     * YouTube's segmented protocol. Each flow is one track from the given position; seek by collecting a new one.
     * PO tokens are attached on their own when the provider has them.
     */
    public class Sabr internal constructor(
        override val stream: ExtractedStream,
        public val bootstrap: SabrBootstrap,
        private val innerTube: InnerTube,
        private val logger: InnerTubeLogger,
        private val tokenSupplier: (suspend () -> ByteArray?)?,
    ) : PlayableStream {
        /** Video renditions, lowest first. Empty for audio. A player can switch between them at any segment. */
        public val videoVariants: List<SabrVideoVariant> get() = bootstrap.videoVariants

        /**
         * [playbackPositionMs] lets the stream pace itself to the player instead of downloading ahead without limit.
         * [onResponse] reports sizes and timings, which a bandwidth estimate can use.
         * [partialSegments] delivers each segment in pieces while it downloads, so playback can start on its first
         * frames. See [SabrChunk.isSegmentEnd].
         */
        @OptIn(ExperimentalSabrApi::class)
        public fun audio(
            startMs: Long = 0L,
            playbackPositionMs: (() -> Long)? = null,
            onResponse: ((SabrResponseDiagnostics) -> Unit)? = null,
            partialSegments: Boolean = false,
        ): Flow<SabrChunk> =
            SabrAudioStream(
                httpClient = innerTube.httpClient,
                bootstrap = bootstrap,
                playbackPositionMs = playbackPositionMs,
                onResponse = onResponse,
                initialPlayerTimeMs = startMs,
                logger = logger,
                tokenSupplier = tokenSupplier,
            ).chunks(partialSegments)

        /** Without a [variant] this plays the rendition the extraction selected. */
        @OptIn(ExperimentalSabrApi::class)
        public fun video(
            variant: SabrVideoVariant? = null,
            startMs: Long = 0L,
            playbackPositionMs: (() -> Long)? = null,
            onResponse: ((SabrResponseDiagnostics) -> Unit)? = null,
            partialSegments: Boolean = false,
        ): Flow<SabrChunk> =
            SabrVideoStream(
                httpClient = innerTube.httpClient,
                bootstrap = if (variant == null) bootstrap else bootstrap.withVideoVariant(variant),
                playbackPositionMs = playbackPositionMs,
                onResponse = onResponse,
                initialPlayerTimeMs = startMs,
                logger = logger,
                tokenSupplier = tokenSupplier,
            ).chunks(partialSegments)
    }
}

/**
 * Playable streams for YouTube and YouTube Music videos from one call. This wires up client selection, the player
 * cipher, PO tokens and transport selection. Build an [InnerTubeExtractor] yourself to replace any of those parts.
 *
 * Without a [tokenProvider] most videos still play, but some clients and long SABR sessions need one: use
 * `WebViewTokenProvider` on Android and `PageBoundTokenProvider` elsewhere. Create one instance per [innerTube] and
 * keep it, because player scripts and client health are cached in it.
 */
public class YouTubeStreams internal constructor(
    private val innerTube: InnerTube,
    private val extractor: StreamExtractor,
    private val tokenProvider: TokenProvider?,
    private val logger: InnerTubeLogger,
    private val dispose: suspend () -> Unit,
) {
    private constructor(
        innerTube: InnerTube,
        tokenProvider: TokenProvider?,
        logger: InnerTubeLogger,
        configs: RemotePlayerConfigStore,
        cipher: YouTubeCipherService,
    ) : this(
        innerTube = innerTube,
        extractor =
            InnerTubeExtractor(
                configParser = YtConfigParserImpl(innerTube.httpClient, innerTube, configs, logger, cipherService = cipher),
                cipherService = cipher,
                innerTube = innerTube,
                tokenProvider = tokenProvider,
                logger = logger,
            ),
        tokenProvider = tokenProvider,
        logger = logger,
        dispose = cipher::dispose,
    )

    private constructor(
        innerTube: InnerTube,
        tokenProvider: TokenProvider?,
        logger: InnerTubeLogger,
        configs: RemotePlayerConfigStore,
    ) : this(innerTube, tokenProvider, logger, configs, YouTubeCipherService(innerTube.httpClient, configs, logger))

    public constructor(
        innerTube: InnerTube,
        tokenProvider: TokenProvider? = null,
        logger: InnerTubeLogger = InnerTubeLogger.NONE,
        playerConfigs: PlayerConfigRepository = PlayerConfigRepository.disabled(),
    ) : this(innerTube, tokenProvider, logger, RemotePlayerConfigStore(innerTube.httpClient, playerConfigs, logger))

    /** Fetches what the first [resolve] would otherwise wait for. */
    public suspend fun prewarm(): Unit = extractor.prewarm()

    /**
     * Fetches what the first [resolve] with these [hints] waits for when no client needs a player script or PO token.
     * That is a few kilobytes, where the full [prewarm] loads a watch page and a script of more than a megabyte.
     */
    public suspend fun prewarm(hints: ContentHints): Unit = extractor.prewarm(hints)

    /**
     * Finds a stream for [videoId], or throws [StreamResolveException] with the reason there is none.
     *
     * After a stream fails during playback, call this again with its [ExtractedStream.profileId] in [excludedClients].
     */
    public suspend fun resolve(
        videoId: String,
        hints: ContentHints = ContentHints(),
        audioQuality: AudioQuality = AudioQuality.AUTO,
        excludedClients: Set<String> = emptySet(),
    ): PlayableStream {
        val stream =
            try {
                extractor.extract(videoId, hints, excludedClients, audioQuality)
            } catch (error: StreamResolveException) {
                extractWithLastResort(videoId, hints, audioQuality, excludedClients, error) ?: throw error
            }
        return playable(
            stream ?: throw StreamResolveException(StreamResolveException.Reason.NO_PLAYABLE_STREAM, "No playable stream"),
        )
    }

    /**
     * YouTube's bot check comes and goes per address, and while it is up the usual clients all report a video as
     * unavailable. The mobile web client still streams then. It is slower to start, so it only goes last.
     */
    private suspend fun extractWithLastResort(
        videoId: String,
        hints: ContentHints,
        audioQuality: AudioQuality,
        excludedClients: Set<String>,
        failure: StreamResolveException,
    ): ExtractedStream? {
        val worthRetrying =
            failure.reason == StreamResolveException.Reason.UNAVAILABLE ||
                failure.reason == StreamResolveException.Reason.NO_PLAYABLE_STREAM
        val excluded = excludedClients.any { it.substringBefore("__") == LAST_RESORT_CLIENT }
        if (!worthRetrying || excluded || !hints.allowSabr || hints.playbackClientOverrideId != null) return null
        logger.i(YOUTUBE_STREAMS_TAG, "Usual clients failed, trying $LAST_RESORT_CLIENT")
        return try {
            extractor.extract(videoId, hints.copy(playbackClientOverrideId = LAST_RESORT_CLIENT), excludedClients, audioQuality)
        } catch (_: StreamResolveException) {
            // The first failure describes the video better than the one of a forced client.
            null
        }
    }

    /** Wraps a stream from your own [StreamExtractor] call. */
    public fun playable(stream: ExtractedStream): PlayableStream {
        val bootstrap = stream.sabrVideoBootstrap ?: stream.sabrBootstrap
        return when {
            bootstrap != null -> {
                PlayableStream.Sabr(
                    stream = stream,
                    bootstrap = bootstrap,
                    innerTube = innerTube,
                    logger = logger,
                    tokenSupplier = streamingTokenSupplier(bootstrap, stream.profileId, innerTube, tokenProvider),
                )
            }

            stream.mimeType.isHls() -> {
                PlayableStream.Hls(stream)
            }

            else -> {
                PlayableStream.Direct(stream)
            }
        }
    }

    /** Frees the cached player scripts and closes the token provider. The caller keeps the [InnerTube]. */
    public suspend fun close() {
        dispose()
        tokenProvider?.close()
    }

    private fun String?.isHls(): Boolean = this != null && HLS_TYPES.any { startsWith(it, ignoreCase = true) }
}
