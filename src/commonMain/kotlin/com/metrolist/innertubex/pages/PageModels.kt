package com.metrolist.innertubex.pages


/** [id] is null when the name isn't linked. */
public data class ArtistRef(
    val name: String,
    val id: String?,
)

public data class AlbumRef(
    val name: String,
    val id: String,
)

/** [id] is the video ID for songs and episodes, otherwise the browse ID. */
public sealed interface YTItem {
    public val id: String
    public val title: String
    public val thumbnail: String?
}

public data class SongItem(
    override val id: String,
    override val title: String,
    override val thumbnail: String?,
    val artists: List<ArtistRef>,
    val album: AlbumRef? = null,
    val durationSeconds: Int? = null,
    val explicit: Boolean = false,
    val playlistSetVideoId: String? = null,
    val musicVideoType: String? = null,
) : YTItem

public data class EpisodeItem(
    override val id: String,
    override val title: String,
    override val thumbnail: String?,
    val author: ArtistRef?,
    val podcastId: String? = null,
    /** Only set for "52:10" style durations. Podcasts usually send [durationText] like "52 min". */
    val durationSeconds: Int? = null,
    val durationText: String? = null,
    /** Usually the publish date, e.g. "3 days ago". */
    val subtitle: String? = null,
    val description: String? = null,
    val playlistSetVideoId: String? = null,
) : YTItem

public data class AlbumItem(
    override val id: String,
    override val title: String,
    override val thumbnail: String?,
    val artists: List<ArtistRef>,
    val year: Int? = null,
    val playlistId: String? = null,
    val explicit: Boolean = false,
) : YTItem

public data class ArtistItem(
    override val id: String,
    override val title: String,
    override val thumbnail: String?,
    val subtitle: String? = null,
) : YTItem

public data class PlaylistItem(
    override val id: String,
    override val title: String,
    override val thumbnail: String?,
    val author: ArtistRef? = null,
    val subtitle: String? = null,
) : YTItem {
    val playlistId: String get() = id.removePrefix("VL")
}

public data class PodcastItem(
    override val id: String,
    override val title: String,
    override val thumbnail: String?,
    val author: ArtistRef? = null,
) : YTItem

/** A mood or genre, home chip or "more" button. */
public data class BrowseLink(
    override val id: String,
    override val title: String,
    override val thumbnail: String? = null,
    val params: String? = null,
    val color: Long? = null,
) : YTItem

public data class Section(
    val title: String?,
    val items: List<YTItem>,
    val more: BrowseLink? = null,
    val continuation: String? = null,
)

public data class BrowsePage(
    val title: String?,
    val chips: List<BrowseLink>,
    val sections: List<Section>,
    val continuation: String?,
)
