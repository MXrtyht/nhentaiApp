<div align="center">

# NhentaiClient 🍧

基于 Jetpack Compose 的 [nhentai](https://nhentai.net) v2 REST API 非官方 Android 客户端<br>
**流畅浏览 · 收藏管理 · 离线阅读 · 以图搜本**

[English](README.en.md) · **中文**

</div>

> [!WARNING]
> **非官方项目。** 本项目与 [nhentai](https://nhentai.net) 无任何关联，也未获其授权，仅供学习与个人使用。欢迎再创作 ✨

---

## ✨ 特性一览

### 📚 首页与检索
- 显式分页浏览，支持语言、页数、上传时间与排序四组持久化筛选。
- 搜索支持语法高亮、本地校验、300 ms 防抖标签联想与 LRU 缓存、可删减查询胶囊，可选继承首页筛选。
- 🖼️ 以图搜本：接入 soutubot.moe 异步搜图，图片本地压缩缓存后提交任务、轮询结果，仅保留 nhentai 画廊并按相似度去重排序。

### 📖 详情与阅读器
- 封面共享元素转场；支持日/英标题切换、长按复制与多标签组合搜索。
- 连续纵向阅读：双指缩放、单页重试、滑窗预取（省电模式暂停、计费网络限流）、`ColorMatrix` 暗角护眼、阅读进度自动保存、沉浸模式。
- 从下载页或系统文件管理器打开未加密的 ZIP、CBZ（含 ZIP64）。通过 [libarchive-android](https://github.com/zhanghai/libarchive-android) 按页读取本地文件，无需整包复制。仅支持顺序读取的来源需临时缓存，超过 1 GiB 时请先保存到本机。

### ⬇️ 离线下载与存储
- 按作品后台逐页下载：全局并发与限速、断点续传、低电量自动暂停、完全离线阅读。
- 存储配额：冷启动快照、可配置上限、Coil 磁盘缓存动态预算、使用量展示与一键清理。

### 👤 账号与设置
- 登录/注册（Turnstile + PoW）、收藏夹检索、设备会话与 API Key 管理。
- 分区设置页：明暗/OLED 主题与主题色、可变/固定刷新率与静止降频、中英文即时切换、应用内更新。

> 底部导航：**🏠 首页 → ❤️ 收藏 → ⬇️ 下载 → ⚙️ 设置**

---

## 📦 环境与配置

| 项目 | 要求 |
| :--- | :--- |
| **IDE / 工具链** | Android Studio（AGP 9.x）、JDK 17+ |
| **Android SDK** | `compileSdk` / `targetSdk` **37** · `minSdk` **26**（Android 8.0+） |

敏感配置与签名参数放在 `local.properties`（已被 `.gitignore` 忽略）：

```properties
sdk.dir=/path/to/Android/Sdk
NHENTAI_BASE_URL=https://nhentai.net/

# Release 签名（可选；缺失时 assembleRelease 仍会生成未签名 APK）
RELEASE_STORE_FILE=release.keystore
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=...
RELEASE_KEY_PASSWORD=...
```

- 🔐 **零内置 Key**：不打包任何硬编码 API Key；登录使用用户自有账号凭证（独立 DataStore），以图搜图调用无需密钥的 soutubot.moe 公共接口。
- 🗄️ **备份排除**：仅排除 `auth_tokens.preferences_pb`，保留其余设置与阅读进度；规则由测试双向校验。

---

## 🛠️ 构建与测试

```bash
./gradlew assembleDebug       # Debug 包
./gradlew assembleRelease     # Release 包（R8 + 资源裁剪）
./gradlew testDebugUnitTest   # 单元测试
./gradlew lintDebug           # Android Lint
```

> Release 构建开启 `isMinifyEnabled` 与 `isShrinkResources`；`proguard-rules.pro` 保留 Retrofit、kotlinx.serialization、WorkManager 与 Turnstile `@JavascriptInterface` 所需入口。

> GitHub Actions 发布流程：`.github/workflows/release-manifest.yml` 会在 GitHub Release 发布时构建并上传签名 `app-release.apk`，并在 Release 发布或编辑时生成并上传 `update.json`。仓库需配置 Secrets：`RELEASE_KEYSTORE_BASE64`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`。

---

## 🏗️ 架构与关键设计

`🧩 单 Activity · Jetpack Compose · ViewModel/StateFlow · Hilt · Coil 3 · Retrofit + kotlinx.serialization · WorkManager · Preferences DataStore`

| 目录 | 职责 |
| :--- | :--- |
| `data/` | Retrofit 接口、DTO、拦截器、仓储实现、本地文件存储、下载引擎 |
| `domain/` | 纯 Kotlin 领域模型与仓储接口 |
| `ui/` | Compose 页面、组件与状态管理 |
| `di/` | Hilt 依赖注入模块 |

<details>
<summary>🔧 关键设计（展开查看）</summary>

- 🌐 **网络分层**：共享 OkHttp 连接池与系统代理；API 客户端负责认证、Token 刷新、分端点限流与退避重试，媒体客户端不携带凭证。
- 🖼️ **以图搜本**：图片单次读取并压缩缓存，提交 soutubot.moe 任务后轮询完成；兼容内联结果与 `result_id` 二次取回。
- 🛡️ **搜图请求头**：向 soutubot.moe 发送浏览器风格请求头（`User-Agent`、`Sec-Ch-Ua`、`Sec-Fetch-*` 等，不含 Cookie）以匹配站点的 Cloudflare 流量特征；`Accept-Encoding` 交给 OkHttp 协商 `gzip` 并透明解压，不照搬浏览器的 `br`/`zstd` 列表。不保存 `cf_clearance`，站点加强校验时仍可能失效。
- 🧭 **信息流路由**：无筛选且默认排序走 `/api/v2/galleries`（60 条/页），其余查询走 `/api/v2/search`（25 条/页）。
- ⬇️ **下载引擎**：全局 `Semaphore(2)` 与令牌桶限速、固定 worker 池、断点续传、`.part` 原子写入与连续失败熔断。
- 🚀 **冷启动与内存**：`SharedPreferences` 冷启动快照、Coil 缓存动态预算、阅读器解码尺寸上限与离线图片头并发读取。
- 📱 **刷新率与交互**：可变/固定刷新率策略与静止降频；嵌套滚动驱动顶部/底部栏显隐，转场使用逐帧 `Shape` 与共享元素覆盖层。
- 🔄 **更新与本地化**：优先读取 GitHub Release 的 `update.json`，异常时回退 REST API；通过 `LocalResources` 实时切换中英，API 原文不翻译。
- ✅ **质量保障**：核心逻辑有单元测试覆盖，并可通过 `lintDebug` 做静态检查。

</details>

---

## 📄 免责声明

本项目与 nhentai 官方无关，仅供个人学习与使用。
