package com.metrolist.innertubex.extraction

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.w
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Tells YouTube what was watched, the way its own player does: one playback ping, then the watched ranges. This feeds
 * the account's history, its resume positions and its recommendations.
 *
 * Create one per playback from [ExtractedStream.playbackTracking]. Call it from one thread. Reports are sent in
 * [scope] with the session that was active on creation, and failures are logged, never thrown.
 */
public class WatchReporter(
    private val innerTube: InnerTube,
    private val scope: CoroutineScope,
    private val tracking: PlaybackTrackingData,
    /** The itag that plays. */
    private val format: Int? = null,
    /** [YouTubeClient.WEB_REMIX] files the playback under YouTube Music. */
    private val client: YouTubeClient = YouTubeClient.WEB,
    private val logger: InnerTubeLogger = InnerTubeLogger.NONE,
) {
    private val session = innerTube.sessionSnapshot()
    private var started = false
    private var rangeStartMs = -1L
    private var lastPositionMs = -1L
    private var watchedMs = 0L
    private var nextFlushMs = FIRST_FLUSH_MS

    /** Call a few times per second while media plays, and not while it is paused. */
    public fun onPosition(positionMs: Long) {
        if (!started) {
            started = true
            tracking.playbackUrl?.let { url ->
                send {
                    innerTube
                        .registerPlaybackWithSession(
                            client = client,
                            url = url,
                            cpn = tracking.clientPlaybackNonce,
                            playlistId = null,
                            requestSession = session,
                            currentMediaTime = seconds(positionMs),
                            format = format,
                        ).status.value
                }
            }
        }
        val step = positionMs - lastPositionMs
        if (lastPositionMs < 0 || step !in 0..MAX_STEP_MS) {
            // A seek ends the current range.
            flush()
            rangeStartMs = positionMs
        } else {
            watchedMs += step
        }
        lastPositionMs = positionMs
        if (watchedMs >= nextFlushMs) {
            flush()
            nextFlushMs = watchedMs + FLUSH_INTERVAL_MS
        }
    }

    /** Reports what is still open. Pass [final] when playback ends or the video changes. */
    public fun flush(final: Boolean = false) {
        val start = rangeStartMs
        val end = lastPositionMs
        if (start < 0 || end <= start) return
        rangeStartMs = end
        val watched = watchedMs
        val url = tracking.watchtimeUrl ?: return
        send {
            innerTube
                .registerWatchtimeWithSession(
                    client = client,
                    url = url,
                    cpn = tracking.clientPlaybackNonce,
                    startTimes = seconds(start),
                    endTimes = seconds(end),
                    currentMediaTime = seconds(end),
                    realTime = seconds(watched),
                    final = final,
                    format = format,
                    requestSession = session,
                ).status.value
        }
    }

    private fun send(block: suspend () -> Int) {
        scope.launch {
            try {
                val status = block()
                if (status !in 200..299) logger.w(TAG, "Watch report returned HTTP $status")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                logger.w(TAG, "Watch report failed (${error::class.simpleName})")
            }
        }
    }

    /** Seconds with three decimals and a point, whatever the locale. */
    private fun seconds(ms: Long): String = "${ms / 1000}.${(ms % 1000).toString().padStart(3, '0')}"

    private companion object {
        const val TAG = "WatchReporter"
        const val FIRST_FLUSH_MS = 10_000L
        const val FLUSH_INTERVAL_MS = 30_000L
        const val MAX_STEP_MS = 2_000L
    }
}
