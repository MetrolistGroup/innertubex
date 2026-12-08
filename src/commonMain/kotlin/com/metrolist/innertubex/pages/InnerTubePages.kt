package com.metrolist.innertubex.pages

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.bodyAsJsonObjectLimited
import com.metrolist.innertubex.models.YouTubeClient
import io.ktor.client.statement.HttpResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** Any shelf-based browse page. Library pages (`FEmusic_library_*`, `FEmusic_liked_*`) need [setLogin]. */
public suspend fun InnerTube.browsePage(
    browseId: String,
    params: String? = null,
    setLogin: Boolean = false,
): BrowsePage = parse(browse(YouTubeClient.WEB_REMIX, browseId = browseId, params = params, setLogin = setLogin), PageParser::browsePage)

/** Pass a chip's [BrowseLink.params] to open that chip. */
public suspend fun InnerTube.home(params: String? = null): BrowsePage = browsePage("FEmusic_home", params)

public suspend fun InnerTube.charts(params: String? = null): BrowsePage = browsePage("FEmusic_charts", params)

public suspend fun InnerTube.moodsAndGenres(): BrowsePage = browsePage("FEmusic_moods_and_genres")

public suspend fun InnerTube.moreSections(
    continuation: String,
    setLogin: Boolean = false,
): BrowsePage = parse(browse(YouTubeClient.WEB_REMIX, continuation = continuation, setLogin = setLogin), PageParser::browsePage)

public suspend fun InnerTube.artistPage(browseId: String): ArtistPage? =
    parse(browse(YouTubeClient.WEB_REMIX, browseId = browseId)) { PageParser.artistPage(it, browseId) }

public suspend fun InnerTube.albumPage(browseId: String): AlbumPage? =
    parse(browse(YouTubeClient.WEB_REMIX, browseId = browseId)) { PageParser.albumPage(it, browseId) }

/** Takes the ID with or without the `VL` prefix. Private playlists need [setLogin]. */
public suspend fun InnerTube.playlistPage(
    playlistId: String,
    setLogin: Boolean = false,
): PlaylistPage? {
    val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
    return parse(browse(YouTubeClient.WEB_REMIX, browseId = browseId, setLogin = setLogin)) { PageParser.playlistPage(it, browseId) }
}

public suspend fun InnerTube.podcastPage(
    browseId: String,
    setLogin: Boolean = false,
): PodcastPage? = parse(browse(YouTubeClient.WEB_REMIX, browseId = browseId, setLogin = setLogin)) { PageParser.podcastPage(it, browseId) }

private suspend fun <T> parse(
    response: HttpResponse,
    block: (JsonObject) -> T,
): T = withContext(Dispatchers.Default) { block(response.bodyAsJsonObjectLimited(MAX_PAGE_BYTES)) }

private const val MAX_PAGE_BYTES = 4 * 1024 * 1024
