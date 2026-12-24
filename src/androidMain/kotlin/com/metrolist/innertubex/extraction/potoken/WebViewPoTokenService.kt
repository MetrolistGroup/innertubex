package com.metrolist.innertubex.extraction.potoken

import android.app.Application
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.webkit.WebView
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.w
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

/**
 * Runs BotGuard for [WebViewTokenProvider] in the `:potoken` process, which the library manifest declares.
 *
 * Android also creates the app's `Application` in that process, so keep heavy setup out of it there. To use your own
 * HTTP client or logger, subclass this, declare the subclass in your manifest with the same attributes, and pass it to
 * [WebViewTokenProvider].
 */
public open class WebViewPoTokenService : Service() {
    private val sessions = mutableMapOf<String, Session>()

    /**
     * Called once per process. The client lives as long as the process and is never closed, so it may use an engine the
     * app shares. Defaults to the Ktor engine on the classpath.
     */
    protected open fun createHttpClient(): HttpClient = HttpClient()

    protected open val logger: InnerTubeLogger get() = InnerTubeLogger.NONE

    override fun onCreate() {
        super.onCreate()
        // Two processes may not share a WebView directory. This fails when the app has already used one, which is fine.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && Application.getProcessName() != packageName) {
            val _ = runCatching { WebView.setDataDirectorySuffix("potoken") }
        }
    }

    final override fun onBind(intent: Intent): IBinder =
        Session().also { sessions.put(requireNotNull(intent.action), it)?.close() }.messenger.binder

    final override fun onUnbind(intent: Intent): Boolean {
        sessions.remove(intent.action)?.close()
        return false
    }

    override fun onDestroy() {
        sessions.values.forEach(Session::close)
        sessions.clear()
        super.onDestroy()
    }

    private inner class Session {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var runtime: WebViewPoTokenRuntime? = null
        private var minter: PageBoundPoTokenMinter? = null
        private var identity: PoTokenMintCache.Identity? = null
        private var playerToken: String? = null
        private var busy = false
        val messenger = Messenger(Handler(Looper.getMainLooper(), ::handleMessage))

        private fun handleMessage(message: Message): Boolean {
            if (message.what != PoTokenIpc.MINT) return false
            val replyTo = message.replyTo ?: return true
            val requestId = message.arg1
            val request = message.data
            val visitorData = request.getString(PoTokenIpc.VISITOR_DATA) ?: return true
            val videoId = request.getString(PoTokenIpc.VIDEO_ID) ?: return true
            val cookie = request.getString(PoTokenIpc.COOKIE)

            fun reply(response: Bundle) {
                // The client may be gone, and then nobody needs the answer.
                val _ = runCatching { replyTo.send(Message.obtain(null, PoTokenIpc.MINT, requestId, 0).apply { data = response }) }
            }
            if (busy) {
                reply(failure("busy"))
                return true
            }
            busy = true
            scope.launch {
                var stage = "attestation"
                val response =
                    try {
                        val active = minterFor(PoTokenMintCache.Identity(visitorData, cookie), videoId)
                        stage = "tokens"
                        val (session, video) =
                            withTimeout(TOKEN_TIMEOUT) {
                                val session = playerToken ?: active.generate(visitorData).also { playerToken = it }
                                session to active.generate(videoId)
                            }
                        Bundle().apply {
                            putString(PoTokenIpc.PLAYER_TOKEN, session)
                            putString(PoTokenIpc.VIDEO_TOKEN, video)
                            putLong(PoTokenIpc.EXPIRES_AT, active.expiresAtMs)
                        }
                    } catch (error: Exception) {
                        if (error is CancellationException && !scope.isActive) throw error
                        logger.w(TAG, "PO token $stage failed (${error::class.simpleName}): ${(error as? PoTokenException)?.message}")
                        reset()
                        failure(stage)
                    } finally {
                        busy = false
                    }
                reply(response)
            }
            return true
        }

        private suspend fun minterFor(
            requested: PoTokenMintCache.Identity,
            videoId: String,
        ): PageBoundPoTokenMinter {
            minter
                ?.takeIf { identity == requested && !it.isExpired && runtime?.available == true }
                ?.let { return it }
            reset()
            return withTimeout(ATTESTATION_TIMEOUT) {
                val page = WebViewPoTokenRuntime.create(this@WebViewPoTokenService).also { runtime = it }
                PageBoundPoTokenMinter.create(
                    httpClient = httpClients.getOrPut(this@WebViewPoTokenService.javaClass, ::createHttpClient),
                    runtime = page,
                    visitorData = requested.visitorData,
                    cookie = requested.cookie,
                    videoId = videoId,
                    userAgent = page.userAgent,
                )
            }.also {
                minter = it
                identity = requested
            }
        }

        private fun reset() {
            runtime?.close()
            runtime = null
            minter = null
            identity = null
            playerToken = null
        }

        fun close() {
            scope.cancel()
            reset()
        }
    }

    private fun failure(stage: String) = Bundle().apply { putString(PoTokenIpc.FAILURE_STAGE, stage) }

    private companion object {
        /**
         * Android keeps the process and starts new services in it. Closing a client here would also shut down the thread
         * pool of an OkHttp client the app passed in, and every later mint would fail. Main thread only.
         */
        val httpClients = mutableMapOf<Class<*>, HttpClient>()

        const val TAG = "WebViewPoTokenService"
        val ATTESTATION_TIMEOUT = 20.seconds
        val TOKEN_TIMEOUT = 10.seconds
    }
}

internal object PoTokenIpc {
    const val MINT = 1
    const val VIDEO_ID = "videoId"
    const val VISITOR_DATA = "visitorData"
    const val COOKIE = "cookie"
    const val PLAYER_TOKEN = "playerToken"
    const val VIDEO_TOKEN = "videoToken"
    const val EXPIRES_AT = "expiresAtMs"
    const val FAILURE_STAGE = "failureStage"
}
