package com.metrolist.innertubex.utils

import kotlin.concurrent.Volatile

/**
 * Whether a `Connection: close` request header makes the platform's HTTP client drop the connection afterwards. OkHttp
 * does so for HTTP/2 too, where it never sends the header. Apple's URL loading system reserves the header.
 */
internal expect val canCloseConnections: Boolean

/**
 * How often to repeat a request that YouTube refused because of its connection.
 *
 * YouTube refuses the visionOS and iOS clients on most connections that start with a full TLS handshake, which was
 * measured on Android, and accepts them once the TLS session is resumed. Sessions are kept per host, but HTTP/2 also
 * sends a request over a connection to another YouTube host. A cold start can therefore be refused twice: on the other
 * host's connection, and on the first one to its own host. After an accepted request one repeat is enough.
 */
internal class ConnectionRepeats {
    @Volatile
    private var accepted = false

    val limit: Int
        get() =
            when {
                !canCloseConnections -> 0
                accepted -> 1
                else -> 2
            }

    fun markAccepted() {
        accepted = true
    }
}
