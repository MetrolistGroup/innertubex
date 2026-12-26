package com.metrolist.innertubex.youtube

import kotlinx.serialization.json.JsonElement

internal object PlayerParser {
    /** What [contentWarning] and [extras] read: about 3 kB of an answer that is otherwise 150 kB. Verify additions live. */
    const val FIELD_MASK =
        "playabilityStatus," +
            "captions.playerCaptionsTracklistRenderer.captionTracks(name,languageCode,kind,baseUrl)," +
            "storyboards.playerStoryboardSpecRenderer.spec," +
            "videoDetails.lengthSeconds"

    fun contentWarning(root: JsonElement): String? {
        val status = root.at("playabilityStatus")
        if (status.string("status") != "CONTENT_CHECK_REQUIRED") return null
        return status.string("reason") ?: status.find("interstitialViewModel").text("description").orEmpty()
    }

    fun isAccepted(root: JsonElement): Boolean = root.string("playabilityStatus", "status") == "OK"

    fun isConnectionRefusal(root: JsonElement): Boolean =
        root.string("playabilityStatus", "status").let { it == "LOGIN_REQUIRED" || it == "UNPLAYABLE" }

    fun extras(root: JsonElement): PlayerExtras {
        val captions =
            root.array("captions", "playerCaptionsTracklistRenderer", "captionTracks").mapNotNull {
                CaptionTrack(
                    name = it.text("name") ?: return@mapNotNull null,
                    languageCode = it.string("languageCode") ?: return@mapNotNull null,
                    isAutomatic = it.string("kind") == "asr",
                    url = it.string("baseUrl")?.let(::absoluteUrl) ?: return@mapNotNull null,
                )
            }
        val durationMs = root.string("videoDetails", "lengthSeconds")?.toLongOrNull()?.times(1000) ?: 0
        return PlayerExtras(
            captions = captions,
            storyboard = storyboard(root.string("storyboards", "playerStoryboardSpecRenderer", "spec"), durationMs),
            contentWarning = contentWarning(root),
        )
    }

    /** Spec: base URL with $L/$N/$M, then per level `width#height#count#columns#rows#interval#name#signature`. */
    fun storyboard(
        spec: String?,
        durationMs: Long,
    ): Storyboard? {
        val sections = spec?.split('|') ?: return null
        val levels = sections.drop(1)
        return levels
            .withIndex()
            .mapNotNull { (level, section) ->
                val fields = section.split('#')
                if (fields.size < 8) return@mapNotNull null
                val count = fields[2].toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
                // Level 0 covers the whole video in a fixed number of frames and reports no interval.
                val interval = fields[5].toLongOrNull()?.takeIf { it > 0 } ?: (durationMs / count).coerceAtLeast(1)
                Storyboard(
                    urlTemplate = sections[0].replace("\$L", level.toString()).replace("\$N", fields[6]) + "&sigh=" + fields[7],
                    frameWidth = fields[0].toIntOrNull() ?: return@mapNotNull null,
                    frameHeight = fields[1].toIntOrNull() ?: return@mapNotNull null,
                    frameCount = count,
                    columns = fields[3].toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null,
                    rows = fields[4].toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null,
                    intervalMs = interval,
                )
            }.lastOrNull()
    }

    fun captionCues(root: JsonElement): List<CaptionCue> {
        val cues =
            root
                .array("events")
                .mapNotNull { event ->
                    // Rolling automatic captions emit extra events that only append a line break.
                    if (event.string("aAppend") == "1") return@mapNotNull null
                    val start = event.string("tStartMs")?.toLongOrNull() ?: return@mapNotNull null
                    val text = event.array("segs").joinToString("") { it.string("utf8").orEmpty() }.trim()
                    if (text.isEmpty()) return@mapNotNull null
                    CaptionCue(start, start + (event.string("dDurationMs")?.toLongOrNull() ?: 0L), text)
                }.sortedBy { it.startMs }
        // Automatic captions overlap the next line. Ending each one when the next starts keeps a single line up.
        return cues.mapIndexed { index, cue ->
            val next = cues.getOrNull(index + 1)?.startMs ?: Long.MAX_VALUE
            if (next > cue.startMs && next < cue.endMs) cue.copy(endMs = next) else cue
        }
    }
}
