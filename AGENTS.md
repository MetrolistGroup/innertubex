# InnerTubeX Library

This repository contains the reusable Kotlin Multiplatform InnerTubeX client: requests, parsed YouTube and YouTube Music
pages, player ciphers, PO token minting, stream extraction and SABR/UMP. It runs on Android, desktop JVM and iOS.

## Boundaries

- Do not depend on Metrolist application modules, models, settings, logging, playback engines, or UI.
- Keep host integration behind library-owned interfaces such as `InnerTubeLogger` and `PlayerConfigRepository`.
- Never log cookies, auth values, PO tokens, signed media URLs, media titles, or account identifiers.
- Never attach credentials to a caller-provided URL without validating its scheme, host, and endpoint path.
- Bound all remote response bodies and protocol allocations before materializing them in memory.
- Parsed plain YouTube pages live in `youtube`, YouTube Music pages in `pages`. Parser fixtures must be signed-out
  recordings without account data or real commenters.
- Keep Android and desktop JVM source-set implementations in parity.
- Do not add hardcoded locale fallbacks; callers or the system locale must provide locale values.

## API Compatibility

- Keep public API minimal. `api/desktop/innertubex.api` is a committed binary API contract, not a disposable build artifact.
- After an intentional public API change, run `./gradlew desktopApiDump`, review the generated API diff, and commit it with the source change.
- Do not edit the API baseline manually. If no public API change is intended, investigate any diff instead of accepting it.
- Run `./gradlew apiCheck` before review and release.

## Git Hooks

- The version-controlled `.githooks/pre-commit` runs `ktlintCheck` and `apiCheck` without modifying files.
- After cloning, enable it with `git config core.hooksPath .githooks`.
- Do not make the hook auto-format source, regenerate API baselines, or stage changes. Those changes require explicit review.

## Verification

```bash
./gradlew ktlintFormat
./gradlew allTests ktlintCheck apiCheck assemble publishToMavenLocal
```
