# NhentaiClient 🍧

**English** · [中文](README.md)

> [!WARNING]
> **Unofficial software.** This project has no affiliation with, and no authorization
> from, [nhentai](https://nhentai.net). It is a personal hobby project for learning and
> personal use. Remixing is welcome ✨

An Android client for the [nhentai](https://nhentai.net) v2 REST API built with
Jetpack Compose, focused on browsing, favourites, and offline downloads.

---

## Features 🎈

- **Home feed**: Explicitly paginated grid with persistent 4-group filtering (language,
  page count, upload age `3d` / `3m` / `6m`, and sort order), persisted on a singleton
  store scope so leaving the screen immediately never cancels an in-flight write.
- **Search**: Local syntax highlighting and validation with submit-on-action requests;
  prefix tag suggestions (300 ms debounce + 32-entry cache), removable query capsules
  (atomically recomposing active filter conditions when removing terms so panel filters
  never drop mid-transition), and optional inherited feed filtering (typed terms override
  matching filter groups).
- **Gallery detail**: Grouped tags, page thumbnail strip, related galleries, shared
  cover transition with `PageBar` occlusion clipping (retaining the list card's
  thumbnail source for the detail screen's lifetime when opened from a browse
  grid so Coil's memory cache key stays identical without a reload flash, while
  preferring the local first page from Downloads, cold starts, or deep links),
  tap-to-toggle Japanese/English title, long-press title copy, and long-press
  multi-tag search.
- **Reader**: Continuous vertical scroll, centroid-anchored pinch-to-zoom, tap-to-reload on
  failed pages, 0–3 page incremental sliding-window disk prefetch after 150 ms scroll settle
  (retaining overlapping in-flight requests across page turns, paused in battery saver,
  capped at 1 page on metered networks), bounded-parallel offline header aspect-ratio
  probing (`inJustDecodeBounds` with `Semaphore(8)`), single-pass `ColorMatrix` dimming,
  saved reading progress on close (100-entry LRU; pages 1–3 ignored on longer galleries),
  and tap-to-toggle immersive mode.
- **Downloads**: Per-gallery background workers fetching pages individually with shared
  global throttling, resumable partial downloads, optional low-battery pause
  (`setRequiresBatteryNotLow`), and full offline reading.
- **Account**: Sign-in, favourites (with cutout heart-lens search and query capsules),
  active session management, and API keys (with standalone banner collection across
  both sub-routes).
- **Settings & updates**: Two-level settings organised into focused sub-groups
  (Appearance & Theme, Display & Language, Reading & Browsing; Space Quota, Download
  Strategy, Data Cleanup) covering light/dark mode, theme colour, pure-black OLED
  neutral dark, variable/fixed display refresh-rate gears with automatic idle drop
  (dynamically updating supported refresh rates on display/resolution changes and
  shortening idle revert delay with idle drop in the reader), storage cap with live
  image-cache budget and active constraint source readout,
  low-battery download pause and cache cleanup, instant EN/ZH UI language toggle, and
  manual GitHub Release update checks.
- **Unified notices & skeletons**: App-wide top capsule banners (`TopBannerHost`) and
  shimmer-free skeleton placeholders delayed by 200 ms.

Bottom bar order: Home → Favourites → Downloads → Settings.

---

## Requirements 📦

- Android Studio (AGP 9.x), JDK 17
- Android SDK 37 / `minSdk` 26 (Android 8.0+)

---

## Configuration 🔧

Local and sensitive settings live in `local.properties` (git-ignored):

```properties
sdk.dir=/path/to/Android/Sdk
NHENTAI_BASE_URL=https://nhentai.net/
```

- **No bundled API key**: No hardcoded API key is shipped; authenticated actions use
  the signed-in user's token and everything else works anonymously.
- **Release signing**: Add the four properties below to `local.properties` to produce a
  signed release APK (if omitted, `assembleRelease` still succeeds and outputs an
  unsigned APK):
  ```properties
  RELEASE_STORE_FILE=release.keystore
  RELEASE_STORE_PASSWORD=...
  RELEASE_KEY_ALIAS=...
  RELEASE_KEY_PASSWORD=...
  ```
- **Backup exclusions**: `backup_rules.xml` (API 26–30) and
  `data_extraction_rules.xml` (API 31+) exclude only
  `files/datastore/auth_tokens.preferences_pb`, preserving settings and reading progress
  while never backing up credentials (`BackupRulesTest` verifies both files).

---

## Build & Test 🛠️

```bash
./gradlew assembleDebug          # Debug build
./gradlew assembleRelease        # Minified release build (R8 + resource shrinking)
./gradlew testDebugUnitTest      # Unit tests (pass --rerun-tasks after XML-only edits)
```

Release builds enable `isMinifyEnabled = true` and `isShrinkResources = true` (~2.3 MB APK
vs ~23.9 MB unshrunk), with `proguard-rules.pro` keeping reflective paths for Retrofit,
`kotlinx.serialization`, WorkManager, and the Turnstile `@JavascriptInterface` bridge.

---

## Architecture & Key Design Notes 🏗️

```
data/       Retrofit services, DTOs, interceptors, repository implementations,
            local file storage, WorkManager download engine
domain/     Pure Kotlin models and repository interfaces
ui/         Compose screens and ViewModels grouped by feature
di/         Hilt modules
```

Single-activity Compose app using `ViewModel` + `StateFlow`, Hilt, Coil 3, Retrofit +
kotlinx.serialization, WorkManager, and Preferences DataStore (no SQLite/Room database).

- **Split OkHttp stack**: `@Named("baseHttp")` owns the shared `ConnectionPool(5, 75s)`,
  dispatcher, and system proxy settings. The API client adds auth, token refresh,
  per-endpoint rate limiting, and backoff retries; `@Named("mediaHttp")` (image CDNs and
  GitHub updates) reuses the pool and retry policy; page downloads derive directly from
  `@Named("baseHttp")` with `User-Agent` only, avoiding credential leaks, rate-limit
  budget pollution, or stacked retry loops.
- **Backoff & rate limiting**: `RetryBackoffInterceptor` honours `Retry-After` on
  `429`, backs off with jitter on `5xx`/IO failures, and wakes per-call
  `CountDownLatch` waits immediately via OkHttp `EventListener.canceled` when a call
  is cancelled mid-backoff. `RateLimitInterceptor` only waits up to 8 s so exhausted
  buckets fail fast rather than stalling behind a dead proxy.
- **Feed endpoint routing**: `GET /api/v2/galleries` ignores `sort` and filter terms, so
  only a completely unfiltered default feed hits `/galleries` (60/page); any active
  filter or non-default sort routes to `/api/v2/search` (25/page).
- **Download engine**: One `MangaDownloadWorker` per gallery, sharing a process-wide
  `Semaphore(2)` and `TokenBucket(2 req/s)` across concurrent workers. Deduplicates
  page entries and rejects empty 0-page metadata before marking completion, and uses
  atomic `ExistingWorkPolicy.REPLACE` when restarting/resuming stalled work while
  preserving existing pages on disk. Page requests run without `RetryBackoffInterceptor`
  so `fetchWithRetry` owns the single 3-attempt retry budget and honours `isStopped`
  cleanly between attempts. Supports optional low-battery pause (`setRequiresBatteryNotLow`)
  and suppresses WorkManager `setProgress` IPC when no UI observer is active
  (`DownloadEvents`). `ServerReachability` probes with a 5 s connect timeout before
  enqueue/start, and 5 consecutive page failures abort early with partial metadata saved
  (`complete = false`) to prevent wasted background retries. Pages write to `.part` before
  atomic rename.
- **Storage budget, cold-start & memory bounds**: `StoragePreferences` maintains a
  non-blocking `SharedPreferences` cold-start snapshot of the configured storage tier and
  last-measured download footprint so `NhentaiApplication` resolves Coil's `DiskCache`
  cap without blocking the main thread on DataStore or directory walks.
  `DiskCacheBudgetResolver` serves as the single source of truth for Coil's LRU disk-cache
  cap and Storage Settings readout—scaling with the configured storage tier after
  subtracting downloaded bytes (with a `128 MiB` floor and `6 GiB` Unlimited ceiling)
  while bounding against `3%` of partition capacity and `25%` of free space so entries
  evict smoothly instead of wiping on cold start. `AppStartup` pre-warms
  `SingletonImageLoader` on `Dispatchers.IO` at launch (opening the `DiskCache` journal off
  the main thread), checks `NET_CAPABILITY_VALIDATED` before refreshing user state, and
  delays storage quota enforcement by 3.5 s so disk traversal never contends with
  first-frame rendering. The reader bounds decode dimensions to screen width ×
  `min(2× screen height, 4096 px)` for tall strips, probes local page aspect ratios
  concurrently via `inJustDecodeBounds` (`Semaphore(8)`), and applies dimming via a
  single-pass `ColorMatrix` without full-screen overdraw.
- **Pixel-accurate chrome scroll & per-frame outline invalidation**: `ChromeVisibility`
  attaches `nestedScrollConnection` directly to scrollable grids to consume exact pixel
  scroll deltas (replacing index-based estimates that spiked across row boundaries) and
  settles cleanly when drag/fling finishes so bars never stay half-clipped. Transition
  clip shapes (`InterpolatedRoundedShape` for shared-cover morphing and
  `CircularRevealShape` for the reader radial reveal) are implemented as `data class`
  types parameterised by per-frame `progress` so `ReusableGraphicsLayerScope` detects
  value changes and invalidates outlines on every frame.
- **In-app localisation**: Overrides `LocalConfiguration` and `LocalResources` while
  keeping the `Activity`-backed `LocalContext` intact for `hiltViewModel()`. API
  content (titles, tags, comments) is never translated.
- **Refresh-rate scheduling & user activity tracking**: `DisplayRefreshRate` resolves
  `SystemDefault`, `Variable`, and `Fixed` policies along with idle revert delays
  (`400 ms` standard, `180 ms` in the reader with idle drop when above the panel's
  lowest rate, while keeping fixed lowest-rate gears such as 60 Hz pinned so touch
  input cannot boost them); `MainActivity` tracks `DisplayListener`,
  `onConfigurationChanged`, and `ACTION_CANCEL` events across foldable and resolution
  changes; `UserActivity` provides `Modifier.trackUserActivity()` for pointer and
  nested-scroll deltas (covering separate `Dialog`/`Popup` windows) and a
  reference-counted `ReaderRefreshRateScope` so overlapping navigation transitions do
  not release reader refresh-rate claims prematurely.
- **Self-updater**: Queries GitHub Releases via a separate Retrofit instance, compares
  semver `tag_name` against `BuildConfig.VERSION_NAME`, checks
  `canRequestPackageInstalls()` up front, launches the system installer via
  `FileProvider`, and cleans up downloaded APKs on next app launch.

---

## License 📄

Not affiliated with nhentai. For personal learning and use; see the notice at the top.
