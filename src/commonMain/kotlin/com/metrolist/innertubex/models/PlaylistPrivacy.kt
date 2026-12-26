package com.metrolist.innertubex.models

/** Who can open a playlist. YouTube requires the account to have a channel for anything but [PRIVATE]. */
enum class PlaylistPrivacy {
    PRIVATE,
    UNLISTED,
    PUBLIC,
}
