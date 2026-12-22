# 代码审计问题清单（2026-12-19）

> 日期：2026-12-19（由 `AUDIT_CHECKLIST_2026-12-18.md` 更新并重命名）
>
> 范围：基于当前工作区源码（`HEAD`: `73108ea` + 工作区未提交改动 `ReaderScreen.kt`、`Theme.kt`、`StatusBarAppearanceTest.kt`）持续维护。历史基准 **A1–A15** 源自 `63e235d` 的逐行复核，已避开 [REVIEW_FIX_CHECKLIST.md](REVIEW_FIX_CHECKLIST.md)（R1–R24）与 [PERFORMANCE_FIX_CHECKLIST.md](PERFORMANCE_FIX_CHECKLIST.md)（1–14）中已勾选完成的项。
>
> 状态说明：`[ ]` 待修复 / `[x]` 已修复；当前进度：**15/15** 基线问题已修复（**A1–A15**），**5/5** 后续加固与 UI 收口项已完成（**B1–B5**，其中 **B1–B4** 已提交于 `73108ea`，**B5** 已提交于 `715d44b`），**C1–C17** 及模块 3、4 审计新增项（**D1–D9**）已全部修复并通过单测，**N1–N5** 为刻意权衡暂不修改；2026-12-22 单元测试已通过。

## 验证命令与结果

### 2026-12-22 最终单测（模块 1–4 审计修复后）

```powershell
.\gradlew.bat :app:testDebugUnitTest --console=plain
.\gradlew.bat :app:testDebugUnitTest --tests "com.example.nhentai.domain.model.DomainModelsBoundaryTest" --console=plain
```

- **`:app:testDebugUnitTest`**：**49 个测试套件、380 项测试全部通过**（`failures=0`、`errors=0`、`skipped=0`）。
  - 较 `2026-12-19`（48 个套件、359 项）累计新增 **1 个套件、21 项测试**：
    - 模块 1、2（+9 项）：`ApiCallTest`、`ImageUrlBuilderTest`、`RateLimitRegistryTest`、`DtoSerializationTest`、`DownloadMetaStoreTest`、`DownloadDiskScanTest`、`ServerReachabilityDownloadClientTest`、`UpdateRepositoryImplTest`。
    - 模块 3、4（+12 项）：`SuggestionQueryTest`（+4）、`SearchQueryParserTest`（+3）、`QueryComposerTest`（+1）、`DomainModelsBoundaryTest`（新增，5 项；首跑 `Semver.parse("1.-2.3")` 断言未考虑 `-` 为预发布分隔符已修正并单独复跑通过）。

### 2026-12-19 全量单测（当前工作区）

```powershell
.\gradlew.bat :app:testDebugUnitTest
```

- **`:app:testDebugUnitTest`**：已通过（`BUILD SUCCESSFUL in 19s`；`33 actionable tasks: 1 executed, 32 up-to-date`）—— **48 个测试套件、359 项测试全部通过**（`failures=0`、`errors=0`、`skipped=0`；报告目录 `app/build/test-results/testDebugUnitTest/`，写入时间 `2026-12-19 14:12:27` HKT / `06:12:27Z`）。
  - 较 `2026-12-18`（45 个套件、339 项）新增 **3 个套件、20 项测试**。
  - 本轮相关新增/变更测试套件：`DownloadMetaStoreTest`（6 项）、`ApiCallTest`（4 项）、`DownloadPathsTest`（4 项，+1）、`UpdateRepositoryImplTest`（22 项）、`UpdateViewModelTest`（5 项）、`ReadingProgressStoreCancellationTest`（6 项）、`StatusBarAppearanceTest`（3 项，工作区未提交）。
- **说明**：`:app:lintDebug`、`:app:assembleDebug`、`:app:assembleRelease` 本轮未重跑；构建输出仅包含既有非阻断 Gradle 配置告警（`android.builtInKotlin=false`、`android.newDsl=false`、`org.jetbrains.kotlin.android` 弃用提示及 AGP `9.1.0` 对 `compileSdk 37.0` 兼容性提示）。

### 2026-12-18 最终复验（历史基线，1.5.2）

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --rerun-tasks --console=plain
.\gradlew.bat :app:assembleDebug --console=plain
.\gradlew.bat :app:assembleRelease --console=plain
```

- **`:app:testDebugUnitTest`**：已通过（强制重跑，`BUILD SUCCESSFUL in 2m 20s`；`42 actionable tasks: 42 executed`）—— **45 个测试套件、339 项测试全部通过**（`failures=0`、`errors=0`、`skipped=0`；报告目录 `app/build/test-results/testDebugUnitTest/`，最近写入 `2026-12-18 18:08:36`）。
  - 当轮修复并复验的测试：`AuthTokenStoreTest`（2 项）、`RetryBackoffInterceptorTest`（15 项，含 `parseRetryAfterMillis` 溢出边界及超大/略超上限 `Retry-After` 不重试用例）、`MangaDownloadWorkerRetryTest`（12 项）、`MangaDownloadWorkerUnreachableRaceTest`（3 项）、`RateLimitInterceptorTest`（7 项）、`PowSolverTest`（15 项）、`ImageSearchViewModelTest`（9 项）、`DownloadPathsTest`（3 项）、`ReadingProgressClearEntriesTest`（1 项）、`StoragePreferencesSnapshotTest`（8 项）、`StorageQuotaCheckTest`（2 项）、`AuthRepositoryImplTest`（4 项）均通过。
- **`:app:lintDebug`**：已通过（强制重跑并重新生成报告，`0 errors, 11 warnings`；报告 `app/build/reports/lint-results-debug.txt`，写入 `2026-12-18 18:09:54`）。
  - 代码警告（2 项，均与当轮改动无关）：`MainActivity.kt:155` `[AppBundleLocaleChanges]`、`DiskCacheBudget.kt:87` `[UsableSpace]`。
  - 依赖更新提示（9 项）：`gradle/libs.versions.toml` `[NewerVersionAvailable]`（`kotlin` 2.3.21 → 2.5.0、`hilt` 2.59.2 → 2.61、`coil` 3.3.0 → 3.7.0、`kotlinx-coroutines-test` 1.10.2 → 1.11.0）。
- **`:app:assembleDebug`（1.5.2）**：已通过（`BUILD SUCCESSFUL in 4s`；`42 actionable tasks: 4 executed, 38 up-to-date`）。产物 [app-debug.apk](app/build/outputs/apk/debug/app-debug.apk)（23,992,072 字节，`applicationId=com.example.nhentai`、`versionCode=21`、`versionName=1.5.2`、`minSdk=26`、`targetSdk=37`、ABI `arm64-v8a/armeabi-v7a/x86/x86_64`）；`SHA-256=FF64272D9F0784309181C10EE00AE8293C937CAA247EAE8CF50AB1049DA9CB88`；`apksigner verify` 通过（APK Signature Scheme v2，Android Debug 证书，1 个签名者）；`zipalign -c -v 4` 通过；`aapt2 dump badging` 退出码 0。
- **`:app:assembleRelease`（1.5.3 / versionCode 22）**：已通过（`BUILD SUCCESSFUL in 2m 52s`；`57 actionable tasks: 33 executed, 24 up-to-date`；R8、资源裁剪与 `lintVital` 均通过）。产物 [app-release.apk](app/build/outputs/apk/release/app-release.apk) 已生成。
- **版本号变更后回归（2026-12-18 18:28）**：`:app:testDebugUnitTest :app:lintDebug` 再次通过（`BUILD SUCCESSFUL in 2m 6s`；`42 actionable tasks: 25 executed, 17 up-to-date`），45 个套件、339 项测试全部通过，lint 仍为 `0 errors, 11 warnings`。
- **发布工作流**：`.github/workflows/release-manifest.yml` 会在 GitHub Release 发布时构建并上传签名 `app-release.apk`，并在发布或编辑时生成并上传 `update.json`；保留 `workflow_dispatch`。签名优先读取 `RELEASE_*` 环境变量（CI Secrets），再回退 `local.properties`；`:app:signingReport` 已验证环境变量签名路径。workflow 通过 `actionlint` 检查，4 个签名 Secrets 已配置（只记录名称，不记录值）。
  - **CI 修复记录**：首次发布触发两个重复运行，已移除 `released` 触发类型；`android-actions/setup-android@v3` 的旧 `tools` 包查询失败，改用 runner 预装的 `sdkmanager`；Gradle 9.3.1 wrapper 尚未进入 setup-gradle 校验列表，设置 `validate-wrappers: false`；`gradlew` 缺少可执行位，提交 mode `100755` 并在 workflow 中显式 `chmod +x`。
  - **最终 CI 验证**：run `50277576852`（`workflow_dispatch`，tag `v1.5.2`）成功，`Build and upload signed APK` 与 `Generate and upload update.json` 均通过；编辑 Release 的 run `50278529236` 成功跳过 APK 构建并刷新 manifest。
  - **发布资产**：`app-release.apk` 2,411,994 bytes，SHA-256 `ba4172529c5388ff7c591f5b921d4a907abc56aa97358764133c47caf266ef82`；`update.json` 1,770 bytes，SHA-256 `3652e917d65c99e5675cda26f8cf8f73ebd81aa0e579973a2a6978b4f27499a6`，其中 `versionName=1.5.2`、`tagName=v1.5.2`、`sizeBytes=2411994`、`draft=false`、`prerelease=false`。
- **源文件收尾核验**：`MangaDownloadWorker.kt` 现为 965 行、`UTF-8` 无 BOM、`LF` 换行（`CR=0`、`LF=965`）；`git diff --check` 无空白错误。
- **构建输出中的非阻断告警**：Gradle 配置告警（`android.builtInKotlin=false`、`android.newDsl=false`、`org.jetbrains.kotlin.android` 弃用提示及 AGP `9.1.0` 对 `compileSdk 37.0` 兼容性提示）；Kotlin 编译期弃用/注解目标告警（`TurnstileProbeActivity`、`hiltViewModel` 迁移、`VisualTransformation`、`LocalClipboardManager`、`@Inject` 注解目标等）；`app/src/debug/AndroidManifest.xml` 的 `networkSecurityConfig` 覆盖告警。上述告警均未导致构建失败，且不计入 lint 的 11 warnings。

## 已查模块清单（2026-12-18 完整通读）

- 构建与入口：`gradle.properties`、`app/build.gradle.kts`、`gradle/libs.versions.toml`、`NhentaiApplication.kt`、`di/NetworkModule.kt`
- 网络与鉴权：`data/remote/interceptor/RetryBackoffInterceptor.kt`、`data/remote/interceptor/TokenRefreshInterceptor.kt`、`data/remote/interceptor/RateLimitInterceptor.kt`、`data/remote/pow/PowSolver.kt`、`data/local/AuthTokenStore.kt`、`data/repository/AuthRepositoryImpl.kt`
- 下载与存储：`data/download/MangaDownloadWorker.kt`、`data/local/download/DownloadPaths.kt`、`data/storage/StorageQuota.kt`、`data/storage/DiskCacheBudget.kt`、`data/preferences/StoragePreferences.kt`、`data/preferences/ReadingProgressStore.kt`
- 界面逻辑：`ui/feature/imagesearch/ImageSearchViewModel.kt`
- **2026-12-19 增量 diff 复核（未全文件逐行审计）**：`data/remote/ApiCall.kt`、`data/local/download/DownloadMetaStore.kt`、`data/local/download/DownloadPaths.kt`、`data/repository/UpdateRepositoryImpl.kt`、`domain/repository/UpdateRepository.kt`、`ui/feature/settings/UpdateViewModel.kt`、`ui/feature/settings/UpdateErrorText.kt`、`ui/feature/settings/SettingsSectionScreen.kt`（局部）、`ui/feature/settings/sections/AboutSettingsSection.kt`（局部）、`.github/workflows/release-manifest.yml`（局部）、`ui/feature/reader/ReaderScreen.kt`（局部）、`ui/theme/Theme.kt`（已完整通读）

---

## 一、已确认问题清单

### P0：高风险边界与并发缺陷

- [x] **A1 `RetryBackoffInterceptor.retryAfterMillis()` 乘法整数溢出**
  - 位置：[RetryBackoffInterceptor.kt](app/src/main/java/com/example/nhentai/data/remote/interceptor/RetryBackoffInterceptor.kt)（第 154–158 行）
  - 现状：`(seconds * 1_000).coerceAtLeast(0)` 在服务端返回超大 `Retry-After`（`seconds > Long.MAX_VALUE / 1000`）时会溢出为负数并被钳制为 `0L`，从而绕过 `retryAfterMillis > MAX_RETRY_AFTER_MILLIS` 的放弃重试判断，触发零退避立即重试。
  - 修复：先做溢出边界判断（`seconds > Long.MAX_VALUE / 1_000L` 时返回 `Long.MAX_VALUE`，负值归零），保持“超出上限则返回原响应不重试”的语义，并补充单元测试。
  - **已修复（2026-12-18）**：提取 `internal fun parseRetryAfterMillis(rawHeader: String?): Long?`，`seconds <= 0L` 返回 `0L`，`seconds > Long.MAX_VALUE / 1_000L` 返回 `Long.MAX_VALUE`；`RetryBackoffInterceptor.retryAfterMillis()` 与 `MangaDownloadWorker` 均复用该函数。专项用例已在 [RetryBackoffInterceptorTest.kt](app/src/test/java/com/example/nhentai/data/remote/interceptor/RetryBackoffInterceptorTest.kt) 补齐：`parseRetryAfterMillis` 溢出边界，以及超大/略超上限的 `Retry-After` 返回 429 且不重试（该类共 15 项通过）。

- [x] **A2 `AuthRepositoryImpl.authenticate()` 吞掉 `CancellationException`**
  - 位置：[AuthRepositoryImpl.kt](app/src/main/java/com/example/nhentai/data/repository/AuthRepositoryImpl.kt)（第 186–190 行）
  - 现状：`catch (e: Exception)` 捕获了 `powSolver.solve()` 可能抛出的 `CancellationException` 并包装为 `ApiException.Unknown(e)`，破坏结构化并发取消。
  - 修复：在 `catch` 内显式增加 `if (e is CancellationException) throw e`。
  - **已修复（2026-12-18）**：在 `powSolver.solve()` 的 `try` 块前新增 `catch (e: CancellationException) { throw e }` 透传取消信号。已新增 [AuthRepositoryImplTest.kt](app/src/test/java/com/example/nhentai/data/repository/AuthRepositoryImplTest.kt) 覆盖 `signIn`/`register` 取消传播、非取消异常包装与单次 `saveSession` 调用（4 项通过）。

- [x] **A3 `MangaDownloadWorker.fetchWithRetry()` 用字符串匹配 `"429"` 且无差别重试 4xx**
  - 位置：[MangaDownloadWorker.kt](app/src/main/java/com/example/nhentai/data/download/MangaDownloadWorker.kt)（第 425–484 行、第 486–504 行、第 775–792 行）
  - 现状：
    - `download()` 将所有非 2xx 响应统一抛为 `IOException("HTTP ${response.code} for $url")`，导致 `400`/`403`/`404`/`410` 等非瞬态错误也被重试 3 次；
    - `e.message?.contains("429") == true` 在 URL 路径或画廊 ID 恰好包含 `429` 时会把任意错误误判为限流，额外睡眠 `RATE_LIMIT_BACKOFF_MS`（3s）；
    - 未读取 `429` 响应头中的 `Retry-After`。
  - 修复：引入私有 `HttpStatusException(val code: Int, val retryAfterMs: Long?, message: String)`，仅重试 `429` 与 `5xx`，并按上限遵守 `Retry-After`。
  - **已修复（2026-12-18）**：新增 `internal class HttpStatusException` 与 `internal fun downloadRetryDelayMs(...)`，非 2xx 响应解析 `Retry-After`（复用 `parseRetryAfterMillis`）后抛 `HttpStatusException`；移除 `"429"` 字符串匹配，仅重试 `429`（上限 `MAX_RETRY_AFTER_MS = 60_000L`）与 `500..599`（线性退避）。已新增 [MangaDownloadWorkerRetryTest.kt](app/src/test/java/com/example/nhentai/data/download/MangaDownloadWorkerRetryTest.kt)（A3/A13，共 12 项通过）。

- [x] **A4 `MangaDownloadWorker.downloadAll()` 存在 `consecutiveFailures` 归零竞态**
  - 位置：[MangaDownloadWorker.kt](app/src/main/java/com/example/nhentai/data/download/MangaDownloadWorker.kt)（第 370–413 行委托、第 866–964 行实现）
  - 现状：某 worker 连续失败达到 `UNREACHABLE_THRESHOLD`（5）抛出 `ServerUnreachable` 后，另一个在途 worker 若在取消完成前恰好成功一页并执行 `consecutiveFailures.set(0)`，返回时 `unreachable = consecutiveFailures.get() >= UNREACHABLE_THRESHOLD` 会变为 `false`，导致不可达下载被误判为普通失败并进入 `Result.retry()`。
  - 修复：增加 `AtomicBoolean(false)`（如 `abortedAsUnreachable`），触发 `ServerUnreachable` 时置 `true` 并以该标记作为 `DownloadOutcome.unreachable` 的返回值。
  - **已修复（2026-12-18）**：在 `runDownloadAll()` 中新增 `val abortedAsUnreachable = AtomicBoolean(false)`，达到 `UNREACHABLE_THRESHOLD` 时置为 `true` 并直接作为 `DownloadOutcome.unreachable` 返回。已新增 [MangaDownloadWorkerUnreachableRaceTest.kt](app/src/test/java/com/example/nhentai/data/download/MangaDownloadWorkerUnreachableRaceTest.kt)（3 项通过，覆盖在途成功把连续失败计数归零后仍保持 `unreachable = true`、达到阈值停止继续请求、以及中途成功重置失败计数）。

### P1：稳定性与状态一致性

- [x] **A5 `DownloadPaths.root` 未防御 `getExternalFilesDir(null)` 返回 `null`**
  - 位置：[DownloadPaths.kt](app/src/main/java/com/example/nhentai/data/local/download/DownloadPaths.kt)（第 39–40 行）
  - 现状：`File(context.getExternalFilesDir(null), ROOT_DIR_NAME)` 在外部存储不可用返回 `null` 时会退化为相对路径 `manga`。
  - 修复：改为 `val base = context.getExternalFilesDir(null) ?: context.filesDir`（或评估显式不可用处理与日志）。
  - **已修复（2026-12-18）**：已改为 `File(context.getExternalFilesDir(null) ?: context.filesDir, ROOT_DIR_NAME)`。已新增 [DownloadPathsTest.kt](app/src/test/java/com/example/nhentai/data/local/download/DownloadPathsTest.kt) 回归用例（现共 4 项通过）。

- [x] **A6 `AuthRepositoryImpl.persist()` 分两次写 DataStore 存在撕裂状态窗口**
  - 位置：[AuthRepositoryImpl.kt](app/src/main/java/com/example/nhentai/data/repository/AuthRepositoryImpl.kt)（第 344–360 行）、[AuthTokenStore.kt](app/src/main/java/com/example/nhentai/data/local/AuthTokenStore.kt)（第 137–159 行）
  - 现状：`tokenStore.save()` 与 `tokenStore.saveUser()` 是两次独立的 `dataStore.edit`。进程若在两次写入之间被杀，冷启动可能出现“有 token 但无用户”（被 `restoreSession()` 判为 `SignedOut`）或“新 token + 旧账号信息”。
  - 修复：在 `AuthTokenStore` 增加 `saveSession(tokens, user)`，在单次 `dataStore.edit` 内原子写入。
  - **已修复（2026-12-18）**：在 `AuthTokenStore` 新增 `saveSession(tokens, user)` 单事务写入全部 6 个键，并在 `AuthRepositoryImpl.persist()` 中改调 `tokenStore.saveSession(...)`；已补充 [AuthTokenStoreTest.kt](app/src/test/java/com/example/nhentai/data/local/AuthTokenStoreTest.kt) 单事务与失败回滚单测（2 项通过）。

- [x] **A7 `RateLimitInterceptor.awaitSlot()` 限流等待期间不可取消且未处理中断**
  - 位置：[RateLimitInterceptor.kt](app/src/main/java/com/example/nhentai/data/remote/interceptor/RateLimitInterceptor.kt)（第 115–120 行）
  - 现状：直接使用 `Thread.sleep(slice)`（最长 8s），未监听 `Call.cancel()` 提前唤醒，也未捕获 `InterruptedException` 恢复线程中断标志；页面销毁取消请求后仍占住 OkHttp dispatcher 线程。
  - 修复：参照 `RetryBackoffInterceptor.sleepOrThrow()` 使用 `CountDownLatch` + `EventListener.canceled` 实现可取消等待，并在等待前后检查 `chain.call().isCanceled()`。
  - **已修复（2026-12-18）**：在 `RateLimitInterceptor` 中新增 `pendingWaits`、`eventListenerFactory` 与 `internal fun sleepOrThrow(call, delayMillis)`，使用 `CountDownLatch.await` 并监听 `EventListener.canceled` 立即唤醒；注册前后与等待后均检查 `call.isCanceled()`，捕获 `InterruptedException` 后恢复线程中断标志并抛出 `IOException`。已在 [NetworkModule.kt](app/src/main/java/com/example/nhentai/di/NetworkModule.kt) 通过 `compositeEventListenerFactory` 组合 `baseClient.eventListenerFactory` 与 `rateLimitInterceptor.eventListenerFactory`（不覆盖 `RetryBackoffInterceptor` 的取消监听）。已在 [RateLimitInterceptorTest.kt](app/src/test/java/com/example/nhentai/data/remote/interceptor/RateLimitInterceptorTest.kt) 新增 3 项用例覆盖取消唤醒、中断标志恢复与预取消请求（共 7 项通过）。

- [x] **A8 `StorageQuota.check()` 在仅下载体积已超限时仍清空整个图片缓存**
  - 位置：[StorageQuota.kt](app/src/main/java/com/example/nhentai/data/storage/StorageQuota.kt)（第 117–129 行）
  - 现状：只要 `before.totalBytes > limit.bytes && before.imageCacheBytes > 0` 就执行 `clearImageCache()`。当 `before.downloadsBytes > limit.bytes` 时，清完缓存仍必然返回 `QuotaCheck.Exceeded`，无端清空全部缩略图缓存并造成冷加载尖峰。
  - 修复：先判断 `if (before.downloadsBytes > limit.bytes) return@withContext QuotaCheck.Exceeded(before, limit)`，仅在清空缓存确实能解除超限时才执行清理（若产品语义确为“超限时尽量腾空间”，则应明确注释并在 UI 说明）。
  - **已修复（2026-12-18）**：已在清缓存判断前新增 `if (before.downloadsBytes > limit.bytes) return@withContext QuotaCheck.Exceeded(before, limit)`。已在 [StorageQuotaCheckTest.kt](app/src/test/java/com/example/nhentai/data/storage/StorageQuotaCheckTest.kt) 新增用例验证不再调用 `diskCache.clear()`（2 项通过）。

- [x] **A9 `ReadingProgressStore.clearAll()` 无法删除损坏的 `progress_*` 键**
  - 位置：[ReadingProgressStore.kt](app/src/main/java/com/example/nhentai/data/preferences/ReadingProgressStore.kt)（第 125–129 行）
  - 现状：通过 `prefs.toProgressMap().keys` 遍历删除，会跳过 `decode()` 失败的损坏条目，导致其永久残留在 DataStore 中。
  - 修复：改为遍历 `prefs.asMap().keys.filter { it.name.startsWith(KEY_PREFIX) }` 删除。
  - **已修复（2026-12-18）**：提取 `internal fun MutablePreferences.clearProgressEntries()` 按 `PROGRESS_KEY_PREFIX` 删除全部匹配键（含损坏值与异常类型键），`clearAll()` 改调该方法。已新增 [ReadingProgressClearEntriesTest.kt](app/src/test/java/com/example/nhentai/data/preferences/ReadingProgressClearEntriesTest.kt)（1 项通过）。

- [x] **A10 `StoragePreferences.setLimit()` 提前更新快照 & `shouldPruneWork()` 未防时钟回拨**
  - 位置：[StoragePreferences.kt](app/src/main/java/com/example/nhentai/data/preferences/StoragePreferences.kt)（第 116–119 行、第 178–186 行）
  - 现状：
    - `setLimit()` 在 `dataStore.edit` 之前调用 `syncCachedLimit(limit)`，若写入失败或取消会导致快照与持久化状态不一致；
    - `shouldPruneWork()` 使用 `nowMs - lastPruned < intervalMs`，系统时间回拨（`nowMs < lastPruned`）时会长期跳过 `pruneWork()`。
  - 修复：将 `syncCachedLimit(limit)` 移到 `dataStore.edit` 成功之后；将判断改为 `val elapsed = nowMs - lastPruned; if (lastPruned > 0L && elapsed in 0 until intervalMs) return false`。
  - **已修复（2026-12-18）**：已将 `syncCachedLimit(limit)` 移至 `dataStore.edit` 之后；`shouldPruneWork()` 条件改为 `if (lastPruned > 0L && nowMs >= lastPruned && nowMs - lastPruned < intervalMs) return false`。已在 [StoragePreferencesSnapshotTest.kt](app/src/test/java/com/example/nhentai/data/preferences/StoragePreferencesSnapshotTest.kt) 新增时钟回拨、`setLimit()` 写入抛 `IOException`/被取消后快照保持不变、提交后才更新缓存等用例（共 8 项通过）。

### P2：性能、内存与文件写入健壮性

- [x] **A11 `PowSolver.solve()` 热循环逐次分配 `String` 与 `ByteArray`**
  - 位置：[PowSolver.kt](app/src/main/java/com/example/nhentai/data/remote/pow/PowSolver.kt)（第 64–70 行）
  - 现状：`nonce.toString().toByteArray(Charsets.UTF_8)` 与 `digest.digest()` 在每次哈希迭代中都会分配新对象（难度 20 约 100 万次迭代）。
  - 修复：预分配 `ByteArray(20)` 手写 ASCII 十进制编码 `nonce`，配合 `digest.digest(hashBuffer, 0, hashBuffer.size)` 复用输出缓冲区。
  - **已修复（2026-12-18）**：预分配 `nonceBuffer = ByteArray(MAX_NONCE_BYTES)`（`MAX_NONCE_BYTES = 20`）与 `hashBuffer = ByteArray(digest.digestLength)`，新增 `internal fun writeAsciiLong(value: Long, buffer: ByteArray): Int` 在循环内原地写入 ASCII 十进制字节，并改用 `digest.digest(hashBuffer, 0, hashBuffer.size)` 复用输出缓冲区（消除逐次 `String`/`ByteArray` 分配）。已在 [PowSolverTest.kt](app/src/test/java/com/example/nhentai/data/remote/pow/PowSolverTest.kt) 新增 3 项用例覆盖边界值、负数拒收与 `difficulty = 12` 朴素 SHA-256 等价性（共 15 项通过；未单独跑基准测试）。

- [x] **A12 `ImageSearchViewModel.readAndPrepareImageBytes()` 内存峰值放大与缓存非原子写入**
  - 位置：[ImageSearchViewModel.kt](app/src/main/java/com/example/nhentai/ui/feature/imagesearch/ImageSearchViewModel.kt)（第 188–266 行）
  - 现状：
    - `readBoundedBytes` 最高读取 15 MB 到 `ByteArrayOutputStream`，扩容与 `toByteArray()` 阶段可能产生 2–3 倍内存峰值；
    - `persistPreparedImageCache()` 直接 `writeBytes()` 无 `.tmp` + `renameTo` 原子替换；
    - `BitmapFactory` 解码失败回退时仍以 `.jpg` 后缀写入 `rawBytes`；
    - `runCatching` 会包裹 `CancellationException`（当前唯一调用方 `executeSearch()` 第 127 行已重新抛出，但函数本身存在隐性风险）。
  - 修复：改为流式落盘临时文件后从文件路径解码/读取 EXIF（降低峰值内存），缓存写入采用 `.tmp` + `renameTo`，并在 `runCatching` 后透传 `CancellationException`。
  - **已修复（2026-12-18）**：新增 `copyBoundedToFile()` 将输入流分段写入临时 `.part` 文件（每块执行 `ensureActive()` 响应取消，异常/超限/空文件/取消时删除残文件）；改用 `BitmapFactory.decodeFile()` 与 `ExifInterface(tempFile.absolutePath)` 读取尺寸、方向与像素（规避 `ByteArrayOutputStream` 扩容峰值）；JPEG 缓存改用 `writeFileAtomically()` / `replaceFileAtomically()`（`.tmp` 写入并配合 `.bak` 回退替换），解码失败回退分支改用 `.raw` 后缀并通过 `persistPreparedImageFile()` 原子落盘（同时清理同名旧后缀文件，`findCachedFile()` 优先 `.jpg` 再回退 `.raw`），`pruneCacheDir()` 过滤 `.tmp`/`.part`/`.bak`；`readAndPrepareImageBytes()` 改为显式 `try/catch` 透传 `CancellationException`。已在 [ImageSearchViewModelTest.kt](app/src/test/java/com/example/nhentai/ui/feature/imagesearch/ImageSearchViewModelTest.kt) 新增 3 项用例（共 9 项通过）。

- [x] **A13 `MangaDownloadWorker.download()` 退回 `copyTo` 失败与空响应体边界**
  - 位置：[MangaDownloadWorker.kt](app/src/main/java/com/example/nhentai/data/download/MangaDownloadWorker.kt)（第 486–503 行、第 707–733 行、第 739–762 行）
  - 现状：`renameTo` 失败后执行 `temp.copyTo(target, overwrite = true)` 若中途抛 `IOException`，`target` 可能残留半截文件；且未校验 200 OK 空响应体（0 字节）或 `Content-Length` 一致性。
  - 修复：校验响应体长度大于 0（若 `Content-Length > 0` 校验写入字节数一致）；`copyTo` 失败时清理半写入的 `target`。
  - **已修复（2026-12-18）**：提取 `internal fun commitDownloadedFile(temp, target, rename, copy)`（带默认实现以便单测注入）：`rename` 失败后回退 `copy`，若抛 `IOException` 或拷贝字节数与 `temp.length()` 不一致则删除残缺 `target` 并抛异常，且 `finally` 始终清理 `temp`；提取 `internal fun writeValidatedStream()` 拒绝空响应体（`written <= 0L`）或 `Content-Length` 截断/不匹配（`contentLength > 0L && written != contentLength`），异常时删除残文件；顺手移除 `MangaDownloadWorker.kt` 第 548–551 行多余的闭括号与空行。已在 [MangaDownloadWorkerRetryTest.kt](app/src/test/java/com/example/nhentai/data/download/MangaDownloadWorkerRetryTest.kt) 补齐 3 项 `copyTo` 回退/异常清理/截断校验单测（共 12 项通过）。

### P3：Locale 安全与过时注释

- [x] **A14 `DownloadPaths.pageFileName()` 未显式指定 `Locale.ROOT` 及扩展名未规范化**
  - 位置：[DownloadPaths.kt](app/src/main/java/com/example/nhentai/data/local/download/DownloadPaths.kt)（第 72 行、第 108–115 行）
  - 现状：`"%03d.%s".format(...)` 依赖 JVM 默认 `Locale`（非 ASCII 数字区域存在风险）；`extensionOf()` 未转小写且未限制字母数字字符。
  - 修复：使用 `String.format(Locale.ROOT, "%03d.%s", page.number, extensionOf(page))`，扩展名 `.lowercase(Locale.ROOT)` 并仅允许 `[a-z0-9]+`。
  - **已修复（2026-12-18）**：改用 `String.format(Locale.ROOT, ...)`，并先 `substringAfterLast('/')` 规避无扩展名路径误抓域名中的 `.`，转 `lowercase(Locale.ROOT)` 且仅允许 `a-z`/`0-9`。已在 [DownloadPathsTest.kt](app/src/test/java/com/example/nhentai/data/local/download/DownloadPathsTest.kt) 新增 `ar-EG` Locale 与异常扩展名测试（现共 4 项通过）。

- [x] **A15 过时 / 与实现不符的注释**
  - [gradle.properties](gradle.properties)（第 9 行）：注释写 `Hilt and Room both need KSP`，但项目实际未使用 Room（`libs.versions.toml` 与 `app/build.gradle.kts` 均无依赖）。
  - [StoragePreferences.kt](app/src/main/java/com/example/nhentai/data/preferences/StoragePreferences.kt)（第 60 行）：`Default = GB2` 上方注释仍写 `where nothing was capped`。
  - [StoragePreferences.kt](app/src/main/java/com/example/nhentai/data/preferences/StoragePreferences.kt)（第 63 行）：`fromBytes()` 注释称 `nearest rung at or below`，实际为精确匹配 `==` 否则回退 `Default`。
  - **已修复（2026-12-18）**：上述 3 处注释已同步修正（`Hilt uses KSP.`、`Default combined cap...`、`exact matching rung... or [Default]`）。
  - **最终收尾（2026-12-18）**：删除 [MangaDownloadWorker.kt](app/src/main/java/com/example/nhentai/data/download/MangaDownloadWorker.kt#L353) 中位于 `ensureDescribable()` 与 `downloadAll()` 之间的 8 行游离 KDoc（旧行号 353–360，为与文件末尾 `private class Cancelled` 重复的注释块及空行）；文件末尾类声明前的正式 KDoc 保留，文件写回为 `UTF-8` 无 BOM、`LF` 换行，共 965 行。

### 2026-12-19 后续加固与 UI 收口记录（B1–B5）

- [x] **B1 `ApiCall.kt` 有界错误体读取与 `Retry-After` 解析复用**（已提交于 `73108ea`）
  - 位置：[ApiCall.kt](app/src/main/java/com/example/nhentai/data/remote/ApiCall.kt)
  - 改动：提取 `parseRetryAfterSeconds()` 复用 `parseRetryAfterMillis()`（统一空白裁剪、非正数与溢出过滤，异常值返回 `null`）；`readErrorMessage()` 替代无上限 `ResponseBody.string()`，改用 `readPrefix(maxBytes = 16 * 1024)` 流式读取并通过 `body.use` 确保关闭，优先解析 `jsonFields`（`ERROR_JSON`）并在截断/非标准 JSON 时走转义还原正则兜底，最终截断至 200 字符。
  - 验证：[ApiCallTest.kt](app/src/test/java/com/example/nhentai/data/remote/ApiCallTest.kt)（4 项通过）。

- [x] **B2 `DownloadMetaStore` / `DownloadPaths` 原子替换与瞬态文件过滤**（已提交于 `73108ea`）
  - 位置：[DownloadMetaStore.kt](app/src/main/java/com/example/nhentai/data/local/download/DownloadMetaStore.kt)、[DownloadPaths.kt](app/src/main/java/com/example/nhentai/data/local/download/DownloadPaths.kt)
  - 改动：新增 `replaceFileWithBackup()`（含目录守卫、直连 `rename` 失败时 `.bak` 暂存并在替换失败时回滚）；写入过程包在 `try/finally` 确保残留 `.tmp` 被清理；移除冗余 `readBlocking()` 转发；`DownloadPaths.isTransientFile()` 增加 `BACKUP_SUFFIX`（`.bak`）过滤。
  - 验证：[DownloadMetaStoreTest.kt](app/src/test/java/com/example/nhentai/data/local/download/DownloadMetaStoreTest.kt)（6 项通过）、[DownloadPathsTest.kt](app/src/test/java/com/example/nhentai/data/local/download/DownloadPathsTest.kt)（4 项通过）。

- [x] **B3 `UpdateRepositoryImpl` 与更新 UI 即时取消及安装失败态拆分**（已提交于 `73108ea`）
  - 位置：[UpdateRepositoryImpl.kt](app/src/main/java/com/example/nhentai/data/repository/UpdateRepositoryImpl.kt)、[UpdateRepository.kt](app/src/main/java/com/example/nhentai/domain/repository/UpdateRepository.kt)、[UpdateViewModel.kt](app/src/main/java/com/example/nhentai/ui/feature/settings/UpdateViewModel.kt)、[UpdateErrorText.kt](app/src/main/java/com/example/nhentai/ui/feature/settings/UpdateErrorText.kt)、[SettingsSectionScreen.kt](app/src/main/java/com/example/nhentai/ui/feature/settings/SettingsSectionScreen.kt)、[AboutSettingsSection.kt](app/src/main/java/com/example/nhentai/ui/feature/settings/sections/AboutSettingsSection.kt)、`values/strings.xml`、`values-zh/strings.xml`
  - 改动：复用 `commitDownloadedFile()`、`parseRetryAfterSeconds()` 与 `readErrorMessage(GITHUB_ERROR_FIELDS)`；拒绝 0 字节 APK 响应；在 `download()` 中通过 `coroutineScope` + `CoroutineStart.UNDISPATCHED` 的 `awaitCancellation()` 在取消时立刻调用 `call.cancel()` 解除阻塞中的 `execute()`/`read()`（并在循环与 `IOException` 分支执行 `ensureActive()`）；新增 `InstallProgress.InstallerLaunchFailed`、`UpdateFailurePhase.Install`、`UpdateError.InstallerUnavailable`、`UpdateMessage.InstallerLaunchFailed` 及 EN/ZH 文案，修复已授权安装权限但无法拉起安装器时误报权限缺失的问题。
  - 验证：[UpdateRepositoryImplTest.kt](app/src/test/java/com/example/nhentai/data/repository/UpdateRepositoryImplTest.kt)（22 项通过）、[UpdateViewModelTest.kt](app/src/test/java/com/example/nhentai/ui/feature/settings/UpdateViewModelTest.kt)（5 项通过）。

- [x] **B4 CI `release-manifest.yml` `env.TAG` 与取消测试隔离**（已提交于 `73108ea`）
  - 位置：[release-manifest.yml](.github/workflows/release-manifest.yml)、[ReadingProgressStoreCancellationTest.kt](app/src/test/java/com/example/nhentai/data/preferences/ReadingProgressStoreCancellationTest.kt)
  - 改动：`Verify release APK` 步骤改为经 `env.TAG` 传入 `needs.resolve.outputs.tag`；隔离 `ReadingProgressStoreCancellationTest` 作用域（`CoroutineExceptionHandler`、显式 `job.join()` 与 `Flow` 等待）。
  - 验证：[ReadingProgressStoreCancellationTest.kt](app/src/test/java/com/example/nhentai/data/preferences/ReadingProgressStoreCancellationTest.kt)（6 项通过）。

- [x] **B5 移除阅读器 `ReaderStatusBarScrim` 并下沉状态栏外观订阅**（工作区未提交）
  - 位置：[ReaderScreen.kt](app/src/main/java/com/example/nhentai/ui/feature/reader/ReaderScreen.kt)、[Theme.kt](app/src/main/java/com/example/nhentai/ui/theme/Theme.kt)、[StatusBarAppearanceTest.kt](app/src/test/java/com/example/nhentai/ui/theme/StatusBarAppearanceTest.kt)
  - 改动：
    - `ReaderScreen.kt` 移除 `ReaderStatusBarScrim` 渐变遮罩与重复的私有 `findActivity()`，改为调用 `LocalStatusBarAppearanceScope.current.ForceDarkIconsWhileComposed()` 并复用 `ui.theme.findActivity`。
    - `Theme.kt` 新增 `StatusBarAppearanceScope`（引用计数防止重叠转场提前释放与下溢）、`LocalStatusBarAppearanceScope`、`resolveLightStatusBarAppearance()`、`StatusBarIconAppearanceEffect` 与 `findActivity()`。
    - **根重组消除**：已将 `statusBarScope.hasDarkIconOverride` 的读取从 `NhentaiTheme` 下沉至 `StatusBarIconAppearanceEffect`，通过 `remember(darkTheme, statusBarScope) { derivedStateOf { ... } }` 折叠等价状态变更，并以精确 key `DisposableEffect(view, lightStatusBars)` 替代无 key `SideEffect`（同步生效避免 1 帧图标反色闪烁，同时避免浅色主题进出阅读器及重叠转场触发 `NhentaiTheme` 根重组或无效窗口控制器查找）。
  - 验证：[StatusBarAppearanceTest.kt](app/src/test/java/com/example/nhentai/ui/theme/StatusBarAppearanceTest.kt)（3 项通过）。

### 2026-12-20 全量逐行审计结果（批 1–4，共 40 个代码文件；模块 1、2 已于 2026-12-22 复核并修复）

> 交叉核验文件（确认边界与消除误报）：`RetryBackoffInterceptor.kt`、`RateLimitInterceptor.kt`、`NetworkModule.kt`、`DownloadPaths.kt`、`MangaDownloadWorker.kt`（`commitDownloadedFile` / `isConnectivityFailure` / `doWork` 探测）、`AuthTokenStore.kt`、`AuthRepositoryImpl.kt`（`restoreSession` / `refreshUser`）、`ReadingProgressStore.kt`、`AndroidManifest.xml`、`res/xml/update_file_paths.xml`、`release-manifest.yml`、`DtoSerializationTest.kt`。

#### 批 1：`data/remote/` + `data/remote/interceptor/`（9 个 `.kt`）
- [x] **C1（P3，文档/冗余/性能）`ApiCall.kt`**：已移除冗余的 `SocketTimeoutException` / `UnknownHostException` 分支；`FALLBACK_REGEX_CACHE` 按 `jsonFields` 缓存编译后的正则；`looksLikeHtml()` 拦截 `<!doctype`/`<html` 避免原始 HTML 透出。（保留 `parseRetryAfterSeconds()` 与现有 UTF-8 截断说明。）
- [x] **C2（P3，边界/性能）`ImageUrlBuilder.kt`**：构造时对 `imageServers`/`thumbServers` 做 `trim().trimEnd('/')` 并过滤空白 host；`resolveUrl()` 统一做 `trim()`、空串守卫与大小写不敏感 `http://`/`https://` 判断；`collapseDuplicatedExtension()` 改用 `lastIndexOf('.')` 零 `List` 分配实现，先剥离 `?query`/`#fragment` 并仅处理最后 `/` 之后的文件名段。
- [x] **C3（P3，过时注释/死代码）`NhentaiApi.kt`**：已更新类 KDoc 描述（不再写 `"read-only surface"`）；移除未被引用的 `enum class GallerySort` 并以 `DEFAULT_SORT = "date"` 替代。
- [x] **C4（P3，边界）`AuthInterceptor.kt` & `RateLimitRegistry.kt`**：
  - `AuthInterceptor` 收敛 `GET /auth/sessions` 为 `encodedPath.trimEnd('/').endsWith("/auth/sessions")`，并为 `accessToken()` 增加 `takeIf { it.isNotBlank() }`。
  - `RateLimitRegistry` 新增 `isGalleryDetailPath()` / `isGalleryFavoritePath()`（`/api/v2/galleries/{id}/favorite` 已归入认证态 15/min 规则）；`normalize("///")` 补 `.ifEmpty { "/" }`。
- **已通过**：`ApiException.kt`、`SoutubotApi.kt`、`UpdateApi.kt`、`SoutubotHeadersInterceptor.kt`。

#### 批 2：`data/remote/dto/` + `data/mapper/DtoMappers.kt`（10 个 `.kt`）
- [x] **C5（P3，安全加固）`AuthDto.kt`**：已为 `TokenResponseDto`、`LoginRequestDto`、`RegisterRequestDto`、`RefreshRequestDto`、`LogoutRequestDto`、`ApiKeyCreatedDto` 覆写 `toString()` 脱敏敏感字段。
- [x] **C6（P3，死代码/注释/核实）`CommentDto.kt`、`ConfigDto.kt`、`GalleryDto.kt`、`TagDto.kt`**：
  - 已删除零引用的 `CdnConfigDto`（`ConfigDto.kt`）；**核实纠正**：`ErrorResponseDto`（`CommentDto.kt:37`）仍被 [DtoSerializationTest.kt](app/src/test/java/com/example/nhentai/data/remote/dto/DtoSerializationTest.kt#L176) 引用，予以保留；`GallerySuggestion*` 为服务端字段模型暂留。
  - `TagDto.kt:51` 注释已与 `DEFAULT_LIMIT = 10` 对齐。
  - 非空无默认值字段暂不盲目添加默认值，避免掩盖契约异常。
- [x] **C7（P3，一致性/性能）`DtoMappers.kt`**：详情 `title` 在 `english` 与 `pretty` 均空时回退 `japanese`；新增零额外分配的 `sortedByNumberIfNeeded()` 确保 `pages` 有序。
- **已通过**：`GitHubReleaseDto.kt`（已同步增加可选 `digest`/`sha256` 字段供更新校验）、`PagingDto.kt`、`SoutubotDto.kt`、`UserDto.kt`。

#### 批 3：`data/download/` + `data/local/` + `data/repository/`（13 个 `.kt`）
- [x] **C8（P2，性能）`DownloadRepositoryImpl.runningCoordinatorIds()` & `activeDownloads()`**：改用 `WorkQuery.Builder.fromTags(...).addStates(ENQUEUED, RUNNING, BLOCKED)` 在 SQLite 层过滤；**新增优化**：仅在存在 `RUNNING` 任务时保持 `500ms` 轮询，仅 `ENQUEUED`/`BLOCKED` 时放宽为 `2000ms`。
- [x] **C9（P2，并发/取消/性能）`DownloadRepositoryImpl.kt`**：
  - `cancel()` / `delete()` / `deleteAll()` 显式透传 `CancellationException`；
  - `changes` 改用 `BufferOverflow.DROP_OLDEST`；
  - **新增修复**：`download(restart = false)` 先检查 `isCoordinatorActive(galleryId)` 短路返回成功，避免双击重复探测、清 Coil 缓存与重复弹 `Started` 通知；
  - **新增修复**：`deleteAll()` 同时合并磁盘目录 ID 与 WorkManager 活跃 ID（确保未建目录的 `ENQUEUED` 任务也能取消），并调用 `ReadingProgressStore.forgetAll()` 单事务批量清理；`cancel()` / `deleteAll()` 记录 `deleteGallery()` 失败日志；移除冗余同包 import `ImageUrlBuilderProvider`；
  - **新增优化**：`snapshotOnDisk()` 对已完成画廊信任 `.meta.json` 的 `downloadedPages` 与 `totalBytes`，仅通过 `firstPageFileByName()` 选封面，跳过逐页 `stat()`。
  - 注：`cancelAndAwait()` 仍仅等待 WorkManager 写入取消指令（受 Worker 自身 `isStopped`/`Cancelled` 守卫约束）。
- [x] **C10（P2，边界/并发）`DownloadMetaStore.kt` & `DownloadMeta.kt`**：
  - `DownloadMeta.kt` 修正 `"Room row"` 注释为 `"database row"`（JSON 字段名保持不变）；
  - `write()` 增加按 `galleryId` 的 `Mutex` 串行保护、`flush() + fd.sync()` 及 `CancellationException` 透传；
  - `replaceFileWithBackup()` 补 `parentFile` 守卫及 `bak.delete()` 失败日志；
  - `read()` / `readNow()` 统一走 `readFromDisk()`：主文件缺失但 `.bak` 存在时自动尝试恢复并解码；`readNow()` 失败补 `Log.w`。
- [x] **C11（P2，安全/边界）`UpdateRepositoryImpl.kt`、`UpdatePackageStore.kt`、`UpdateInfo.kt`、`release-manifest.yml`**：
  - `validateDownloadUrl()` 收紧为 HTTPS + GitHub 域名白名单（`github.com`、`objects.githubusercontent.com`、`release-assets.githubusercontent.com`），`LOCAL_TEST_HOSTS` 仅限 `BuildConfig.DEBUG`；
  - `UpdateManifestDto` / `GitHubAssetDto` / `UpdateInfo` / `release-manifest.yml` 支持可选 `sha256`（源自 GitHub asset `digest`），下载流式计算并校验 SHA-256；
  - `isUnexpectedApkContentType()` 拒绝 `text/*`、`application/json`、`application/xml` 及 `+json`/`+xml`；
  - `downloadAndInstall()` 增加 `downloadMutex.tryLock()` 单飞守卫；长度校验改为 `copied != contentLength`；`packageStore.contentUriFor(apk)` 移出 `Dispatchers.Main`；`mapGitHubHttpError()` 忽略 `reset <= 0L`；`Locale.ROOT` 规范化；
  - `UpdatePackageStore.ensureDirectory()` 检查 `mkdirs()` 与 `isDirectory` 失败抛 `IOException`；缓存 `UNSAFE_VERSION_CHARS` 正则。
- [x] **C12（P2，边界/并发/性能）`TokenBucket.kt` & `ServerReachability.kt`**：
  - `TokenBucket` 新增 `require(permitsPerSecond > 0)`，缓存 `intervalNanos`，以 `initialized` + `(nextFreeAtNanos - now) > 0L` 安全处理 `System.nanoTime()` 负值与回绕；
  - `ServerReachability` 修正过时 KDoc；`probeClient` 独立设置 `PROBE_READ_TIMEOUT_SECONDS = 5L`、`PROBE_CALL_TIMEOUT_SECONDS = 8L`；新增 5s `AtomicReference<CachedProbe?>` TTL 缓存消除 `download()` 与 `MangaDownloadWorker.doWork()` 的连续重复探测。
- [x] **C13（P3，边界/性能/加固）`TokenProvider.kt`、`ConfigRepositoryImpl.kt`、`GalleryRepositoryImpl.kt`、`ImageSearchRepositoryImpl.kt`**：
  - `TokenProvider` 为 `tokenStore.tokens` 收集链补 `.catch` + 日志，防止意外异常静默杀死收集器；
  - `ConfigRepositoryImpl` 仅在配置有效且 `_cdnConfig.value != domain` 时调用 `imageUrlBuilderProvider.invalidate()`；
  - `GalleryRepositoryImpl` `detailCache` 改用 `System.nanoTime()`，增加按 `galleryId` 的 `invalidationVersions` 防止并发慢响应在 `setFavorite()` 失效后回填旧值，并删除孤立 `// endregion`；
  - `ImageSearchRepositoryImpl`：先比较 `score <= existing.similarity` 再分配 `Gallery`/`ImageSearchMatch` 与格式化文本；缓存 `IMAGE_JPEG_MEDIA_TYPE`/`TEXT_PLAIN_MEDIA_TYPE`；`sourceKey` 先 `trim()`、`galleryId > 0L`、`pageCount.coerceAtLeast(0)`；`parseLanguage()` 兼容 `"Textless narrative"` 并排除 `Language.TRANSLATED`；`asMessage()` 支持 `detail`/`message`/`error`；`awaitResult()` 允许最多 2 次瞬态可重试错误。
- **已通过**：`DownloadEvents.kt`、`ImageUrlBuilderProvider.kt`。

#### 批 4：`data/preferences/` + `data/session/` + `MainActivity.kt` + `di/`（8 个 `.kt`）
- [x] **C14（P2，崩溃/乱序风险）`FeedFilterPreferences.kt`**：`saveInBackground()` 改用 `Channel<FeedFilter>(Channel.CONFLATED)` 单通道串行落盘（按序收敛为最新筛选条件），捕获异常并打日志（透传 `CancellationException`）；`filter` Flow 补 `.distinctUntilChanged()`。
- [x] **C15（P3，边界/性能）`ReaderPreferences.kt`、`LanguagePreferences.kt`、`ThemePreferences.kt`**：三个 Flow 均已补 `.distinctUntilChanged()`；`ReaderPreferences` 读取端补 `.coerceIn(MIN_PREFETCH, MAX_PREFETCH)`；`ThemePreferences` 中 `booleanPreferencesKey` 已改为 import。
- [x] **C16（P3，边界/性能）`MainActivity.kt`**：
  - `onPause()` 已补 `isDynamicIdleDropActive = false`、`idleRevertDelayMs = -1L`；`notifyUserInteraction()` 已补 `Lifecycle.State.RESUMED` 守卫；
  - `onStart()` `registerDisplayListener()` 改为传 `null`（直接使用主线程 Looper，消除每次新建 `Handler`）；
  - 新增 `lastAppliedModeId` 本地缓存（`onResume()` 重置为 `UNKNOWN_MODE_ID`），消除高频 `ACTION_MOVE` 每帧读取 `window.attributes` 的开销。
  - 既有 lint：`setLocale` (`AppBundleLocaleChanges`)；`AndroidManifest.xml` 未声明 `android:configChanges`。
- [x] **C17（P3，加固/设计）`StartupModule.kt`**：
  - `AppStartup.initialize()` 已加 `AtomicBoolean` 幂等保护；`restoreSession()` / `refreshUser()` 协程已包 `try/catch`（透传 `CancellationException` 并打日志）；
  - 按确认保留双注入（`AuthRepository` + `AuthRepositoryImpl`）与 `NET_CAPABILITY_VALIDATED`（防 Captive Portal 假联网）。
- **已通过**：`SessionEvents.kt`、`RepositoryModule.kt`、`AndroidManifest.xml`、`res/xml/update_file_paths.xml`。

#### 模块 4：Domain 层（2026-12-22 逐行审计并修复，共 21 个 `.kt`）
- [x] **D1（P1，逻辑/越界 Bug）`SuggestionQuery.kt`**：`termStart()` 复刻引号感知（修复 `tag:"big bre"` 被替换为 `tag:"big tag:"big breasts"`、`-tag:"big bre"` 丢失负号及 `applyKeyword("title:\"foo bar\"")` 截断）；`apply()` 补 `caret.coerceIn(0, text.length)`；抽出零分配 `isInsideQuotes()`；复用 `TagKind.fromApi(field)`。（`resolve()` 引号内丢弃命名空间保持刻意设计。）
- [x] **D2（P1，越界 Bug）`SearchQueryParser.kt`**：`completionsFor()` 边界检查改为 `caret !in 0..input.length`（修复负 `caret` 越界），空白判定支持非空格空白字符；`classifyNumeric()` / `classifyDate()` 对超出 `Long.MAX_VALUE` 的数字报告非法而非静默归 `0L`。
- [x] **D5（P2，Locale 安全）`SearchQueryParser.kt`、`QueryComposer.kt`、`SuggestionQuery.kt`、`FeedFilter.kt`、`Language.kt`**：统一指定 `Locale.ROOT`，规避土耳其语等区域下 `title`/`IL` 大小写映射异常。
- [x] **D6（P2，边界）`Gallery.kt`、`DownloadedGallery.kt`**：`heightToWidthRatio` 补 `height > 0` 判断；`DownloadProgress.fraction` 补 `.coerceIn(0f, 1f)`。
- [x] **D7（P2，边界）`FeedFilter.kt`、`QueryComposer.kt`**：对空白 `languageValue` 做 `trim().takeIf { it.isNotEmpty() }` 过滤，防止拼接无效 `"language:"`。
- [x] **D8–D9（P3，性能/小边界/KDoc）**：`MainActivity.kt` 已补 `lastAppliedModeId`（归并至 C16）；`UpdateInfo.kt` `Semver.parse()` 显式过滤负组件；`AuthRepository.kt`、`DownloadRepository.kt`、`GalleryRepository.kt` KDoc 已修正。
- **已通过**：`AuthState.kt`、`Comment.kt`、`ImageSearchResult.kt`、`User.kt`、`Tag.kt`（`equals(ignoreCase = true)` 为 Locale 无关）、`ConfigRepository.kt`、`ImageSearchRepository.kt`、`UpdateRepository.kt`、`QueryTerms.kt`、`TagQuery.kt`。

### 已核实的刻意权衡（暂不修改）

- [ ] **N1 `NhentaiApplication.resolveDiskCacheMaxBytes()` 传 `existingCacheBytes = 0L`**：注释已说明为避免冷启动遍历目录；但在设备可用空间极低且已有较大缓存时，可能将上限临时压回 `128 MiB` 触发缩容。后续如需与设置页完全一致，可在 `StoragePreferences` 一并快照 `existingCacheBytes`。
- [ ] **N2 `NetworkModule.provideOkHttpClient()` 内 `runBlocking` 调用 `refreshTokens()`**：OkHttp 拦截器在后台线程运行，已注明原因；仅需关注极端取消时等待 `refreshMutex` 的行为。
- [ ] **N3 `AuthTokenStore` 明文 DataStore**：文件注释已明确记录为未引入 Android Keystore 的已知权衡，且依赖 `backup_rules.xml` / `data_extraction_rules.xml` 排除。
- [ ] **N4 `ReadingProgressStore.recordInBackground()` 独立 `SupervisorJob` 作用域**：用于跨越 `ViewModel.onCleared()`，注释与测试已覆盖。
- [ ] **N5 `AuthRepositoryImpl.authenticate()` 中空的 `if (error is ApiException.BadRequest)` 分支**（第 206–210 行）：无行为缺陷，可随手整理进 KDoc。

---

## 二、原定优先级批次（已完成）

- **第一批（9/9 已完成）**：**A1**、**A2**、**A4**、**A3**、**A5 + A14**、**A6**、**A8**、**A9**、**A10 + A15**。
- **第二批（4/4 已完成，基线总计 15/15）**：**A7**、**A11**、**A12**、**A13**。
- **2026-12-19 后续加固与收口（5/5 已完成）**：**B1–B4**（已提交于 `73108ea`）、**B5**（工作区已干净 / 请结合 git log 核对提交状态）。
- **2026-12-20 全量逐行审计批 1–4 & 2026-12-22 修复（模块 1–4 全部已完成）**：覆盖 `data/remote/`、`data/remote/interceptor/`、`data/remote/dto/`、`data/mapper/`、`data/download/`、`data/local/`、`data/repository/`、`data/preferences/`、`data/session/`、`MainActivity.kt`、`di/RepositoryModule.kt`、`di/StartupModule.kt`、`domain/model/`、`domain/repository/`、`domain/search/`。**C1–C17** 与 **D1–D9** 均已修复并单测通过。

---

## 三、还未查的模块清单（待按顺序审计）

> 注：原模块 1–2（Data 层）、模块 3（应用入口与 DI）及模块 4（Domain 层）均已完成审计与修复，详见上方 **C1–C17** 及 **D1–D9**。

### 5. UI 基础框架、导航、主题与通用组件（除 `Theme.kt` 外全部未查）
- 根层：`ui/NhentaiApp.kt`、`ui/DownloadEventHolder.kt`、`ui/DownloadEventHost.kt`、`ui/SessionEventHost.kt`
- `ui/common/`：`DisplayRefreshRate.kt`、`FormatBytes.kt`、`Labels.kt`、`LanguageViewModel.kt`、`LocalAppLanguage.kt`、`UserActivity.kt`
- `ui/component/`（15 个）：`ErrorViews.kt`、`FloatingPill.kt`、`GalleryGridDefaults.kt`、`GalleryGridSkeleton.kt`、`HeartSearchIcon.kt`、`ImageSearchDialog.kt`、`LocalBannerQueue.kt`、`PageBar.kt`、`PullToRefresh.kt`、`QueryTermsRow.kt`、`RoundActionButton.kt`、`SearchQueryDialog.kt`、`Skeleton.kt`、`TopBannerHost.kt`、`TurnstileCaptcha.kt`
- `ui/navigation/`：`BottomBar.kt`、`ChromeVisibility.kt`、`Destinations.kt`、`Transitions.kt`、`shared/HeroCover.kt`、`shared/ReaderRevealTransition.kt`、`shared/SharedGalleryTransition.kt`、`shared/ThumbnailSize.kt`
- `ui/theme/`：`AccentPalette.kt`、`Color.kt`、`LocalizedResources.kt`、`ThemeViewModel.kt`、`Type.kt`（`Theme.kt` 已于 2026-12-19 完整通读并收口）

### 6. UI Feature 页面与 ViewModel（除 `ImageSearchViewModel.kt` 外全部未全量审计）
- `ui/feature/home/`（6 个）：`FeedFilterSheet.kt`、`GalleryCard.kt`、`HomeChrome.kt`、`HomeScreen.kt`、`HomeUiState.kt`、`HomeViewModel.kt`
- `ui/feature/detail/`（4 个）：`DetailScreen.kt`、`DetailUiState.kt`、`DetailViewModel.kt`、`components/TagChip.kt`
- `ui/feature/reader/`（4 个）：`PagePrefetcher.kt`、`ReaderScreen.kt`（局部已改 B5，待全量逐行审计）、`ReaderUiState.kt`、`ReaderViewModel.kt`
- `ui/feature/search/`（6 个）：`SearchField.kt`、`SearchScreen.kt`、`SearchSuggestionsPanel.kt`、`SearchSuggestionsViewModel.kt`、`SearchUiState.kt`、`SearchViewModel.kt`
- `ui/feature/favorites/`（3 个）：`FavoritesScreen.kt`、`FavoritesUiState.kt`、`FavoritesViewModel.kt`
- `ui/feature/downloads/`（2 个）：`DownloadsScreen.kt`、`DownloadsViewModel.kt`
- `ui/feature/imagesearch/`（2 个）：`ImageSearchScreen.kt`、`ImageSearchUiState.kt`
- `ui/feature/settings/`（22 个）：
  - 根层：`SettingsAccountRoutes.kt`、`SettingsAuthRoutes.kt`、`SettingsCommon.kt`、`SettingsLandingScreen.kt`、`SettingsSectionScreen.kt`（局部已改 B3）、`StorageViewModel.kt`、`UpdateErrorText.kt`（局部已改 B3）、`UpdateViewModel.kt`（局部已改 B3）
  - `account/`：`AccountErrorText.kt`、`AccountViewModel.kt`、`ApiKeysScreen.kt`、`AuthScreens.kt`、`AuthUiState.kt`、`Avatar.kt`、`SessionsScreen.kt`
  - `components/`：`SettingsComponents.kt`、`SettingsDetailScaffold.kt`
  - `sections/`：`AboutSettingsSection.kt`（局部已改 B3）、`AccountSettingsSection.kt`、`ColorPicker.kt`、`PersonalizationSettingsSection.kt`、`StorageSettingsSection.kt`

### 7. 资源、Manifest、Debug 变体、构建脚本与 CI
- `app/src/main/AndroidManifest.xml`、`app/src/main/res/`（字符串、主题、备份/网络规则等）
- `app/src/debug/`（`AndroidManifest.xml`、`java/`、`res/`）
- `app/proguard-rules.pro`、`build.gradle.kts`、`settings.gradle.kts`、`.github/workflows/`（`release-manifest.yml` 局部已改 B4）

### 8. 单元测试质量与覆盖缺口（`app/src/test/`）
- **2026-12-18 已补充/更新**：`AuthTokenStoreTest.kt`（A6，2 项）、`RetryBackoffInterceptorTest.kt`（A1 + 并发竞态回归，15 项）、`MangaDownloadWorkerRetryTest.kt`（A3/A13，12 项）、`MangaDownloadWorkerUnreachableRaceTest.kt`（A4，3 项）、`RateLimitInterceptorTest.kt`（A7，7 项）、`PowSolverTest.kt`（A11，15 项）、`ImageSearchViewModelTest.kt`（A12，9 项）、`DownloadPathsTest.kt`（A5/A14，现 4 项）、`ReadingProgressClearEntriesTest.kt`（A9，1 项）、`StorageQuotaCheckTest.kt`（A8，2 项）、`StoragePreferencesSnapshotTest.kt`（A10，8 项）、`AuthRepositoryImplTest.kt`（A2/A6，4 项）。
- **2026-12-19 新增/更新**：`ApiCallTest.kt`（B1，4 项）、`DownloadMetaStoreTest.kt`（B2，6 项）、`DownloadPathsTest.kt`（B2，4 项，+1）、`UpdateRepositoryImplTest.kt`（B3，22 项）、`UpdateViewModelTest.kt`（B3，5 项）、`ReadingProgressStoreCancellationTest.kt`（B4，6 项）、`StatusBarAppearanceTest.kt`（B5，3 项，工作区未提交）。
- **当前总览**：**48 个套件、359 项测试全部通过**（`failures=0`、`errors=0`、`skipped=0`）。其余未列出的历史测试文件尚未逐一审计。
