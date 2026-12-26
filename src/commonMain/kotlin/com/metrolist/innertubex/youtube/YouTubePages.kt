package com.metrolist.innertubex.youtube

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeHttpException
import com.metrolist.innertubex.bodyAsJsonObjectLimited
import com.metrolist.innertubex.cipher.getTextOnDirectClient
import com.metrolist.innertubex.fetchCaptionText
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.utils.ConnectionRepeats
import io.ktor.client.statement.HttpResponse
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val MAX_PAGE_BYTES = 4 * 1024 * 1024
private const val MAX_SUGGESTIONS_BYTES = 256 * 1024

public enum class YouTubeSearchFilter(
    internal val params: String?,
) {
    ALL(null),
    VIDEOS("EgIQAQ=="),
    CHANNELS("EgIQAg=="),
    PLAYLISTS("EgIQAw=="),
}

public enum class ChannelTab(
    internal val params: String,
) {
    HOME("EghmZWF0dXJlZPIGBAoCMgA="),
    VIDEOS("EgZ2aWRlb3PyBgQKAjoA"),
    LIVE("EgdzdHJlYW1z8gYECgJ6AA=="),
    PLAYLISTS("EglwbGF5bGlzdHPyBgQKAkIA"),
    POSTS("EgVwb3N0c_IGBAoCSgA="),
    ;

    internal companion object {
        /** The parameters start with the tab's name, and what follows it varies. */
        fun of(params: String?): ChannelTab? {
            val start = params?.replace("%3D", "=")?.take(PREFIX) ?: return null
            return entries.firstOrNull { it.params.take(PREFIX) == start }
        }

        private const val PREFIX = 10
    }
}

/** YouTube answered 200 but did not do what was asked, as it does for a comment it refuses. */
public class YouTubeActionRejectedException internal constructor(
    operation: String,
) : IllegalStateException("$operation was rejected")

/**
 * Parsed pages and actions of plain YouTube, the counterpart of the YouTube Music functions in
 * `com.metrolist.innertubex.pages`. Shorts are left out of every page.
 *
 * Requests use the session of [innerTube], signed in when it has a login. Failed requests throw
 * [InnerTubeHttpException], with status 401 when an account action is called while signed out.
 *
 * Tokens and settings on a page belong to the account that loaded it. Drop them when [innerTube] switches accounts,
 * since an action always runs as the current one.
 */
public class YouTubePages(
    private val innerTube: InnerTube,
) {
    private val client = YouTubeClient.WEB

    // Apart from the one for streams, whose requests go to another host with TLS sessions of its own.
    private val connectionRepeats = ConnectionRepeats()

    public val isSignedIn: Boolean get() = innerTube.hasSapCookieAuth()

    /** Recommendations. Signed-out sessions get an empty page until YouTube has seen them watch something. */
    public suspend fun home(): FeedPage = feed("FEwhat_to_watch")

    public suspend fun subscriptions(): FeedPage = feed("FEsubscriptions")

    public suspend fun history(): FeedPage = feed("FEhistory")

    /** The account's playlists. */
    public suspend fun library(): FeedPage = feed("FEplaylist_aggregation")

    private suspend fun feed(browseId: String): FeedPage =
        innerTube.browse(client, browseId = browseId, setLogin = isSignedIn).parse(FeedParser::parse)

    /** Continues any [FeedPage] except search results and related videos. Also opens a [FeedChip]. */
    public suspend fun moreFeed(token: String): FeedPage =
        innerTube.browse(client, continuation = token, setLogin = isSignedIn).parse(FeedParser::parse)

    public suspend fun search(
        query: String,
        filter: YouTubeSearchFilter = YouTubeSearchFilter.ALL,
    ): FeedPage = innerTube.search(client, query = query, params = filter.params, setLogin = isSignedIn).parse(FeedParser::parse)

    public suspend fun moreSearch(token: String): FeedPage =
        innerTube.search(client, continuation = token, setLogin = isSignedIn).parse(FeedParser::parse)

    /** Completions from the endpoint youtube.com uses. [InnerTube.getSearchSuggestions] is the YouTube Music one. */
    public suspend fun suggestions(query: String): List<String> {
        val locale = innerTube.sessionSnapshot().locale
        val url =
            URLBuilder("https://suggestqueries-clients6.youtube.com/complete/search")
                .apply {
                    parameters.append("client", "youtube")
                    parameters.append("ds", "yt")
                    parameters.append("xhr", "t")
                    if (locale.hl.isNotBlank()) parameters.append("hl", locale.hl)
                    if (locale.gl.isNotBlank()) parameters.append("gl", locale.gl)
                    parameters.append("q", query)
                }.build()
        val response = innerTube.noRedirectClient.getTextOnDirectClient(url, MAX_SUGGESTIONS_BYTES)
        if (!response.status.isSuccess()) throw InnerTubeHttpException("suggestions", response.status)
        return SuggestionParser.parse(response.body.orEmpty())
    }

    /** With a [playlistId] the page also carries the playlist as [WatchPage.queue]. */
    public suspend fun watch(
        videoId: String,
        playlistId: String? = null,
    ): WatchPage = next(videoId = videoId, playlistId = playlistId).parse { WatchParser.parse(videoId, it) }

    public suspend fun moreRelated(token: String): FeedPage = next(continuation = token).parse(FeedParser::parse)

    /** [token] is [WatchPage.commentsToken], a [CommentSort.token], [Comment.repliesToken] or [CommentsPage.continuation]. */
    public suspend fun comments(
        token: String,
        videoId: String,
    ): CommentsPage = next(continuation = token).parse { CommentParser.parse(it, videoId) }

    public suspend fun channel(
        channelId: String,
        tab: ChannelTab = ChannelTab.HOME,
    ): ChannelPage =
        innerTube.browse(client, browseId = channelId, params = tab.params, setLogin = isSignedIn).parse {
            ChannelParser.channel(channelId, tab, it)
        }

    public suspend fun searchChannel(
        channelId: String,
        query: String,
    ): FeedPage =
        innerTube
            .postEndpoint("browse", client, account = isSignedIn) {
                put("browseId", channelId)
                put("params", "EgZzZWFyY2jyBgQKAloA")
                put("query", query)
            }.parse { with(ChannelParser) { FeedParser.parse(it.at("contents")).ownedBy(channelId) } }

    /** Takes the ID with or without the `VL` prefix. */
    public suspend fun playlist(playlistId: String): PlaylistPage {
        val id = playlistId.removePrefix("VL")
        return innerTube.browse(client, browseId = "VL$id", setLogin = isSignedIn).parse { ChannelParser.playlist(id, it) }
    }

    /** Resolves a handle or vanity address such as `https://www.youtube.com/@name` to a channel ID. */
    public suspend fun resolveChannel(url: String): String? =
        innerTube.postEndpoint("navigation/resolve_url", client) { put("url", url) }.parse {
            it.string("endpoint", "browseEndpoint", "browseId")
        }

    public suspend fun account(): Account? = innerTube.accountMenu(client).parse(ChannelParser::account)

    /** The subscribed channels in the order of YouTube's sidebar. */
    public suspend fun subscribedChannels(): List<SubscribedChannel> = accountRead("guide", NotificationParser::subscribedChannels) {}

    /** Every subscription with its notification level, a page at a time. */
    public suspend fun manageSubscriptions(): FeedPage = feed("FEchannels")

    public suspend fun notifications(): NotificationsPage =
        accountRead("notification/get_notification_menu", NotificationParser::page) {
            put("notificationsMenuRequestType", "NOTIFICATIONS_MENU_REQUEST_TYPE_INBOX")
        }

    public suspend fun moreNotifications(token: String): NotificationsPage =
        accountRead("notification/get_notification_menu", NotificationParser::page) { put("ctoken", token) }

    public suspend fun unseenNotifications(): Int = accountRead("notification/get_unseen_count", NotificationParser::unseen) {}

    public suspend fun setNotifications(
        channelId: String,
        level: NotificationLevel,
    ) {
        val params = NotificationParser.request(channelId, level)
        accountMutation("notification/modify_channel_preference") { put("params", params) }
    }

    public suspend fun notificationSettings(): List<AccountSetting> =
        accountRead("browse", NotificationParser::settings) { put("browseId", "SPaccount_notifications") }

    public suspend fun changeSetting(
        setting: AccountSetting,
        enabled: Boolean,
    ) {
        accountMutation("account/set_setting") {
            put("settingItemId", setting.id)
            put("newValue", buildJsonObject { put("boolValue", enabled) })
            setting.clientId?.let { put("settingItemIdForClient", it) }
        }
    }

    public suspend fun setLikeStatus(
        videoId: String,
        status: LikeStatus,
    ) {
        when (status) {
            LikeStatus.LIKE -> innerTube.likeVideo(client, videoId)
            LikeStatus.DISLIKE -> innerTube.dislikeVideo(client, videoId)
            LikeStatus.NONE -> innerTube.unlikeVideo(client, videoId)
        }.requireSuccess("setLikeStatus")
    }

    public suspend fun setSubscribed(
        channelId: String,
        subscribed: Boolean,
    ) {
        val response = if (subscribed) innerTube.subscribeChannel(client, channelId) else innerTube.unsubscribeChannel(client, channelId)
        response.requireSuccess("setSubscribed")
    }

    /** Watch later is the playlist `WL`. */
    public suspend fun saveToPlaylist(
        videoId: String,
        playlistId: String,
    ) {
        innerTube.addToPlaylist(client, playlistId, videoId).requireSuccess("saveToPlaylist")
    }

    /** Throws [YouTubeActionRejectedException] when YouTube refuses the text. */
    public suspend fun comment(
        videoId: String,
        text: String,
    ) {
        innerTube.createComment(client, videoId, text).requireAccepted("comment")
    }

    /** [replyParams] is [Comment.replyParams]. Throws [YouTubeActionRejectedException] when YouTube refuses the text. */
    public suspend fun reply(
        replyParams: String,
        text: String,
    ) {
        innerTube.createCommentReply(client, replyParams, text).requireAccepted("reply")
    }

    /** [action] is one of the action tokens of a [Comment], such as [Comment.likeAction]. */
    public suspend fun commentAction(action: String) {
        innerTube.performCommentAction(client, action).requireSuccess("commentAction")
    }

    /** What YouTube warns about before it plays the video, or null when it plays without a warning. */
    public suspend fun contentWarning(videoId: String): String? =
        playerDetails(videoId, warningAccepted = false, PlayerParser::contentWarning)

    /**
     * Captions, scrub previews and the [contentWarning], usually from one request. The iOS client still gets addresses
     * that work without a PO token.
     */
    public suspend fun playerExtras(videoId: String): PlayerExtras {
        val extras = playerDetails(videoId, warningAccepted = false, PlayerParser::extras)
        // Captions stay out of the answer until the warning is accepted.
        val warning = extras.contentWarning ?: return extras
        return playerDetails(videoId, warningAccepted = true, PlayerParser::extras).copy(contentWarning = warning)
    }

    private suspend fun <T> playerDetails(
        videoId: String,
        warningAccepted: Boolean,
        transform: (JsonObject) -> T,
    ): T {
        suspend fun request(): JsonObject =
            innerTube
                .postEndpoint("player", YouTubeClient.IOS, fieldMask = PlayerParser.FIELD_MASK, closeConnection = true) {
                    put("videoId", videoId)
                    if (warningAccepted) {
                        put("contentCheckOk", true)
                        put("racyCheckOk", true)
                    }
                }.parse { it }
        var answer = request()
        // A refused connection looks like a video without captions or a warning.
        var repeats = connectionRepeats.limit
        while (repeats-- > 0 && PlayerParser.isConnectionRefusal(answer)) answer = request()
        if (PlayerParser.isAccepted(answer)) connectionRepeats.markAccepted()
        return withContext(Dispatchers.Default) { transform(answer) }
    }

    public suspend fun captions(track: CaptionTrack): List<CaptionCue> {
        val url =
            URLBuilder()
                .takeFrom(Url(track.url))
                .apply { parameters["fmt"] = "json3" }
                .buildString()
        val body = innerTube.fetchCaptionText(url)
        return withContext(Dispatchers.Default) { PlayerParser.captionCues(Json.parseToJsonElement(body)) }
    }

    private suspend fun next(
        videoId: String? = null,
        playlistId: String? = null,
        continuation: String? = null,
    ): HttpResponse =
        innerTube.next(
            client,
            videoId = videoId,
            playlistId = playlistId,
            continuation = continuation,
            requestVisitorData = null,
            setLogin = isSignedIn,
        )

    private suspend fun <T> accountRead(
        endpoint: String,
        transform: (JsonObject) -> T,
        body: JsonObjectBuilder.() -> Unit,
    ): T = innerTube.postEndpoint(endpoint, client, account = true, body = body).parse(transform)

    private suspend fun accountMutation(
        endpoint: String,
        body: JsonObjectBuilder.() -> Unit,
    ) {
        innerTube.postEndpoint(endpoint, client, account = true, retry = false, body = body)
    }

    private suspend fun <T> HttpResponse.parse(transform: (JsonObject) -> T): T {
        requireSuccess("page")
        // Pages run to megabytes, so neither decoding nor walking them belongs on the caller's thread.
        return withContext(Dispatchers.Default) { transform(bodyAsJsonObjectLimited(MAX_PAGE_BYTES)) }
    }

    private fun HttpResponse.requireSuccess(operation: String) {
        if (!status.isSuccess()) throw InnerTubeHttpException(operation, status)
    }

    private suspend fun HttpResponse.requireAccepted(operation: String) {
        requireSuccess(operation)
        val status = bodyAsJsonObjectLimited(MAX_PAGE_BYTES).string("actionResult", "status")
        if (status != null && status != "STATUS_SUCCEEDED") throw YouTubeActionRejectedException(operation)
    }
}

internal object SuggestionParser {
    /** The answer is a JSON array, sometimes wrapped in a callback. */
    fun parse(body: String): List<String> {
        val start = body.indexOf('[')
        val end = body.lastIndexOf(']')
        if (start < 0 || end < start) return emptyList()
        return Json.parseToJsonElement(body.substring(start, end + 1)).array(1).mapNotNull { it.string(0) }
    }
}
