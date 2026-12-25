<div align="center">

# NhentaiClient 🍧

An unofficial Jetpack Compose client for the [nhentai](https://nhentai.net) v2 REST API<br>
**Smooth browsing · Favourites · Offline reading · Reverse image search**

**English** · [中文](README.md)

</div>

> [!WARNING]
> **Unofficial project.** This project has no affiliation with, and no authorization from, [nhentai](https://nhentai.net). It is a personal hobby project for learning and personal use. Remixing is welcome ✨

---

## ✨ Features

### 📚 Home & Search
- Explicitly paginated browsing with persistent filters for language, page count, upload date and sort order.
- Search with syntax highlighting, local validation, 300 ms debounced tag suggestions with an LRU cache, removable query capsules and optional feed-filter inheritance.
- 🖼️ Reverse image search via soutubot.moe: images are compressed and cached locally, submitted as async jobs and polled; only nhentai galleries are kept, deduplicated and ranked by similarity.

### 📖 Detail & Reader
- Shared cover transition; JP/EN title toggle, long-press copy and multi-tag search.
- Continuous vertical reader with pinch-to-zoom, per-page retry, sliding-window prefetch (paused on battery saver, capped on metered networks), `ColorMatrix` dimming, automatic reading-progress saving and immersive mode.
- Open unencrypted ZIP and CBZ files (including ZIP64) from Downloads or a file manager. [libarchive-android](https://github.com/zhanghai/libarchive-android) reads local files on demand. Stream-only providers require a temporary copy capped at 1 GiB. Save larger streams locally first.

### ⬇️ Offline Downloads & Storage
- Background per-gallery downloads with global concurrency and rate limits, resumable transfers, low-battery pause and fully offline reading.
- Storage quota with a cold-start snapshot, configurable limit, dynamic Coil disk-cache budget, usage breakdown and one-tap cleanup.

### 👤 Account & Settings
- Sign-in/registration (Turnstile + PoW), favourites search, device sessions and API-key management.
- Sectioned settings for light/dark/OLED themes and accents, variable/fixed refresh-rate modes with idle drop, instant EN/ZH switching and in-app updates.

> Bottom navigation: **🏠 Home → ❤️ Favourites → ⬇️ Downloads → ⚙️ Settings**

---

## 📦 Requirements & Configuration

| Item | Requirement |
| :--- | :--- |
| **IDE / Toolchain** | Android Studio (AGP 9.x), JDK 17+ |
| **Android SDK** | `compileSdk` / `targetSdk` **37** · `minSdk` **26** (Android 8.0+) |

Sensitive settings and signing parameters live in `local.properties` (git-ignored):

```properties
sdk.dir=/path/to/Android/Sdk
NHENTAI_BASE_URL=https://nhentai.net/

# Release signing (optional; assembleRelease still outputs an unsigned APK if omitted)
RELEASE_STORE_FILE=release.keystore
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=...
RELEASE_KEY_PASSWORD=...
```

- 🔐 **No bundled API key**: No hardcoded API key is shipped. Sign-in uses the user's own account credentials (stored in a separate DataStore); image search calls the keyless public soutubot.moe API.
- 🗄️ **Backup exclusions**: Only `auth_tokens.preferences_pb` is excluded; settings and reading progress are preserved. The rules are asserted by tests.

---

## 🛠️ Build & Test

```bash
./gradlew assembleDebug       # Debug build
./gradlew assembleRelease     # Release build (R8 + resource shrinking)
./gradlew testDebugUnitTest   # Unit tests
./gradlew lintDebug           # Android Lint
```

> Release builds enable `isMinifyEnabled` and `isShrinkResources`; `proguard-rules.pro` keeps the reflective entry points required by Retrofit, kotlinx.serialization, WorkManager and the Turnstile `@JavascriptInterface` bridge.

> GitHub Actions release pipeline: `.github/workflows/release-manifest.yml` builds and uploads the signed `app-release.apk` when a GitHub Release is published; publishing or editing a Release regenerates and uploads `update.json`. The repository must define these secrets: `RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`.

---

## 🏗️ Architecture & Key Design

`🧩 Single Activity · Jetpack Compose · ViewModel/StateFlow · Hilt · Coil 3 · Retrofit + kotlinx.serialization · WorkManager · Preferences DataStore`

| Package | Responsibility |
| :--- | :--- |
| `data/` | Retrofit services, DTOs, interceptors, repositories, local file storage, download engine |
| `domain/` | Pure Kotlin models and repository interfaces |
| `ui/` | Compose screens, components and state holders |
| `di/` | Hilt dependency injection modules |

<details>
<summary>🔧 Key design details (expand)</summary>

- 🌐 **Network layering**: Shared OkHttp connection pool and system proxy. The API client adds auth, token refresh, per-endpoint rate limiting and retry backoff; media clients carry no credentials.
- 🖼️ **Reverse image search**: One-pass local image read, compression and caching, then soutubot.moe async job submission and polling. Both inline results and a second `result_id` fetch are supported.
- 🛡️ **Image-search headers**: soutubot.moe requests use browser-style headers (`User-Agent`, `Sec-Ch-Ua`, `Sec-Fetch-*`, etc.) without cookies to match the site's Cloudflare-facing client. `Accept-Encoding` stays with OkHttp (`gzip`, transparently decompressed) instead of copying the browser's `br`/`zstd` list. No `cf_clearance` cookie is stored, so stronger future challenges may still fail.
- 🧭 **Feed routing**: Unfiltered default feeds use `/api/v2/galleries` (60/page); filtered or custom-sorted queries use `/api/v2/search` (25/page).
- ⬇️ **Download engine**: Process-wide `Semaphore(2)` and token-bucket pacing, a fixed worker pool, resumable downloads, atomic `.part` writes and a consecutive-failure breaker.
- 🚀 **Cold start & memory**: `SharedPreferences` snapshots for cold start, a dynamic Coil cache budget, capped reader decode dimensions and concurrent offline image-header reads.
- 📱 **Refresh-rate & interaction**: Variable/fixed refresh-rate policies with idle drop; nested scrolling drives top/bottom chrome visibility, with per-frame `Shape` transitions and a shared-element overlay.
- 🔄 **Updates & localization**: Prefer the GitHub Release `update.json` manifest with REST API fallback; instant EN/ZH switching through `LocalResources`, while API content stays untranslated.
- ✅ **Quality**: Core logic has unit-test coverage and static checks are available through `lintDebug`.

</details>

---

## 📄 Disclaimer

Not affiliated with nhentai. For personal learning and use only.
