# InnerTubeX

[![CI](https://github.com/MetrolistGroup/innertubex/actions/workflows/ci.yml/badge.svg)](https://github.com/MetrolistGroup/innertubex/actions/workflows/ci.yml)
[![JitPack](https://jitpack.io/v/MetrolistGroup/innertubex.svg)](https://jitpack.io/#MetrolistGroup/innertubex)
[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)

InnerTubeX is an extended Android, JVM, and iOS Kotlin Multiplatform client for
YouTube's InnerTube APIs. It retains standard browse, search, account,
playlist, and player operations while adding:

- Playable streams for YouTube and YouTube Music from one call, whichever transport YouTube offers.
- Parsed YouTube and YouTube Music pages, comments, notifications, captions and scrub previews.
- PO token minting, with a ready-made provider for Android.
- SABR/UMP audio and video streaming with seekable segmented sources.
- SABR video representation selection for host video playback.
- Kotlin-only player cipher deobfuscation through hosted [QuackJS](https://github.com/MetrolistGroup/quackjs).
- Optional validated Faraday landmarks, hint-free discovery, and bounded compiled-player caches.
- Isolated authenticated sessions with generation-safe cancellation.
- Channel discovery, account switching support, and streaming music uploads.
- Bounded remote bodies and protocol state with strict media URL validation.
- Injectable logging, player configuration, diagnostics, and token providers.


## Used by

InnerTubeX powers YouTube API access and stream extraction in a growing number of open-source music applications.

| Project | Stars | Downloads |
| --- | --- | --- |
| [Metrolist](https://github.com/MetrolistGroup/Metrolist) | ![Stars](https://img.shields.io/github/stars/MetrolistGroup/Metrolist) | ![Downloads](https://img.shields.io/github/downloads/MetrolistGroup/Metrolist/total) |
| [BitChord](https://github.com/kushagrasinghx/BitChord) | ![Stars](https://img.shields.io/github/stars/kushagrasinghx/BitChord) | ![Downloads](https://img.shields.io/github/downloads/kushagrasinghx/BitChord/total) |
| [Vivi Music](https://github.com/vivizzz007/vivi-music) | ![Stars](https://img.shields.io/github/stars/vivizzz007/vivi-music) | ![Downloads](https://img.shields.io/github/downloads/vivizzz007/vivi-music/total) |
| [LastWave Native](https://github.com/Clash-Projects/LastWave-Native) | ![Stars](https://img.shields.io/github/stars/Clash-Projects/LastWave-Native) | ![Downloads](https://img.shields.io/github/downloads/Clash-Projects/LastWave-Native/total) |
| [Echo Music](https://github.com/EchoMusicApp/Echo-Music) | ![Stars](https://img.shields.io/github/stars/EchoMusicApp/Echo-Music) | ![Downloads](https://img.shields.io/github/downloads/EchoMusicApp/Echo-Music/total) |
| [Kreate](https://github.com/knighthat/Kreate) | ![Stars](https://img.shields.io/github/stars/knighthat/Kreate) | ![Downloads](https://img.shields.io/github/downloads/knighthat/Kreate/total) |
| [Muzza](https://github.com/Maloy-Android/Muzza) | ![Stars](https://img.shields.io/github/stars/Maloy-Android/Muzza) | ![Downloads](https://img.shields.io/github/downloads/Maloy-Android/Muzza/total) |
| [N-Zik](https://github.com/N-Zik-Group/N-Zik) | ![Stars](https://img.shields.io/github/stars/N-Zik-Group/N-Zik) | ![Downloads](https://img.shields.io/github/downloads/N-Zik-Group/N-Zik/total) |
| [OpenTune](https://github.com/justshivv/Opentune) | ![Stars](https://img.shields.io/github/stars/justshivv/Opentune) | ![Downloads](https://img.shields.io/github/downloads/justshivv/Opentune/total) |
| [SimpMusic](https://github.com/maxrave-dev/SimpMusic) | ![Stars](https://img.shields.io/github/stars/maxrave-dev/SimpMusic) | ![Downloads](https://img.shields.io/github/downloads/maxrave-dev/SimpMusic/total) |
| [Melo](https://github.com/aarush-io/melo) | ![Stars](https://img.shields.io/github/stars/aarush-io/melo) | ![Downloads](https://img.shields.io/github/downloads/aarush-io/melo/total) |
| [SpatialFlow](https://github.com/MythicalSHUB/SpatialFlow) | ![Stars](https://img.shields.io/github/stars/MythicalSHUB/SpatialFlow) | ![Downloads](https://img.shields.io/github/downloads/MythicalSHUB/SpatialFlow/total) |
| [Laya](https://github.com/impin2rex/Laya) | ![Stars](https://img.shields.io/github/stars/impin2rex/Laya) | ![Downloads](https://img.shields.io/github/downloads/impin2rex/Laya/total) |
| [Umihi Music](https://github.com/ilianoKokoro/umihi-music) | ![Stars](https://img.shields.io/github/stars/ilianoKokoro/umihi-music) | ![Downloads](https://img.shields.io/github/downloads/ilianoKokoro/umihi-music/total) |
| [InterTune](https://github.com/ItzSkyeYT/InterTune) | ![Stars](https://img.shields.io/github/stars/ItzSkyeYT/InterTune) | ![Downloads](https://img.shields.io/github/downloads/ItzSkyeYT/InterTune/total) |
| [Hikari](https://github.com/codegeasse1/hikari) | ![Stars](https://img.shields.io/github/stars/codegeasse1/hikari) | ![Downloads](https://img.shields.io/github/downloads/codegeasse1/hikari/total) |
| [ii-p3drovfx](https://github.com/P3DROVFX/ii-p3drovfx) | ![Stars](https://img.shields.io/github/stars/P3DROVFX/ii-p3drovfx) | ![Downloads](https://img.shields.io/github/downloads/P3DROVFX/ii-p3drovfx/total) |

... and many more

>[!NOTE]
> Some projects use InnerTubeX as a dependency, while others vendor or adapt its source code. This is a non-exhaustive list. Please don't make PRs asking us to add your client to this list if it doesn't have at least 200 stars and a proper git history.


## Install

```kotlin
repositories {
    maven("https://jitpack.io") {
        content {
            includeGroup("com.github.MetrolistGroup.innertubex")
            includeGroup("com.github.MetrolistGroup.quackjs")
        }
    }
}

dependencies {
    implementation("com.github.MetrolistGroup.innertubex:innertubex:v0.15.0")
}
```

## Minimal Usage

```kotlin
val httpClient = HttpClient(OkHttp)
val client = InnerTube(httpClient = httpClient)

try {
    val response = client.search(YouTubeClient.WEB, query = "query").body<SearchResponse>()
} finally {
    client.close()
    httpClient.close()
}
```

The caller owns the supplied `HttpClient`. `InnerTube.close()` cancels only
library-owned visitor-data work and session-bound requests. Authenticated
sessions contain sensitive cookies and SAPISID values; follow
[`SECURITY.md`](SECURITY.md) when storing or logging them.

## Streams

`YouTubeStreams` sets up client selection, the signature and n transforms, PO tokens and transport selection:

```kotlin
// Android. See "PO tokens" for other platforms.
val streams = YouTubeStreams(client, tokenProvider = WebViewTokenProvider(context))

when (val playable = streams.resolve(videoId, ContentHints(wantVideo = true, sabrFirst = true))) {
    is PlayableStream.Direct -> play(playable.audioUrl, playable.videoUrl, playable.stream.headers)
    is PlayableStream.Hls -> playHls(playable.url)
    is PlayableStream.Sabr -> {
        // Each flow is one track. Seek by collecting a new one from another position.
        val position = { player.positionMs }
        coroutineScope {
            launch { playable.audio(playbackPositionMs = position).collect { feedAudio(it) } }
            launch { playable.video(playable.videoVariants.last(), playbackPositionMs = position).collect { feedVideo(it) } }
        }
    }
}
```

A flow emits whole segments, so nothing arrives until the first one has downloaded. Pass `partialSegments = true` to
start sooner: segments then arrive in consecutive pieces, and `SabrChunk.isSegmentEnd` marks the last piece of each.

`resolve` throws `StreamResolveException` with a reason when there is no stream. When a stream fails during playback,
call it again with that stream's `profileId` in `excludedClients`. Keep one `YouTubeStreams` for the life of the app,
because it caches player scripts and learns which clients work. `prewarm(hints)` prepares the first stream for a few
kilobytes. `prewarm()` also loads the player script and a PO token.

`WatchReporter` reports playback to the account's history from `playable.stream.playbackTracking`.

### PO tokens

Most videos start without a token, but YouTube stops many of them after about a minute. The token is minted while
playback already runs and joins the stream when it is ready.

- **Android.** `WebViewTokenProvider(context)` runs BotGuard in a WebView in its own `:potoken` process, declared by the
  library manifest. Android creates your `Application` in that process too, so skip heavy setup there. Subclass
  `WebViewPoTokenService` to supply your own HTTP client and logger.
- **iOS and desktop.** Keep a hidden WebView on `PAGE_BOUND_PO_TOKEN_ORIGIN_URL` with `PAGE_BOUND_PO_TOKEN_SCRIPT`
  injected at document start, implement `PageBoundPoTokenJavaScriptRuntime` for it, and pass that to
  `PageBoundTokenProvider`. The user agent must be the real one of that WebView's engine.
- **Anything else.** Implement `TokenProvider`.

## YouTube pages

```kotlin
val youtube = YouTubePages(client)
val home = youtube.home()
val results = youtube.search("query", YouTubeSearchFilter.VIDEOS)
val more = results.continuation?.let { youtube.moreSearch(it) }

val watch = youtube.watch(videoId)          // details, chapters, related videos, comment tokens
val comments = watch.commentsToken?.let { youtube.comments(it, videoId) }
val channel = youtube.channel(channelId, ChannelTab.VIDEOS)
val extras = youtube.playerExtras(videoId)  // captions, scrub previews and the content warning
val cues = youtube.captions(extras.captions.first())
```

`YouTubePages` also covers playlists, subscriptions, history, notifications and their settings, likes and commenting.
Those account calls need a session with a login. Shorts are left out of every page.

## YouTube Music pages

Parsed YouTube Music pages, so apps don't have to walk raw responses themselves:

```kotlin
val home = client.home()
val album = client.albumPage("MPREb...")
val results = client.searchPage("query", SearchFilter.SONGS)
val nextResults = results.continuation?.let { client.moreSearchResults(it) }
val queue = client.watchQueue(videoId = "dQw4w9WgXcQ")

// Load the rest of a playlist page by page
val playlist = client.playlistPage("PL...")
continuationFlow(playlist!!.items) { client.moreItems(it) }.collect { show(it) }
```

Use `client.lyricsForVideo(videoId)` to fetch plain lyrics, or
`queue.lyricsBrowseId?.let { client.lyrics(it) }` when you already have the queue.
`syncedLyricsForVideo(videoId)` returns lines with start and end times, or null when the song only has plain lyrics.

Also available: `charts()`, `moodsAndGenres()`, `artistPage()`, `podcastPage()` and
`browsePage()` for any other shelf page, plus `moreSections`, `moreEpisodes`,
`moreSearchResults` and `moreQueue` for continuations. Localized text such as podcast
durations and dates is passed through as-is.

Pass the returned `PageContinuation` directly to a continuation function. It keeps
YouTube's response visitor data with its token, including during region overrides.
`AlbumPage.songsContinuation` loads further tracks with `moreItems`.
The existing raw `YouTubeDataPage` API is unchanged.

## Locale

A new `InnerTube` uses the system language and region. For a choice of your own, map it first with
`client.locale = youTubeLocale(listOf("en-PL", "pl-PL"))`: YouTube answers 400 to tags it does not know, such as `en-PL`.

## Custom extraction

`YouTubeStreams` is a thin layer over the extraction stack, which you can also assemble yourself to replace
the fallback strategy, health tracking or player configuration source:

```kotlin
val configStore = RemotePlayerConfigStore(
    httpClient = client.httpClient,
    repository = PlayerConfigRepository.disabled(),
)
val cipher = YouTubeCipherService(client.httpClient, configStore)
val extractor = InnerTubeExtractor(
    configParser = YtConfigParserImpl(client.httpClient, client, configStore, cipherService = cipher),
    cipherService = cipher,
    innerTube = client,
)

val stream = extractor.extract(
    videoId = "dQw4w9WgXcQ",
    hints = ContentHints(wantVideo = false),
    audioQuality = AudioQuality.HIGH,
)
```

### Player cipher backend

The common backend uses hosted `com.github.MetrolistGroup.quackjs:quackjs:0.1.6`,
without JavaScript engines, JNI, or bundled solver scripts. `preloadPlayerCode(url)`
downloads and compiles the player off the UI thread; compiled programs are reused
across batches and single calls. Unsupported players fail closed: affected formats
have no URL and single helpers return null, while unaffected direct URLs remain usable.

`prewarmEjs()` and `setPreprocessedPlayerCache(read, write)` remain binary-compatible
no-ops. The callbacks are never invoked, and existing persistent EJS data is left untouched.

### Optional authenticated TV discovery

Hosts with an independently confirmed Premium entitlement may opt into one
additional, scoped TV comparison:

```kotlin
val stream = extractor.extractWithAuthenticatedTvDiscovery(
    videoId = "dQw4w9WgXcQ",
    confirmedPremium = hostConfirmedPremium,
    credentialProvider = object : TvBearerCredentialProvider {
        override suspend fun getCredential(videoId: String, sessionGeneration: Long) =
            hostAcquireShortLivedTvCredential(sessionGeneration)
        override suspend fun isCredentialCurrent(credential: TvBearerCredential) =
            hostCredentialIsStillCurrent(credential)
    },
    hints = ContentHints(wantVideo = false),
    audioQuality = AudioQuality.HIGH,
)
```

The provider owns consent, acquisition, secure storage, refresh, and revocation.
It should return a short-lived credential scoped to the existing `TVHTML5` or
`TVHTML5_DOWNGRADED` manifest and current session generation. The library calls
this path only when explicitly requested, isolates the bearer from cookies and
media requests, and keeps the ordinary result unless the TV audio result is
strictly higher quality. This is experimental and audio-only: video requests
use ordinary extraction, and Premium does not guarantee a better
response, and no OAuth or credential harvesting is provided.

The catalog also exposes four explicit, unverified probes through the existing
`playbackClientOverrideId` hint: `IOS_MUSIC` (26), `ANDROID_KIDS` (18),
`ANDROID_PRODUCER` (91), and `MEDIA_CONNECT_FRONTEND` (95). They are `PROBE_ONLY`, never
automatic fallbacks, and their content/transport support remains conservative.
No DASH playback is implemented by these probe profiles.

Applications can inject `TokenProvider`, `ClientHealthMonitor`,
`ClientFallbackStrategy`, and `InnerTubeLogger` implementations. Platform token
minting, persistence, playback engines, UI, and application settings remain
host-owned. Never log an `ExtractedStream`, PO-token values, signed URLs, or
authenticated session fields; library model `toString()` implementations redact
those values as defense in depth.

## Standalone playback diagnostics

Run `./gradlew :harness:run --args='--help'` to see the offline CLI help, or
`--args='--list-clients'` for the offline profile catalog. The source-built
JVM harness performs opt-in 90-second paced audio playback with real backward/forward
transport seeks, HLS/direct/SABR profiles, a quick `--seconds` smoke mode and
sanitized local reports. Run `--help` for options. Live checks are never part
of `allTests`.

## Development

To test changes in the sibling `../quackjs` checkout without changing the hosted
dependency, pass `-PuseLocalQuackJS`. This also works when Metrolist includes
InnerTubeX with `-PuseLocalInnerTubeX -PuseLocalQuackJS`.

Watch configs that advertise `player_es6` first try the standard `player_ias`
build for the same player hash, including when remote hints are unavailable.
A failed preferred build still falls back to the exact supplied variant.

Unsupported player compilations retain their bounded cooldown, but subsequent
attempts report the cached diagnostic reason. Compile diagnostics are bounded and
URLs are redacted. A playable response with unusable audio is reported as
`NO_PLAYABLE_STREAM`, including explicit tracks; an explicit metadata hint alone
does not establish a content restriction.

```bash
./gradlew ktlintFormat
./gradlew allTests ktlintCheck apiCheck assemble publishToMavenLocal
```

Enable the repository hook with `git config core.hooksPath .githooks`.
Contributions and releases are documented in [`CONTRIBUTING.md`](CONTRIBUTING.md)
and [`RELEASING.md`](RELEASING.md).

## Status

InnerTubeX uses experimental `0.x` versioning. YouTube can change private APIs,
player scripts, and SABR behavior without notice, so pin exact versions and
review [`CHANGELOG.md`](CHANGELOG.md) before upgrading.

## Disclaimer

InnerTubeX is an independent open-source project. It is not affiliated with,
endorsed by, or sponsored by YouTube or Google. YouTube and Google are
trademarks of their respective owners. Users are responsible for complying
with applicable terms of service and law.

## License

[GNU General Public License v3.0](LICENSE)
