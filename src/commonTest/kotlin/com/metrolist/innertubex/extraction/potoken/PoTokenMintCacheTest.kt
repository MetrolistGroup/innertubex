package com.metrolist.innertubex.extraction.potoken

import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.extraction.PoTokenResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

@OptIn(ExperimentalCoroutinesApi::class)
class PoTokenMintCacheTest {
    private val clock = TestTimeSource()
    private val start = clock.markNow()
    private var mints = 0
    private var resets = 0

    private fun TestScope.cache(mint: suspend (PoTokenMintCache.Request) -> Unit = {}) =
        PoTokenMintCache(
            scope = backgroundScope,
            logger = InnerTubeLogger.NONE,
            nowMs = { start.elapsedNow().inWholeMilliseconds },
            timeSource = clock,
            mint = { request ->
                mints++
                mint(request)
                MintedPoToken(PoTokenResult("p$mints", "v$mints", request.identity.visitorData), Long.MAX_VALUE)
            },
            reset = { resets++ },
        )

    private fun request(
        video: String = "video",
        visitor: String = "visitor",
    ) = PoTokenMintCache.Request(video, PoTokenMintCache.Identity(visitor, null))

    @Test
    fun concurrentRequestsShareOneMintThatSurvivesACancelledCaller() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val cache = cache { gate.await() }
            val first = async { cache.get(request()) }
            val second = async { cache.get(request()) }
            runCurrent()
            first.cancel()
            gate.complete(Unit)

            assertEquals("v1", second.await()?.streamingDataToken)
            assertEquals(1, mints)
        }

    @Test
    fun anExpiredTokenIsMintedAgain() =
        runTest {
            val cache = cache()
            assertEquals("v1", cache.get(request())?.streamingDataToken)
            assertNotNull(cache.peek(request()))
            clock += 11.minutes
            assertNull(cache.peek(request()))
            assertEquals("v2", cache.get(request())?.streamingDataToken)
        }

    @Test
    fun aFailurePausesMintingForThatIdentityOnly() =
        runTest {
            val cache = cache { if (it.identity.visitorData == "visitor") throw PoTokenException("refused") }
            assertNull(cache.get(request()))
            assertNull(cache.get(request()))
            assertEquals(1, mints)
            assertNotNull(cache.get(request(visitor = "other")))
            clock += 31.seconds
            assertNull(cache.get(request()))
            assertEquals(3, mints)
        }

    @Test
    fun aTimeoutCountsAsAFailure() =
        runTest {
            val cache = cache { withTimeout(1.seconds) { CompletableDeferred<Unit>().await() } }
            assertNull(cache.get(request()))
            assertEquals(1, resets)
        }

    @Test
    fun anotherIdentityStartsAFreshAttestation() =
        runTest {
            val cache = cache()
            cache.get(request())
            cache.get(request(visitor = "other"))
            assertEquals(1, resets)
            assertNull(cache.peek(request()))
        }

    @Test
    fun aReleasedCacheMintsAgain() =
        runTest {
            // Hosts release the provider while idle and keep using it afterwards.
            val cache = cache()
            cache.get(request())
            cache.invalidate()
            assertNull(cache.peek(request()))
            assertEquals("v2", cache.get(request())?.streamingDataToken)
        }

    @Test
    fun invalidatingRestartsARunningMint() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val cache = cache { if (mints == 1) gate.await() }
            val waiting = async { cache.get(request()) }
            runCurrent()
            cache.invalidate()
            assertEquals("v2", waiting.await()?.streamingDataToken)
        }
}
