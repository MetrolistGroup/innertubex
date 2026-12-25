package com.metrolist.innertubex.utils

/**
 * Whether a `Connection: close` request header makes the platform's HTTP client drop the connection afterwards. OkHttp
 * does so for HTTP/2 too, where it never sends the header. Apple's URL loading system reserves the header.
 */
internal expect val canCloseConnections: Boolean
