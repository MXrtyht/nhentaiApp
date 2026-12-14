# NhentaiClient 🍧

[English](README.en.md) · **中文**

> [!WARNING]
> **非官方软件。** 本项目与 [nhentai](https://nhentai.net) 无任何关联，亦未获其授权。
> 纯属个人兴趣之作，仅供学习与个人使用，欢迎再创作 ✨

一个基于 Jetpack Compose 构建的 [nhentai](https://nhentai.net) v2 REST API 客户端，专注于浏览、收藏与离线下载。

---

## 功能特性 🎈

- **首页信息流**：显式分页（底栏与分页条联动），支持语言、页数、上传时间（`3 天` / `3 个月` / `6 个月`）与排序四项持久化筛选（提交后在独立仓储作用域后台落盘，避免立即离开页面时取消写入）。
- **搜索**：内置语法高亮与本地校验，仅在提交时发起请求；支持防抖标签前缀联想（300 ms 防抖 + 32 条缓存）、可删减查询胶囊（删除胶囊时与激活筛选条件原子重组，避免瞬态丢失面板过滤），以及可选的首页筛选继承（手打同名字段自动覆盖面板整组）。
- **详情页**：分组标签、页面缩略图预览、相关作品、列表与详情之间的共享封面转场（含分页栏遮挡裁剪；从列表点入时在详情页生命周期内保留卡片同源缩略图以复用 Coil 内存缓存避免二次解码闪烁，从下载页或冷启动/深链进入时优先加载本地首图）、点击标题切换日/英标题、长按复制标题，以及长按进入多标签组合搜索。
- **阅读器**：连续纵向滚动、围绕手势中心双指缩放、单页加载失败点击重试、0–3 页增量滑窗磁盘预取（150 ms 滚动停稳后触发，保留窗口内重叠在途请求、省电模式暂停、计费网络上限 1 页）、离线阅读并发解析图片头宽高比（`Semaphore(8)`）、单通道 `ColorMatrix` 暗角护眼、关闭时自动保存阅读进度（100 条 LRU，前 3 页不误记），以及点击切换沉浸模式。
- **离线下载**：按作品粒度后台任务逐页下载，全局限流防 429，支持断点续传、可选低电量自动暂停下载与纯离线浏览。
- **账号功能**：支持登录、收藏夹（含爱心中空放大镜搜索与胶囊过滤）、设备会话管理与 API Key 管理（子路由独立收集操作提示横幅）。
- **设置与更新**：二级分区导航（外观与主题、显示与语言、阅读与浏览；空间配额、下载策略、数据清理），支持明暗模式、主题色与纯黑 OLED 中性暗色、可变/固定刷新率挡位与静止自动降频（屏幕或分辨率变更时动态更新可用刷新率列表，阅读器静止看图缩短回落延迟并支持降频）、存储上限与图片缓存动态配额/受限来源展示、低电量暂停下载、缓存清理、中英界面语言即时切换，以及手动检查 GitHub Release 更新与包安装。
- **统一通知与加载态**：全局顶部胶囊横幅（`TopBannerHost`）统一播报各页面与下载状态；网格与详情页采用延迟 200 ms 出现的无流光骨架占位。

底栏顺序：首页 → 收藏 → 下载 → 设置。

---

## 环境要求 📦

- Android Studio（AGP 9.x），JDK 17
- Android SDK 37 / `minSdk` 26（Android 8.0+）

---

## 配置 🔧

敏感与本机配置均放在 `local.properties`（已被 `.gitignore` 忽略）：

```properties
sdk.dir=/path/to/Android/Sdk
NHENTAI_BASE_URL=https://nhentai.net/
```

- **不内置 API Key**：包内不打入硬编码 Key，登录功能使用用户自己的 Token，其余功能匿名访问。
- **Release 签名**：在 `local.properties` 中配置以下四项即可生成签名包；缺失时 `assembleRelease` 仍可编译出未签名 APK：
  ```properties
  RELEASE_STORE_FILE=release.keystore
  RELEASE_STORE_PASSWORD=...
  RELEASE_KEY_ALIAS=...
  RELEASE_KEY_PASSWORD=...
  ```
- **备份排除**：`backup_rules.xml`（API 26–30）与 `data_extraction_rules.xml`（API 31+）仅排除 `files/datastore/auth_tokens.preferences_pb`，保留其它设置与阅读进度可备份，由 `BackupRulesTest` 双向校验。

---

## 构建与测试 🛠️

```bash
./gradlew assembleDebug          # 编译 Debug 包
./gradlew assembleRelease        # 编译 Release 包（开启 R8 压缩与资源裁剪）
./gradlew testDebugUnitTest      # 运行单元测试（只改 XML 资源后请加 --rerun-tasks）
```

Release 构建默认开启 `isMinifyEnabled = true` 与 `isShrinkResources = true`（APK 约 2.3 MB，未压缩约 23.9 MB），`proguard-rules.pro` 保留 Retrofit、kotlinx.serialization、WorkManager 及 Turnstile `@JavascriptInterface` 所需的反射入口。

---

## 架构与关键设计 🏗️

```
data/       Retrofit 接口、DTO、拦截器、仓储实现、本地存储、WorkManager 下载引擎
domain/     纯 Kotlin 领域模型与仓储接口
ui/         Compose 页面与状态管理（按功能分包）
di/         Hilt 依赖注入模块
```

单 Activity + Jetpack Compose + `ViewModel`/`StateFlow` + Hilt + Coil 3 + Retrofit + kotlinx.serialization + WorkManager + Preferences DataStore（不使用 SQLite/Room）。

- **网络客户端分层**：共享 `@Named("baseHttp")` 底层连接池（`ConnectionPool(5, 75s)`）与系统代理配置；API 客户端附加认证、Token 刷新、分端点限流与退避重试；`@Named("mediaHttp")`（图片 CDN 与 GitHub 更新）共享连接池与重试策略；页面下载客户端直接基于 `@Named("baseHttp")` 派生（仅附带 `User-Agent`），避免泄露凭证、污染 API 限流计数或与下载器重试叠加。
- **退避与限流策略**：`RetryBackoffInterceptor` 对 `429` 遵守 `Retry-After`、对 `5xx`/IO 异常做抖动指数退避，并通过 OkHttp `EventListener.canceled` 绑定每请求 `CountDownLatch`，在请求取消时即时唤醒退出；`RateLimitInterceptor` 对超出 8 秒等待上限的已耗尽额度直接放行交由服务端裁决，避免在弱代理下卡死 UI。
- **信息流路由**：`/api/v2/galleries` 会忽略 `sort` 与查询词，因此仅完全无筛选且默认排序时走列表端点，其余筛选条件（包括仅选排序）统一路由至 `/api/v2/search`；`/galleries` 每页 60 条，`/search` 固定每页 25 条。
- **下载引擎**：每个画廊对应一个 `MangaDownloadWorker`，进程内全局共享 `Semaphore(2)` 与 `TokenBucket(2 req/s)` 防止并发多开击穿代理或触发 CDN `429`；自动对页码列表去重并拦截零页异常元数据；手动重启/恢复卡住任务时使用 `ExistingWorkPolicy.REPLACE` 原子替换旧任务并复用磁盘已有分片；页面请求不叠加 `RetryBackoffInterceptor`，由 `fetchWithRetry` 独占 3 次重试预算并在重试间隙响应取消；支持配置低电量暂停（`setRequiresBatteryNotLow`），且仅在界面存在活跃观察者时上报进度，降低后台 IPC 开销；下载前及异常时通过 `ServerReachability`（5s 连接超时）快速识别死代理，连续 5 页失败即熔断保存半成品元数据并停止；临时文件写为 `.part` 后原子重命名。
- **存储预算、冷启动与内存边界**：`StoragePreferences` 维护基于 `SharedPreferences` 的非阻塞冷启动快照（同步缓存存储上限与已下载体积），使 `NhentaiApplication` 在构建 Coil `DiskCache` 时无需主线程阻塞读取 DataStore 或遍历下载目录；`DiskCacheBudgetResolver` 统一计算缓存上限并同步至存储设置页（按用户存储档位扣除已下载体积、保底 `128 MiB`、不限制模式封顶 `6 GiB`，并受设备分区总容量 `3%` 与当前可用空间 `25%` 约束），让 LRU 平滑淘汰而非冷启动全量清空；`AppStartup` 启动即在 `Dispatchers.IO` 后台预热 `SingletonImageLoader`（提前打开 `DiskCache` 日志避免首帧主线程磁盘 I/O）、仅在具备 `NET_CAPABILITY_VALIDATED` 网络时刷新用户状态，并将存储配额巡检延后 3.5 秒执行；阅读器按屏幕宽度与 `min(2× 屏高, 4096 px)` 限制超长条漫解码尺寸，离线阅读通过 `Semaphore(8)` 并发执行 `inJustDecodeBounds` 读取图片头比例，暗角模式直接通过 `ColorMatrix` 单通道绘制以消除全屏过绘。
- **底栏像素级联动与逐帧轮廓失效**：`ChromeVisibility` 通过 `nestedScrollConnection` 直接消费网格精确像素滚动增量（替代基于索引估算的跳跃判定），并在拖曳/惯性结束后通过 `settle` 自动吸附，避免控制栏半截悬停；共享封面缩放（`InterpolatedRoundedShape`）与阅读器圆形展开（`CircularRevealShape`）均以按帧 `progress` 参数化的 `data class` 实现 `Shape`，确保 `ReusableGraphicsLayerScope` 每帧都能识别值变化并重新生成裁剪轮廓。
- **应用内本地化**：通过同时覆盖 `LocalConfiguration` 与 `LocalResources`（保留承载 `Activity` 的 `LocalContext` 以兼容 `hiltViewModel()`）实现中英实时切换；画廊标题、标签与评论等 API 原文永不翻译。
- **刷新率策略与用户活动追踪**：`DisplayRefreshRate` 统一解析 `SystemDefault`、`Variable`、`Fixed` 策略及静止回落延迟（常规 `400 ms`，阅读器静止看图缩短至 `180 ms` 并在高于面板最低刷新率时自动降频，同时在阅读器内锁定面板最低固定挡位如 `60 Hz` 防止系统触控提频）；`MainActivity` 同时监听 `DisplayListener`、`onConfigurationChanged` 与触控取消事件以适配折叠屏/分辨率切换；`UserActivity` 提供 `Modifier.trackUserActivity()` 追踪指针与嵌套滚动增量（覆盖 `Dialog`/`Popup` 等独立窗口）及引用计数的 `ReaderRefreshRateScope`，避免多路由过渡期间过早释放阅读器刷新率作用域。
- **应用内更新**：通过独立 Retrofit 请求 GitHub Releases 并以语义化版本比对 `tag_name` 与 `BuildConfig.VERSION_NAME`；检查前先校验 `canRequestPackageInstalls()`，安装包通过 `FileProvider` 拉起系统安装器并在下次启动时清理。

---

## 许可 📄

与 nhentai 官方无关，仅供个人学习与使用，详情见文首声明。
