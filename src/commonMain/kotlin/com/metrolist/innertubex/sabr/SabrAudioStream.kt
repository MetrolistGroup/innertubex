package com.metrolist.innertubex.sabr

import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.d
import com.metrolist.innertubex.e
import com.metrolist.innertubex.i
import com.metrolist.innertubex.w
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpResponseRedirectEvent
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.utils.unwrapCancellationException
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Fixed-format, audio-only SABR transport. */
@ExperimentalSabrApi
class SabrAudioStream(
    private val httpClient: HttpClient,
    private val bootstrap: SabrBootstrap,
    private val maxRequestsWithoutProgress: Int = 3,
    private val playbackPositionMs: (() -> Long)? = null,
    private val onResponse: ((SabrResponseDiagnostics) -> Unit)? = null,
    private val requestRetryDelay: suspend (Long) -> Unit = { delay(it) },
    private val initialPlayerTimeMs: Long = 0,
    private val logger: InnerTubeLogger = InnerTubeLogger.NONE,
    private val tokenSupplier: (suspend () -> ByteArray?)? = null,
) {
    private val delegate =
        SabrMediaStream(
            httpClient = httpClient,
            bootstrap = bootstrap,
            mediaType = SabrMediaType.AUDIO,
            tokenSupplier = tokenSupplier,
            maxRequestsWithoutProgress = maxRequestsWithoutProgress,
            playbackPositionMs = playbackPositionMs,
            onResponse = onResponse,
            requestRetryDelay = requestRetryDelay,
            initialPlayerTimeMs = initialPlayerTimeMs,
            logger = logger,
        )

    fun bytes(): Flow<ByteArray> = chunks().map { it.data }

    /** Emits one complete segment per chunk. */
    fun chunks(): Flow<SabrChunk> = chunks(partialSegments = false)

    /**
     * With [partialSegments] a segment arrives in consecutive pieces as it downloads, so a player can start on its
     * first frames. The last piece has [SabrChunk.isSegmentEnd] set. A retried request does not repeat bytes.
     */
    fun chunks(partialSegments: Boolean): Flow<SabrChunk> = delegate.chunks(partialSegments)
}

/** Fixed-format SABR video transport synchronized to an external playback clock. */
@ExperimentalSabrApi
class SabrVideoStream(
    httpClient: HttpClient,
    bootstrap: SabrBootstrap,
    maxRequestsWithoutProgress: Int = 3,
    playbackPositionMs: (() -> Long)? = null,
    onResponse: ((SabrResponseDiagnostics) -> Unit)? = null,
    requestRetryDelay: suspend (Long) -> Unit = { delay(it) },
    initialPlayerTimeMs: Long = 0,
    logger: InnerTubeLogger = InnerTubeLogger.NONE,
    private val tokenSupplier: (suspend () -> ByteArray?)? = null,
) {
    private val delegate =
        SabrMediaStream(
            httpClient = httpClient,
            bootstrap = bootstrap,
            mediaType = SabrMediaType.VIDEO,
            tokenSupplier = tokenSupplier,
            maxRequestsWithoutProgress = maxRequestsWithoutProgress,
            playbackPositionMs = playbackPositionMs,
            onResponse = onResponse,
            requestRetryDelay = requestRetryDelay,
            initialPlayerTimeMs = initialPlayerTimeMs,
            logger = logger,
        )

    fun bytes(): Flow<ByteArray> = chunks().map { it.data }

    /** Emits one complete segment per chunk. */
    fun chunks(): Flow<SabrChunk> = chunks(partialSegments = false)

    /**
     * With [partialSegments] a segment arrives in consecutive pieces as it downloads, so a player can start on its
     * first frames. The last piece has [SabrChunk.isSegmentEnd] set. A retried request does not repeat bytes.
     */
    fun chunks(partialSegments: Boolean): Flow<SabrChunk> = delegate.chunks(partialSegments)
}

private class SabrMediaStream(
    private val httpClient: HttpClient,
    private val bootstrap: SabrBootstrap,
    private val mediaType: SabrMediaType,
    private val maxRequestsWithoutProgress: Int,
    private val playbackPositionMs: (() -> Long)?,
    private val onResponse: ((SabrResponseDiagnostics) -> Unit)?,
    private val requestRetryDelay: suspend (Long) -> Unit,
    private val initialPlayerTimeMs: Long,
    private val logger: InnerTubeLogger,
    private val tokenSupplier: (suspend () -> ByteArray?)? = null,
) {
    private val selectedFormat =
        when (mediaType) {
            SabrMediaType.AUDIO -> bootstrap.audioFormat
            SabrMediaType.VIDEO -> requireNotNull(bootstrap.selectedVideoFormat) { "SABR video format is not selected" }
        }
    private val mediaLabel = mediaType.name.lowercase()
    private val tag = if (mediaType == SabrMediaType.AUDIO) "SabrAudioStream" else "SabrVideoStream"
    private val expectedContentLengthBytes =
        when (mediaType) {
            SabrMediaType.AUDIO -> bootstrap.contentLengthBytes
            SabrMediaType.VIDEO -> bootstrap.selectedVideoContentLengthBytes
        }

    fun chunks(partialSegments: Boolean): Flow<SabrChunk> = flow { emitAll(collectionChunks(partialSegments)) }

    private fun collectionChunks(partialSegments: Boolean): Flow<SabrChunk> {
        val session = StreamSession(partialSegments)
        return channelFlow {
            session.run(this)
        }.buffer(0).catch { error ->
            if (error is CancellationException) throw error
            onResponse?.invoke(
                SabrResponseDiagnostics(
                    requestNumber = session.requestNumber,
                    requestPlayerTimeMs = session.lastRequestPlayerTimeMs,
                    observedPlaybackPositionMs = session.lastObservedPlaybackPositionMs,
                    bufferedRanges = emptyList(),
                    receivedSequences = emptyList(),
                    receivedStartRanges = emptyList(),
                    receivedContentLengths = emptyList(),
                    initializationReceived = false,
                    playbackCookieSize = 0,
                    contextTypes = emptySet(),
                    activeContextTypes = emptySet(),
                    targetAudioReadaheadMs = 0L,
                    minAudioReadaheadMs = 0L,
                    maxTimeSinceLastRequestMs = 0L,
                    backoffTimeMs = 0L,
                    responseBytes = session.lastResponseBytes,
                    httpStatus = session.lastResponseStatus,
                    contentType = session.lastResponseContentType,
                    failureCategory = error.findSabrProtocolException()?.kind?.name ?: error::class.simpleName,
                    failureMessage = "SABR stream failed",
                ),
            )
            logger.e(
                tag,
                "SABR $mediaLabel stream failed",
                mediaId = bootstrap.videoId,
                details =
                    bootstrap.logDetails(selectedFormat, mediaType) +
                        buildMap {
                            put("failureType", error::class.simpleName ?: "Throwable")
                            error.findSabrProtocolException()?.let { failure ->
                                put("sabrKind", failure.kind.name)
                                failure.httpStatusCode?.let { put("httpStatus", it.toString()) }
                            }
                        },
            )
            // The type alone: transport messages can contain signed media URLs.
            throw if (error is SabrProtocolException) error else SabrProtocolException("SABR transport failed: ${error::class.simpleName}")
        }
    }

    private inner class StreamSession(
        private val partialSegments: Boolean,
    ) {
        var requestNumber = 0
        var lastResponseStatus: Int? = null
        var lastResponseContentType: String? = null
        var lastResponseBytes = 0L
        var lastRequestPlayerTimeMs = initialPlayerTimeMs
        var lastObservedPlaybackPositionMs: Long? = null

        private var poToken = bootstrap.poToken
        private var retryWithToken = false
        private lateinit var streamingUrl: String
        private val clampedInitialPlayerTimeMs = initialPlayerTimeMs.coerceIn(0L, (bootstrap.durationMs - 1L).coerceAtLeast(0L))
        private var playerTimeMs = clampedInitialPlayerTimeMs
        private var initialized = false
        private var initialization: SabrFormatInitialization? = null
        private var initSegmentEmitted = false
        private var initializationEnd = 0L

        /** The segment whose first [partialBytesSent] bytes were delivered. It survives a retried request. */
        private var partialHeader: SabrMediaHeader? = null
        private var partialBytesSent = 0
        private var playbackCookie: ByteArray? = null
        private var targetAudioReadaheadMs = 0L
        private var maxTimeSinceLastRequestMs = 0L
        private var lastRequestStarted = TimeSource.Monotonic.markNow()
        private var minAudioReadaheadMs = 0L
        private var bufferedRanges = emptyList<SabrBufferedRange>()
        private var firstBufferedSegment: SabrMediaHeader? = null
        private var backoffTimeMs = 0L
        private var requestsWithoutProgress = 0
        private var ended = false
        private var firstSequenceNumber: Int? = null
        private var lastSequenceNumber: Int? = null
        private var seekStartEstablished = false
        private var consecutiveTransientFailures = 0
        private var transientRetryCount = 0
        private var consecutiveRedirects = 0
        private var cumulativeMediaBytes = 0L
        private var cumulativeStreamBytes = 0L
        private var cumulativeSegmentCount = 0
        private var protectionPending = false
        private var protectionRetryCount = 0
        private var protectionRetryLimit: Int? = null
        private var omittedAllowancePending = false
        private var omittedProtectionPendingCount = 0
        private val contexts = mutableMapOf<Int, SabrContext>()
        private val activeContextTypes = mutableSetOf<Int>()
        private var retainedContextBytes = 0L
        private val requestWriter = ProtoWriter()
        private val readBuffer = ByteArray(64 * 1024)
        private val chunkEvents = ArrayDeque<SabrEvent>(8)
        private val enqueueEvent: (SabrEvent) -> Unit = chunkEvents::addLast

        private val processor =
            SabrUmpProcessor(
                shouldCollectMedia = { header ->
                    header.formatId.matches(selectedFormat) &&
                        (header.videoId == null || header.videoId == bootstrap.videoId)
                },
                shouldDiscardMedia = { header -> !header.isInitSegment && isAlreadyEmitted(header.sequenceNumber) },
                maxResponseMediaBytes = MAX_RESPONSE_MEDIA_BYTES,
                streamVideo = partialSegments && mediaType == SabrMediaType.VIDEO,
            )

        private fun hasReachedFinalSequence(): Boolean =
            initialization?.endSegmentNumber?.let { end -> lastSequenceNumber?.let { it >= end } == true } == true

        private fun isAlreadyEmitted(sequenceNumber: Int): Boolean =
            (seekStartEstablished && firstSequenceNumber?.let { sequenceNumber < it } == true) ||
                lastSequenceNumber?.let { last -> sequenceNumber >= checkNotNull(firstSequenceNumber) && sequenceNumber <= last } == true

        suspend fun run(scope: ProducerScope<SabrChunk>) {
            streamingUrl = requireAllowedSabrUrl(bootstrap.serverAbrStreamingUrl)
            val pendingToken =
                tokenSupplier?.takeIf { bootstrap.poToken == null }?.let { supplier ->
                    scope.async {
                        try {
                            withTimeoutOrNull(LATE_TOKEN_TIMEOUT_MS) {
                                supplier()?.takeIf { it.isNotEmpty() && it.size <= MAX_PO_TOKEN_BYTES }
                            }
                        } catch (cancelled: CancellationException) {
                            currentCoroutineContext().ensureActive()
                            null
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
            logger.i(
                tag,
                buildString {
                    append("Opened SABR $mediaLabel stream itag=${selectedFormat.itag}")
                    append(", duration=${bootstrap.durationMs}ms")
                    append(", poToken=${if (bootstrap.poToken == null) "missing" else "present"}")
                    append(", clientVersion=${bootstrap.clientVersion}.")
                },
                mediaId = bootstrap.videoId,
                details = bootstrap.logDetails(selectedFormat, mediaType),
            )
            httpClient.withRedirectsDisabled {
                while (
                    retryWithToken || (
                        !ended &&
                            !hasReachedFinalSequence() &&
                            (initialization?.endSegmentNumber != null || playerTimeMs < expectedDurationMs(initialization))
                    )
                ) {
                    retryWithToken = false
                    if (poToken == null && pendingToken != null &&
                        (
                            pendingToken.isCompleted ||
                                (requestNumber > 0 && playerTimeMs - clampedInitialPlayerTimeMs >= LATE_TOKEN_MEDIA_LIMIT_MS)
                        )
                    ) {
                        poToken = pendingToken.await()
                    }
                    if (requestNumber >= MAX_REQUEST_COUNT) {
                        throw SabrProtocolException("SABR exceeded $MAX_REQUEST_COUNT requests")
                    }
                    if (playbackPositionMs != null && targetAudioReadaheadMs > 0 && playerTimeMs > 0) {
                        awaitReadaheadCapacity(
                            downloadedPositionMs = playerTimeMs,
                            targetAudioReadaheadMs = targetAudioReadaheadMs,
                            deadline = heartbeatDeadline(lastRequestStarted, maxTimeSinceLastRequestMs),
                        )
                    }
                    if (backoffTimeMs > 0) {
                        val backoff = backoffTimeMs.coerceAtMost(MAX_BACKOFF_MS)
                        backoffTimeMs = 0L
                        val remaining = remainingWaitMs(heartbeatDeadline(lastRequestStarted, maxTimeSinceLastRequestMs))
                        delay(if (maxTimeSinceLastRequestMs > 0) minOf(backoff, remaining) else backoff)
                    }
                    if (executeNextRequest(this, scope, pendingToken)) continue
                }
            }

            if (protectionPending) {
                throw SabrProtocolException("SABR stream protection remains pending", SabrFailureKind.ATTESTATION_REQUIRED)
            }
            // Without a declared last segment, a track can end while the next segment is still arriving.
            partialHeader?.let { throw SabrProtocolException("SABR stream ended inside segment ${it.sequenceNumber}") }
            validateCompleteStream(
                initialization = initialization,
                initSegmentEmitted = initSegmentEmitted,
                lastSequenceNumber = lastSequenceNumber,
                downloadedDurationMs = playerTimeMs,
                emittedBytes = cumulativeStreamBytes,
            )
            logger.i(
                tag,
                "SABR $mediaLabel stream finished after $requestNumber UMP requests, " +
                    "$cumulativeSegmentCount segments, $cumulativeMediaBytes bytes.",
                mediaId = bootstrap.videoId,
                details =
                    mapOf(
                        "requestCount" to requestNumber.toString(),
                        "segments" to cumulativeSegmentCount.toString(),
                        "mediaBytes" to cumulativeMediaBytes.toString(),
                        "transientRetries" to transientRetryCount.toString(),
                        "protectionRetries" to protectionRetryCount.toString(),
                    ) + bootstrap.logDetails(selectedFormat, mediaType),
            )
            pendingToken?.cancel()
        }

        private suspend fun executeNextRequest(
            client: HttpClient,
            scope: ProducerScope<SabrChunk>,
            pendingToken: Deferred<ByteArray?>?,
        ): Boolean {
            val currentRequestNumber = requestNumber
            val observedPlaybackPositionMs = playbackPositionMs?.invoke()?.coerceAtLeast(0L)
            val requestPlayerTimeMs = playerTimeMs
            lastRequestPlayerTimeMs = requestPlayerTimeMs
            lastObservedPlaybackPositionMs = observedPlaybackPositionMs
            if (poToken == null && pendingToken?.isCompleted == true) {
                poToken = pendingToken.await()
            }
            val request =
                SabrProtoCodec.encodeRequest(
                    bootstrap = bootstrap,
                    playerTimeMs = requestPlayerTimeMs,
                    initialized = initialized,
                    bufferedRanges = bufferedRanges,
                    playbackCookie = playbackCookie,
                    contexts = contexts.values,
                    activeContextTypes = activeContextTypes,
                    mediaType = mediaType,
                    writer = requestWriter,
                    poToken = poToken,
                )
            lastRequestStarted = TimeSource.Monotonic.markNow()
            var retryableTransportFailure = true
            return try {
                client
                    .preparePost(withRequestNumber(streamingUrl, requestNumber++)) {
                        expectSuccess = false
                        attributes.put(SABR_REQUEST_ATTRIBUTE, Unit)
                        contentType(ContentType.parse(CONTENT_TYPE_PROTOBUF))
                        header(HttpHeaders.Accept, CONTENT_TYPE_UMP)
                        header(HttpHeaders.AcceptEncoding, "identity")
                        bootstrap.requestUserAgent?.let { header(HttpHeaders.UserAgent, it) }
                        bootstrap.requestOrigin?.let {
                            header(HttpHeaders.Origin, it)
                            header(HttpHeaders.Referrer, "$it/")
                        }
                        setBody(request)
                    }.execute { response ->
                        retryableTransportFailure = false
                        handleResponse(
                            response = response,
                            scope = scope,
                            currentRequestNumber = currentRequestNumber,
                            requestPlayerTimeMs = requestPlayerTimeMs,
                            observedPlaybackPositionMs = observedPlaybackPositionMs,
                            pendingToken = pendingToken,
                            markRetryableTransportFailure = { retryableTransportFailure = true },
                        )
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                handleTransportException(error, retryableTransportFailure)
            }
        }

        private suspend fun handleTransportException(
            error: Exception,
            retryableTransportFailure: Boolean,
        ): Boolean {
            if (
                !retryableTransportFailure ||
                (error !is IOException && error !is HttpRequestTimeoutException) ||
                ended || hasReachedFinalSequence() ||
                (initialization?.endSegmentNumber == null && playerTimeMs >= expectedDurationMs(initialization)) ||
                consecutiveTransientFailures >= MAX_TRANSIENT_RETRIES
            ) {
                throw error
            }
            consecutiveTransientFailures++
            transientRetryCount++
            logger.w(
                tag,
                "SABR transport error (${error::class.simpleName ?: "Exception"}) is transient; " +
                    "retry $consecutiveTransientFailures/$MAX_TRANSIENT_RETRIES.",
                mediaId = bootstrap.videoId,
                details =
                    buildMap {
                        put("exceptionType", error::class.simpleName ?: "Exception")
                        put("transientRetry", "$consecutiveTransientFailures/$MAX_TRANSIENT_RETRIES")
                        putAll(bootstrap.logDetails(selectedFormat, mediaType))
                    },
            )
            requestRetryDelay((RETRY_BASE_DELAY_MS shl (consecutiveTransientFailures - 1)).coerceAtMost(RETRY_MAX_DELAY_MS))
            return true
        }

        private suspend fun handleResponse(
            response: HttpResponse,
            scope: ProducerScope<SabrChunk>,
            currentRequestNumber: Int,
            requestPlayerTimeMs: Long,
            observedPlaybackPositionMs: Long?,
            pendingToken: Deferred<ByteArray?>?,
            markRetryableTransportFailure: () -> Unit,
        ): Boolean {
            lastResponseStatus = response.status.value
            lastResponseContentType = response.headers[HttpHeaders.ContentType]
            lastResponseBytes = 0L
            val channel = response.bodyAsChannel()
            if (!response.status.isSuccess()) {
                channel.cancel(null)
                return handleHttpFailure(response)
            }
            val responseContentType = response.headers[HttpHeaders.ContentType].orEmpty()
            if (!responseContentType.startsWith(CONTENT_TYPE_UMP)) {
                channel.cancel(null)
                throw SabrProtocolException("Unexpected SABR content type")
            }

            processor.resetForNextResponse()
            val state = ResponseState(requestPlayerTimeMs)
            val bodyFailure = readResponseBody(channel, scope, state)
            if (bodyFailure == null) {
                consecutiveTransientFailures = 0
                if (!state.responseRedirected) consecutiveRedirects = 0
            }
            recordEmittedSegments(state)
            updateProtectionState(state)
            emitResponseDiagnostics(response, currentRequestNumber, requestPlayerTimeMs, observedPlaybackPositionMs, state)

            if (poToken == null && pendingToken != null) {
                val protectionWouldStop = isProtectionStopping(state)
                val noProgressRetry = state.newSegmentCount == 0 && !ended && !state.responseRedirected
                val shouldRetry = protectionWouldStop || noProgressRetry
                if (pendingToken.isCompleted || shouldRetry) {
                    val supplied = pendingToken.await()
                    if (supplied != null) {
                        poToken = supplied
                        protectionRetryCount = 0
                        protectionRetryLimit = null
                        omittedProtectionPendingCount = 0
                        if (shouldRetry) {
                            ended = false
                            retryWithToken = true
                            return true
                        }
                    }
                }
            }

            validateProtectionAfterResponse(state)
            bodyFailure?.let {
                markRetryableTransportFailure()
                throw it
            }
            if (state.newSegmentCount == 0 && !ended) {
                handleNoProgressResponse(state)
            }
            return false
        }

        private suspend fun handleHttpFailure(response: HttpResponse): Boolean {
            val responseDetails =
                listOfNotNull(
                    response.headers[HttpHeaders.ContentType]?.let { "type=$it" },
                    response.headers[HttpHeaders.ContentLength]?.let { "length=$it" },
                    response.headers[HttpHeaders.Allow]?.let { "allow=$it" },
                    response.headers[HttpHeaders.Server]?.let { "server=$it" },
                ).joinToString()
            if (
                response.status.value in TRANSIENT_HTTP_STATUSES &&
                consecutiveTransientFailures < MAX_TRANSIENT_RETRIES
            ) {
                consecutiveTransientFailures++
                transientRetryCount++
                logger.w(
                    tag,
                    buildString {
                        append("SABR HTTP ${response.status.value} is transient; ")
                        append("retry $consecutiveTransientFailures/$MAX_TRANSIENT_RETRIES.")
                    },
                    mediaId = bootstrap.videoId,
                    details =
                        buildMap {
                            put("http", response.status.value.toString())
                            put("transientRetry", "$consecutiveTransientFailures/$MAX_TRANSIENT_RETRIES")
                            if (responseDetails.isNotEmpty()) put("responseHeaders", responseDetails)
                            putAll(bootstrap.logDetails(selectedFormat, mediaType))
                        },
                )
                val retryDelayMs =
                    response.headers[HttpHeaders.RetryAfter]
                        ?.toLongOrNull()
                        ?.times(1_000L)
                        ?.coerceIn(RETRY_BASE_DELAY_MS, RETRY_MAX_DELAY_MS)
                        ?: (RETRY_BASE_DELAY_MS shl (consecutiveTransientFailures - 1)).coerceAtMost(RETRY_MAX_DELAY_MS)
                requestRetryDelay(retryDelayMs)
                return true
            }
            throw SabrProtocolException(
                "SABR request failed with HTTP ${response.status.value}" +
                    responseDetails.takeIf(String::isNotEmpty)?.let { " ($it)" }.orEmpty(),
                httpStatusCode = response.status.value,
            )
        }

        private suspend fun readResponseBody(
            channel: ByteReadChannel,
            scope: ProducerScope<SabrChunk>,
            state: ResponseState,
        ): Throwable? {
            var drainTimedOut = false
            return try {
                while (!state.terminalProtection) {
                    // Only time spent waiting on the network counts; emitting can block on player readahead.
                    val readStart = TimeSource.Monotonic.markNow()
                    if (ended || (state.newSegmentCount > 0 && hasReachedFinalSequence())) {
                        if (state.trackEndDeadline == null) state.trackEndDeadline = readStart + TRACK_END_DRAIN_MS.milliseconds
                        val timeLeft = -checkNotNull(state.trackEndDeadline).elapsedNow()
                        if (withTimeoutOrNull(timeLeft) { channel.awaitContent() } == null) {
                            drainTimedOut = true
                            break
                        }
                    }
                    if (hasPendingOpening(state)) {
                        if (state.openingDeadline == null) {
                            state.openingDeadline = readStart + OPENING_REORDER_WAIT_MS.milliseconds
                        }
                        val timeLeft = -checkNotNull(state.openingDeadline).elapsedNow()
                        if (withTimeoutOrNull(timeLeft) { channel.awaitContent() } == null) {
                            state.networkReadMs += readStart.elapsedNow().inWholeMilliseconds
                            emitReadyMediaSegments(scope, state, establishFromMinimum = true)
                            continue
                        }
                    }
                    val count = channel.readAvailable(readBuffer, 0, readBuffer.size)
                    state.networkReadMs += readStart.elapsedNow().inWholeMilliseconds
                    if (count == -1) break
                    if (count == 0) continue
                    state.responseBytes += count
                    lastResponseBytes = state.responseBytes
                    try {
                        processor.feed(readBuffer, count, enqueueEvent)
                        while (chunkEvents.isNotEmpty()) {
                            processEvent(chunkEvents.removeFirst(), scope, state)
                            if (state.terminalProtection) break
                        }
                        if (partialSegments && !state.terminalProtection) emitPartialSegment(scope, state)
                    } finally {
                        chunkEvents.clear()
                    }
                }
                if (state.terminalProtection || ended || drainTimedOut) channel.cancel(null)
                if (!state.terminalProtection) {
                    if (!drainTimedOut) processor.finish()
                    emitReadyMediaSegments(scope, state, establishFromMinimum = true)
                }
                if (!state.terminalProtection && state.pendingMediaBySequence.isNotEmpty()) {
                    throw SabrProtocolException(
                        "SABR segment sequence gap: expected ${checkNotNull(lastSequenceNumber) + 1}, " +
                            "received ${state.pendingMediaBySequence.keys.minOrNull()}",
                    )
                }
                null
            } catch (cancelled: CancellationException) {
                channel.cancel(cancelled)
                // Ktor can cancel only the response when its body reader fails.
                currentCoroutineContext().ensureActive()
                val transportFailure = cancelled.unwrapCancellationException()
                if (transportFailure !is IOException && transportFailure !is HttpRequestTimeoutException) {
                    throw cancelled
                }
                transportFailure
            } catch (error: Throwable) {
                channel.cancel(error)
                if (error !is IOException && error !is HttpRequestTimeoutException) throw error
                error
            }
        }

        private suspend fun processEvent(
            event: SabrEvent,
            scope: ProducerScope<SabrChunk>,
            state: ResponseState,
        ) {
            when (event) {
                is SabrEvent.MediaHeader -> {
                    if (
                        !event.header.isInitSegment &&
                        event.header.formatId.matches(selectedFormat) &&
                        (event.header.videoId == null || event.header.videoId == bootstrap.videoId)
                    ) {
                        if (state.selectedHeaderSequences.size < MAX_HEADER_DIAGNOSTICS) {
                            state.selectedHeaderSequences += event.header.sequenceNumber
                            state.selectedHeaderStartRanges += event.header.startRange
                            state.selectedHeaderContentLengths += event.header.contentLength
                        }
                    } else if (!event.header.isInitSegment) {
                        state.unselectedHeaderCount++
                    }
                }

                is SabrEvent.Segment -> {
                    val segment = event.segment
                    if (segment.header.isInitSegment) {
                        state.responseInitializationReceived = true
                        state.responseInitSegmentCount++
                        if (state.responseInitSegmentCount > 1) {
                            throw SabrProtocolException("SABR returned duplicate initialization segments")
                        }
                        if (!initSegmentEmitted) {
                            scope.send(segment.toChunk())
                            initSegmentEmitted = true
                            initializationEnd = segment.header.startRange + segment.data.size
                            cumulativeStreamBytes += segment.data.size
                            emitAvailableMediaSegments(scope, state)
                        }
                    } else {
                        val sequenceNumber = segment.header.sequenceNumber
                        if (!isAlreadyEmitted(sequenceNumber)) {
                            if (state.pendingMediaBySequence.size >= MAX_PENDING_SEGMENTS) {
                                throw SabrProtocolException("SABR pending segment count exceeded the memory limit")
                            }
                            if (state.pendingMediaBySequence.put(sequenceNumber, segment) != null) {
                                throw SabrProtocolException("SABR returned duplicate segment $sequenceNumber")
                            }
                            if (initSegmentEmitted) {
                                emitAvailableMediaSegments(scope, state)
                            }
                        }
                    }
                }

                is SabrEvent.FormatInitialized -> {
                    val value = event.initialization
                    if (value?.formatId?.matches(selectedFormat) == true) {
                        initialized = true
                        initialization = value
                    }
                }

                is SabrEvent.NextRequestPolicy -> {
                    targetAudioReadaheadMs = event.targetAudioReadaheadMs
                    maxTimeSinceLastRequestMs = event.maxTimeSinceLastRequestMs
                    backoffTimeMs = event.backoffTimeMs
                    minAudioReadaheadMs = event.minAudioReadaheadMs
                    if ((event.playbackCookie?.size ?: 0) > MAX_PLAYBACK_COOKIE_BYTES) {
                        throw SabrProtocolException("SABR playback cookie exceeded the memory limit")
                    }
                    playbackCookie = event.playbackCookie
                }

                is SabrEvent.Redirect -> {
                    val nextUrl = requireAllowedSabrUrl(event.url)
                    if (nextUrl != streamingUrl) state.responseRedirected = true
                    streamingUrl = nextUrl
                }

                is SabrEvent.ContextUpdate -> {
                    val existing = contexts[event.context.type]
                    if (event.context.writePolicy != KEEP_EXISTING || existing == null) {
                        if (event.context.value.size > MAX_CONTEXT_VALUE_BYTES) {
                            throw SabrProtocolException("SABR context value exceeded the memory limit")
                        }
                        if (existing == null && contexts.size >= MAX_CONTEXT_COUNT) {
                            throw SabrProtocolException("SABR context count exceeded the memory limit")
                        }
                        val updatedContextBytes =
                            retainedContextBytes - (existing?.value?.size ?: 0) + event.context.value.size
                        if (updatedContextBytes > MAX_CONTEXT_BYTES) {
                            throw SabrProtocolException("SABR contexts exceeded the memory limit")
                        }
                        contexts[event.context.type] = event.context
                        retainedContextBytes = updatedContextBytes
                        if (event.context.sendByDefault) {
                            activeContextTypes += event.context.type
                        }
                    }
                }

                is SabrEvent.ContextSendingPolicy -> {
                    if (
                        event.start.size > MAX_CONTEXT_COUNT ||
                        event.stop.size > MAX_CONTEXT_COUNT ||
                        event.discard.size > MAX_CONTEXT_COUNT
                    ) {
                        throw SabrProtocolException("SABR context policy exceeded the type limit")
                    }
                    activeContextTypes += event.start
                    activeContextTypes -= event.stop
                    event.discard.forEach { type ->
                        activeContextTypes -= type
                        contexts.remove(type)?.let { retainedContextBytes -= it.value.size }
                    }
                    if (activeContextTypes.size > MAX_CONTEXT_COUNT) {
                        throw SabrProtocolException("SABR active context count exceeded the memory limit")
                    }
                }

                is SabrEvent.StreamProtectionStatus -> {
                    state.responseProtectionStatus = event.status
                    state.responseProtectionMaxRetries = event.maxRetries.takeIf { it >= 0 }
                    if (event.status >= PROTECTION_ATTESTATION_REQUIRED) state.terminalProtection = true
                }

                is SabrEvent.Error -> {
                    throw SabrProtocolException("SABR error ${event.type.orEmpty()} (${event.code})")
                }

                SabrEvent.ReloadPlayerResponse -> {
                    throw SabrProtocolException(
                        "SABR requested a fresh player response",
                        SabrFailureKind.RELOAD_PLAYER,
                    )
                }

                SabrEvent.EndOfTrack -> {
                    ended = true
                }
            }
        }

        private fun recordEmittedSegments(state: ResponseState) {
            if (state.newSegmentCount <= 0) return
            requestsWithoutProgress = 0
            consecutiveRedirects = 0
            if (firstBufferedSegment == null) firstBufferedSegment = state.firstNewSegmentHeader
            val first = checkNotNull(firstBufferedSegment)
            val last = checkNotNull(state.lastNewSegmentHeader)
            bufferedRanges =
                listOf(
                    SabrBufferedRange(
                        formatId = selectedFormat,
                        startTimeMs = first.startMs,
                        durationMs = (last.startMs + last.durationMs - first.startMs).coerceAtLeast(0L),
                        startSegmentIndex = first.sequenceNumber,
                        endSegmentIndex = last.sequenceNumber,
                    ),
                )
        }

        private suspend fun emitPartialSegment(
            scope: ProducerScope<SabrChunk>,
            state: ResponseState,
        ) {
            if (!initSegmentEmitted) return
            val finalSequence = initialization?.endSegmentNumber ?: Int.MAX_VALUE
            val partial =
                processor.partialSegment { header ->
                    // The stream ends after the final segment, so a later one would never get its last piece.
                    if (header.sequenceNumber <= finalSequence && isNextSegment(header, state)) sentBytesOf(header) else null
                } ?: return
            scope.send(partial.toChunk(offset = partialBytesSent, isSegmentEnd = false))
            partialHeader = partial.header
            partialBytesSent += partial.data.size
        }

        /** Whether the unfinished segment with this [header] is certain to be the one the stream emits next. */
        private fun isNextSegment(
            header: SabrMediaHeader,
            state: ResponseState,
        ): Boolean {
            if (header.isInitSegment) return false
            partialHeader?.let { return header.sequenceNumber == it.sequenceNumber }
            lastSequenceNumber?.let { return header.sequenceNumber == it + 1 }
            return if (state.requestPlayerTimeMs > 0L) coversSeek(header, state) else opensTrack(header)
        }

        /** Nothing can precede a segment that starts at the byte where initialization ends. */
        private fun opensTrack(header: SabrMediaHeader): Boolean =
            initializationEnd > 0L && header.startRange == initializationEnd && header.startMs <= START_TIME_TOLERANCE_MS &&
                header.checkedEndTimeMs() > 0L

        private fun coversSeek(
            header: SabrMediaHeader,
            state: ResponseState,
        ): Boolean =
            header.startMs - state.requestPlayerTimeMs <= START_TIME_TOLERANCE_MS &&
                state.requestPlayerTimeMs < header.checkedEndTimeMs()

        /** Bytes of this segment the consumer already has. A retry must resend the same segment for them to line up. */
        private fun sentBytesOf(header: SabrMediaHeader): Int {
            val partial = partialHeader ?: return 0
            if (
                header.sequenceNumber != partial.sequenceNumber ||
                header.startRange != partial.startRange ||
                header.contentLength != partial.contentLength
            ) {
                throw SabrProtocolException("SABR replaced segment ${partial.sequenceNumber} after part of it was delivered")
            }
            return partialBytesSent
        }

        private suspend fun emitMediaSegment(
            scope: ProducerScope<SabrChunk>,
            state: ResponseState,
            segment: SabrSegment,
        ) {
            if (firstSequenceNumber == null) {
                val startGapMs = segment.header.startMs - state.requestPlayerTimeMs
                if (startGapMs > START_TIME_TOLERANCE_MS || segment.header.checkedEndTimeMs() <= state.requestPlayerTimeMs) {
                    throw SabrProtocolException("SABR first media segment does not cover the requested start")
                }
            }
            // Streamed video keeps only its unsent suffix. A retried response can also include a replayed prefix.
            val size = if (segment.header.contentLength > 0) segment.header.contentLength.toInt() else segment.data.size
            val released = size - segment.data.size
            scope.send(segment.withoutFirst(sentBytesOf(segment.header) - released).toChunk(offset = partialBytesSent))
            partialHeader = null
            partialBytesSent = 0
            if (firstSequenceNumber == null) firstSequenceNumber = segment.header.sequenceNumber
            lastSequenceNumber = segment.header.sequenceNumber
            playerTimeMs = maxOf(playerTimeMs, segment.header.checkedEndTimeMs())
            cumulativeMediaBytes += size
            cumulativeStreamBytes += size
            cumulativeSegmentCount++
            if (state.firstNewSegmentHeader == null) state.firstNewSegmentHeader = segment.header
            state.lastNewSegmentHeader = segment.header
            state.newSegmentsBytes += size
            state.newSegmentCount++
        }

        private suspend fun emitReadyMediaSegments(
            scope: ProducerScope<SabrChunk>,
            state: ResponseState,
            initialSeekSequence: Int? = null,
            establishFromMinimum: Boolean = false,
        ) {
            if (!initSegmentEmitted && state.pendingMediaBySequence.isNotEmpty()) {
                throw SabrProtocolException("SABR media arrived without initialization")
            }
            if (lastSequenceNumber == null) {
                if (state.requestPlayerTimeMs > 0L) {
                    state.pendingMediaBySequence.entries.removeAll { it.value.header.checkedEndTimeMs() <= state.requestPlayerTimeMs }
                }
                initialSeekSequence?.let { seekSequence ->
                    state.pendingMediaBySequence.keys
                        .filter { it < seekSequence }
                        .forEach(state.pendingMediaBySequence::remove)
                }
                val opening =
                    state.pendingMediaBySequence.values
                        .firstOrNull { state.requestPlayerTimeMs <= 0L && opensTrack(it.header) }
                        ?.header
                        ?.sequenceNumber
                val firstSequence =
                    when {
                        initialSeekSequence != null -> initialSeekSequence

                        state.pendingMediaBySequence.containsKey(0) &&
                            (state.requestPlayerTimeMs <= 0L || establishFromMinimum) -> 0

                        opening != null -> opening

                        establishFromMinimum -> state.pendingMediaBySequence.keys.minOrNull()

                        else -> null
                    } ?: return
                emitMediaSegment(scope, state, checkNotNull(state.pendingMediaBySequence.remove(firstSequence)))
            }

            while (true) {
                val expectedSequence = checkNotNull(lastSequenceNumber) + 1
                val segment = state.pendingMediaBySequence.remove(expectedSequence) ?: break
                emitMediaSegment(scope, state, segment)
            }
        }

        private fun hasPendingOpening(state: ResponseState): Boolean {
            if (!initSegmentEmitted || firstSequenceNumber != null || state.requestPlayerTimeMs > 0L) return false
            val sequence = state.pendingMediaBySequence.keys.minOrNull() ?: return false
            val segment = state.pendingMediaBySequence.getValue(sequence)
            return segment.header.startMs <= START_TIME_TOLERANCE_MS && segment.header.checkedEndTimeMs() > 0L
        }

        private fun initialSeekSequence(state: ResponseState): Int? {
            if (firstSequenceNumber != null || state.requestPlayerTimeMs <= 0L) return null
            return state.pendingMediaBySequence.values
                .firstOrNull { pending -> isNextSegment(pending.header, state) }
                ?.header
                ?.sequenceNumber
        }

        private suspend fun emitAvailableMediaSegments(
            scope: ProducerScope<SabrChunk>,
            state: ResponseState,
        ) {
            val establishSeekSequence = initialSeekSequence(state)
            if (establishSeekSequence != null) seekStartEstablished = true
            emitReadyMediaSegments(scope, state, initialSeekSequence = establishSeekSequence)
        }

        private fun updateProtectionState(state: ResponseState) {
            when {
                state.responseProtectionStatus?.let { it >= PROTECTION_ATTESTATION_REQUIRED } == true -> {
                    protectionPending = true
                }

                state.responseProtectionStatus == PROTECTION_ATTESTATION_PENDING -> {
                    protectionPending = true
                    omittedAllowancePending = state.responseProtectionMaxRetries == null
                    state.responseProtectionMaxRetries?.let { protectionRetryLimit = it }
                }

                state.responseProtectionStatus == PROTECTION_ATTESTATION_ACCEPTED -> {
                    protectionPending = false
                    protectionRetryCount = 0
                    protectionRetryLimit = null
                    omittedAllowancePending = false
                }
            }
            if (protectionPending && state.responseProtectionStatus?.let { it >= PROTECTION_ATTESTATION_REQUIRED } != true) {
                protectionRetryCount++
                if (omittedAllowancePending) omittedProtectionPendingCount++
            }
        }

        private fun isProtectionStopping(state: ResponseState): Boolean {
            // Allow at most five responses while an omitted allowance is pending per stream.
            val protectionRetriesExhausted =
                protectionRetryLimit?.let { protectionRetryCount > it } == true ||
                    omittedProtectionPendingCount > MAX_OMITTED_PROTECTION_PENDING
            val protectionRequired =
                state.responseProtectionStatus?.let { it >= PROTECTION_ATTESTATION_REQUIRED } == true
            return protectionPending && (protectionRequired || state.newSegmentCount == 0 || protectionRetriesExhausted)
        }

        private fun validateProtectionAfterResponse(state: ResponseState) {
            if (isProtectionStopping(state)) {
                throw SabrProtocolException(
                    "SABR stream protection requires attestation " +
                        "(status ${state.responseProtectionStatus ?: PROTECTION_ATTESTATION_PENDING}, " +
                        "retry=$protectionRetryCount/${protectionRetryLimit ?: "unspecified"})",
                    SabrFailureKind.ATTESTATION_REQUIRED,
                )
            }
        }

        private fun emitResponseDiagnostics(
            response: HttpResponse,
            currentRequestNumber: Int,
            requestPlayerTimeMs: Long,
            observedPlaybackPositionMs: Long?,
            state: ResponseState,
        ) {
            if (onResponse == null && logger === InnerTubeLogger.NONE) return
            val diagnostics =
                SabrResponseDiagnostics(
                    requestNumber = currentRequestNumber,
                    requestPlayerTimeMs = requestPlayerTimeMs,
                    observedPlaybackPositionMs = observedPlaybackPositionMs,
                    bufferedRanges = bufferedRanges,
                    receivedSequences = state.selectedHeaderSequences,
                    receivedStartRanges = state.selectedHeaderStartRanges,
                    receivedContentLengths = state.selectedHeaderContentLengths,
                    initializationReceived = state.responseInitializationReceived,
                    playbackCookieSize = playbackCookie?.size ?: 0,
                    contextTypes = contexts.keys.toSet(),
                    activeContextTypes = activeContextTypes.toSet(),
                    targetAudioReadaheadMs = targetAudioReadaheadMs,
                    minAudioReadaheadMs = minAudioReadaheadMs,
                    maxTimeSinceLastRequestMs = maxTimeSinceLastRequestMs,
                    backoffTimeMs = backoffTimeMs,
                    responseBytes = state.responseBytes,
                    networkReadMs = state.networkReadMs,
                    httpStatus = response.status.value,
                    selectedMediaBytes = state.newSegmentsBytes,
                    cumulativeMediaBytes = cumulativeMediaBytes,
                    selectedSegmentCount = state.newSegmentCount,
                    cumulativeSegmentCount = cumulativeSegmentCount,
                    transientRetryCount = transientRetryCount,
                    noProgressRequestCount = requestsWithoutProgress,
                    protectionStatus = state.responseProtectionStatus,
                    protectionMaxRetries = state.responseProtectionMaxRetries,
                )
            onResponse?.invoke(diagnostics)
            logResponse(diagnostics)
        }

        private suspend fun handleNoProgressResponse(state: ResponseState) {
            if (state.responseRedirected) {
                if (++consecutiveRedirects > MAX_CONSECUTIVE_REDIRECTS) {
                    throw SabrProtocolException("SABR exceeded $MAX_CONSECUTIVE_REDIRECTS consecutive redirects")
                }
                return
            }
            val playbackPosition = playbackPositionMs?.invoke()?.coerceAtLeast(0L)
            val hasSafeReadahead = playbackPosition != null && playerTimeMs - playbackPosition > STARVATION_TOLERANCE_MS
            if (hasSafeReadahead) {
                requestsWithoutProgress = 0
                awaitPlaybackProgress(
                    playbackPosition,
                    heartbeatDeadline(lastRequestStarted, maxTimeSinceLastRequestMs),
                )
            } else if (++requestsWithoutProgress >= maxRequestsWithoutProgress) {
                val lastSeg = lastSequenceNumber ?: "none"
                val endSeg = initialization?.endSegmentNumber ?: "unknown"
                val expectedMs = expectedDurationMs(initialization)
                throw SabrProtocolException(
                    "SABR made no $mediaLabel progress for $requestsWithoutProgress requests " +
                        "(segment=$lastSeg/$endSeg, " +
                        "time=$playerTimeMs/${expectedMs}ms, initialized=$initialized, " +
                        "readahead=$minAudioReadaheadMs..$targetAudioReadaheadMs, " +
                        "maxRequestInterval=$maxTimeSinceLastRequestMs, backoff=$backoffTimeMs, " +
                        "headers=${state.selectedHeaderSequences.joinToString()}/${state.unselectedHeaderCount})",
                )
            }
        }
    }

    private class ResponseState(
        val requestPlayerTimeMs: Long,
    ) {
        var responseBytes = 0L
        var networkReadMs = 0L
        var responseInitializationReceived = false
        var responseInitSegmentCount = 0
        var responseRedirected = false
        val selectedHeaderSequences = mutableListOf<Int>()
        val selectedHeaderStartRanges = mutableListOf<Long>()
        val selectedHeaderContentLengths = mutableListOf<Long>()
        var unselectedHeaderCount = 0
        var responseProtectionStatus: Int? = null
        var terminalProtection = false
        var responseProtectionMaxRetries: Int? = null
        val pendingMediaBySequence = linkedMapOf<Int, SabrSegment>()
        var firstNewSegmentHeader: SabrMediaHeader? = null
        var lastNewSegmentHeader: SabrMediaHeader? = null
        var newSegmentsBytes = 0L
        var newSegmentCount = 0
        var openingDeadline: TimeMark? = null
        var trackEndDeadline: TimeMark? = null
    }

    private fun heartbeatDeadline(
        requestStarted: TimeMark,
        maxTimeSinceLastRequestMs: Long,
    ): TimeMark {
        val intervalMs =
            maxTimeSinceLastRequestMs
                .takeIf { it > 0 }
                ?.coerceAtMost(MAX_HEARTBEAT_INTERVAL_MS)
                ?: DEFAULT_HEARTBEAT_INTERVAL_MS
        return requestStarted + intervalMs.milliseconds
    }

    private fun remainingWaitMs(deadline: TimeMark): Long = (-deadline.elapsedNow()).inWholeMilliseconds.coerceAtLeast(0L)

    private suspend fun awaitPlaybackProgress(
        previousPositionMs: Long,
        deadline: TimeMark,
    ) {
        while (playbackPositionMs?.invoke()?.coerceAtLeast(0L) == previousPositionMs) {
            val remaining = remainingWaitMs(deadline)
            if (remaining == 0L) return
            delay(minOf(PLAYBACK_POLL_INTERVAL_MS, remaining))
        }
    }

    private fun logResponse(diagnostics: SabrResponseDiagnostics) {
        if (logger === InnerTubeLogger.NONE) return
        val notable =
            (diagnostics.protectionStatus ?: 0) >= PROTECTION_ATTESTATION_PENDING ||
                diagnostics.selectedSegmentCount == 0 ||
                diagnostics.transientRetryCount > 0 ||
                diagnostics.noProgressRequestCount > 0 ||
                diagnostics.backoffTimeMs > 0L
        val message =
            buildString {
                append("SABR UMP request #${diagnostics.requestNumber}")
                append(": playerTime=${diagnostics.requestPlayerTimeMs}ms")
                append(", segments=${diagnostics.selectedSegmentCount}")
                append(" (total ${diagnostics.cumulativeSegmentCount})")
                append(", mediaBytes=${diagnostics.selectedMediaBytes}")
                append(", responseBytes=${diagnostics.responseBytes}")
                if (diagnostics.receivedSequences.isNotEmpty()) {
                    append(", sequences=${diagnostics.receivedSequences.joinToString()}")
                }
                diagnostics.protectionStatus?.let { append(", protection=$it") }
                if (diagnostics.backoffTimeMs > 0L) append(", backoff=${diagnostics.backoffTimeMs}ms")
                if (diagnostics.noProgressRequestCount > 0) {
                    append(", noProgressRequests=${diagnostics.noProgressRequestCount}")
                }
            }
        if (notable) {
            logger.w(tag, message, details = diagnostics.logDetails())
        } else {
            logger.d(tag, message, details = diagnostics.logDetails())
        }
    }

    private suspend fun awaitReadaheadCapacity(
        downloadedPositionMs: Long,
        targetAudioReadaheadMs: Long,
        deadline: TimeMark,
    ) {
        while (true) {
            val playbackPosition = playbackPositionMs?.invoke()?.coerceAtLeast(0L) ?: return
            val excessMs = downloadedPositionMs - playbackPosition - targetAudioReadaheadMs
            if (excessMs <= 0L) return
            val remaining = remainingWaitMs(deadline)
            if (remaining == 0L) return
            val pollMs = excessMs.coerceIn(PLAYBACK_POLL_INTERVAL_MS, MAX_READAHEAD_POLL_INTERVAL_MS)
            delay(minOf(pollMs, remaining))
        }
    }

    private fun validateCompleteStream(
        initialization: SabrFormatInitialization?,
        initSegmentEmitted: Boolean,
        lastSequenceNumber: Int?,
        downloadedDurationMs: Long,
        emittedBytes: Long,
    ) {
        if (!initSegmentEmitted) throw SabrProtocolException("SABR stream has no initialization segment")
        val finalSequenceNumber = lastSequenceNumber ?: throw SabrProtocolException("SABR stream has no media segments")
        initialization?.endSegmentNumber?.let { expected ->
            if (finalSequenceNumber != expected) {
                throw SabrProtocolException(
                    "Incomplete SABR stream: last segment is $finalSequenceNumber, expected $expected",
                )
            }
        }
        val expectedDurationMs = expectedDurationMs(initialization)
        val toleranceMs = maxOf(MIN_DURATION_TOLERANCE_MS, expectedDurationMs / 100)
        val durationDifference =
            if (downloadedDurationMs >= expectedDurationMs) {
                downloadedDurationMs - expectedDurationMs
            } else {
                expectedDurationMs - downloadedDurationMs
            }
        if (durationDifference > toleranceMs) {
            throw SabrProtocolException(
                "Incomplete SABR stream duration: downloaded ${downloadedDurationMs}ms, expected ${expectedDurationMs}ms",
            )
        }
        if (initialPlayerTimeMs == 0L) {
            expectedContentLengthBytes?.takeIf { it > 0L }?.let { expectedBytes ->
                if (emittedBytes != expectedBytes) {
                    throw SabrProtocolException(
                        "Incomplete SABR stream bytes: emitted $emittedBytes, expected $expectedBytes",
                    )
                }
            }
        }
    }

    private fun expectedDurationMs(initialization: SabrFormatInitialization?): Long =
        initialization?.durationMs?.takeIf { it > 0 } ?: bootstrap.durationMs

    private fun withRequestNumber(
        url: String,
        requestNumber: Int,
    ): String {
        val fragmentStart = url.indexOf('#').takeIf { it >= 0 } ?: url.length
        val queryStart = url.indexOf('?')
        if (queryStart < 0 || queryStart >= fragmentStart) {
            return buildString(url.length + 14) {
                append(url, 0, fragmentStart)
                append("?rn=")
                append(requestNumber)
                append(url, fragmentStart, url.length)
            }
        }
        var foundStart = -1
        var foundEnd = -1
        var cursor = queryStart + 1
        while (cursor < fragmentStart) {
            val amp = url.indexOf('&', cursor).let { if (it < 0 || it > fragmentStart) fragmentStart else it }
            val isRn =
                (amp - cursor == 2 && url[cursor] == 'r' && url[cursor + 1] == 'n') ||
                    (amp - cursor >= 3 && url[cursor] == 'r' && url[cursor + 1] == 'n' && url[cursor + 2] == '=')
            if (isRn) {
                if (foundStart >= 0) {
                    return URLBuilder(url)
                        .apply { parameters["rn"] = requestNumber.toString() }
                        .buildString()
                }
                foundStart = cursor
                foundEnd = amp
            }
            cursor = amp + 1
        }
        if (foundStart >= 0) {
            return buildString(url.length + 10) {
                append(url, 0, foundStart)
                append("rn=")
                append(requestNumber)
                append(url, foundEnd, url.length)
            }
        }
        val separator = if (fragmentStart > 0 && url[fragmentStart - 1] in "?&") "" else "&"
        return buildString(url.length + 14) {
            append(url, 0, fragmentStart)
            append(separator)
            append("rn=")
            append(requestNumber)
            append(url, fragmentStart, url.length)
        }
    }

    private fun SabrSegment.withoutFirst(bytes: Int): SabrSegment =
        if (bytes == 0) this else SabrSegment(header, data.copyOfRange(bytes, data.size))

    private fun SabrSegment.toChunk(
        offset: Int = 0,
        isSegmentEnd: Boolean = true,
    ) = SabrChunk(
        data = data,
        startRange = header.startRange + offset,
        isInitialization = header.isInitSegment,
        sequenceNumber = header.sequenceNumber.takeUnless { header.isInitSegment },
        startMs = header.startMs.takeUnless { header.isInitSegment },
        durationMs = header.durationMs.takeUnless { header.isInitSegment },
        isSegmentEnd = isSegmentEnd,
    )

    private fun SabrMediaHeader.checkedEndTimeMs(): Long {
        if (startMs < 0L || durationMs < 0L || startMs > Long.MAX_VALUE - durationMs) {
            throw SabrProtocolException("SABR segment has an invalid time range")
        }
        return startMs + durationMs
    }

    private companion object {
        const val CONTENT_TYPE_PROTOBUF = "application/x-protobuf"
        const val CONTENT_TYPE_UMP = "application/vnd.yt-ump"
        const val KEEP_EXISTING = 2
        const val PROTECTION_ATTESTATION_ACCEPTED = 1
        const val PROTECTION_ATTESTATION_PENDING = 2
        const val PROTECTION_ATTESTATION_REQUIRED = 3
        const val MAX_OMITTED_PROTECTION_PENDING = 5

        // Leave room before networks that enforce attestation around 90 to 100 seconds of media.
        const val LATE_TOKEN_MEDIA_LIMIT_MS = 80_000L
        const val LATE_TOKEN_TIMEOUT_MS = 30_000L
        const val MAX_PO_TOKEN_BYTES = 16 * 1024
        const val MAX_REQUEST_COUNT = 10_000
        const val MAX_BACKOFF_MS = 30_000L
        const val MAX_RESPONSE_MEDIA_BYTES = 64L * 1024 * 1024
        const val MAX_HEADER_DIAGNOSTICS = 128
        const val MAX_PENDING_SEGMENTS = 1_024
        const val MAX_CONTEXT_COUNT = 64
        const val MAX_CONTEXT_VALUE_BYTES = 64 * 1024
        const val MAX_CONTEXT_BYTES = 256L * 1024
        const val MAX_PLAYBACK_COOKIE_BYTES = 64 * 1024

        // Tick-to-millisecond rounding can shift the opening boundary by one millisecond.
        const val START_TIME_TOLERANCE_MS = 1L

        const val TRACK_END_DRAIN_MS = 100L

        // Bounds startup reordering for an opening segment that does not start right after initialization.
        const val OPENING_REORDER_WAIT_MS = 250L
        const val MIN_DURATION_TOLERANCE_MS = 2_000L
        const val STARVATION_TOLERANCE_MS = 2_000L
        const val PLAYBACK_POLL_INTERVAL_MS = 250L
        const val MAX_READAHEAD_POLL_INTERVAL_MS = 1_000L
        const val DEFAULT_HEARTBEAT_INTERVAL_MS = 60_000L
        const val MAX_HEARTBEAT_INTERVAL_MS = 60_000L
        const val MAX_TRANSIENT_RETRIES = 5
        const val MAX_CONSECUTIVE_REDIRECTS = 5
        const val RETRY_BASE_DELAY_MS = 250L
        const val RETRY_MAX_DELAY_MS = 5_000L
        val TRANSIENT_HTTP_STATUSES = setOf(408, 425, 429, 500, 502, 503, 504)
    }
}

private suspend fun <T> HttpClient.withRedirectsDisabled(block: suspend HttpClient.() -> T): T {
    val rejectRedirect: (HttpResponse) -> Unit = { response ->
        val requestAttributes = response.call.request.attributes
        if (requestAttributes.contains(SABR_REQUEST_ATTRIBUTE)) {
            throw SabrProtocolException("SABR HTTP redirects are not allowed")
        }
    }
    val subscription = monitor.subscribe(HttpResponseRedirectEvent, rejectRedirect)
    return try {
        block()
    } finally {
        subscription.dispose()
    }
}

private val SABR_REQUEST_ATTRIBUTE = AttributeKey<Unit>("SabrRequest")

private fun SabrBootstrap.logDetails(
    selectedFormat: SabrFormatId,
    mediaType: SabrMediaType,
): Map<String, String> =
    buildMap {
        put("sabrMediaType", mediaType.name)
        put("sabrItag", selectedFormat.itag.toString())
        put("sabrLastModified", selectedFormat.lastModified.toString())
        selectedFormat.xtags?.let { put("sabrXtags", it) }
        put("sabrDurationMs", durationMs.toString())
        contentLengthBytes?.let { put("sabrContentLength", it.toString()) }
        put("sabrMime", mimeType)
        put("sabrClientId", clientName.toString())
        put("sabrClientVersion", clientVersion)
        put("sabrDrc", isDrc.toString())
        put("sabrPoToken", if (poToken == null) "missing" else "present")
        put("sabrUstreamerConfig", "${videoPlaybackUstreamerConfig.size}bytes")
        put("sabrDiscardVideoItag", discardVideoFormat.itag.toString())
        put("sabrDiscardVideoHeight", discardVideoHeight.toString())
        audioTrackId?.takeIf { it.isNotBlank() }?.let { put("sabrAudioTrackId", it) }
    }

private fun SabrResponseDiagnostics.logDetails(): Map<String, String> =
    buildMap {
        put("requestNumber", requestNumber.toString())
        put("playerTimeMs", requestPlayerTimeMs.toString())
        observedPlaybackPositionMs?.let { put("playbackPositionMs", it.toString()) }
        put("segments", selectedSegmentCount.toString())
        put("cumulativeSegments", cumulativeSegmentCount.toString())
        put("responseBytes", responseBytes.toString())
        put("mediaBytes", selectedMediaBytes.toString())
        put("cumulativeMediaBytes", cumulativeMediaBytes.toString())
        put("initializationReceived", initializationReceived.toString())
        put("playbackCookieSize", playbackCookieSize.toString())
        put("targetAudioReadaheadMs", targetAudioReadaheadMs.toString())
        put("minAudioReadaheadMs", minAudioReadaheadMs.toString())
        put("maxTimeSinceLastRequestMs", maxTimeSinceLastRequestMs.toString())
        put("backoffTimeMs", backoffTimeMs.toString())
        put("transientRetryCount", transientRetryCount.toString())
        put("noProgressRequestCount", noProgressRequestCount.toString())
        httpStatus?.let { put("httpStatus", it.toString()) }
        contentType?.let { put("contentType", it) }
        protectionStatus?.let { put("protectionStatus", it.toString()) }
        protectionMaxRetries?.let { put("protectionMaxRetries", it.toString()) }
        if (receivedSequences.isNotEmpty()) put("receivedSequences", receivedSequences.joinToString(","))
    }
