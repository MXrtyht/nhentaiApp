<div align="center">

# NhentaiClient 🍧

An unofficial Jetpack Compose client for the [nhentai](https://nhentai.net) v2 REST API, focused on smooth browsing, favourites, and offline reading.

**English** · [中文](README.md)

</div>

> [!WARNING]
> **Unofficial software.** This project has no affiliation with, and no authorization from, [nhentai](https://nhentai.net). It is a personal hobby project for learning and personal use. Remixing is welcome ✨

---

## ✨ Features

- **Home Feed & Search**
  - Explicitly paginated grid with persistent 4-group filtering (language, page count, upload age `3d` / `3m` / `6m`, and sort order).
  - Local syntax highlighting and validation, debounced prefix tag suggestions (300 ms + cache), removable query capsules, and optional inherited feed filtering.
- **Gallery Detail & Reader**
  - Shared cover transition with `PageBar` occlusion clipping (retaining card thumbnail cache keys from browse grids while preferring local pages from Downloads/deep links), tap-to-toggle JP/EN title, long-press copy, and multi-tag search.
  - Vertical continuous reader with centroid-anchored pinch-to-zoom, tap-to-retry, sliding-window disk prefetch (paused on battery saver, capped on metered networks), single-pass `ColorMatrix` dimming, 100-entry LRU reading progress, and tap-to-toggle immersive mode.
- **Offline Downloads & Storage Quota**
  - Per-gallery background workers with shared global throttling, resumable partial downloads, optional low-battery pause, and full offline reading.
  - Non-blocking cold-start storage budget snapshot with configurable storage cap, live image-cache budget/constraint readout, and one-tap cleanup.
- **Account & Settings**
  - Sign-in, registration, favourites search, device sessions, and API key management—with standalone banner collection across sign-in, registration, session, and API key sub-routes via the root `TopBannerHost`.
  - Section-scoped two-level settings (Account, Personalization, Storage, About) supporting light/dark/OLED neutral themes, variable/fixed display refresh-rate gears with idle drop, instant EN/ZH UI switching, and manual GitHub Release updates with granular error diagnostics.

Bottom bar order: **Home → Favourites → Downloads → Settings**

---

## 📦 Requirements & Configuration

| Item | Requirement |
| :--- | :--- |
| **IDE / Toolchain** | Android Studio (AGP 9.x), JDK 17 |
| **Android SDK** | `compileSdk` / `targetSdk` **37** · `minSdk` **26** (Android 8.0+) |

Local and sensitive settings live in `local.properties` (git-ignored):

```properties
sdk.dir=/path/to/Android/Sdk
NHENTAI_BASE_URL=https://nhentai.net/

# Release signing (optional; assembleRelease still outputs an unsigned APK if omitted)
RELEASE_STORE_FILE=release.keystore
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=...
RELEASE_KEY_PASSWORD=...
```

- **No bundled API key**: No hardcoded API key is shipped; authenticated actions use the signed-in user's token and all other features work anonymously.
- **Backup exclusions**: `backup_rules.xml` and `data_extraction_rules.xml` exclude only `files/datastore/auth_tokens.preferences_pb`, preserving settings and reading progress (`BackupRulesTest` verifies both files).

---

## 🛠️ Build & Test

```bash
./gradlew assembleDebug          # Debug build
./gradlew assembleRelease        # Minified release build (R8 + resource shrinking)
./gradlew testDebugUnitTest      # Unit tests (pass --rerun-tasks after XML-only edits)
```

> Release builds enable `isMinifyEnabled = true` and `isShrinkResources = true` (~2.3 MB APK), with `proguard-rules.pro` keeping reflective paths for Retrofit, `kotlinx.serialization`, WorkManager, and the Turnstile `@JavascriptInterface` bridge.

---

## 🏗️ Architecture & Design Notes

Single-activity Jetpack Compose app using `ViewModel` + `StateFlow`, Hilt, Coil 3, Retrofit + kotlinx.serialization, WorkManager, and Preferences DataStore (no SQLite/Room).

| Package | Responsibility |
| :--- | :--- |
| `data/` | Retrofit services, DTOs, interceptors, repository implementations, local storage, WorkManager download engine |
| `domain/` | Pure Kotlin domain models and repository interfaces |
| `ui/` | Feature-grouped Compose screens and ViewModels |
| `di/` | Hilt dependency injection modules |

<details>
<summary>Key design details (networking, download engine, refresh-rate scheduling & rendering)</summary>

- **Split OkHttp stack & rate limiting**: Shares `@Named("baseHttp")` connection pool and system proxy. API client adds auth, token refresh, per-endpoint rate limiting (8 s wait cap), and jittered backoff retries (`EventListener.canceled` wakes cancelled waits immediately). Page downloads derive directly from `@Named("baseHttp")` with `User-Agent` only to avoid credential leaks and stacked retries.
- **Feed endpoint routing**: Unfiltered default feeds route to `/api/v2/galleries` (60/page); any active filter or non-default sort routes to `/api/v2/search` (25/page).
- **Download engine**: `MangaDownloadWorker` shares a process-wide `Semaphore(2)` and `TokenBucket(2 req/s)`, deduplicates pages, rejects 0-page metadata, resumes cleanly via `ExistingWorkPolicy.REPLACE`, probes dead proxies with a 5 s timeout, aborts after 5 consecutive failures with partial metadata saved, and writes to `.part` before atomic rename.
- **Cold-start & memory bounds**: `StoragePreferences` keeps a non-blocking `SharedPreferences` snapshot aligned with `DiskCacheBudgetResolver`, while `AppStartup` pre-warms `SingletonImageLoader` off the main thread. Reader decoding caps tall strips to screen width × `min(2× height, 4096 px)` and probes offline aspect ratios concurrently (`Semaphore(8)`).
- **Refresh-rate scheduling & chrome sync**: `DisplayRefreshRate` resolves `SystemDefault`, `Variable`, and `Fixed` policies with idle revert delays (`400 ms` standard, `180 ms` in reader) and reacts to display/foldable/resolution changes. `ChromeVisibility` uses `nestedScrollConnection` pixel deltas and snaps cleanly on settle; transition shapes (`InterpolatedRoundedShape`, `CircularRevealShape`) are `data class` types keyed by per-frame `progress`.
- **Self-updater & localization**: Prefers a static `update.json` release manifest on GitHub Releases (bypassing `api.github.com`'s 60 req/hr unauthenticated IP rate limit with automatic REST API fallback) via a dedicated Retrofit client, checks `canRequestPackageInstalls()` up front, and surfaces categorized failures (timeout, DNS, TLS, rate-limit wait, HTTP status, storage). Instant EN/ZH switching overrides `LocalConfiguration` + `LocalResources` while keeping API content untranslated.

</details>

---

## 📄 License

Not affiliated with nhentai. For personal learning and use; see the notice at the top.
