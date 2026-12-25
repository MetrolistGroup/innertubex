package com.metrolist.innertubex.extraction.potoken

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration.Companion.seconds

/** An offline WebView on YouTube's origin. The minter makes every request itself, so the page never needs the network. */
internal class WebViewPoTokenRuntime private constructor(
    private val webView: WebView,
) : PageBoundPoTokenJavaScriptRuntime {
    private val loaded = CompletableDeferred<Unit>()
    private val evaluations = mutableSetOf<CancellableContinuation<String>>()

    @Volatile
    override var available: Boolean = true
        private set

    val userAgent: String = webView.settings.userAgentString

    init {
        @SuppressLint("SetJavaScriptEnabled")
        webView.settings.javaScriptEnabled = true
        webView.settings.apply {
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
        webView.webViewClient =
            object : WebViewClient() {
                override fun onPageFinished(
                    view: WebView,
                    url: String,
                ) {
                    loaded.complete(Unit)
                }

                override fun onRenderProcessGone(
                    view: WebView,
                    detail: RenderProcessGoneDetail,
                ): Boolean {
                    // Returning false here would kill the process.
                    fail("BotGuard WebView renderer exited")
                    return true
                }
            }
    }

    override suspend fun evaluate(script: String): String =
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { continuation ->
                if (!available) throw PoTokenException("BotGuard WebView is closed")
                evaluations += continuation
                continuation.invokeOnCancellation { webView.post { evaluations -= continuation } }
                webView.evaluateJavascript(script) { json ->
                    if (evaluations.remove(continuation)) continuation.resume(decode(json))
                }
            }
        }

    /** Android hands over the value as JSON, so a string arrives quoted and escaped. */
    private fun decode(json: String?): String =
        runCatching { Json.parseToJsonElement(json.orEmpty()) as? JsonPrimitive }
            .getOrNull()
            ?.takeUnless { it is JsonNull }
            ?.content
            .orEmpty()

    override suspend fun reset() {
        evaluate(PAGE_BOUND_PO_TOKEN_RESET_SCRIPT)
    }

    private fun fail(message: String) {
        available = false
        val error = PoTokenException(message)
        loaded.completeExceptionally(error)
        val waiting = evaluations.toList()
        evaluations.clear()
        waiting.forEach { if (it.isActive) it.resumeWithException(error) }
    }

    /** Call on the main thread. */
    fun close() {
        if (available) fail("BotGuard WebView is closed")
        webView.destroy()
    }

    companion object {
        private val LOAD_TIMEOUT = 10.seconds

        suspend fun create(context: Context): WebViewPoTokenRuntime =
            withContext(Dispatchers.Main.immediate) {
                val runtime = WebViewPoTokenRuntime(WebView(context.applicationContext))
                try {
                    runtime.webView.loadDataWithBaseURL(
                        "https://www.youtube.com",
                        "<!DOCTYPE html><html><head><title></title><script>$PAGE_BOUND_PO_TOKEN_SCRIPT</script></head><body></body></html>",
                        "text/html",
                        "utf-8",
                        null,
                    )
                    withTimeout(LOAD_TIMEOUT) { runtime.loaded.await() }
                } catch (error: Throwable) {
                    runtime.close()
                    throw error
                }
                runtime
            }
    }
}
