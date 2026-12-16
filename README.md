<div align="center">

# NhentaiClient 🍧

基于 Jetpack Compose 构建的 [nhentai](https://nhentai.net) v2 REST API 非官方 Android 客户端，专注于流畅浏览、收藏管理与离线下载。

[English](README.en.md) · **中文**

</div>

> [!WARNING]
> **非官方软件。** 本项目与 [nhentai](https://nhentai.net) 无任何关联，亦未获其授权。纯属个人兴趣之作，仅供学习与个人使用，欢迎再创作 ✨

---

## ✨ 核心特性

- **首页与检索**
  - 显式分页浏览，支持语言、页数、上传时间（`3 天` / `3 个月` / `6 个月`）与排序四组持久化筛选。
  - 搜索支持语法高亮、本地校验、防抖标签联想（300 ms + 缓存）、可删减查询胶囊，以及可选的首页筛选继承。
- **详情与阅读器**
  - 列表与详情共享封面转场（复用列表缩略图内存缓存，离线/深链优先本地首图），支持点击切换日/英标题、长按复制与多标签组合搜索。
  - 纵向连续阅读器支持围绕手势中心双指缩放、单页重试、滑窗磁盘预取（省电模式暂停 / 计费网络限流）、`ColorMatrix` 单通道暗角护眼、阅读进度 LRU 自动保存及点击切换沉浸模式。
- **离线下载与配额管理**
  - 按作品粒度后台逐页下载，全局限流防 `429`，支持断点续传、低电量自动暂停与纯离线浏览。
  - 基于非阻塞快照的冷启动存储预算管理，支持存储上限设置、动态图片缓存配额/受限来源展示与一键清理。
- **账号与个性化设置**
  - 支持登录、注册、收藏夹检索、设备会话管理与 API Key 管理；登录/注册及所有账号子路由均独立收集并向全局 `TopBannerHost` 播报提示横幅。
  - 二级分区的设置页面（各分区独立按需加载自身状态与生命周期副作用），支持明暗主题、主题色与纯黑 OLED 中性暗色、可变/固定刷新率挡位与静止自动降频、中英界面语言即时切换，以及细分错误提示的手动 GitHub Release 更新安装。

底栏导航顺序：**首页 → 收藏 → 下载 → 设置**

---

## 📦 环境与配置

| 项目 | 要求 |
| :--- | :--- |
| **IDE / 工具链** | Android Studio（AGP 9.x）、JDK 17 |
| **Android SDK** | `compileSdk` / `targetSdk` **37** · `minSdk` **26**（Android 8.0+） |

敏感配置与签名参数统一置于 `local.properties`（已被 `.gitignore` 忽略）：

```properties
sdk.dir=/path/to/Android/Sdk
NHENTAI_BASE_URL=https://nhentai.net/

# Release 签名（可选；缺失时 assembleRelease 仍会生成未签名 APK）
RELEASE_STORE_FILE=release.keystore
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=...
RELEASE_KEY_PASSWORD=...
```

- **零内置 Key**：不打包任何硬编码 API Key；登录使用用户自有凭证，其余接口匿名访问。
- **备份排除**：`backup_rules.xml` 与 `data_extraction_rules.xml` 仅排除 `files/datastore/auth_tokens.preferences_pb`，保留其余配置与阅读进度（由 `BackupRulesTest` 双向校验）。

---

## 🛠️ 构建与测试

```bash
./gradlew assembleDebug          # 编译 Debug 包
./gradlew assembleRelease        # 编译 Release 包（开启 R8 压缩与资源裁剪）
./gradlew testDebugUnitTest      # 运行单元测试（仅修改 XML 资源后请加 --rerun-tasks）
```

> Release 构建默认开启 `isMinifyEnabled = true` 与 `isShrinkResources = true`（APK 约 2.3 MB），`proguard-rules.pro` 保留 Retrofit、kotlinx.serialization、WorkManager 与 Turnstile `@JavascriptInterface` 反射入口。

---

## 🏗️ 架构与关键设计

单 Activity + Jetpack Compose + `ViewModel`/`StateFlow` + Hilt + Coil 3 + Retrofit + kotlinx.serialization + WorkManager + Preferences DataStore（无 SQLite/Room）。

| 目录 | 职责 |
| :--- | :--- |
| `data/` | Retrofit 接口、DTO、拦截器、仓储实现、本地文件存储、WorkManager 下载引擎 |
| `domain/` | 纯 Kotlin 领域模型与仓储接口 |
| `ui/` | 按功能分包的 Compose 页面与状态管理 |
| `di/` | Hilt 依赖注入模块 |

<details>
<summary>关键设计细节（网络分层、下载引擎、刷新率与渲染优化）</summary>

- **网络与限流分层**：共享 `@Named("baseHttp")` 连接池与系统代理；API 客户端附加认证、Token 刷新、分端点限流（上限 8 秒防弱代理卡死）与指数退避重试（`EventListener.canceled` 即时唤醒取消）；页面下载端直接基于 `@Named("baseHttp")` 派生，避免凭证泄露或双重重试叠加。
- **信息流路由**：仅无筛选且默认排序时请求 `/api/v2/galleries`（60 条/页），其余筛选或排序统一路由至 `/api/v2/search`（25 条/页）。
- **下载引擎**：`MangaDownloadWorker` 全局共享 `Semaphore(2)` 与 `TokenBucket(2 req/s)`；支持去重、零页拦截、`ExistingWorkPolicy.REPLACE` 断点续传、死代理 5 秒快速探测与连续 5 页失败熔断；写 `.part` 后原子重命名。
- **冷启动与内存边界**：`StoragePreferences` 维护 `SharedPreferences` 冷启动快照与 `DiskCacheBudgetResolver` 对齐，结合 `AppStartup` 后台预热 `SingletonImageLoader` 消除首帧主线程 I/O；阅读器按屏宽与 `min(2× 屏高, 4096 px)` 限制解码尺寸，离线阅读并发读取图片头比例（`Semaphore(8)`）。
- **刷新率与交互联动**：`DisplayRefreshRate` 统一解析 `SystemDefault`、`Variable` 与 `Fixed` 策略（常规 400 ms / 阅读器 180 ms 静止回落），监听多屏/折叠屏与分辨率变化；`ChromeVisibility` 通过 `nestedScrollConnection` 消费精确像素增量并在停止滑动后自动吸附；转场裁剪轮廓使用按帧 `progress` 参数化的 `data class Shape` 保证逐帧失效重绘。
- **应用内更新与本地化**：通过独立 Retrofit 优先请求 GitHub Release 静态 `update.json` 清单（绕开 `api.github.com` 60 次/小时未认证 IP 限流，缺失或异常时自动回退 REST API），并提前校验 `canRequestPackageInstalls()`，区分超时、DNS、TLS、限流等待时间与存储异常；通过覆盖 `LocalConfiguration` 与 `LocalResources` 实现中英实时切换，API 原文永不翻译。

</details>

---

## 📄 许可

与 nhentai 官方无关，仅供个人学习与使用，详情见文首声明。
