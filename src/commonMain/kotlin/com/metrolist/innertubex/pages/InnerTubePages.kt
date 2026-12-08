package com.metrolist.innertubex.pages

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.bodyAsJsonObjectLimited
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.YouTubeDataPage
import io.ktor.client.statement.HttpResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** YouTube Music search filters, passed as the search `params`. */
public enum class SearchFilter(
    public val params: String,
) {
    SONGS("EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"),
    VIDEOS("EgWKAQIQAWoKEAkQChAFEAMQBA%3D%3D"),
    ALBUMS("EgWKAQIYAWoKEAkQChAFEAMQBA%3D%3D"),
    ARTISTS("EgWKAQIgAWoKEAkQChAFEAMQBA%3D%3D"),
    FEATURED_PLAYLISTS("EgeKAQQoADgBagwQDhAKEAMQBRAJEAQ%3D"),
    COMMUNITY_PLAYLISTS("EgeKAQQoAEABagoQAxAEEAoQCRAF"),
    PODCASTS("EgWKAQJQAWoKEAkQChAFEAMQBA%3D%3D"),
    EPISODES("EgWKAQJIAWoKEAkQChAFEAMQBA%3D%3D"),
    PROFILES("EgWKAQJYAWoSEAUQCRADEAQQEBAVEAoQDhAR"),
}

/** Any shelf-based browse page. Library pages (`FEmusic_library_*`, `FEmusic_liked_*`) need [setLogin]. */
public suspend fun InnerTube.browsePage(
    browseId: String,
    params: String? = null,
    setLogin: Boolean = false,
): BrowsePage = parse(PageParser::browsePage) { browse(YouTubeClient.WEB_REMIX, browseId = browseId, params = params, setLogin = setLogin) }

/** Pass a chip's [BrowseLink.params] to open that chip. */
public suspend fun InnerTube.home(params: String? = null): BrowsePage = browsePage("FEmusic_home", params)

public suspend fun InnerTube.charts(params: String? = null): BrowsePage = browsePage("FEmusic_charts", params)

public suspend fun InnerTube.moodsAndGenres(): BrowsePage = browsePage("FEmusic_moods_and_genres")

public suspend fun InnerTube.moreSections(
    continuation: String,
    setLogin: Boolean = false,
): BrowsePage = parse(PageParser::browsePage) { browse(YouTubeClient.WEB_REMIX, continuation = continuation, setLogin = setLogin) }

public suspend fun InnerTube.artistPage(browseId: String): ArtistPage? =
    parse({ PageParser.artistPage(it, browseId) }) { browse(YouTubeClient.WEB_REMIX, browseId = browseId) }

public suspend fun InnerTube.albumPage(browseId: String): AlbumPage? =
    parse({ PageParser.albumPage(it, browseId) }) { browse(YouTubeClient.WEB_REMIX, browseId = browseId) }

/** Takes the ID with or without the `VL` prefix. Private playlists need [setLogin]. */
public suspend fun InnerTube.playlistPage(
    playlistId: String,
    setLogin: Boolean = false,
): PlaylistPage? {
    val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
    return parse({ PageParser.playlistPage(it, browseId) }) { browse(YouTubeClient.WEB_REMIX, browseId = browseId, setLogin = setLogin) }
}

public suspend fun InnerTube.podcastPage(
    browseId: String,
    setLogin: Boolean = false,
): PodcastPage? =
    parse({ PageParser.podcastPage(it, browseId) }) {
        browse(YouTubeClient.WEB_REMIX, browseId = browseId, setLogin = setLogin)
    }

public suspend fun InnerTube.moreItems(
    continuation: String,
    setLogin: Boolean = false,
): YouTubeDataPage<YTItem> =
    parse(PageParser::itemsPage) {
        browse(YouTubeClient.WEB_REMIX, continuation = continuation, setLogin = setLogin)
    }

public suspend fun InnerTube.moreEpisodes(
    continuation: String,
    setLogin: Boolean = false,
): YouTubeDataPage<EpisodeItem> =
    moreItems(continuation, setLogin).let { YouTubeDataPage(it.items.filterIsInstance<EpisodeItem>(), it.continuation) }

public suspend fun InnerTube.searchPage(
    query: String,
    filter: SearchFilter? = null,
): SearchPage = parse(PageParser::searchPage) { search(YouTubeClient.WEB_REMIX, query = query, params = filter?.params) }

public suspend fun InnerTube.moreSearchResults(continuation: String): YouTubeDataPage<YTItem> =
    parse(PageParser::itemsPage) { search(YouTubeClient.WEB_REMIX, continuation = continuation) }

public suspend fun InnerTube.watchQueue(
    videoId: String? = null,
    playlistId: String? = null,
    params: String? = null,
): WatchQueue {
    require(videoId != null || playlistId != null) { "A video or playlist ID is required" }
    return parse(PageParser::watchQueue) { next(YouTubeClient.WEB_REMIX, videoId = videoId, playlistId = playlistId, params = params) }
}

public suspend fun InnerTube.moreQueue(
    continuation: String,
    playlistId: String? = null,
): YouTubeDataPage<SongItem> =
    parse(PageParser::watchQueue) { next(YouTubeClient.WEB_REMIX, playlistId = playlistId, continuation = continuation) }.items

/**
 * Emits every page until the list ends. YouTube sometimes repeats the last token instead of
 * ending a list, so a repeated token also stops it.
 *
 * ```
 * continuationFlow(page.items) { innerTube.moreItems(it) }.collect { show(it) }
 * ```
 */
public fun <T> continuationFlow(
    first: YouTubeDataPage<T>,
    maxPages: Int = 100,
    next: suspend (continuation: String) -> YouTubeDataPage<T>,
): Flow<List<T>> =
    flow {
        require(maxPages > 0) { "maxPages must be positive" }
        val seen = mutableSetOf<String>()
        var page = first
        var pages = 1
        while (true) {
            emit(page.items)
            val token = page.continuation ?: break
            if (!seen.add(token) || pages >= maxPages) break
            page = next(token)
            pages++
        }
    }

// Continuation tokens only work with the visitor ID of the first page, so make sure the session has one.
private suspend fun <T> InnerTube.parse(
    block: (JsonObject) -> T,
    request: suspend InnerTube.() -> HttpResponse,
): T {
    fetchFreshVisitorData(sessionSnapshot())
    val response = request()
    return withContext(Dispatchers.Default) { block(response.bodyAsJsonObjectLimited(MAX_PAGE_BYTES)) }
}

private const val MAX_PAGE_BYTES = 4 * 1024 * 1024
