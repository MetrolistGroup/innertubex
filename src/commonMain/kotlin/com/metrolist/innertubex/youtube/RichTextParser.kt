package com.metrolist.innertubex.youtube

import com.metrolist.innertubex.utils.decodeQueryComponent
import kotlinx.serialization.json.JsonElement

internal object RichTextParser {
    /** Parses `{content, commandRuns}`. Offsets are UTF-16 units, the same as Kotlin string indices. */
    fun attributed(
        node: JsonElement?,
        currentVideoId: String?,
    ): RichText? {
        val text = node.string("content") ?: return null
        val runs = node.array("commandRuns")
        if (runs.isEmpty()) return RichText(text)
        val links =
            runs.mapNotNull { run ->
                val start = run.string("startIndex")?.toIntOrNull() ?: 0
                val end = start + (run.string("length")?.toIntOrNull() ?: return@mapNotNull null)
                if (start !in 0..end || end > text.length) return@mapNotNull null
                target(run.at("onTap", "innertubeCommand"), currentVideoId)?.let { TextLink(start, end, it) }
            }
        return RichText(text, links)
    }

    /** Parses `runs`, where each piece of text carries its own link. */
    fun runs(node: JsonElement?): RichText {
        val simpleText = node.string("simpleText").orEmpty()
        val runs = node.array("runs")
        if (runs.isEmpty()) return RichText(simpleText)
        val text = StringBuilder(simpleText)
        val links = mutableListOf<TextLink>()
        runs.forEach { run ->
            val start = text.length
            text.append(run.string("text").orEmpty())
            target(run.at("navigationEndpoint"), null)?.let { links += TextLink(start, text.length, it) }
        }
        return RichText(text.toString(), links)
    }

    fun target(
        command: JsonElement?,
        currentVideoId: String?,
    ): LinkTarget? {
        if (command == null) return null
        command.at("watchEndpoint")?.let { watch ->
            val id = watch.string("videoId") ?: return null
            val seconds = watch.string("startTimeSeconds")?.toIntOrNull()
            return if (id == currentVideoId && seconds != null) LinkTarget.Seek(seconds) else LinkTarget.Video(id, seconds)
        }
        command.string("browseEndpoint", "browseId")?.let { id ->
            return when {
                id.startsWith("UC") -> {
                    LinkTarget.Channel(id)
                }

                id.startsWith("VL") -> {
                    LinkTarget.Playlist(id.removePrefix("VL"))
                }

                else -> {
                    command.string("commandMetadata", "webCommandMetadata", "url")?.let { url ->
                        if (url.startsWith("/hashtag/")) {
                            decodeOrNull(url.removePrefix("/hashtag/"))?.let { LinkTarget.Search("#$it") }
                        } else {
                            LinkTarget.Web("https://www.youtube.com$url")
                        }
                    }
                }
            }
        }
        return command.string("urlEndpoint", "url")?.let { LinkTarget.Web(unwrapRedirect(it)) }
    }

    /** YouTube routes outgoing links through a tracking redirect that carries the real address in `q`. */
    fun unwrapRedirect(url: String): String {
        val absolute = if (url.startsWith("/redirect")) "https://www.youtube.com$url" else url
        if (!absolute.startsWith("https://www.youtube.com/redirect?")) return absolute
        val query = absolute.substringAfter('?').split('&').firstOrNull { it.startsWith("q=") } ?: return absolute
        return decodeOrNull(query.removePrefix("q=")) ?: absolute
    }

    /** One badly encoded link must not lose the page it is on. */
    private fun decodeOrNull(value: String): String? = runCatching { decodeQueryComponent(value) }.getOrNull()
}
