package com.metrolist.innertubex

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.readBuffer
import kotlinx.io.Buffer
import kotlinx.io.readByteArray

/** Reads a response body while enforcing a byte limit before and during streaming. */
public suspend fun HttpResponse.bodyAsTextLimited(maxBytes: Int): String = bodyAsTextLimited(maxBytes, stopWhen = null)

/**
 * Like [bodyAsTextLimited], but returns the prefix read so far and cancels the rest of the body once
 * [stopWhen] accepts it. [stopWhen] is checked at doubling intervals so a full read stays linear.
 * Only effective on streaming responses; a non-streaming call has already buffered the whole body.
 */
internal suspend fun HttpResponse.bodyAsTextLimited(
    maxBytes: Int,
    stopWhen: (suspend (String) -> Boolean)?,
): String {
    require(maxBytes > 0) { "Maximum response size must be positive" }
    val channel = bodyAsChannel()
    try {
        if (stopWhen == null) {
            return channel.readBodyLimited(contentLength(), maxBytes).readByteArray().decodeToString()
        }

        return channel.readPrefixLimited(maxBytes, stopWhen)
    } catch (error: Throwable) {
        channel.cancel(error)
        throw error
    }
}

internal suspend fun ByteReadChannel.readPrefixLimited(
    maxBytes: Int,
    stopWhen: suspend (String) -> Boolean,
): String {
    val readBuffer = ByteArray(minOf(DEFAULT_READ_BUFFER_SIZE, maxBytes))
    var bytes = ByteArray(minOf(FIRST_STOP_CHECK_BYTES, maxBytes))
    var size = 0
    var nextCheck = FIRST_STOP_CHECK_BYTES.toLong()
    while (true) {
        // Check the final legal prefix before a read can consume bytes beyond the limit.
        val readSize = if (size < maxBytes) minOf(readBuffer.size, maxBytes - size) else 1
        val count = readAvailable(readBuffer, 0, readSize)
        if (count == -1) break
        if (count == 0) continue
        if (size > maxBytes - count) {
            throw ResponseTooLargeException(maxBytes)
        }
        if (size + count > bytes.size) {
            bytes = bytes.copyOf(minOf(maxBytes.toLong(), maxOf(size.toLong() + count, bytes.size * 2L)).toInt())
        }
        readBuffer.copyInto(bytes, destinationOffset = size, endIndex = count)
        size += count
        if (size >= nextCheck || size == maxBytes) {
            nextCheck = size * 2L
            val prefix = bytes.decodeToString(endIndex = completeUtf8End(bytes, size))
            if (stopWhen(prefix)) {
                cancel(null)
                return prefix
            }
        }
    }
    closedCause?.let { throw it }
    return bytes.decodeToString(endIndex = size)
}

internal suspend fun ByteReadChannel.readBodyLimited(
    declaredLength: Long?,
    maxBytes: Int,
): Buffer {
    if (declaredLength != null && declaredLength > maxBytes) throw ResponseTooLargeException(maxBytes)
    // Read one extra byte to distinguish an exact fit from a truncated body.
    val body = readBuffer(maxBytes.toLong() + 1)
    if (body.size > maxBytes) throw ResponseTooLargeException(maxBytes)
    closedCause?.let { throw it }
    return body
}

/**
 * Returns the largest index in `[0, limit]` that does not split a trailing multi-byte UTF-8 sequence,
 * so incremental decoding never emits spurious replacement characters across chunk boundaries.
 */
private fun completeUtf8End(
    bytes: ByteArray,
    limit: Int,
): Int {
    var index = limit - 1
    var continuations = 0
    while (index >= 0 && continuations < 3 && (bytes[index].toInt() and 0xC0) == 0x80) {
        continuations++
        index--
    }
    if (index < 0) return limit
    val lead = bytes[index].toInt() and 0xFF
    val expectedLength =
        when {
            lead < 0x80 -> 1
            lead in 0xC2..0xDF -> 2
            lead in 0xE0..0xEF -> 3
            lead in 0xF0..0xF4 -> 4
            else -> return limit
        }
    return if (limit - index < expectedLength) index else limit
}

/** A bounded body exceeded its limit; deterministic, so callers should not retry it. */
internal class ResponseTooLargeException(
    maxBytes: Int,
) : IllegalStateException("Response exceeded the $maxBytes byte limit")

private const val DEFAULT_READ_BUFFER_SIZE = 8 * 1024
private const val FIRST_STOP_CHECK_BYTES = 32 * 1024
