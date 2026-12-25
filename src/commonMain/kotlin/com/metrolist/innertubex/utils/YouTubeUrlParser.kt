package com.metrolist.innertubex.utils

import com.metrolist.innertubex.models.WatchEndpoint
import io.ktor.http.Url

object YouTubeUrlParser {
    sealed class ParsedUrl {
        abstract val id: String

        data class Video(
            override val id: String,
        ) : ParsedUrl()

        data class Playlist(
            override val id: String,
        ) : ParsedUrl()

        data class Album(
            override val id: String,
        ) : ParsedUrl()

        data class Artist(
            override val id: String,
        ) : ParsedUrl()
    }

    private val videoPaths = listOf("/shorts/", "/live/", "/embed/", "/v/")
    private val youtubeHosts =
        setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "www.music.youtube.com", "www.youtube-nocookie.com")
    private val musicHosts = setOf("music.youtube.com", "www.music.youtube.com")
    private val videoId = Regex("[a-zA-Z0-9_-]{11}")
    private val playlistId = Regex("[a-zA-Z0-9_-]+")
    private val clockTime = Regex("(?:(\\d{1,9})h)?(?:(\\d{1,9})m)?(?:(\\d{1,9})s?)?")
    private val artistId = Regex("[a-zA-Z0-9_-]+")

    fun isYouTubeUrl(text: String): Boolean = parse(text) != null

    fun parse(url: String): ParsedUrl? {
        val parsed = parseUrl(url) ?: return null
        val path = parsed.encodedPath
        val host = parsed.host

        if (host == "youtu.be") {
            val id = path.removePrefix("/").removeSuffix("/").takeIf { it.matches(videoId) }
            return id?.let(::video)
        }
        if (host !in youtubeHosts) return null

        if (path == "/watch") {
            return parsed.parameters["v"]?.takeIf { it.matches(videoId) }?.let(::video)
        }
        videoPaths.firstOrNull { path.startsWith(it) }?.let { prefix ->
            val id = path.removePrefix(prefix).removeSuffix("/").takeIf { it.matches(videoId) }
            return id?.let(::video)
        }
        if (path == "/playlist") {
            val id = parsed.parameters["list"]?.takeIf { it.matches(playlistId) }
            return id?.let {
                if (host in musicHosts && it.isAlbumLikeId()) {
                    ParsedUrl.Album(it)
                } else {
                    ParsedUrl.Playlist(it)
                }
            }
        }
        if (host !in musicHosts) return null
        if (path.startsWith("/browse/")) {
            val id = path.removePrefix("/browse/").takeIf { it.startsWith("MPRE") && it.matches(playlistId) }
            return id?.let(ParsedUrl::Album)
        }
        if (path.startsWith("/channel/")) {
            val id = path.removePrefix("/channel/").takeIf { it.matches(artistId) }
            return id?.let(ParsedUrl::Artist)
        }
        return null
    }

    fun extractVideoId(url: String): String? = (parse(url) as? ParsedUrl.Video)?.id

    /**
     * Where a shared video link starts, from `t`, `start` or a `#t=` fragment written as `90`, `90s` or `1h2m3s`.
     * Null when [url] is not a video link or names no valid position.
     */
    fun extractStartPositionMs(url: String): Long? {
        if (extractVideoId(url) == null) return null
        val parsed = parseUrl(url) ?: return null
        val value =
            parsed.parameters["t"]
                ?: parsed.parameters["start"]
                ?: parsed.fragment.takeIf { it.startsWith("t=") }?.removePrefix("t=")
        if (value.isNullOrEmpty()) return null
        val (hours, minutes, seconds) = clockTime.matchEntire(value)?.destructured ?: return null
        return ((hours.toLongOrNull() ?: 0L) * 3600 + (minutes.toLongOrNull() ?: 0L) * 60 + (seconds.toLongOrNull() ?: 0L)) * 1000
    }

    fun extractPlaylistId(url: String): String? =
        when (val parsed = parse(url)) {
            is ParsedUrl.Playlist -> parsed.id
            is ParsedUrl.Album -> parsed.id
            else -> null
        }

    fun createWatchEndpoint(url: String): WatchEndpoint? = extractVideoId(url)?.let(::WatchEndpoint)

    private fun parseUrl(value: String): Url? {
        val input = value.trim()
        if (input.isEmpty() || input.any(Char::isWhitespace)) return null
        val candidate =
            if (input.startsWith("https://", ignoreCase = true) ||
                input.startsWith("http://", ignoreCase = true)
            ) {
                input
            } else {
                "https://$input"
            }
        return runCatching { Url(candidate) }
            .getOrNull()
            ?.takeIf { it.protocol.name in setOf("http", "https") && !it.hasUserInfo() }
    }

    private fun Url.hasUserInfo(): Boolean = user != null || password != null

    private fun video(id: String) = ParsedUrl.Video(id)

    private fun String.isAlbumLikeId(): Boolean = startsWith("OLAK5uy_") || startsWith("MPRE")
}
