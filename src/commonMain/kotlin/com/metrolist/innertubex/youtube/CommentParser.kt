package com.metrolist.innertubex.youtube

import kotlinx.serialization.json.JsonElement

/** Comment pages list view models that hold only keys; the text, author and counts arrive as separate entities. */
internal object CommentParser {
    fun parse(
        root: JsonElement,
        videoId: String,
    ): CommentsPage {
        val entities =
            WatchParser
                .mutations(root)
                .mapNotNull { mutation ->
                    mutation.string("entityKey")?.let { it to mutation.at("payload") }
                }.toMap()
        val comments = mutableListOf<Comment>()
        var continuation: String? = null
        root.walk { key, value ->
            when (key) {
                "frameworkUpdates", "header", "responseContext" -> {
                    false
                }

                "commentThreadRenderer" -> {
                    false.also {
                        val replies = value.at("replies", "commentRepliesRenderer")
                        comment(value.at("commentViewModel", "commentViewModel"), entities, videoId)?.let {
                            comments +=
                                it.copy(
                                    repliesText = replies.text("viewReplies", "buttonRenderer", "text"),
                                    repliesToken = FeedParser.continuationToken(replies),
                                )
                        }
                    }
                }

                "commentViewModel" -> {
                    false.also { comment(value, entities, videoId)?.let(comments::add) }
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
            comments = comments.distinctBy { it.id },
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
    ): Comment? {
        val entity = entities[model.string("commentKey")].at("commentEntityPayload") ?: return null
        val state = entities[model.string("toolbarStateKey")].at("engagementToolbarStateEntityPayload")
        val surface = entities[model.string("toolbarSurfaceKey")].at("engagementToolbarSurfaceEntityPayload")
        val author = entity.at("author")

        val likeStatus =
            when (state.string("likeState")) {
                "TOOLBAR_LIKE_STATE_LIKED" -> LikeStatus.LIKE
                "TOOLBAR_LIKE_STATE_DISLIKED" -> LikeStatus.DISLIKE
                else -> LikeStatus.NONE
            }

        fun action(name: String) = surface.at(name).find("performCommentActionEndpoint").string("action")
        return Comment(
            id = entity.string("properties", "commentId") ?: return null,
            author = author.string("displayName")?.ifBlank { null } ?: legacyName(author).orEmpty(),
            authorId = author.string("channelId"),
            authorAvatar = author.string("avatarThumbnailUrl"),
            isCreator = author.bool("isCreator") == true,
            isVerified = author.bool("isVerified") == true || author.bool("isArtist") == true,
            isPinned = model.string("pinnedText") != null,
            isHearted = state.string("heartState") == "TOOLBAR_HEART_STATE_HEARTED",
            body = RichTextParser.attributed(entity.at("properties", "content"), videoId) ?: RichText(""),
            publishedText = entity.string("properties", "publishedTime"),
            // YouTube sends the count with and without the account's own like.
            likesText =
                (
                    entity.string("toolbar", "likeCountLiked").takeIf { likeStatus == LikeStatus.LIKE }
                        ?: entity.string("toolbar", "likeCountNotliked")
                )?.trim()
                    ?.ifEmpty { null },
            likeStatus = likeStatus,
            repliesText = null,
            repliesToken = null,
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
