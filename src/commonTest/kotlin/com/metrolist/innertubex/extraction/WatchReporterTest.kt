package com.metrolist.innertubex.extraction

import com.metrolist.innertubex.InnerTube
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class WatchReporterTest {
    private val sent = mutableListOf<Url>()
    private var failures = 0
    private var failureStatus = HttpStatusCode.ServiceUnavailable
    private val innerTube =
        InnerTube(
            HttpClient(
                MockEngine {
                    sent += it.url
                    respond("", if (failures-- > 0) failureStatus else HttpStatusCode.NoContent)
                },
            ),
        )
    private val tracking =
        PlaybackTrackingData(
            clientPlaybackNonce = "nonce",
            playbackUrl = "https://s.youtube.com/api/stats/playback?docid=x",
            watchtimeUrl = "https://s.youtube.com/api/stats/watchtime?docid=x",
            scheduledFlushWalltimeSeconds = null,
            defaultFlushIntervalSeconds = null,
            resolvedAtEpochMs = 0,
        )

    private fun report(block: WatchReporter.() -> Unit) =
        runTest {
            coroutineScope { WatchReporter(innerTube, this, tracking, format = 251).block() }
        }

    private val ranges get() =
        sent
            .filter { it.encodedPath.endsWith("watchtime") }
            .map { "${it.parameters["st"]}-${it.parameters["et"]}" }
            .sorted()

    @Test
    fun aSeekSplitsTheWatchedRange() {
        report {
            for (position in 0L..3_000L step 500) onPosition(position)
            for (position in 60_000L..61_250L step 250) onPosition(position)
            flush(final = true)
        }
        assertEquals(listOf("0.000-3.000", "60.000-61.250"), ranges)
        val last = sent.single { it.parameters["st"] == "60.000" }
        assertEquals("1", last.parameters["final"])
        assertEquals("4.250", last.parameters["rt"])
        assertEquals("nonce", last.parameters["cpn"])
        assertEquals(1, sent.count { it.encodedPath.endsWith("playback") })
    }

    @Test
    fun longPlaybackIsReportedAlongTheWay() {
        report { for (position in 0L..45_000L step 1_000) onPosition(position) }
        assertEquals(listOf("0.000-10.000", "10.000-40.000"), ranges)
    }

    @Test
    fun nothingIsSentTwice() {
        report {
            onPosition(0)
            onPosition(1_000)
            flush()
            flush(final = true)
        }
        assertEquals(1, ranges.size)
    }

    @Test
    fun aFailedReportIsRepeated() {
        failures = 2
        report { onPosition(0) }
        assertEquals(3, sent.size)
    }

    @Test
    fun aRefusedReportIsNotRepeated() {
        failures = 2
        failureStatus = HttpStatusCode.Forbidden
        report { onPosition(0) }
        assertEquals(1, sent.size)
    }
}
