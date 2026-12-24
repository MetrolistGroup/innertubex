package com.metrolist.innertubex.models

import java.util.Locale

internal actual fun defaultYouTubeLocale(): YouTubeLocale = systemYouTubeLocale(Locale.getDefault())

internal fun systemYouTubeLocale(locale: Locale): YouTubeLocale = youTubeLocale(listOf(locale.toLanguageTag()))
