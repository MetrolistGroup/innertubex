package com.metrolist.innertubex.youtube

import kotlinx.serialization.json.JsonElement

/** Comment pages list view models that hold only keys; the text, author and counts arrive as separate entities. */
internal object CommentParser {
    fun parse(
        root: JsonElement,
        videoId: String,
    ): CommentsPage {
        val entities = HashMap<String, JsonElement?>()
        for (mutation in WatchParser.mutations(root)) {
            val key = mutation.string("entityKey") ?: continue
            entities[key] = mutation.at("payload")
        }
        val comments = mutableListOf<Comment>()
        val seenIds = HashSet<String>()
        var continuation: String? = null
        root.walk { key, value ->
            when (key) {
                "frameworkUpdates", "header", "responseContext" -> {
                    false
                }

                "commentThreadRenderer" -> {
                    val model = value.at("commentViewModel", "commentViewModel")
                    val replies = value.at("replies", "commentRepliesRenderer")
                    comment(model, entities, videoId, seenIds, replies)?.let(comments::add)
                    false
                }

                "commentViewModel" -> {
                    comment(value, entities, videoId, seenIds)?.let(comments::add)
                    false
                }

                "continuationItemRenderer" -> {
                    false.also { FeedParser.continuationToken(value)?.let { continuation = it } }
                }

                else -> {
                    true
                }
            }
        }
        return CommentsPage(
            comments = comments,
            continuation = continuation,
            countText = root.find("commentsHeaderRenderer").text("countText"),
        )
    }

    fun sorts(panel: JsonElement?): List<CommentSort> =
        panel.at("header").find("sortFilterSubMenuRenderer").array("subMenuItems").mapNotNull {
            CommentSort(
                title = it.string("title") ?: return@mapNotNull null,
                token = it.at("serviceEndpoint").find("continuationCommand").string("token") ?: return@mapNotNull null,
                selected = it.bool("selected") == true,
            )
        }

    private fun comment(
        model: JsonElement?,
        entities: Map<String, JsonElement?>,
        videoId: String,
        seenIds: MutableSet<String>,
        replies: JsonElement? = null,
    ): Comment? {
        val entity = entities[model.string("commentKey")].at("commentEntityPayload") ?: return null
        val properties = entity.at("properties")
        val id = properties.string("commentId") ?: return null
        if (!seenIds.add(id)) return null
        val state = entities[model.string("toolbarStateKey")].at("engagementToolbarStateEntityPayload")
        val surface = entities[model.string("toolbarSurfaceKey")].at("engagementToolbarSurfaceEntityPayload")
        val author = entity.at("author")
        val toolbar = entity.at("toolbar")

        val likeStatus =
            when (state.string("likeState")) {
                "TOOLBAR_LIKE_STATE_LIKED" -> LikeStatus.LIKE
                "TOOLBAR_LIKE_STATE_DISLIKED" -> LikeStatus.DISLIKE
                else -> LikeStatus.NONE
            }

        // YouTube sends the count with and without the account's own like.
        val likedCount = if (likeStatus == LikeStatus.LIKE) toolbar.string("likeCountLiked") else null

        fun action(name: String) = surface.at(name).find("performCommentActionEndpoint").string("action")
        return Comment(
            id = id,
            author = author.string("displayName")?.ifBlank { null } ?: legacyName(author).orEmpty(),
            authorId = author.string("channelId"),
            authorAvatar = author.string("avatarThumbnailUrl"),
            isCreator = author.bool("isCreator") == true,
            isVerified = author.bool("isVerified") == true || author.bool("isArtist") == true,
            isPinned = model.string("pinnedText") != null,
            isHearted = state.string("heartState") == "TOOLBAR_HEART_STATE_HEARTED",
            body = RichTextParser.attributed(properties.at("content"), videoId) ?: RichText(""),
            publishedText = properties.string("publishedTime"),
            likesText = (likedCount ?: toolbar.string("likeCountNotliked"))?.trim()?.ifEmpty { null },
            likeStatus = likeStatus,
            repliesText = replies?.text("viewReplies", "buttonRenderer", "text"),
            repliesToken = FeedParser.continuationToken(replies),
            likeAction = action("likeCommand"),
            unlikeAction = action("unlikeCommand"),
            dislikeAction = action("dislikeCommand"),
            undislikeAction = action("undislikeCommand"),
            replyParams = surface.at("replyCommand").find("createCommentReplyEndpoint").string("createReplyParams"),
        )
    }

    /** YouTube sends no name for a channel without a handle, but its old address holds one, as in `/user/name`. */
    private fun legacyName(author: JsonElement?): String? =
        author
            .at("channelCommand")
            .find("browseEndpoint")
            .string("canonicalBaseUrl")
            ?.takeUnless { it.startsWith("/channel/") }
            ?.substringAfterLast('/')
            ?.ifBlank { null }
}
