package com.metrolist.innertubex.youtube

import com.metrolist.innertubex.utils.decodeQueryComponent
import kotlinx.serialization.json.JsonElement
import kotlin.io.encoding.Base64

/** Subscriptions, their bells, and the notifications they send. */
internal object NotificationParser {
    /** The bell sits next to the subscribe button in one of two shapes, and both mark the current choice. */
    fun level(node: JsonElement?): NotificationLevel? {
        node
            .find("subscriptionNotificationToggleButtonRenderer")
            .string("currentStateId")
            ?.toIntOrNull()
            ?.let { state -> return NotificationLevel.entries.firstOrNull { it.state == state } }
        val choice =
            node.findAll("listItemViewModel").firstOrNull { it.bool("isSelected") == true && it.find(ENDPOINT) != null }
                ?: node.findAll("menuServiceItemRenderer").firstOrNull { it.bool("isSelected") == true && it.find(ENDPOINT) != null }
        choice.find(ENDPOINT).string("params")?.let { params -> requestedLevel(params)?.let { return it } }
        // Newer pages keep the state apart from the button, as SUBSCRIPTION_NOTIFICATION_STATE_ALL and so on.
        val states = WatchParser.mutations(node).mapNotNull { it.at("payload").find("state").string() }.filter { "NOTIFICATION" in it }
        return states.singleOrNull()?.let {
            when {
                it.endsWith("_ALL") -> NotificationLevel.ALL
                it.endsWith("_OFF") || it.endsWith("_NONE") -> NotificationLevel.NONE
                else -> NotificationLevel.PERSONALIZED
            }
        }
    }

    /** Protobuf of the channel in field 1 and the level in field 2, the way youtube.com builds it. */
    fun request(
        channelId: String,
        level: NotificationLevel,
    ): String {
        require(CHANNEL_ID.matches(channelId)) { "Invalid channel ID" }
        val channel = channelId.encodeToByteArray()
        val bytes = byteArrayOf(0x0A, channel.size.toByte()) + channel + byteArrayOf(0x12, 2, 8, level.request.toByte(), 0x18, 0, 0x20, 4)
        return Base64.UrlSafe.encode(bytes).replace("=", "%3D")
    }

    fun requestedLevel(params: String): NotificationLevel? {
        val encoded = runCatching { decodeQueryComponent(params) }.getOrNull() ?: return null
        val bytes = runCatching { PARAMS_BASE64.decode(encoded.replace('+', '-').replace('/', '_')) }.getOrNull() ?: return null
        val at = 2 + (bytes.getOrNull(1) ?: return null)
        if (bytes.getOrNull(at) != 0x12.toByte() || bytes.getOrNull(at + 2) != 8.toByte()) return null
        return NotificationLevel.entries.firstOrNull { it.request == bytes.getOrNull(at + 3)?.toInt() }
    }

    fun subscribedChannels(root: JsonElement): List<SubscribedChannel> =
        root
            .findAll("guideEntryRenderer")
            .mapNotNull { entry ->
                SubscribedChannel(
                    id =
                        entry.string("navigationEndpoint", "browseEndpoint", "browseId")?.takeIf { it.startsWith("UC") }
                            ?: return@mapNotNull null,
                    name = entry.text("formattedTitle") ?: return@mapNotNull null,
                    avatar = entry.largestImage("thumbnail", "thumbnails") ?: return@mapNotNull null,
                    hasNew = entry.string("presentationStyle").orEmpty().endsWith("_NEW_CONTENT"),
                    isLive = entry.bool("badges", "liveBroadcasting") == true,
                )
            }.distinctBy { it.id }

    fun page(root: JsonElement): NotificationsPage =
        NotificationsPage(
            notifications = root.findAll("notificationRenderer").mapNotNull(::notification).distinctBy { it.id },
            continuation =
                root
                    .findAll(
                        "continuationItemRenderer",
                    ).firstNotNullOfOrNull { it.find("getNotificationMenuEndpoint").string("ctoken") },
        )

    private fun notification(node: JsonElement): Notification? {
        val endpoint = node.at("navigationEndpoint")
        return Notification(
            id = node.string("notificationId") ?: return null,
            text = node.text("shortMessage") ?: return null,
            sentText = node.text("sentTimeText"),
            avatar = node.largestImage("thumbnail", "thumbnails"),
            thumbnail = node.largestImage("videoThumbnail", "thumbnails"),
            read = node.bool("read") == true,
            // Replies to a comment open the video they were left on.
            target =
                endpoint.string("getCommentsFromInboxCommand", "videoId")?.let { LinkTarget.Video(it, null) }
                    ?: RichTextParser.target(endpoint, null),
        )
    }

    fun unseen(root: JsonElement): Int =
        (root.string("unseenCount") ?: root.find("updateNotificationsUnseenCountAction").string("unseenCount"))?.toIntOrNull() ?: 0

    fun settings(root: JsonElement): List<AccountSetting> =
        root.findAll("settingsSwitchRenderer").mapNotNull { node ->
            val change =
                node.at("enableServiceEndpoint").find("setSettingEndpoint") ?: node.at("disableServiceEndpoint").find("setSettingEndpoint")
            AccountSetting(
                id = change.string("settingItemId") ?: return@mapNotNull null,
                title = node.text("title") ?: return@mapNotNull null,
                hint = node.text("subtitle"),
                enabled = node.bool("enabled") == true,
                clientId = change.string("settingItemIdForClient"),
            )
        }

    private const val ENDPOINT = "modifyChannelNotificationPreferenceEndpoint"
    private val CHANNEL_ID = Regex("UC[A-Za-z0-9_-]{22}")
    private val PARAMS_BASE64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)
}
