package com.metrolist.innertubex.models

/** Every language in YouTube's own picker, by its current ISO code. */
private val LANGUAGES =
    (
        "af am ar as az be bg bn bs ca cs da de el en es et eu fa fi fil fr gl gu he hi hr hu hy id is it ja ka kk km kn ko ky " +
            "lo lt lv mk ml mn mr ms my ne nl no or pa pl pt ro ru si sk sl sq sr sv sw ta te th tr uk ur uz vi zh zu"
    ).split(' ').toSet()

/** Codes that Java and older Android versions still report, and Norwegian, which YouTube has only one of. */
private val LANGUAGE_ALIASES = mapOf("iw" to "he", "in" to "id", "tl" to "fil", "nb" to "no", "nn" to "no", "mo" to "ro")

private val REGIONAL_LANGUAGES = setOf("en-GB", "en-IN", "es-US", "fr-CA", "pt-PT")

private val LATIN_AMERICA = "AR BO CL CO CR CU DO EC GT HN MX NI PA PE PR PY SV UY VE 419".split(' ').toSet()

/**
 * The language and region to request for a user who prefers [languageTags], best first.
 *
 * YouTube answers 400 to a language it does not know, and devices produce plenty of those: English in Poland is
 * `en-PL`, and choosing Celsius in the system settings gives `pl-PL-u-mu-celsius`. A part nothing matches stays
 * blank. InnerTubeX leaves blank parts out of requests, and YouTube then picks one from the network address.
 */
public fun youTubeLocale(languageTags: List<String>): YouTubeLocale {
    val tags = languageTags.map(::LanguageTag)
    return YouTubeLocale(
        // Numeric regions such as 150 for Europe are not countries.
        gl = tags.firstOrNull { it.region.length == 2 }?.region.orEmpty(),
        hl = tags.firstNotNullOfOrNull { it.youTubeLanguage() }.orEmpty(),
    )
}

private class LanguageTag(
    tag: String,
) {
    // Everything after a single-character subtag is an extension such as `u-mu-celsius`.
    private val subtags =
        tag
            .substringBefore('@')
            .split('-', '_')
            .takeWhile { it.length > 1 }
    private val language = subtags.firstOrNull().orEmpty().lowercase()
    private val script =
        subtags
            .drop(1)
            .firstOrNull { it.length == 4 && it.all(Char::isLetter) }
            .orEmpty()
            .lowercase()
    val region =
        subtags
            .drop(1)
            .firstOrNull { (it.length == 2 && it.all(Char::isLetter)) || (it.length == 3 && it.all(Char::isDigit)) }
            .orEmpty()
            .uppercase()

    fun youTubeLanguage(): String? {
        val known = (LANGUAGE_ALIASES[language] ?: language).takeIf { it in LANGUAGES } ?: return null
        return when {
            known == "zh" -> {
                when {
                    script == "hans" -> "zh-CN"
                    region == "HK" || region == "MO" -> "zh-HK"
                    region == "TW" || script == "hant" -> "zh-TW"
                    else -> "zh-CN"
                }
            }

            known == "sr" && script == "latn" -> {
                "sr-Latn"
            }

            known == "es" && region in LATIN_AMERICA -> {
                "es-419"
            }

            "$known-$region" in REGIONAL_LANGUAGES -> {
                "$known-$region"
            }

            else -> {
                known
            }
        }
    }
}
