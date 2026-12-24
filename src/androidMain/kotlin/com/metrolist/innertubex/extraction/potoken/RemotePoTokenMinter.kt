package com.metrolist.innertubex.extraction.potoken

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.metrolist.innertubex.extraction.PoTokenResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The app's end of [WebViewPoTokenService]. Use it on the main thread only. */
internal class RemotePoTokenMinter(
    private val context: Context,
    private val serviceClass: Class<out WebViewPoTokenService>,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var connection: Connection? = null
    private var pending: CompletableDeferred<Bundle>? = null
    private var requestId = 0
    private val idleUnbind = Runnable { close() }
    private val replies =
        Messenger(
            Handler(Looper.getMainLooper()) { message ->
                if (message.what == PoTokenIpc.MINT && message.arg1 == requestId) pending?.complete(message.data)
                true
            },
        )

    suspend fun mint(request: PoTokenMintCache.Request): MintedPoToken {
        handler.removeCallbacks(idleUnbind)
        var succeeded = false
        var stage = "binding"
        try {
            val response =
                withTimeoutOrNull(REQUEST_TIMEOUT) {
                    val service = connect().ready.await()
                    stage = "reply"
                    val reply = CompletableDeferred<Bundle>().also { pending = it }
                    service.send(
                        Message.obtain(null, PoTokenIpc.MINT, ++requestId, 0).apply {
                            replyTo = replies
                            data =
                                Bundle().apply {
                                    putString(PoTokenIpc.VIDEO_ID, request.videoId)
                                    putString(PoTokenIpc.VISITOR_DATA, request.identity.visitorData)
                                    putString(PoTokenIpc.COOKIE, request.identity.cookie)
                                }
                        },
                    )
                    reply.await()
                } ?: throw PoTokenException("PO token service timed out at $stage")
            response.getString(PoTokenIpc.FAILURE_STAGE)?.let { throw PoTokenException("PO token service failed at $it") }
            val minted =
                MintedPoToken(
                    result =
                        PoTokenResult(
                            playerRequestToken = response.requireToken(PoTokenIpc.PLAYER_TOKEN),
                            streamingDataToken = response.requireToken(PoTokenIpc.VIDEO_TOKEN),
                            visitorData = request.identity.visitorData,
                        ),
                    expiresAtMs = response.getLong(PoTokenIpc.EXPIRES_AT),
                )
            handler.postDelayed(idleUnbind, IDLE_TIMEOUT.inWholeMilliseconds)
            succeeded = true
            return minted
        } finally {
            pending = null
            if (!succeeded) close()
        }
    }

    fun prewarm() {
        if (connection != null) return
        connect()
        handler.removeCallbacks(idleUnbind)
        handler.postDelayed(idleUnbind, IDLE_TIMEOUT.inWholeMilliseconds)
    }

    private fun connect(): Connection =
        connection ?: Connection().also {
            connection = it
            // The action keeps the sessions of separate providers apart, because Android shares one bind per intent.
            val intent = Intent(context, serviceClass).setAction(UUID.randomUUID().toString())
            if (!context.bindService(intent, it, Context.BIND_AUTO_CREATE)) {
                close()
                throw PoTokenException("PO token service cannot be bound")
            }
        }

    private fun Bundle.requireToken(key: String): String =
        getString(key)?.takeIf(String::isNotBlank) ?: throw PoTokenException("PO token service returned no token")

    fun close() {
        handler.removeCallbacks(idleUnbind)
        val old = connection ?: return
        connection = null
        val error = PoTokenException("PO token service disconnected")
        pending?.completeExceptionally(error)
        old.ready.completeExceptionally(error)
        try {
            context.unbindService(old)
        } catch (_: IllegalArgumentException) {
            // bindService can fail before Android registers the connection.
        }
    }

    private inner class Connection : ServiceConnection {
        val ready = CompletableDeferred<Messenger>()

        override fun onServiceConnected(
            name: ComponentName,
            service: IBinder,
        ) {
            ready.complete(Messenger(service))
        }

        // Also called when the service's process dies.
        override fun onServiceDisconnected(name: ComponentName) = disconnected()

        override fun onBindingDied(name: ComponentName) = disconnected()

        override fun onNullBinding(name: ComponentName) = disconnected()

        private fun disconnected() {
            if (connection === this) close()
        }
    }

    private companion object {
        /** Covers process start, a full attestation and both tokens. */
        val REQUEST_TIMEOUT = 40.seconds
        val IDLE_TIMEOUT = 6.minutes
    }
}
