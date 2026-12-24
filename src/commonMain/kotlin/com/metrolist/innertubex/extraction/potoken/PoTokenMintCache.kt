package com.metrolist.innertubex.extraction.potoken

import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.d
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.w
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal data class MintedPoToken(
    val result: PoTokenResult,
    val expiresAtMs: Long,
)

/**
 * Shares one attestation between callers. Concurrent requests for a video join a single mint, which a cancelled caller
 * does not abort, and a failure pauses minting briefly instead of rerunning a slow attestation for every request.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class PoTokenMintCache(
    private val scope: CoroutineScope,
    private val logger: InnerTubeLogger,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val mint: suspend (Request) -> MintedPoToken,
    private val reset: suspend () -> Unit,
) {
    /** Compared by value and never logged. */
    data class Request(
        val videoId: String,
        val identity: Identity,
    ) {
        override fun toString(): String = "Request(redacted)"
    }

    data class Identity(
        val visitorData: String,
        val cookie: String?,
    ) {
        override fun toString(): String = "Identity(redacted)"
    }

    private val results = AtomicReference<Map<Request, MintedPoToken>>(emptyMap())
    private val pendingMutex = Mutex()
    private val pending = mutableMapOf<Request, Deferred<PoTokenResult?>>()

    // Guarded by mintMutex.
    private val mintMutex = Mutex()
    private var mintedIdentity: Identity? = null
    private var failedIdentity: Identity? = null
    private var retryAfter = timeSource.markNow()

    fun peek(request: Request): PoTokenResult? = results.load()[request]?.takeIf { nowMs() < it.expiresAtMs }?.result

    suspend fun get(request: Request): PoTokenResult? {
        while (true) {
            peek(request)?.let { return it }
            val flight =
                pendingMutex.withLock {
                    // A settled mint stays here until the next request; its token may have expired since.
                    pending.values.removeAll { it.isCompleted || it.isCancelled }
                    pending.getOrPut(request) { scope.async(start = CoroutineStart.LAZY) { mintOnce(request) } }
                }
            try {
                return flight.await()
            } catch (_: CancellationException) {
                // Either this caller was cancelled, or invalidate() dropped the mint and it has to start over.
                currentCoroutineContext().ensureActive()
            }
        }
    }

    private suspend fun mintOnce(request: Request): PoTokenResult? =
        mintMutex.withLock {
            peek(request)?.let { return@withLock it }
            if (request.identity == failedIdentity && !retryAfter.hasPassedNow()) return@withLock null
            val started = timeSource.markNow()
            try {
                if (mintedIdentity != null && mintedIdentity != request.identity) resetLocked()
                val minted = mint(request)
                mintedIdentity = request.identity
                failedIdentity = null
                store(request, minted.copy(expiresAtMs = minOf(minted.expiresAtMs, nowMs() + TOKEN_LIFETIME.inWholeMilliseconds)))
                logger.d(TAG, "PO token minted in ${started.elapsedNow().inWholeMilliseconds}ms")
                minted.result
            } catch (error: Exception) {
                if (error is CancellationException && error !is TimeoutCancellationException) {
                    withContext(NonCancellable) { resetLocked() }
                    currentCoroutineContext().ensureActive()
                }
                logger.w(TAG, "PO token mint failed (${error::class.simpleName}): ${(error as? PoTokenException)?.message}")
                resetLocked()
                failedIdentity = request.identity
                retryAfter = timeSource.markNow() + FAILURE_COOLDOWN
                null
            }
        }

    private fun store(
        request: Request,
        minted: MintedPoToken,
    ) = results.update { current ->
        val now = nowMs()
        val live = current.filterValues { now < it.expiresAtMs } + (request to minted)
        if (live.size <= MAX_RESULTS) live else live.entries.drop(live.size - MAX_RESULTS).associate { it.toPair() }
    }

    /** Drops every token and running mint. Callers that wait for one start over with a new attestation. */
    suspend fun invalidate() =
        withContext(NonCancellable) {
            pendingMutex.withLock {
                pending.values.forEach { it.cancel() }
                pending.clear()
            }
            mintMutex.withLock {
                resetLocked()
                failedIdentity = null
            }
        }

    private suspend fun resetLocked() {
        results.store(emptyMap())
        mintedIdentity = null
        reset()
    }

    private companion object {
        const val TAG = "PoTokenMintCache"
        const val MAX_RESULTS = 32
        val TOKEN_LIFETIME = 10.minutes
        val FAILURE_COOLDOWN = 30.seconds
    }
}
