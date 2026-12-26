package com.metrolist.innertubex.extraction

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The visitor ID that clients without account data and PO tokens send.
 *
 * YouTube decides per visitor whether such a client works: some always get an empty player response, others lose
 * their media after the first minute. The assignment stays with the visitor, so a host that stores one would fail on
 * every song. These clients work with any visitor, so a refused one is replaced for them and the session keeps its own.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class TokenlessVisitors(
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val fetch: suspend () -> String?,
) {
    private val replacement = AtomicReference<String?>(null)
    private val checked = AtomicReference<Checked?>(null)

    private class Checked(
        val visitor: String,
        val until: TimeMark?,
    )

    // Guarded by mutex.
    private val mutex = Mutex()
    private var retryAfter: TimeMark? = null

    fun visitorFor(sessionVisitor: String): String = replacement.load() ?: sessionVisitor

    fun needsCheck(visitor: String): Boolean = checked.load()?.let { it.visitor != visitor || it.until?.hasPassedNow() == true } ?: true

    /** Without [forGood] the check gave no answer, so it runs again after a while instead of delaying every song. */
    fun markChecked(
        visitor: String,
        forGood: Boolean,
    ) {
        val result = Checked(visitor, if (forGood) null else timeSource.markNow() + RETRY_DELAY)
        while (true) {
            val known = checked.load()
            // A check that ran alongside may already have had a definite answer.
            if (!forGood && known?.visitor == visitor && known.until == null) return
            if (checked.compareAndSet(known, result)) return
        }
    }

    /**
     * Runs [attempt] with visitors other than [refused] and keeps the first one that gets a result. When YouTube
     * refuses all of them, the video or the network is more likely at fault, so further calls do nothing for a while.
     */
    suspend fun <T : Any> replace(
        refused: String,
        attempt: suspend (visitor: String) -> T?,
    ): T? =
        mutex.withLock {
            val current = replacement.load()
            // Another extraction replaced it while this one waited for its answer.
            if (current != null && current != refused) attempt(current)?.let { return@withLock it }
            if (retryAfter?.hasPassedNow() == false) return@withLock null
            repeat(MAX_CANDIDATES) {
                val fresh = fetch()?.takeIf { it.isNotBlank() && it != refused && it != current } ?: return@repeat
                attempt(fresh)?.let { result ->
                    replacement.store(fresh)
                    return@withLock result
                }
            }
            retryAfter = timeSource.markNow() + RETRY_DELAY
            null
        }

    private companion object {
        /** About one visitor in four is refused by one client or another. */
        const val MAX_CANDIDATES = 3
        val RETRY_DELAY = 5.minutes
    }
}
