package com.metrolist.innertubex.youtube

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun JsonElement?.at(key: String): JsonElement? = (this as? JsonObject)?.get(key)

internal fun JsonElement?.at(vararg path: Any): JsonElement? = resolve(path)

// Keep the caller's array. Forwarding a vararg with the spread operator copies it on the JVM.
private fun JsonElement?.resolve(path: Array<out Any>): JsonElement? {
    var node: JsonElement? = this
    for (step in path) {
        node = when (step) {
            is String -> node.at(step)
            is Int -> (node as? JsonArray)?.getOrNull(step)
            else -> error("Unsupported path step")
        } ?: return null
    }
    return node
}

private val JsonElement?.primitiveContent: String? get() = (this as? JsonPrimitive)?.contentOrNull

private val JsonElement?.arrayElements: List<JsonElement> get() = (this as? JsonArray).orEmpty()

internal fun JsonElement?.string(key: String): String? = at(key).primitiveContent

internal fun JsonElement?.string(vararg path: Any): String? = resolve(path).primitiveContent

internal fun JsonElement?.bool(vararg path: Any): Boolean? = resolve(path).primitiveContent?.toBooleanStrictOrNull()

internal fun JsonElement?.array(vararg path: Any): List<JsonElement> = resolve(path).arrayElements

/** Text in any of YouTube's three encodings: view-model `content`, `simpleText`, or `runs`. */
internal fun JsonElement?.text(vararg path: Any): String? = resolve(path).readText()

internal fun JsonElement?.text(key: String): String? = at(key).readText()

private fun JsonElement?.readText(): String? {
    if (this !is JsonObject) return primitiveContent
    return string("content")
        ?: string("simpleText")
        ?: array("runs").takeIf { it.isNotEmpty() }?.joinToString("") { it.string("text").orEmpty() }
}

/** Visits every object depth first. [visit] returns false to skip an object's children. */
internal fun JsonElement?.walk(visit: (key: String, value: JsonElement) -> Boolean) {
    when (this) {
        is JsonObject -> for ((key, value) in this) if (visit(key, value)) value.walk(visit)
        is JsonArray -> for (value in this) value.walk(visit)
        else -> Unit
    }
}

/** Every object stored under [key], in document order. */
internal fun JsonElement?.findAll(key: String): List<JsonElement> =
    buildList {
        walk { name, value ->
            if (name == key) add(value)
            name != key
        }
    }

internal fun JsonElement?.find(key: String): JsonElement? {
    when (this) {
        is JsonObject -> {
            get(key)?.let { return it }
            for (value in values) value.find(key)?.let { return it }
        }

        is JsonArray -> {
            for (value in this) value.find(key)?.let { return it }
        }

        else -> {
            Unit
        }
    }
    return null
}

internal fun JsonElement?.largestImage(vararg path: Any): String? =
    resolve(path)
        .arrayElements
        .maxByOrNull { it.string("width")?.toIntOrNull() ?: 0 }
        .string("url")
        ?.let(::absoluteUrl)

internal fun absoluteUrl(url: String): String = if (url.startsWith("//")) "https:$url" else url

/** "1:02:03" to seconds, or null for labels such as LIVE. */
internal fun parseClock(text: String?): Int? {
    val parts = text?.trim()?.split(':') ?: return null
    if (parts.size !in 2..3) return null
    return parts.fold(0) { total, part -> total * 60 + (part.toIntOrNull() ?: return null) }
}
