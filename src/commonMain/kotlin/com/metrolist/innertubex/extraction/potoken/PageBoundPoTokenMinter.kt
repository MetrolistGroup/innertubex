package com.metrolist.innertubex.extraction.potoken

import com.metrolist.innertubex.bodyAsTextLimited
import io.ktor.client.HttpClient
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpStatement
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.cancel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A BotGuard attestation that mints PO tokens for one visitor and cookie until [expiresAtMs]. Most hosts want
 * [PageBoundTokenProvider], which creates, caches and renews minters.
 */
public class PageBoundPoTokenMinter private constructor(
    private val runtime: PageBoundPoTokenJavaScriptRuntime,
    public val expiresAtMs: Long,
) {
    private val pageGeneration = runtime.pageGeneration

    // Every call reads its result from the same place in the page.
    private val generateMutex = Mutex()

    /** True once the attestation ran out or its page reloaded. */
    public val isExpired: Boolean
        get() = Clock.System.now().toEpochMilliseconds() >= expiresAtMs || runtime.pageGeneration != pageGeneration

    /** Mints a token bound to [identifier]: visitor data for player requests, a video ID for media requests. */
    public suspend fun generate(identifier: String): String =
        generateMutex.withLock {
            u8ToBase64(
                runtime.runPromise(
                    resultName = "__innertubexToken",
                    promise = "obtainPoToken(${stringToU8(identifier)})",
                    onValue = """Array.from(value).join(",")""",
                ),
            )
        }

    public companion object {
        private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        private const val GOOGLE_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
        private const val CONSENT_COOKIE = "SOCS=CAI"
        private const val EXPIRY_MARGIN_SECONDS = 600L
        private const val INTEGRITY_BODY_LIMIT_BYTES = 1 * 1024 * 1024
        private const val WATCH_PAGE_BODY_LIMIT_BYTES = 4 * 1024 * 1024
        private const val INTERPRETER_BODY_LIMIT_BYTES = 8 * 1024 * 1024

        /**
         * Runs BotGuard in [runtime]. [userAgent] must be the one of the engine behind [runtime]: YouTube rejects tokens
         * from a WebKit view that claims to be Chrome. Requests go through [httpClient] without following redirects.
         */
        public suspend fun create(
            httpClient: HttpClient,
            runtime: PageBoundPoTokenJavaScriptRuntime,
            visitorData: String,
            cookie: String?,
            videoId: String,
            userAgent: String,
        ): PageBoundPoTokenMinter {
            if (!runtime.available) throw PoTokenException("Page-bound JavaScript runtime is unavailable")
            val directClient =
                httpClient.config {
                    expectSuccess = false
                    followRedirects = false
                }
            try {
                val page =
                    directClient
                        .prepareGet("https://www.youtube.com/watch") {
                            parameter("v", videoId)
                            parameter("app", "desktop")
                            header(HttpHeaders.UserAgent, userAgent)
                            header(HttpHeaders.Accept, "text/html")
                            header("X-Goog-Visitor-Id", visitorData)
                            header(HttpHeaders.Cookie, listOfNotNull(cookie, CONSENT_COOKIE).joinToString("; "))
                        }.limitedBody("watch page", WATCH_PAGE_BODY_LIMIT_BYTES)
                val attestation = parseWebPageAttestationContext(page)
                val interpreterUrl = requireTrustedAttestationInterpreterUrl(parseAttestationInterpreterUrl(attestation.challenge))
                val interpreter =
                    directClient
                        .prepareGet(interpreterUrl) { header(HttpHeaders.UserAgent, userAgent) }
                        .limitedBody("interpreter", INTERPRETER_BODY_LIMIT_BYTES)
                val challengeData = parseAttestationChallengeData(attestation.challenge, interpreter)
                val botguardResponse =
                    runtime.runPromise(
                        resultName = "__innertubexSnapshot",
                        setup =
                            "globalThis.yt = { config_: { EVENT_ID: ${Json.encodeToString(attestation.eventId)} } };" +
                                "globalThis.window.yt = globalThis.yt;",
                        promise = "runBotGuard($challengeData)",
                        onValue =
                            "(globalThis.__innertubexSignalOutput = value.webPoSignalOutput, value.botguardResponse)",
                    )
                val integrityBody =
                    directClient
                        .preparePost("https://www.youtube.com/api/jnn/v1/GenerateIT") {
                            contentType(ContentType.parse("application/json+protobuf"))
                            header(HttpHeaders.Accept, "application/json")
                            header(HttpHeaders.UserAgent, userAgent)
                            header("x-goog-api-key", GOOGLE_API_KEY)
                            header("x-user-agent", "grpc-web-javascript/0.1")
                            setBody("[\"$REQUEST_KEY\",${Json.encodeToString(botguardResponse)}]")
                        }.limitedBody("integrity", INTEGRITY_BODY_LIMIT_BYTES)
                val integrity = parseIntegrityTokenData(integrityBody)
                runtime.runPromise(
                    resultName = "__innertubexMinter",
                    promise = "createPoTokenMinter(globalThis.__innertubexSignalOutput, ${integrity.tokenJavaScript})",
                    onValue = "\"ready\"",
                )
                val lifetimeSeconds = (integrity.lifetimeSeconds - EXPIRY_MARGIN_SECONDS).coerceAtLeast(60L)
                return PageBoundPoTokenMinter(
                    runtime = runtime,
                    expiresAtMs = Clock.System.now().toEpochMilliseconds() + lifetimeSeconds * 1_000L,
                )
            } finally {
                directClient.close()
            }
        }
    }
}

/** Streams the body, since a plain call would hold all of it in memory before the limit applies. */
private suspend fun HttpStatement.limitedBody(
    name: String,
    maxBytes: Int,
): String =
    execute { response ->
        if (!response.status.isSuccess()) {
            response.bodyAsChannel().cancel(null)
            throw PoTokenException("BotGuard $name request failed with HTTP ${response.status.value}")
        }
        response.bodyAsTextLimited(maxBytes).ifBlank { throw PoTokenException("BotGuard $name response is empty") }
    }

@Serializable
private data class JavaScriptResult(
    val state: String,
    val value: String? = null,
)

/**
 * Starts [promise] and polls for its result, since WebViews cannot await one. The result object is local to the
 * script, so a cancelled call that settles late cannot overwrite the result of a newer one.
 */
private suspend fun PageBoundPoTokenJavaScriptRuntime.runPromise(
    resultName: String,
    promise: String,
    onValue: String,
    setup: String = "",
): String {
    evaluate(promiseScript(resultName, promise, onValue, setup))
    return withTimeoutOrNull(JAVASCRIPT_TIMEOUT) {
        while (true) {
            val result =
                try {
                    Json.decodeFromString<JavaScriptResult>(evaluate("JSON.stringify(globalThis.$resultName || null)"))
                } catch (error: CancellationException) {
                    throw error
                } catch (error: PoTokenException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
            when (result?.state) {
                "ready" -> return@withTimeoutOrNull result.value.orEmpty()
                "error" -> throw PoTokenException(result.value ?: "BotGuard JavaScript failed")
            }
            delay(JAVASCRIPT_POLL_INTERVAL)
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    } ?: throw PoTokenException("BotGuard JavaScript timed out")
}

internal fun promiseScript(
    resultName: String,
    promise: String,
    onValue: String,
    setup: String = "",
): String =
    """
    (function() {
        const result = { state: "running" };
        globalThis.$resultName = result;
        function fail(error) {
            result.value = String(error);
            result.state = "error";
        }
        try {
            $setup
            $promise.then(function(value) {
                result.value = $onValue;
                result.state = "ready";
            }).catch(fail);
        } catch (error) {
            fail(error);
        }
        return "started";
    })();
    """.trimIndent()

private val JAVASCRIPT_TIMEOUT = 17.seconds
private val JAVASCRIPT_POLL_INTERVAL = 25.milliseconds
