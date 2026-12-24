package com.metrolist.innertubex.youtube

import kotlinx.serialization.json.JsonElement

internal object PostParser {
    fun post(node: JsonElement): PostItem? {
        val attachment = node.at("backstageAttachment")
        return PostItem(
            id = node.string("postId") ?: return null,
            author = node.text("authorText") ?: return null,
            authorAvatar = node.largestImage("authorThumbnail", "thumbnails"),
            publishedText = node.text("publishedTimeText"),
            body = RichTextParser.runs(node.at("contentText")),
            images = attachment.findAll("backstageImageRenderer").mapNotNull { it.largestImage("image", "thumbnails") },
            video = attachment.at("videoRenderer")?.let(FeedParser::video),
            pollChoices = attachment.array("pollRenderer", "choices").mapNotNull { it.text("text") },
            likesText = node.text("voteCount"),
        )
    }
}
