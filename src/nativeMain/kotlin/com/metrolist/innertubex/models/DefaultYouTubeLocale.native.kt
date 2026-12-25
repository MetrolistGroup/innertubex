package com.metrolist.innertubex.models

import platform.Foundation.NSLocale
import platform.Foundation.countryCode
import platform.Foundation.currentLocale
import platform.Foundation.localeIdentifier
import platform.Foundation.preferredLanguages

internal actual fun defaultYouTubeLocale(): YouTubeLocale {
    val current = NSLocale.currentLocale
    val preferred = NSLocale.preferredLanguages.filterIsInstance<String>().filter(String::isNotBlank)
    val locale = youTubeLocale(preferred.ifEmpty { listOf(current.localeIdentifier) })
    return if (locale.gl.isNotEmpty()) locale else locale.copy(gl = current.countryCode.orEmpty().uppercase())
}
