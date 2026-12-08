package com.metrolist.innertubex.pages

import com.metrolist.innertubex.models.YouTubeDataPage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

// Shelves are looked up by renderer name anywhere in the response, so a shelf moving
// to another tab or column doesn't break parsing.
internal object PageParser {
    fun browsePage(root: JsonObject): BrowsePage {
        val sectionList =
            root.o("continuationContents")?.o("sectionListContinuation")
                ?: root.findObject("sectionListRenderer")
        return BrowsePage(
            title = header(root)?.get("title").text(),
            chips = root.findObjects("chipCloudChipRenderer").mapNotNull(::chip),
            sections = sections(root),
            continuation = continuationIn(sectionList),
        )
    }

    fun artistPage(
        root: JsonObject,
        browseId: String,
    ): ArtistPage? {
        val header = header(root) ?: return null
        val title = header["title"].text() ?: return null
        val self = listOf(ArtistRef(title, browseId))
        return ArtistPage(
            artist = ArtistItem(browseId, title, thumbnailOf(header)),
            description = descriptionOf(header) ?: root.findObject("musicDescriptionShelfRenderer")?.get("description").text(),
            subscriberCountText =
                header.findObject("subscribeButtonRenderer")?.get("subscriberCountText").text()
                    ?: header["monthlyListenerCount"].text(),
            // Album cards on an artist's own page leave the artist out.
            sections =
                sections(root).map { section ->
                    section.copy(
                        items = section.items.map { if (it is AlbumItem && it.artists.isEmpty()) it.copy(artists = self) else it },
                    )
                },
        )
    }

    fun albumPage(
        root: JsonObject,
        browseId: String,
    ): AlbumPage? {
        val header = header(root) ?: return null
        val title = header["title"].text() ?: return null
        val artists = metadata(header["straplineTextOne"].runs(), artistFallback = true).artists
        val subtitle = header["subtitle"].runs()
        val playlistId =
            header.findObject("playNavigationEndpoint")?.findString("playlistId")
                ?: header.findObject("watchPlaylistEndpoint").s("playlistId")
                ?: root["microformat"].findString("urlCanonical")?.substringAfter("list=", "")?.takeIf(String::isNotBlank)
        val album =
            AlbumItem(
                id = browseId,
                title = title,
                thumbnail = thumbnailOf(header),
                artists = artists,
                year = metadata(subtitle).year,
                playlistId = playlistId,
                explicit = hasExplicitBadge(header),
            )
        val shelves = shelves(root)
        val main = shelves.firstOrNull { it.first in LIST_SHELVES }
        val songs =
            main
                ?.let(::section)
                ?.items
                .orEmpty()
                .filterIsInstance<SongItem>()
                .map { song ->
                    song.copy(
                        thumbnail = song.thumbnail ?: album.thumbnail,
                        artists = song.artists.ifEmpty { artists },
                        album = song.album ?: AlbumRef(title, browseId),
                    )
                }
        return AlbumPage(
            album = album,
            type = subtitle.firstOrNull().s("text")?.trim(),
            description = descriptionOf(header),
            songs = songs,
            sections = (shelves - setOfNotNull(main)).map(::section).filter { it.items.isNotEmpty() },
        )
    }

    fun playlistPage(
        root: JsonObject,
        browseId: String,
    ): PlaylistPage? {
        val header = header(root) ?: return null
        val title = header["title"].text() ?: return null
        val shelves = shelves(root)
        val mainShelf = shelves.firstOrNull { it.first in LIST_SHELVES }
        val main = mainShelf?.let(::section)
        return PlaylistPage(
            playlist =
                PlaylistItem(
                    id = browseId,
                    title = title,
                    thumbnail = thumbnailOf(header),
                    author = metadata(header["straplineTextOne"].runs(), artistFallback = true).artists.firstOrNull(),
                    subtitle = header["subtitle"].text(),
                ),
            description = descriptionOf(header),
            countText = header["secondSubtitle"].text(),
            items = YouTubeDataPage(main?.items.orEmpty(), main?.continuation),
            sections = (shelves - setOfNotNull(mainShelf)).map(::section).filter { it.items.isNotEmpty() },
        )
    }

    fun podcastPage(
        root: JsonObject,
        browseId: String,
    ): PodcastPage? {
        val header = header(root) ?: return null
        val title = header["title"].text() ?: return null
        val author =
            linkedRefs(header["straplineTextOne"].runs()).firstOrNull()
                ?: header["straplineTextOne"].text()?.let { ArtistRef(it, null) }
        val main = shelves(root).firstOrNull { it.first in LIST_SHELVES }?.let(::section)
        return PodcastPage(
            podcast = PodcastItem(browseId, title, thumbnailOf(header), author),
            description = descriptionOf(header),
            episodes =
                YouTubeDataPage(
                    main
                        ?.items
                        .orEmpty()
                        .filterIsInstance<EpisodeItem>()
                        .map { it.copy(podcastId = it.podcastId ?: browseId, author = it.author ?: author) },
                    main?.continuation,
                ),
        )
    }

    fun searchPage(root: JsonObject): SearchPage {
        val shelves =
            shelves(root).map { shelf ->
                section(shelf).let { if (shelf.first == "musicCardShelfRenderer") linkedArtistsOnly(it) else it }
            }
        // Unfiltered results come as one itemSectionRenderer per row.
        val rows =
            root.findObjects("itemSectionRenderer").flatMap { renderer ->
                renderer["contents"].arr().orEmpty().mapNotNull { item(it.obj()) }
            }
        val sections = (shelves + linkedArtistsOnly(Section(null, rows))).filter { it.items.isNotEmpty() }
        return SearchPage(sections, sections.singleOrNull()?.continuation)
    }

    // Unfiltered rows start with an unlinked type label ("Song • 5:38"), so a plain-text artist there is a guess.
    private fun linkedArtistsOnly(section: Section): Section =
        section.copy(
            items =
                section.items.map { item ->
                    if (item is SongItem && item.artists.all { it.id == null }) item.copy(artists = emptyList()) else item
                },
        )

    fun itemsPage(root: JsonObject): YouTubeDataPage<YTItem> {
        root["onResponseReceivedActions"].findObject("appendContinuationItemsAction")?.get("continuationItems").arr()?.let {
            return YouTubeDataPage(it.mapNotNull { element -> item(element.obj()) }, continuationAtEnd(it))
        }
        val shelf = shelves(root).firstOrNull()?.let(::section) ?: return YouTubeDataPage(emptyList(), null)
        return YouTubeDataPage(shelf.items, shelf.continuation)
    }

    fun watchQueue(root: JsonObject): WatchQueue {
        val panel =
            root.o("continuationContents")?.o("playlistPanelContinuation")
                ?: root.findObject("playlistPanelRenderer")
        val contents = panel?.get("contents").arr().orEmpty()
        val songs = contents.mapNotNull { item(it.obj()) as? SongItem }
        val selectedId =
            contents
                .mapNotNull { it.findObject("playlistPanelVideoRenderer") }
                .firstOrNull { it["selected"]?.bool() == true }
                .s("videoId")
        return WatchQueue(
            items = YouTubeDataPage(songs, continuationIn(panel)),
            currentIndex = selectedId?.let { id -> songs.indexOfFirst { it.id == id }.takeIf { it >= 0 } },
            lyricsBrowseId = root.findString("browseId") { it.startsWith("MPLY") },
            relatedBrowseId = root.findString("browseId") { it.startsWith("MPTR") },
        )
    }

    private val SHELVES =
        setOf(
            "musicCarouselShelfRenderer",
            "musicImmersiveCarouselShelfRenderer",
            "musicShelfRenderer",
            "musicPlaylistShelfRenderer",
            "musicCardShelfRenderer",
            "gridRenderer",
            "musicShelfContinuation",
            "musicPlaylistShelfContinuation",
            "gridContinuation",
        )
    private val LIST_SHELVES = setOf("musicPlaylistShelfRenderer", "musicShelfRenderer")

    private val SKIPPED_KEYS = setOf("responseContext", "frameworkUpdates", "microformat", "menu", "trackingParams")

    private fun sections(root: JsonObject): List<Section> = shelves(root).map(::section).filter { it.items.isNotEmpty() }

    private fun shelves(root: JsonElement): List<Pair<String, JsonObject>> {
        val found = mutableListOf<Pair<String, JsonObject>>()

        fun walk(element: JsonElement?) {
            when (element) {
                is JsonArray -> {
                    element.forEach(::walk)
                }

                is JsonObject -> {
                    for ((key, value) in element) {
                        if (key in SKIPPED_KEYS) continue
                        if (key in SHELVES && value is JsonObject) found += key to value else walk(value)
                    }
                }

                else -> {
                    Unit
                }
            }
        }
        walk(root)
        return found
    }

    private fun section(shelf: Pair<String, JsonObject>): Section {
        val (key, renderer) = shelf
        val header = renderer.o("header")
        // A top result card has its own title, so check the header first.
        val titleElement = header?.findElement("title") ?: renderer["title"]
        val title = titleElement.text()
        val moreEndpoint =
            header?.findObject("moreContentButton")?.findObject("navigationEndpoint")
                ?: renderer.o("bottomEndpoint")
                ?: titleElement.runs().firstOrNull()?.o("navigationEndpoint")
        val more = moreEndpoint.browseId()?.let { BrowseLink(it, title.orEmpty(), params = moreEndpoint.browseParams()) }
        val contents = (renderer["contents"] ?: renderer["items"]).arr().orEmpty()
        val items = contents.mapNotNull { item(it.obj()) }
        return Section(
            title = title,
            items = if (key == "musicCardShelfRenderer") listOfNotNull(listItem(renderer)) + items else items,
            more = more,
            continuation = continuationIn(renderer),
        )
    }

    private fun continuationIn(container: JsonObject?): String? {
        container ?: return null
        container["continuations"].arr()?.forEach { entry ->
            entry.obj()?.values?.forEach { data ->
                data
                    .obj()
                    .s("continuation")
                    ?.takeIf(String::isNotBlank)
                    ?.let { return it }
            }
        }
        return continuationAtEnd((container["contents"] ?: container["items"]).arr())
    }

    private fun continuationAtEnd(items: JsonArray?): String? =
        items
            ?.lastOrNull()
            .obj()
            ?.o("continuationItemRenderer")
            ?.findString("token")
            ?.takeIf(String::isNotBlank)

    private fun item(raw: JsonObject?): YTItem? {
        raw ?: return null
        raw.o("musicNavigationButtonRenderer")?.let { return navigationButton(it) }
        raw.o("musicMultiRowListItemRenderer")?.let { return episode(it) }
        raw.o("playlistPanelVideoRenderer")?.let { return panelSong(it) }
        raw
            .o("playlistPanelVideoWrapperRenderer")
            ?.o("primaryRenderer")
            ?.o("playlistPanelVideoRenderer")
            ?.let { return panelSong(it) }
        val renderer = raw.o("musicResponsiveListItemRenderer") ?: raw.o("musicTwoRowItemRenderer") ?: return null
        return listItem(renderer)
    }

    private fun listItem(renderer: JsonObject): YTItem? {
        val columns =
            renderer["flexColumns"]
                .arr()
                ?.map {
                    it.obj()?.o("musicResponsiveListItemFlexColumnRenderer")?.get("text")
                }.orEmpty()
        val titleElement = columns.firstOrNull() ?: renderer["title"]
        val title = titleElement.text() ?: return null
        val titleEndpoint = titleElement.runs().firstOrNull()?.o("navigationEndpoint")
        val endpoint = renderer.o("navigationEndpoint") ?: renderer.o("onTap") ?: titleEndpoint
        val playEndpoint =
            (renderer["overlay"] ?: renderer["thumbnailOverlay"]).findObject("playNavigationEndpoint")
        val metadataRuns =
            if (columns.size > 1) {
                columns.drop(1).flatMapIndexed { index, column -> (if (index > 0) listOf(SEPARATOR) else emptyList()) + column.runs() }
            } else {
                renderer["subtitle"].runs()
            }
        val thumbnail = thumbnailOf(renderer)
        val browseId = endpoint.browseId()
        val pageType = endpoint.pageType()
        val videoId =
            renderer.o("playlistItemData").s("videoId")
                ?: endpoint.watch().s("videoId")
                ?: titleEndpoint.watch().s("videoId")
                ?: playEndpoint.watch().s("videoId")

        if (videoId != null && !isAlbum(browseId, pageType)) {
            val meta = metadata(metadataRuns, artistFallback = true)
            val duration = meta.duration ?: fixedColumnDuration(renderer)
            val setVideoId = renderer.o("playlistItemData").s("playlistSetVideoId")
            if (isEpisode(browseId, pageType) || meta.podcast != null) {
                return EpisodeItem(
                    id = videoId,
                    title = title,
                    thumbnail = thumbnail,
                    author = meta.podcast ?: meta.artists.firstOrNull(),
                    podcastId = meta.podcast?.id,
                    durationSeconds = duration,
                    playlistSetVideoId = setVideoId,
                )
            }
            return SongItem(
                id = videoId,
                title = title,
                thumbnail = thumbnail,
                artists = meta.artists,
                album = meta.album,
                durationSeconds = duration,
                explicit = hasExplicitBadge(renderer),
                playlistSetVideoId = setVideoId,
                musicVideoType = (endpoint ?: titleEndpoint ?: playEndpoint).findString("musicVideoType"),
            )
        }

        browseId ?: return null
        val meta = metadata(metadataRuns)
        val subtitle = metadataRuns.joinToString("") { it.s("text").orEmpty() }.takeIf(String::isNotBlank)
        return when {
            isEpisode(browseId, pageType) -> {
                EpisodeItem(browseId.removePrefix("MPED"), title, thumbnail, meta.podcast ?: meta.artists.firstOrNull(), meta.podcast?.id)
            }

            isPodcastShow(browseId, pageType) -> {
                PodcastItem(browseId, title, thumbnail, meta.artists.firstOrNull())
            }

            isArtist(browseId, pageType) -> {
                ArtistItem(browseId, title, thumbnail, subtitle)
            }

            isAlbum(browseId, pageType) -> {
                AlbumItem(
                    id = browseId,
                    title = title,
                    thumbnail = thumbnail,
                    artists = meta.artists,
                    year = meta.year,
                    playlistId = playEndpoint?.findString("playlistId"),
                    explicit = hasExplicitBadge(renderer),
                )
            }

            isPlaylist(browseId, pageType) -> {
                PlaylistItem(browseId, title, thumbnail, meta.artists.firstOrNull(), subtitle)
            }

            else -> {
                BrowseLink(browseId, title, thumbnail, endpoint.browseParams())
            }
        }
    }

    private fun episode(renderer: JsonObject): EpisodeItem? {
        val title = renderer["title"].text() ?: return null
        val endpoint = renderer.o("onTap") ?: renderer.o("navigationEndpoint")
        val videoId =
            endpoint.watch().s("videoId")
                ?: renderer["overlay"].findObject("playNavigationEndpoint").watch().s("videoId")
                ?: return null
        val showRuns = renderer["secondTitle"].runs() + renderer["subtitle"].runs()
        val podcast = linkedRefs(showRuns).firstOrNull { it.id?.startsWith("MPSP") == true }
        val durationText =
            renderer
                .o("playbackProgress")
                ?.o("musicPlaybackProgressRenderer")
                ?.get("durationText")
                .text()
                ?.trim(' ', '•', '·')
                ?.takeIf(String::isNotBlank)
        return EpisodeItem(
            id = videoId,
            title = title,
            thumbnail = thumbnailOf(renderer),
            author = podcast ?: renderer["secondTitle"].text()?.let { ArtistRef(it, null) },
            podcastId = podcast?.id,
            durationSeconds = durationText?.let(::parseClock),
            durationText = durationText,
            subtitle = renderer["subtitle"].text(),
            description = renderer["description"].text(),
            playlistSetVideoId = endpoint.watch().s("playlistSetVideoId"),
        )
    }

    private fun panelSong(renderer: JsonObject): SongItem? {
        val endpoint = renderer.o("navigationEndpoint")
        val videoId = renderer.s("videoId") ?: endpoint.watch().s("videoId") ?: return null
        val title = renderer["title"].text() ?: return null
        val meta = metadata(renderer["longBylineText"].runs().ifEmpty { renderer["shortBylineText"].runs() }, artistFallback = true)
        return SongItem(
            id = videoId,
            title = title,
            thumbnail = thumbnailOf(renderer),
            artists = meta.artists,
            album = meta.album,
            durationSeconds = renderer["lengthText"].text()?.let(::parseClock),
            explicit = hasExplicitBadge(renderer),
            playlistSetVideoId = renderer.s("playlistSetVideoId") ?: endpoint.watch().s("playlistSetVideoId"),
            musicVideoType = endpoint.findString("musicVideoType"),
        )
    }

    private fun navigationButton(renderer: JsonObject): BrowseLink? {
        val title = renderer["buttonText"].text() ?: return null
        val endpoint = renderer.o("clickCommand") ?: renderer.o("navigationEndpoint")
        val browseId = endpoint.browseId() ?: return null
        val color = (renderer.o("solid")?.get("leftStripeColor") as? JsonPrimitive)?.longOrNull
        return BrowseLink(browseId, title, params = endpoint.browseParams(), color = color)
    }

    private fun chip(renderer: JsonObject): BrowseLink? {
        val title = renderer["text"].text() ?: return null
        val endpoint = renderer.o("navigationEndpoint")
        return BrowseLink(endpoint.browseId() ?: return null, title, params = endpoint.browseParams())
    }

    private class Metadata(
        val artists: List<ArtistRef>,
        val album: AlbumRef?,
        val podcast: ArtistRef?,
        val year: Int?,
        val duration: Int?,
    )

    // "Artist • Album • 2020 • 3:45". Plain text is never matched against words, since it's localized.
    private fun metadata(
        runs: List<JsonObject>,
        artistFallback: Boolean = false,
    ): Metadata {
        val artists = mutableListOf<ArtistRef>()
        var album: AlbumRef? = null
        var podcast: ArtistRef? = null
        var year: Int? = null
        var duration: Int? = null
        val unlinked = mutableListOf<String>()
        for (part in splitBySeparator(runs)) {
            var linked = false
            for (run in part) {
                val endpoint = run.o("navigationEndpoint") ?: continue
                val id = endpoint.browseId() ?: continue
                val name = run.s("text")?.trim()?.takeIf(String::isNotEmpty) ?: continue
                val pageType = endpoint.pageType()
                when {
                    isAlbum(id, pageType) -> album = AlbumRef(name, id)
                    isPodcastShow(id, pageType) -> podcast = ArtistRef(name, id)
                    isArtist(id, pageType) -> artists += ArtistRef(name, id)
                    else -> continue
                }
                linked = true
            }
            if (linked) continue
            val text = part.joinToString("") { it.s("text").orEmpty() }.trim()
            when {
                text.isEmpty() -> Unit
                parseClock(text) != null -> duration = duration ?: parseClock(text)
                YEAR.matches(text) -> year = year ?: text.toInt()
                else -> unlinked += text
            }
        }
        // Can pick up a type label like "Song" in unfiltered search rows.
        if (artistFallback && artists.isEmpty()) unlinked.firstOrNull()?.let { artists += ArtistRef(it, null) }
        return Metadata(artists, album, podcast, year, duration)
    }

    private fun splitBySeparator(runs: List<JsonObject>): List<List<JsonObject>> {
        val parts = mutableListOf(mutableListOf<JsonObject>())
        for (run in runs) {
            if (run.s("text")?.trim() == "•") parts += mutableListOf<JsonObject>() else parts.last() += run
        }
        return parts
    }

    private fun linkedRefs(runs: List<JsonObject>): List<ArtistRef> =
        runs.mapNotNull { run ->
            val id = run.o("navigationEndpoint").browseId() ?: return@mapNotNull null
            ArtistRef(run.s("text")?.trim() ?: return@mapNotNull null, id)
        }

    private fun fixedColumnDuration(renderer: JsonObject): Int? =
        renderer["fixedColumns"]
            .arr()
            ?.firstOrNull()
            .obj()
            ?.o("musicResponsiveListItemFixedColumnRenderer")
            ?.get("text")
            .text()
            ?.let(::parseClock)

    private fun isAlbum(
        browseId: String?,
        pageType: String?,
    ): Boolean =
        pageType == "MUSIC_PAGE_TYPE_ALBUM" || pageType == "MUSIC_PAGE_TYPE_AUDIOBOOK" ||
            (pageType == null && browseId != null && (browseId.startsWith("MPREb") || browseId.startsWith("FEmusic_release_detail")))

    private fun isArtist(
        browseId: String,
        pageType: String?,
    ): Boolean =
        pageType == "MUSIC_PAGE_TYPE_ARTIST" || pageType == "MUSIC_PAGE_TYPE_LIBRARY_ARTIST" ||
            pageType == "MUSIC_PAGE_TYPE_USER_CHANNEL" || (pageType == null && browseId.startsWith("UC"))

    private fun isPodcastShow(
        browseId: String,
        pageType: String?,
    ): Boolean = pageType == "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE" || browseId.startsWith("MPSP")

    private fun isEpisode(
        browseId: String?,
        pageType: String?,
    ): Boolean =
        browseId?.startsWith("MPED") == true || pageType == "MUSIC_PAGE_TYPE_NON_MUSIC_AUDIO_TRACK_PAGE" ||
            pageType?.contains("PODCAST_EPISODE") == true

    private fun isPlaylist(
        browseId: String,
        pageType: String?,
    ): Boolean =
        pageType == "MUSIC_PAGE_TYPE_PLAYLIST" ||
            (pageType == null && PLAYLIST_PREFIXES.any { browseId.startsWith(it) })

    private val PLAYLIST_PREFIXES = listOf("VL", "PL", "RD", "OLAK5uy_")
    private val YEAR = Regex("\\d{4}")
    private val CLOCK = Regex("\\d{1,3}(?::\\d{2}){1,2}")
    private val SEPARATOR = JsonObject(mapOf("text" to JsonPrimitive(" • ")))

    internal fun parseClock(text: String): Int? {
        val trimmed = text.trim()
        if (!CLOCK.matches(trimmed)) return null
        return trimmed.split(':').fold(0) { total, part -> total * 60 + part.toInt() }
    }

    private val HEADERS =
        setOf(
            "musicImmersiveHeaderRenderer",
            "musicVisualHeaderRenderer",
            "musicDetailHeaderRenderer",
            "musicResponsiveHeaderRenderer",
            "musicHeaderRenderer",
        )

    private fun header(root: JsonObject): JsonObject? = root.findObject(HEADERS)

    private fun descriptionOf(header: JsonObject): String? {
        val description = header["description"]
        return (description.findObject("musicDescriptionShelfRenderer")?.get("description") ?: description).text()
    }

    private fun thumbnailOf(renderer: JsonObject?): String? =
        (renderer?.get("thumbnail") ?: renderer?.get("thumbnailRenderer") ?: renderer?.get("foregroundThumbnail"))
            .findElement("thumbnails")
            .arr()
            ?.lastOrNull()
            .obj()
            .s("url")

    private fun hasExplicitBadge(renderer: JsonObject): Boolean =
        listOf("badges", "subtitleBadges", "subtitleBadge").any { key ->
            renderer[key].findString("iconType") { it == "MUSIC_EXPLICIT_BADGE" } != null
        }

    private fun JsonElement?.obj(): JsonObject? = this as? JsonObject

    private fun JsonElement?.arr(): JsonArray? = this as? JsonArray

    private fun JsonObject?.o(key: String): JsonObject? = this?.get(key) as? JsonObject

    private fun JsonObject?.s(key: String): String? = (this?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonElement.bool(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

    private fun JsonElement?.runs(): List<JsonObject> =
        obj()
            ?.get("runs")
            .arr()
            ?.mapNotNull { it.obj() }
            .orEmpty()

    private fun JsonElement?.text(): String? {
        val element = obj() ?: return null
        element.s("simpleText")?.let { return it.takeIf(String::isNotBlank) }
        return element["runs"]
            .arr()
            ?.joinToString("") { it.obj().s("text").orEmpty() }
            ?.takeIf(String::isNotBlank)
    }

    private fun JsonObject?.watch(): JsonObject? = o("watchEndpoint")

    private fun JsonObject?.browseId(): String? = o("browseEndpoint").s("browseId")

    private fun JsonObject?.browseParams(): String? = o("browseEndpoint").s("params")

    private fun JsonObject?.pageType(): String? = o("browseEndpoint").findString("pageType")

    private fun JsonElement?.findElement(key: String): JsonElement? =
        when (this) {
            is JsonObject -> this[key] ?: values.firstNotNullOfOrNull { it.findElement(key) }
            is JsonArray -> firstNotNullOfOrNull { it.findElement(key) }
            else -> null
        }

    private fun JsonElement?.findObject(key: String): JsonObject? = findObject(setOf(key))

    private fun JsonElement?.findObject(keys: Set<String>): JsonObject? =
        when (this) {
            is JsonObject -> {
                entries.firstNotNullOfOrNull { (key, value) -> (value as? JsonObject)?.takeIf { key in keys } }
                    ?: values.firstNotNullOfOrNull { it.findObject(keys) }
            }

            is JsonArray -> {
                firstNotNullOfOrNull { it.findObject(keys) }
            }

            else -> {
                null
            }
        }

    private fun JsonElement?.findObjects(key: String): List<JsonObject> {
        val found = mutableListOf<JsonObject>()

        fun walk(element: JsonElement?) {
            when (element) {
                is JsonObject -> element.forEach { (k, v) -> if (k == key && v is JsonObject) found += v else walk(v) }
                is JsonArray -> element.forEach(::walk)
                else -> Unit
            }
        }
        walk(this)
        return found
    }

    private fun JsonElement?.findString(
        key: String,
        accept: (String) -> Boolean = { true },
    ): String? =
        when (this) {
            is JsonObject -> {
                (this[key] as? JsonPrimitive)?.takeIf { it.isString && accept(it.content) }?.content
                    ?: values.firstNotNullOfOrNull { it.findString(key, accept) }
            }

            is JsonArray -> {
                firstNotNullOfOrNull { it.findString(key, accept) }
            }

            else -> {
                null
            }
        }
}
