package com.metrolist.innertubex.extraction

import com.metrolist.innertubex.models.response.PlayerResponse.StreamingData.Format
import com.metrolist.innertubex.sabr.ProtoReader
import kotlin.io.encoding.Base64

public fun selectBestAudioFormat(
    formats: List<Format>,
    audioQuality: AudioQuality = AudioQuality.AUTO,
    requireUrl: Boolean = true,
): Format? {
    var best: Format? = null
    var bestTrackRank = 0
    var bestHasPreferredContainer = false
    var bestScore = 0L
    for (format in formats) {
        if (!format.isAudio || !format.mimeType.startsWith("audio/", ignoreCase = true)) continue
        if (requireUrl && format.url.isNullOrBlank()) continue

        // Track priority comes before container eligibility, even if the original has no MP4.
        val trackRank = format.audioTrackRank()
        if (trackRank < bestTrackRank) continue
        if (trackRank > bestTrackRank) {
            bestTrackRank = trackRank
            best = null
        }

        val preferred: Boolean
        val score: Long
        when (audioQuality) {
            AudioQuality.HIGH -> {
                if (best == null || highAudioFormatComparator.compare(format, best) > 0) best = format
                continue
            }

            AudioQuality.LOW -> {
                preferred = format.mimeType.contains("audio/mp4", ignoreCase = true)
                score = -format.bitrate.toLong()
            }

            AudioQuality.AUTO -> {
                val container = format.audioContainerRank()
                preferred = container == 2
                score = format.audioFormatScore(container)
            }

            AudioQuality.MP4 -> {
                if (!format.mimeType.contains("audio/mp4", ignoreCase = true)) continue
                preferred = true
                score = format.audioFormatScore(format.audioContainerRank())
            }
        }
        val better =
            when {
                best == null -> true
                preferred != bestHasPreferredContainer -> preferred
                else -> score > bestScore
            }
        if (better) {
            best = format
            bestHasPreferredContainer = preferred
            bestScore = score
        }
    }
    return best
}

private fun Format.audioTrackRank(): Int =
    when {
        audioContent() == "original" -> 2
        audioTrack?.audioIsDefault == true -> 1
        else -> 0
    }

// xtags is a base64url protobuf map of repeated {1: key, 2: value} entries, e.g. acont=original.
private fun Format.audioContent(): String? {
    val encoded = xtags?.takeIf { it.length <= MAX_XTAGS_LENGTH } ?: return null
    return runCatching {
        val reader = ProtoReader(Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(encoded))
        while (reader.hasRemaining) {
            val tag = reader.tag()
            if (tag.field != 1 || tag.wireType != 2) {
                reader.skip(tag)
                continue
            }
            val entry = reader.slice()
            var key: String? = null
            var valueSlice: ProtoReader? = null
            while (entry.hasRemaining) {
                val entryTag = entry.tag()
                when {
                    entryTag.field == 1 && entryTag.wireType == 2 -> key = entry.string()
                    entryTag.field == 2 && entryTag.wireType == 2 -> valueSlice = entry.slice()
                    else -> entry.skip(entryTag)
                }
            }
            if (key == "acont") {
                return@runCatching valueSlice?.let { slice ->
                    slice.readRemainingUtf8()
                }
            }
        }
        null
    }.getOrNull()
}

private const val MAX_XTAGS_LENGTH = 1024

public fun selectBestVideoFormat(
    formats: List<Format>,
    requireUrl: Boolean = true,
    maxHeight: Int = 2160,
): Format? {
    var best: Format? = null
    for (format in formats) {
        val height = format.height ?: continue
        if (format.width == null || height <= 0 || (requireUrl && format.url.isNullOrBlank())) continue
        val bestHeight = best?.height
        val better =
            when {
                bestHeight == null -> true
                height == bestHeight -> videoFormatComparator.compare(format, best) > 0
                bestHeight > maxHeight -> height < bestHeight
                else -> height <= maxHeight && height > bestHeight
            }
        if (better) best = format
    }
    return best
}

private fun Format.audioFormatScore(containerRank: Int): Long {
    val channelBonus =
        when (audioChannels) {
            2 -> 50_000
            1 -> 0
            else -> 25_000
        }
    return containerRank * 50_000_000L +
        channelBonus +
        bitrate.toLong() +
        (audioSampleRate ?: 0).coerceIn(0, 48_000) / 10
}

private val highAudioFormatComparator =
    compareBy<Format> { it.bitrate }
        .thenBy { it.audioChannelRank() }
        .thenBy { (it.audioSampleRate ?: 0).coerceIn(0, 48_000) }
        .thenBy { it.audioContainerRank() }

private fun Format.audioChannelRank(): Int =
    when (audioChannels) {
        2 -> 2
        null -> 1
        else -> 0
    }

private fun Format.audioContainerRank(): Int =
    when {
        mimeType.contains("audio/webm", ignoreCase = true) -> 2
        mimeType.contains("audio/mp4", ignoreCase = true) -> 1
        else -> 0
    }

// AVC and VP9 both have broad native decoding support; avoid excess bitrate at the same resolution.
private val videoFormatComparator =
    compareBy<Format> {
        val codec = it.mimeType.lowercase()
        when {
            "av01" in codec -> 1
            "avc1" in codec || "vp09" in codec || "vp9" in codec || "video/mp4" in codec || "video/webm" in codec -> 2
            else -> 0
        }
    }.thenByDescending { it.bitrate.takeIf { bitrate -> bitrate > 0 } ?: Int.MAX_VALUE }
