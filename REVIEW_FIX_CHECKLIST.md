# 代码审查问题修复清单

> 日期：2026-12-16  
> 来源：全项目性能 / 过时代码 / 过时注释 / Android Lint 审查  
> 说明：先逐项修复，再统一跑单元测试、lint 与 Debug 构建验证。

## 验证命令

```powershell
.\gradlew.bat :app:testDebugUnitTest --console=plain
.\gradlew.bat :app:lintDebug --console=plain
.\gradlew.bat :app:assembleDebug --console=plain
```

## P1：重复 I/O 与资源扫描

- [x] **R1 详情页重复遍历下载目录**
  - 位置：[DetailViewModel.kt](app/src/main/java/com/example/nhentai/ui/feature/detail/DetailViewModel.kt)
  - 现状：离线路径会反复调用 `existingPages()` / `coverFile()`，并在 `toDetail()` 内再次列举；在线路径还会重复调用 `loadLocalCoverIfPresent()`。
  - 计划：离线路径只列举一次 `existingPages()`，从同一个 map 派生封面、页文件与 `GalleryDetail.pages`；在线路径去掉重复的封面检查。
- [x] **R2 `StorageQuota.check()` 清理缓存后重复全量扫描**
  - 位置：[StorageQuota.kt](app/src/main/java/com/example/nhentai/data/storage/StorageQuota.kt)
  - 现状：清理图片缓存后再次调用 `measure()`，于是下载目录被重新遍历。
  - 计划：清缓存后复用 `before.downloadsBytes`，只重新读取 Coil 缓存大小。
- [x] **R3 `progressFor()` 每 500ms 重复解析 `.meta.json`**
  - 位置：[DownloadRepositoryImpl.kt](app/src/main/java/com/example/nhentai/data/repository/DownloadRepositoryImpl.kt)
  - 现状：`activeDownloads()` 每 500ms 轮询一次，每次都对每个下载中的 gallery 调用 `metaStore.readNow()`。
  - 计划：仅在 `coordinator` 缺失或标题/缩略图缺失时才读取 meta。

## P2：并发与网络

- [x] **R4 `MangaDownloadWorker` 限速等待时占用并发槽**
  - 位置：[MangaDownloadWorker.kt](app/src/main/java/com/example/nhentai/data/download/MangaDownloadWorker.kt)
  - 现状：代码是 `permits.withPermit { rate.acquire(); ... }`，与注释“先 rate 再 request，避免占着槽位等待”相反。
  - 计划：把 `rate.acquire()` 移到 `permits.withPermit` 之前，并保持取消检查。
- [x] **R5 大图库按页无界创建协程**
  - 位置：[MangaDownloadWorker.kt](app/src/main/java/com/example/nhentai/data/download/MangaDownloadWorker.kt)、[ReaderViewModel.kt](app/src/main/java/com/example/nhentai/ui/feature/reader/ReaderViewModel.kt)
  - 现状：下载按页 `launch`、离线阅读按页 `async`，协程数量随页数线性增长。
  - 计划：改为固定数量的 worker + 队列/索引领取任务。
- [x] **R6 并发 401 重复刷新 Token**
  - 位置：[TokenRefreshInterceptor.kt](app/src/main/java/com/example/nhentai/data/remote/interceptor/TokenRefreshInterceptor.kt)、[AuthRepositoryImpl.kt](app/src/main/java/com/example/nhentai/data/repository/AuthRepositoryImpl.kt)、[NetworkModule.kt](app/src/main/java/com/example/nhentai/di/NetworkModule.kt)
  - 现状：多个并发 401 依次拿到锁后，后续请求即使发现 token 已经更换，仍会再调用一次 `/auth/refresh`。
  - 计划：把失败请求使用的 access token 传给刷新流程；如果当前存储的 access token 已不同，直接返回现有 token。
- [x] **R7 `MainActivity` 每个触摸 MOVE 重启 idle 定时器**
  - 位置：[MainActivity.kt](app/src/main/java/com/example/nhentai/MainActivity.kt)
  - 现状：`ACTION_MOVE` 高频调用 `notifyUserInteraction()`，每次都取消并重建 `idleRevertJob`。
  - 计划：改为记录最后交互时间，由一个循环协程按剩余时间延迟，不再每帧取消/重建。

## P3：微优化

- [x] **R8 以图搜本两处 `ImageRequest` 未 `remember`**
  - 位置：[ImageSearchDialog.kt](app/src/main/java/com/example/nhentai/ui/component/ImageSearchDialog.kt)、[ImageSearchScreen.kt](app/src/main/java/com/example/nhentai/ui/feature/imagesearch/ImageSearchScreen.kt)
  - 计划：用 `remember(context, source)` 缓存 `ImageRequest`。
- [x] **R9 `formatEpoch()` 每次调用新建 `SimpleDateFormat`**
  - 位置：[ApiKeysScreen.kt](app/src/main/java/com/example/nhentai/ui/feature/settings/account/ApiKeysScreen.kt)、[SessionsScreen.kt](app/src/main/java/com/example/nhentai/ui/feature/settings/account/SessionsScreen.kt)
  - 计划：复用已 `remember` 的格式化结果或改用时区安全的缓存格式化器。

## 过时代码清理

- [x] **R10 移除无生产调用的 Repository / Retrofit 接口**
  - 位置：[GalleryRepository.kt](app/src/main/java/com/example/nhentai/domain/repository/GalleryRepository.kt)、[GalleryRepositoryImpl.kt](app/src/main/java/com/example/nhentai/data/repository/GalleryRepositoryImpl.kt)、[NhentaiApi.kt](app/src/main/java/com/example/nhentai/data/remote/NhentaiApi.kt)
  - 计划：移除 `getPopularGalleries`、`getGalleriesByTag`、`getRelatedGalleries`、`getRandomGalleryId`、`resolveTags`、`getTagsByType`、`getDownloadUrl` 及对应 Retrofit 端点、孤立 DTO 和测试实现；同步清理 RateLimitRegistry 中的死规则。
- [x] **R11 移除 `DownloadPaths.hasPages()`**
  - 位置：[DownloadPaths.kt](app/src/main/java/com/example/nhentai/data/local/download/DownloadPaths.kt)
  - 计划：确认无调用后删除。

## 过时 / 错误注释

- [x] **R12 `DownloadRepositoryImpl.download()` 关于清缓存的注释**
  - 现状：注释称这里不会清缓存，实际 `storageQuota.check()` 会清图片缓存。
  - 计划：让注释与当前设计一致；若需改变行为另开任务。
- [x] **R13 `StoragePreferences` 配额覆盖范围注释**
  - 现状：注释声称包含 WorkManager 数据库，实际只统计下载 + 图片缓存。
  - 计划：删除不存在的 WorkManager 数据库描述。
- [x] **R14 `ReadingProgressStore` 注释中的“唯一查询”与旧引用**
  - 现状：注释称只有单 gallery 查询，实际存在 `all` Flow 与 `trackedCount`；还引用了已不存在的 `HomeViewModel.applyFilter` “fragile”写法。
  - 计划：同步注释，去掉失效交叉引用。
- [x] **R15 `SearchViewModel` 非法查询分支的注释与实现不一致**
  - 现状：注释称会丢弃旧结果，实际只取消请求；UI 在语法错误时隐藏结果，修正后旧结果会重新出现。
  - 计划：按现有 `isEditing` 设计修正注释，明确“隐藏但保留旧结果”。

## Android Lint / 兼容性

- [x] **R16 `windowLayoutInDisplayCutoutMode` 在 minSdk 26 的 values 中声明**
  - 位置：`app/src/main/res/values/themes.xml`、`app/src/main/res/values-night/themes.xml`
  - 计划：将属性移入 `values-v27` / `values-night-v27` 的主题定义。
- [x] **R17 `TurnstileCaptcha` JavascriptInterface lint 错误**
  - 位置：[TurnstileCaptcha.kt](app/src/main/java/com/example/nhentai/ui/component/TurnstileCaptcha.kt)
  - 计划：确认桥接方法带 `@JavascriptInterface` 后，消除 lint 误报（显式类型或定向抑制）。
- [x] **R18 平台 `android.media.ExifInterface`**
  - 位置：[ImageSearchViewModel.kt](app/src/main/java/com/example/nhentai/ui/feature/imagesearch/ImageSearchViewModel.kt)
  - 计划：改用 `androidx.exifinterface.media.ExifInterface` 并显式声明依赖。
- [x] **R19 阅读器使用 `Configuration.screenWidthDp/screenHeightDp` 计算解码尺寸**
  - 位置：[ReaderScreen.kt](app/src/main/java/com/example/nhentai/ui/feature/reader/ReaderScreen.kt)
  - 计划：改用 `LocalWindowInfo.current.containerSize` 的像素尺寸。
- [x] **R20 `ReaderViewModel.onCleared()` 调用空 super**
  - 位置：[ReaderViewModel.kt](app/src/main/java/com/example/nhentai/ui/feature/reader/ReaderViewModel.kt)
  - 计划：移除多余的 `super.onCleared()`。
- [x] **R21 `mutableStateOf(Int)` 装箱提示**
  - 位置：Home / Favorites / Downloads 的 `resetForPage` 与 `SearchQueryDialog.caret`
  - 计划：改用 `mutableIntStateOf`。
- [x] **R22 未使用资源与字符串格式警告**
  - 删除 `detail_title_copied`；为带字面 `%` 的 `cache_constraint_*` 字符串加 `formatted="false"`；处理 plurals / obsolete mipmap qualifier。
- [x] **R23 其他低风险 lint 清理**
  - 移除 Manifest 冗余 `android:label`；`Uri.parse` 改用 KTX `toUri()`；修 `Modifier` 参数顺序。
- [x] **R24 `local.properties` 路径转义 lint 错误**
  - 计划：修正本机 `sdk.dir` 的冒号转义，确认 Gradle 仍能定位 SDK。

## 暂不处理（有明确原因）

- [ ] **依赖版本升级提示**：`libs.versions.toml` 中 Kotlin/Hilt 版本因 metadata 兼容性刻意锁定，不按 lint 直接升级。
- [ ] **`AppBundleLocaleChanges`**：当前通过 GitHub APK 分发，不使用 Play AAB 语言拆分。
- [ ] **`UsableSpace`**：`StorageManager.getAllocatableBytes` 会引入系统清理其他应用缓存的行为，需单独评估语义。
- [ ] **编译器过时 API 批量迁移**：`hiltViewModel` 新包名、`PasswordVisualTransformation`、`LocalClipboardManager` 等涉及多个界面，单独排期。

## 验证结果

- `.\gradlew.bat :app:testDebugUnitTest --console=plain`：`BUILD SUCCESSFUL`，38 suites / 296 tests，0 failures。
- `.\gradlew.bat :app:lintDebug --console=plain`：`BUILD SUCCESSFUL`，0 errors / 11 warnings（剩余为版本升级提示、`AppBundleLocaleChanges`、`UsableSpace`）。
- `.\gradlew.bat :app:assembleDebug --console=plain`：`BUILD SUCCESSFUL`。
- 新增回归测试：
  - `DetailViewModelOfflineScanTest`：离线详情只列举一次目录，且不再调用 `isDownloaded()`。
  - `StorageQuotaCheckTest`：清图片缓存后不重新扫描下载目录，`readNow` 仅调用一次。
  - `TokenRefreshInterceptorTest`：401 时把失败请求的 access token 传给刷新回调。
