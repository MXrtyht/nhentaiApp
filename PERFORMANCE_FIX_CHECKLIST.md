# 性能优化审查与修复清单（按优先级排序）

本文档整理了代码库性能审查中发现并已落地的 14 项高收益优化与交互稳定性修复，并按照**收益成本比（ROI）**、**并发阻塞风险**以及**用户直观体验敏感度**划分为四个执行梯队。

---

## 现状亮点（已充分优化的核心架构）

- **UI 与图形渲染**：`ReaderScreen` 使用 `graphicsLayer` 配合不触发重新布局的 `mutableFloatStateOf` / `mutableStateOf` lambda 实现缩放与平移；采用单通道 `ColorFilter.colorMatrix` 实现屏幕调暗（避免全屏过度绘制）；对 `LazyColumn` 进行了宽高比预尺寸计算。`GalleryCard` 将 `boundsInRoot()` 遍历推迟到点击时执行，而非滚动过程中运行。
- **网络层**：`NetworkModule` 在 API 与媒体客户端之间共享同一个 `ConnectionPool`（`@Named("baseHttp")` / `@Named("mediaHttp")`）；`RetryBackoffInterceptor` 在 `EventListener.canceled` 时使用单次调用级别的 `CountDownLatch` 唤醒机制，使已取消的请求能够立即退出退避等待。
- **存储与后台任务**：当 `DownloadEvents.hasActiveObservers` 为 `false` 时，`MangaDownloadWorker` 会抑制 WorkManager 的 SQLite `setProgress` 写入，并将进度写入频率限制为 500ms；`DownloadsViewModel` 使用 `SharingStarted.Lazily` 持有 `savedGalleries`，避免冗余目录遍历。

---

## 第一梯队：核心阻塞与资源浪费（最高优先级）

### - [x] 1. `MangaDownloadWorker` 中的双重重试叠加（网络与功耗）
- **优先级**：P0（最高 — 直接阻塞下载并发槽位与限流器）
- **涉及位置**：
  - `MangaDownloadWorker.kt`（`fetchWithRetry` + `downloadClient`）
  - `ServerReachability.kt`（`pageClient`）
- **根本原因**：`ServerReachability.pageClient` 派生自 `@Named("mediaHttp")`，而后者已包含 `RetryBackoffInterceptor`（`DEFAULT_MAX_ATTEMPTS = 3`，指数退避最高可达 30 秒）。在 `MangaDownloadWorker.fetchWithRetry` 内部，`download()` 又被包裹在第二层 `repeat(PAGE_ATTEMPTS)`（3 次尝试）循环中，且带有独立的 `delay()` 退避逻辑。
- **性能影响**：单页遇到一次瞬时 `502`/`503` 或 `429` 响应时，最多会发起 $3 \times 3 = 9$ 次 HTTP 请求，长时间占用信号量许可（`Semaphore(2)`）并阻塞 `TokenBucket` 限流槽位长达数分钟。
- **修复方案**：
  - **方案 A（推荐）**：从 `@Named("baseHttp")` 构建 `pageClient`（仅添加 `User-Agent` 拦截器，不包含 `RetryBackoffInterceptor`），由 `fetchWithRetry` 统一掌控 3 次重试预算并在重试间隙干净地响应 `isStopped`。
  - **方案 B**：移除外层的 `repeat(PAGE_ATTEMPTS)` 循环，将重试完全交由 `RetryBackoffInterceptor` 处理。

---

### - [x] 2. `ReaderViewModel` 进入时无限制顺序解码图片尺寸头
- **优先级**：P0（高 — 直接决定阅读器首帧渲染速度 TTFF）
- **涉及位置**：
  - `ReaderViewModel.kt`（`loadFromDisk`，第 163–175 行）
- **根本原因**：打开离线图库时，`loadFromDisk` 顺序遍历 `onDisk.toSortedMap()`，并在发射初始 UI 状态之前对磁盘上的每一页依次调用 `BitmapFactory.decodeFile(..., inJustDecodeBounds = true)`。
- **性能影响**：对于存储在外部存储（Android 11+ 上的 `getExternalFilesDir` / FUSE 文件系统）上包含 200–400 页的图库，300 多次顺序的 `open()` 与文件头读取在首帧渲染前就会消耗 150–400ms。
- **修复方案**：
  - 使用有界并发（例如在 `coroutineScope` 内使用 `Semaphore(8)`）并行化图片头解码；
  - 或优先围绕 `startIndex` 懒加载/分批读取尺寸，使初始视口立即渲染，其余页面的尺寸信息则在后台异步填充。

---

### - [x] 3. Coil 磁盘缓存按设备总存储比例设置且无上限（对应原审查项 #6）
- **优先级**：P0（高 — 导致缓存膨胀及冷启动全量清空抖动）
- **涉及位置**：
  - `DiskCacheBudget.kt`（`DiskCacheBudgetResolver`、`DiskCacheBudget`、`DiskCacheConstraintSource`）
  - `NhentaiApplication.kt`（`resolveDiskCacheMaxBytes`）
  - `StorageViewModel.kt` & `StorageSettingsSection.kt`（存储设置页实时上限与受限来源展示）
- **根本原因**：在 256 GB 或 512 GB 设备上，`maxSizePercent(0.02)` 会将 Coil 内部 LRU 日志上限配置为 5.12 GB – 10.24 GB，远超应用默认的 `StorageLimit`（2 GB）。由于 Coil 在达到自身的 5–10 GB 上限前不会触发淘汰，缓存会无限制增长，直到下次冷启动执行 `AppStartup` 检查（启动后 3,500ms）时一次性清空整个图片缓存（`loader.diskCache?.clear()`），引发所有缩略图冷缓存重载尖峰。
- **已落地实现**：
  - 抽离 `DiskCacheBudgetResolver` 作为启动初始化与存储设置页的唯一计算真源：按配置的 `StorageLimit` 档位（≤ 1 GiB 100%、≥ 2 GiB 50%、不限制模式默认 6 GiB 封顶）扣除已下载体积，保底 `128 MiB`，同时受设备数据分区总容量 `3%` 与当前可用空间 `25%` 约束；
  - 在「设置 → 存储」页面直接显示当前生效缓存上限、当前受限来源标签以及切换档位后的下次启动生效提示，并通过 `DiskCacheBudgetTest` 覆盖全部 6 种受限来源分支。

---

## 第二梯队：高频交互体验与 I/O 冗余（中高优先级）

### - [x] 4. `PagePrefetcher` 在每次 `settings` 流发射与 `currentIndex` 稳定时取消并重启预取（对应原审查项 #3）
- **优先级**：P1（中高 — 影响连续翻页流畅度并浪费流量）
- **涉及位置**：
  - `PagePrefetcher.kt`（`LaunchedEffect(pages, settings, ...)`）
  - `ReaderScreen.kt`
- **根本原因**：
  1. `LaunchedEffect` 键值绑定了整个 `settings`（完整 `ReaderSettings` 数据类）。切换 `dimEnabled` 或 `showSearchFilter` 时即便 `prefetchPageCount` 未变，也会重启 `LaunchedEffect` 并销毁在途预取请求。
  2. 在 `ReaderScreen.kt` 中，`PagePrefetcher` 接收 `currentIndex = state.currentIndex`。即便有 `debounce(150L)`，用户每翻过一页，`collectLatest` 都会释放（dispose）正在进行的 `inFlight` 任务——导致从第 `N` 页翻到第 `N+1` 页时，已下载 80% 的第 `N+2` 页被直接取消。
- **修复方案**：
  - 将 `LaunchedEffect` 的键改为 `settings.prefetchPageCount`，而非整个 `settings` 对象；
  - 使用 Map 追踪当前已入队的 URL/键值，使仍处于新窗口 `(settledIndex + 1)..(settledIndex + effectivePrefetchCount)` 内的页面保持在途下载状态，仅取消移出窗口的请求，避免从第 0 字节重新下载。

---

### - [x] 5. 存储与下载界面操作中的冗余全目录树文件系统遍历（对应原审查项 #4）
- **优先级**：P1（中高 — 图库数量较多时导致明显 I/O 抖动）
- **涉及位置**：
  - `DownloadMetaStore.kt`（`diskUsageSummaryBlocking`、`totalDownloadedBytesBlocking`、`totalDownloadedBytes`）
  - `DownloadRepositoryImpl.kt`（`snapshotOnDisk`、`diskUsageSummary`）
  - `StorageQuota.kt`（`measure`）
  - `StorageViewModel.kt`（`measure`）
- **根本原因**：
  - `StorageViewModel.measure()` 顺序执行四个独立的 `withContext(Dispatchers.IO)` 代码块（`totalBytes()`、`downloadedGalleriesCount()`、`trackedCount()`、`diskCache?.size`），其中 `totalBytes()` 和 `downloadedGalleriesCount()` 各自独立遍历一遍 `paths.root`；同时冷启动与下载前校验调用的 `StorageQuota.measure()` 仍直接执行 `walkTopDown()` 全树遍历，且未复用已完结画廊 `.meta.json` 中的 `totalBytes`。
  - `DownloadRepositoryImpl.snapshotOnDisk()` 先调用 `paths.existingPages(galleryId)` 构建 `Map<Int, File>`，随后调用 `paths.coverFile(galleryId)`（内部第二次调用 `existingPages(galleryId)`），而当 `meta == null` 时 `orphanedGallery` 又会调用 `paths.galleryBytes(galleryId)`（第三次遍历同一目录）。
- **已落地实现**：
  - 在 `snapshotOnDisk()` 内部复用已计算好的 `Map<Int, File>`，在每个图库的单次目录遍历中直接解析出 `coverFile` 和 `totalBytes`；
  - 将 `StorageViewModel.measure()` 的磁盘检查合并到单个 `withContext(Dispatchers.IO)` 代码块中，并将 `DownloadRepositoryImpl.diskUsageSummary()` 与 `StorageQuota.measure()` 统一收敛至 `DownloadPaths.diskUsageSummaryBlocking(metaStore)`：对已完结画廊（`completedAtEpochSeconds > 0 && totalBytes > 0`）直接累加 `meta.totalBytes + metaFile.length()`，跳过目录列举与逐页 `stat()` 系统调用，仅对未完成或孤立目录回退遍历。

---

## 第三梯队：Compose 运行时微优化（常规优先级）

### - [x] 6. `GalleryCard` 与 `HeroCover` 在每次重组时重建 `ImageRequest`（对应原审查项 #5）
- **优先级**：P2（常规 — 降低列表滚动时的对象分配与 GC 压力）
- **涉及位置**：
  - `GalleryCard.kt`（第 84 行，第 169–173 行）
  - `HeroCover.kt`（第 222–227 行）
- **根本原因**：在 `LazyVerticalGrid` 列表项（`GalleryCard`）中，`ImageRequest.Builder(LocalContext.current).data(...).size(MAX_THUMBNAIL_PX).crossfade(true).build()` 在组合阶段直接内联执行，未使用 `remember(coverFile, gallery.thumbnailUrl)` 缓存。`HeroCover` 在重组时同样会在动画帧中重复构造新的 `ImageRequest`。
- **性能影响**：每次滚动状态变化或角标更新都会为所有可见卡片分配新的 `ImageRequest` 对象，并重建其 `Parameters` / `Extras` 映射表。
- **修复方案**：
  - 在 `GalleryCard` 和 `HeroCover` 中均使用 `remember(context, source)` 包裹 `ImageRequest` 的构建逻辑。

---

### - [x] 7. 冷启动主线程 `DiskCache` 预算阻塞与 `SingletonImageLoader` 后台预热
- **优先级**：P1（中高 — 消除首帧渲染前的主线程同步磁盘/DataStore 阻塞）
- **涉及位置**：
  - `StoragePreferences.kt`（`cachedLimit`、`cachedDownloadedBytes`、`updateCachedDownloadedBytes`）
  - `NhentaiApplication.kt`（`resolveDiskCacheMaxBytes`）
  - `StartupModule.kt`（`AppStartup.initialize`）
  - `StorageQuota.kt`（`measure`）
- **根本原因**：若在冷启动首次创建 `SingletonImageLoader` 时同步阻塞读取 DataStore（`runBlocking`）并遍历下载目录计算已占用体积，同时在首帧绘制路径上首次打开 Coil `DiskCache` 日志，会直接增加首帧延迟（TTFF）。
- **已落地实现**：
  - `StoragePreferences` 维护基于 `SharedPreferences` 的非阻塞冷启动快照（保存存储档位与最近一次在 `StorageQuota.measure()` 中测得的已下载字节数）；
  - `NhentaiApplication.resolveDiskCacheMaxBytes` 直接读取非阻塞快照并传入 `existingCacheBytes = 0L`，使 `ImageLoader` 构建无需主线程等待 DataStore 或目录遍历；
  - `AppStartup.initialize()` 在应用启动时立即于 `Dispatchers.IO` 预热 `SingletonImageLoader.get(context)`，提前完成 `DiskCache` 日志初始化。

---

### - [x] 8. 底栏隐藏联动改用 `NestedScrollConnection` 精确像素滚动增量
- **优先级**：P2（常规 — 消除跨行滚动跳变与控制栏半遮挡悬停）
- **涉及位置**：
  - `ChromeVisibility.kt`（`nestedScrollConnection`、`onScroll`、`settle`）
  - `HomeScreen.kt`、`FavoritesScreen.kt`、`DownloadsScreen.kt`、`SearchScreen.kt`
- **根本原因**：早期基于 `LazyGridState` 首项索引与偏移估算滚动增量，跨越网格行边界时会发生突变；且拖曳/惯性结束后若缺少吸附收尾，底栏与浮动操作栏可能停留在半裁切状态。
- **已落地实现**：
  - 在各网格页面通过 `Modifier.nestedScroll(chrome.nestedScrollConnection)` 直接在 `onPostScroll` 中消费 `-consumed.y` 精确像素增量，移除旧阈值累加器；
  - 在 `LaunchedEffect(gridState)` 监听到滚动结束后调用 `chrome.settle(atTop = !gridState.canScrollBackward)`，确保控制栏干净吸附为完全显示或完全隐藏。

---

### - [x] 9. 共享封面与阅读器展开转场使用按帧参数化 `Shape` 触发轮廓失效
- **优先级**：P2（常规 — 修复合成层裁剪轮廓在动画帧间不更新的问题）
- **涉及位置**：
  - `HeroCover.kt`（`InterpolatedRoundedShape`）
  - `ReaderRevealTransition.kt`（`CircularRevealShape`）
- **根本原因**：在 `graphicsLayer` 中复用单一 `Shape` 实例或依赖闭包捕获变化进度时，Compose 的 `ReusableGraphicsLayerScope` 会因 `Shape` 值相等性检查通过而跳过 `Fields.Shape` 失效，导致圆角半径或圆形裁切半径在动画过程中停滞。
- **已落地实现**：
  - 将 `InterpolatedRoundedShape` 与 `CircularRevealShape` 均实现为携带当帧 `progress` 属性的不可变 `data class`，使每帧 `progress` 变化时 `equals` 返回 `false` 并稳定触发 `createOutline` 重算。

---

## 第四梯队：二次深度审查补充修复（第 10–13 项）

### - [x] 10. 详情页、阅读器、返回转场遮罩、收藏页与搜索框的 Compose 重组缓存与去重
- **优先级**：P2（常规 — 消除滚动与输入期间的重复对象分配与冗余系统调用）
- **涉及位置**：
  - `DetailScreen.kt`（`PageThumbnail`、`RelatedCard`、`TagSection`、`formatDate`）
  - `ReaderScreen.kt`（`ReaderPageContent`、`LaunchedEffect(listState)`）
  - `HeroCover.kt`（`SharedGalleryReturnOverlay`）
  - `FavoritesScreen.kt`（`LaunchedEffect` 本地化 `Resources`）
  - `SearchField.kt`（`searchTokenColours`、`SearchHighlightTransformation`）
- **已落地实现**：
  - 为 `PageThumbnail`、`RelatedCard`（同时补齐 `.size(MAX_THUMBNAIL_PX)` 解码上限）、`ReaderPageContent`（含屏幕解码像素尺寸计算）及 `SharedGalleryReturnOverlay` 补充 `remember` 缓存 `ImageRequest`；
  - 为 `TagSection` 分组排序与 `formatDate` 补充 `remember` 缓存，避免点选标签时重复排序；
  - 在 `ReaderScreen` 的 `snapshotFlow` 视口最大可见页计算后补充 `.distinctUntilChanged()`，消除同页滑动每帧回调 `onPageChanged`；
  - 在 `FavoritesScreen` 直接复用根节点已注入的 `LocalResources.current`，移除每次进入重组的 `createConfigurationContext` 分配；
  - 为 `SearchField` 的 `SearchTokenColours` 与 `SearchHighlightTransformation` 补充 `remember` 缓存。

### - [x] 11. `MangaDownloadWorker` 消除单画廊多次目录扫描，并将 `WorkManager.pruneWork()` 改为终端按天节流
- **优先级**：P1（中高 — 降低外部存储 `stat()` 开销与冷启动 SQLite 竞争）
- **涉及位置**：
  - `MangaDownloadWorker.kt`（`doWork`、`downloadAll`、`fetchWithRetry`、`writeMeta`、`pruneWorkIfDue`）
  - `StoragePreferences.kt`（`shouldPruneWork`）
  - `StartupModule.kt`（移除冷启动无条件 `pruneWork()`）
- **已落地实现**：
  - `MangaDownloadWorker` 仅在启动时遍历一次 `existingPages(galleryId)` 构建有效页码集合与初始已下载字节数，下载过程中通过 `AtomicLong` 累计新增写入字节数并直接传入 `writeMeta()`，彻底消除任务周期内多次 `existingPages` 与 `galleryBytes` 整目录遍历；
  - 将 `WorkManager.pruneWork()` 从 `AppStartup.initialize()` 移至 `MangaDownloadWorker` 终态收尾处，并通过 `StoragePreferences.shouldPruneWork()` 节流至每 24 小时最多执行一次。

### - [x] 12. `SearchViewModel`、`HomeViewModel` 与 `SearchScreen` 状态流发射收敛
- **优先级**：P2（常规 — 消除初始化与筛选切换时的多余中间状态帧）
- **涉及位置**：
  - `SearchViewModel.kt`（`init`）
  - `HomeViewModel.kt`（`applyFilter`）
  - `SearchScreen.kt`（`SearchContent` 光标联想副作用）
- **已落地实现**：
  - `SearchViewModel.init` 改为先一次性读取 `settings` 与 `inheritedFilter` 并合并单次 `_uiState.update`，再启动去重后的增量流监听；
  - `HomeViewModel.applyFilter` 将筛选条件与分页重置合并为单次 `_uiState.update`；
  - `SearchScreen` 将 `LaunchedEffect(fieldValue.text, caret)` 改为在 `LaunchedEffect(uiState.query, suggestions)` 内通过 `snapshotFlow { fieldValue.text to caret }.distinctUntilChanged()` 监听，避免仅点击移动光标时反复重建协程。

### - [x] 13. 过时类注释与 `README` 共享封面行为说明同步
- **优先级**：P3（文档一致性）
- **涉及位置**：
  - `ReaderScreen.kt`（`ReaderRoute` 类注释：同步为纵向 `LazyColumn` 与窗口解码上限）
  - `DetailViewModel.kt`（`DetailViewModel` 类注释：同步为单次 `include=comments,related,favorite` 请求）
  - `README.md` & `README.en.md`（补充详情页从列表点入时保留同源缩略图复用 Coil 内存缓存、从下载页或冷启动/深链进入时优先本地首图的行为说明）
  - `PERFORMANCE_FIX_CHECKLIST.md`（同步第 5 项实现细节与第 10–14 项修复记录）

### - [x] 14. 以图搜本（soutubot.moe 异步接口）图像预处理与结果映射
- **优先级**：P1（中高 — 降低上传流量与冗余内存分配，并避免标题反查耗尽 `/api/v2/search` 配额）
- **涉及位置**：
  - `ImageSearchViewModel.kt`（`readAndPrepareImageBytes`、`prepareForJpegUpload`、`persistPreparedImageCache`）
  - `ImageSearchRepositoryImpl.kt`（`searchByImage`、`awaitResult`、`loadResult`、`extractMatches`、`buildGallery`）
- **根本原因**：
  1. `readAndPrepareImageBytes` 对同一个 `content://` URI 重复打开 3 次 `InputStream`（测尺寸、读 EXIF、采样解码），`prepareForJpegUpload` 在无需旋转与缩放时仍分配全尺寸 `ARGB_8888` 位图拷贝，且 `1600 px @ Q88` 上传包体达 ~430 KB；同时 Photo Picker 临时 URI 在进程重建或切页返回后可能抛出 `SecurityException`。
  2. SauceNAO 的 nhentai 索引较旧，且只返回标题元数据，需要额外 `/api/v2/search` 标题反查，最坏情况下可连续发起 18 次请求耗尽限流预算；改用 soutubot.moe 后，其结果是异步任务（需轮询、结果可能内联或需按 `result_id` 二次取回），且混有多个图源。
- **已落地实现**：
  - 改为单次流式读取 URI 并在方向/尺寸/透明度均满足条件时直接压缩原 `Bitmap`，输出规格调整为 `1024 px @ Q82`（约 120 KB），同步写入 `cacheDir/image_search_cache`（最多保留 5 份）供权限过期重试兜底；
  - `ImageSearchRepositoryImpl` 生成 UUID 提交 `POST /api/search/jobs/{jobId}`（`image_processing_enabled=true`、`factor=1.2`、`metadata_mode=display`、`top_k=50`），每 1 秒轮询至完成（最多 60 次），兼容内联 `result` 与 `GET /api/results/{result_id}` 两种取回方式；仅保留 `source_key=nhentai`、相似度 `≥ 28%` 的结果，按 gallery ID 去重并按分数排序，直接映射标题、语言与页数，移除 SauceNAO API Key 配置与标题反查逻辑。
