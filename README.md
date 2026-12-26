<div align="center">

# [WeiloX](https://github.com/KevinChen222/WeiloX)

<img src="docs/logo.png" width="120px" alt="WeiloX Logo" />

### 高仿 Apple Music 体验的原生 Android 本地无损播放器与模块化插件宿主

![Platform](https://img.shields.io/badge/Platform-Android%2014%2B%20(API%2034%2B)-3DDC84?style=flat-square&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.3.21-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Compose](https://img.shields.io/badge/Jetpack%20Compose-Mochi%20iOS%2026-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white)
![Media3](https://img.shields.io/badge/Media3-ExoPlayer%201.11.1-0F9D58?style=flat-square)
![License](https://img.shields.io/badge/License-GPLv3%2B-blue?style=flat-square)
[![Plugin SDK](https://img.shields.io/badge/Plugin%20SDK-WeiloX--Plugin--SDK-FF2D55?style=flat-square&logo=github&logoColor=white)](https://github.com/KevinChen222/WeiloX-Plugin-SDK)
[![ADB 自动化](https://img.shields.io/badge/ADB%20Automation-Diagnostics%20%26%20Testing-5856D6?style=flat-square)](./docs/ADB_AUTOMATION_GUIDE.md)

</div>

---

**WeiloX** 是一款**高仿 Apple Music 视觉与交互体验**的**纯本地无损优先（Local-First）原生 Android 音乐播放器宿主与模块化隔离插件生态**。**零插件安装即可作为完整的本地无损音频播放器开箱即用**；所有远端、自建（如仓库随附的独立多实例 **Navidrome / OpenSubsonic 参考插件** [`plugins/navidrome/`](./plugins/navidrome/plugin.json)）与社区音源均通过进程隔离的插件运行时按需接入。项目采用 **Kotlin + Jetpack Compose + Mochi Compose（iOS 26 设计基线）+ AndroidX Media3** 独立构建，专注于 120Hz 高刷新率手感、Liquid Glass 液态玻璃质感、流体背景逐字歌词与离线优先（Offline-First）日常主力听歌体验。

> [!NOTE]
> **项目说明、纯本地宿主定位与灵感来源**
> - 本项目旨在原生 Android 平台上还原高质感、流畅细腻的 **Apple Music 风格**界面排版、转场动效与播放体验；部分视觉与交互细节灵感亦来源于 **MeiloX**，在此向 MeiloX 致敬。
> - **纯本地开源播放器宿主定位**：**WeiloX APK 仅内置本地文件夹曲库与高保真播放能力，不硬编码任何远端音乐服务器协议，亦不内置、不提供、不托管任何第三方商业平台脚本或音源接口；所有远端/自建/在线音源均以独立插件按需导入。** 仓库内另提供净室开源的独立多实例 Navidrome / OpenSubsonic 插件源码（[`plugins/navidrome/`](./plugins/navidrome/plugin.json)）作为全功能自建服插件参考实现；插件开发模板、校验打包工具与联调文档见独立仓库 [**WeiloX-Plugin-SDK**](https://github.com/KevinChen222/WeiloX-Plugin-SDK)（无需克隆 Android 宿主工程）。
> - **WeiloX** 是完全独立的开源个人娱乐向作品（Just for fun），**与 Apple Inc. 或 Apple Music 无任何官方关联、授权或隶属关系**；非商业产品，随缘更新、不提供任何 SLA 承诺，欢迎各位同好交流体验与二次探索。

---

## 核心致谢与共同作者

### 核心共同作者与视觉贡献

- **[@KasumiAmi](https://github.com/KasumiAmi)（滴椎Yuno酱）**：核心共同作者，深度参与并贡献了 WeiloX 液态玻璃光学引擎（iOS 26 Tinted / Clear 双模式、全局模糊强度滑块、全分辨率边缘清透 SDF 三级金字塔模糊、暗色防过曝光学与 AGSL Metaball 水滴菜单）、容器变换转场（每日推荐卡片与资料库分类锚点容器变换、预测性返回悬浮卡片、`AlbumZoom` 并行退场与顶栏模糊热交接），以及 Oklab 流体混色、物理弹簧过渡、5 柱弹性均衡器与动态音量图标等动效细节！
- **[@ha7man88](https://github.com/ha7man88)**：为 WeiloX 设计并贡献了全新四款应用图标包（`8MAN-W2` / `8MAN-N` / `8MAN-W` / `8MAN`）！

### 上游项目与开源致谢

- 感谢 **[`feice11/mochi-compose`](https://github.com/feice11/mochi-compose)** 及其贡献者为 WeiloX `v2.0.0` 视觉与交互重构提供的 iOS 26 控件体系、G2 连续曲率几何（`MochiContinuity` / `MochiConcentric`）、弹簧物理（`MochiSprings` / `MochiMotionTokens`）、Cresto 越界阻尼回弹、16 段防色带平滑渐变、顶部灵动岛提示、物理圆角主题揭开动效与 Ionicons (MIT) 图标基线。为严格遵守 `GPL-3.0-or-later` 开源协议，WeiloX 在 `third-party/mochi-compose` 采用纯 Apache-2.0 / MIT Composite Build 方式引入，彻底移除上游 5 份非开源液态玻璃着色器，并以基于 `io.github.kyant0:backdrop:1.0.6`（Apache-2.0）的参数对齐净室实现无缝替代（详见 [`third-party/mochi-compose/THIRD_PARTY_NOTICES.md`](./third-party/mochi-compose/THIRD_PARTY_NOTICES.md) 与 [`NOTICE.md`](./NOTICE.md)）。
- 感谢 **[Zennmn/LyricKt](https://github.com/Zennmn/LyricKt)** 在逐字歌词排版、均衡换行、平滑时钟与动效节奏方面带来的开源灵感（WeiloX 的歌词渲染与动效引擎均基于 Kotlin / Jetpack Compose 独立实现）。
- 感谢 **[Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)**、**[Kyant0/Capsule](https://github.com/Kyant0/Capsule)** 与 **[Nevodev/Cresto](https://github.com/Nevodev/Cresto)** 在液态玻璃光学、G2 超椭圆曲率与越界物理方面的开源贡献。
- 感谢 **Gemini** 作为 AI 共同作者参与本项目的架构演进、性能优化与开发协作。

## 友情链接

- [**MewType Guide**](https://guide.mugendai-bangdream.top) — BanG Dream! 夢限大みゅーたいぷ（梦限大 MewType）非官方粉丝导航站，提供成员档案、配信日程、推文墙与熟肉库索引。

---

## 界面预览

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/home.png" width="200" alt="主页与迷你播放器" /><br /><sub><b>主页与液态玻璃底栏</b></sub></td>
    <td align="center"><img src="docs/screenshots/albums.png" width="200" alt="专辑资料库" /><br /><sub><b>专辑资料库</b></sub></td>
    <td align="center"><img src="docs/screenshots/album.png" width="200" alt="沉浸式专辑详情页" /><br /><sub><b>沉浸式专辑详情</b></sub></td>
    <td align="center"><img src="docs/screenshots/player.png" width="200" alt="流体背景播放页" /><br /><sub><b>流体背景正在播放页</b></sub></td>
  </tr>
</table>

---

## 插件开发 SDK 与原生 ADB 自动化

### 1. 官方独立插件工具包：[`WeiloX-Plugin-SDK`](https://github.com/KevinChen222/WeiloX-Plugin-SDK)

> [!IMPORTANT]
> **WeiloX 仅作为纯开源播放器宿主与隔离脚本运行时，不内置、不提供、不托管任何第三方平台脚本或音源接口；所有插件均由社区或用户自主开发并按需导入。**

面向社区开发者与 AI Agent 的插件开发文档、模板、Schema、类型声明、离线 QuickJS 校验打包工具及真机联调手册已独立迁移至 **[`KevinChen222/WeiloX-Plugin-SDK`](https://github.com/KevinChen222/WeiloX-Plugin-SDK)**，**无需克隆整个 WeiloX Android 工程**：

- **开箱模板与完整规范**：内置 6 套模板（`standard` / `minimal` / `advanced` / `typescript` / `podcast` / `lx-enhancer`）、全量 63 项主音源钩子 + 2 项 LX 增强器动作（共 65 项）契约、可选 `scrobblePolicy` 回传策略与 `getAnimatedArtwork` 动态封面钩子、多实例与 `endpoint_list` / `CatalogSyncFacet` 支持、专项示例（`examples/recipes`）、JSON Schema、TypeScript 声明与 AI Agent 协作手册（`AGENTS.md`）。
- **离线 QuickJS 校验、契约测试与一键打包**：从 [WeiloX-Plugin-SDK Releases](https://github.com/KevinChen222/WeiloX-Plugin-SDK/releases) 下载带运行库的发行包（需 Python 3.10+ 与 JDK 17），即可完成全流程离线开发与原生 ADB 真机热更新联调：
  ```bash
  python3 tools/sdk.py new standard ../my-plugin --id org.example.myplugin
  python3 tools/sdk.py verify ../my-plugin/plugin
  python3 tools/sdk.py contract ../my-plugin/plugin --json
  python3 tools/sdk.py pack ../my-plugin/plugin ../my-plugin/my-plugin-v1.0.0.wlxplugin
  ```

### 2. 原生 ADB 自动化、可观测性诊断与插件自测框架（`:core:automation`）

WeiloX 内置面向开发者与电脑端 AI Agent 的原生 ADB 自动化与可观测性框架，**无需在电脑端安装专用 CLI**：

- **默认关闭、正式版直接可用、零静置开销**：在应用内「设置 → 系统 → ADB 测试会话」中按需开启，仅允许 `adb shell`（UID `2000`）调用；内置 12 项细粒度权限、私密 `noBackupFilesDir` 按需预授权、防自提权守卫（`SelfElevationGuard`，禁止自动化自行扩大权限或预授权高危写/播放/桥接作用域）以及关闭期零帧回调。
- **页面自发现、语义导航与多维诊断包**：提供 `/v1/capabilities`、`/v1/targets`、`/v1/actions`、`/v1/tools`、`/v1/diagnostics/sources` 能力自描述接口与 `plan` / `goto` / `act` / `wait` / `assert` 语义控制；支持 `trace`（增量帧耗时/转场/日志时间轴）、`shots`（关键节点无损截图）与 `video`（无弹窗 `screenrecord` + `MediaExtractor` 零解码 PTS 对齐）流式诊断 ZIP 导出。
- **插件开发热更新与接口测试闭环**：支持原生 ADB 二进制干跑预览与同版本热更新安装，提供 12 项 `plugin.*` 测试工具（`contract` / `runtime` / `integration` 三层分离、覆盖全量 63 主钩子 + 2 LX 动作共 65 项、9 套内置套件、不透明 `entityRef` 串联、宿主歌词解析核对、带自动上下文恢复的真实 Media3 起播/Seek 测试与限流熔断）、12 项内置诊断数据源及可选本地 Loopback MCP 桥接。详见 [《ADB 自动化与诊断指南》](./docs/ADB_AUTOMATION_GUIDE.md) 与 [《插件自动化测试指南》](./docs/PLUGIN_TESTING_GUIDE.md)。

---

## 核心特性

### 1. 纯本地宿主壳 + 独立多实例自建服插件生态（含 Navidrome / OpenSubsonic 参考插件）
- **零插件即完整本地播放器**：冷启引导优先面向本地无损音乐文件夹，无需配置任何远端账号或服务器即可直接使用完整资料库、播放、DSP 与动态歌词体验。
- **独立多实例 Navidrome / OpenSubsonic 插件（`plugins/navidrome/`）**：原内置服务器能力已完全解耦为独立净室插件包（`v1.1.0`），支持 `supportsMultiInstance` 多服务器实例隔离（`plugin:<pkg>@<inst>`）、随机盐 MD5 与 OpenSubsonic `apiKey` 双鉴权、原生 `endpoint_list` 内网/外网多地址自动故障转移、通用自签 HTTPS TOFU 证书指纹钉扎、反向代理子路径规范化、全库镜像同步（`CatalogSyncFacet`）、多维主页精选与艺人分区分页（`getArtistSectionItems`）、动态专辑封面检测（`getAnimatedArtwork`）、歌单/评分/星标/云队列/公开分享管理，以及持久化优先的 Scrobble 断网补发队列。
- **旧版无损平滑迁移**：升级自早期内置 Subsonic 版本的用户可通过 Room v18 `source_migration_ledger` 与迁移引导，将历史曲库记录、本地歌单、评分、听歌画像、离线下载文件与封面缓存无损重映射至独立 Navidrome 插件实例。

### 2. 离线优先曲库、能力门控全库镜像与可定制资料库
- **Room v18 单一可信源（SSOT）**：结合 **Paging 3 (`RemoteMediator`)** 分页加载与 **FTS4** 本地全文检索，曲库浏览与搜索即时响应；本地曲库与显式声明 `supportsFullCatalogSync` 的自建插件经宿主清洗后按 `serverId` 隔离镜像入库，而普通在线插件严格保持 **0 Room 写入**；扩展 `pending_scrobbles` 完整元数据离线补传队列，支持按插件声明 `scrobblePolicy`（`threshold` / `track_end` 真实听歌时长结算、播客进度同步与限流/鉴权退避）及总开关/按插件独立「隐身听歌」隐私开关。
- **可编辑分类与多视图浏览**：支持资料库分类自由排序与显隐（含「已下载与缓存」入口）、专辑网格/列表视图切换、常驻贴边字母快速索引条与本地文件夹目录树直览。
- **双层缓存隔离与按音源精细管控**：严格区分「边听边存 `SimpleCache`」与「永久离线下载文件」，支持跨音源完整曲目字节缓存复用、按音源查看缓存占用明细及「仅清理当前音源 / 清理全部音源」按需清理，清理或限容时 100% 保护离线曲目、设备本地歌单与歌词偏移。

### 3. 本地无损曲库扫描器
- **独立 0-Compose 扫描引擎**：支持多文件夹扫描、4 路并行元数据解析与增量缓存复用。
- **Poweramp 风格扫描规则**：支持多值艺人词边界分隔符、`UnSplit` 艺人白名单、非 Unicode 旧标签编码自动/手动切换，以及散落单曲归类与封面回退。
- **无损、DSD/DST/SACD ISO 与分轨支持**：支持 `.cue` 虚拟分轨切片、FLAC 内嵌 `CUESHEET`、`.m3u` 歌单，以及 `.dsf` / `.dff`（含 44.1k/48k 系列 DSD64–512、5.1 声道立体声下混与纯 Kotlin 净室 MPEG-4 DST 解码）和未加密 SACD `.iso` 虚拟分轨解析；内置基于 **Media3 `decoder_ffmpeg` + FFmpeg 8.1.2 (LGPL-2.1-or-later)** 的软件音频解码器，覆盖 FLAC、ALAC、WavPack、APE、Opus、Vorbis、AAC、MP3、AC-3 / E-AC-3、DTS 与 TrueHD 等格式，并支持纯 Kotlin DSD-to-PCM / DoP v1.1 与原生 WAV/PCM 管线。

### 4. Media3 高保真音频引擎、USB DAC 独占输出与低功耗后台播放
- 前台 `MediaLibraryService` 与 Compose UI 严格解耦，支持 **AAudio / AudioTrack / Android 14+ Bit-Perfect / USB DAC 独占硬件直通输出**（UAC1/UAC2 描述符协商、16 KiB 页对齐原生 `libweilox_usbaudio.so`、PCM / DoP / Native DSD 自动协商与 fail-closed DSP/淡入淡出/软件音量旁路、硬件音量提示与四态信号路径）以及 **Direct 模式 S24→S32 无损整型位深与采样率保留**，兼顾 32 段 PEQ / Crossfeed / Limiter / TPDF Dither DSP 链与外设独立配置。
- **低功耗息屏后台播放**：息屏自动切换 5 秒合并时钟轮询、智能路由低功耗 `AudioTrack` 并在暂停时释放副播放器唤醒锁，长时间后台听歌低发热省电。
- 支持 **Gapless 无缝播放**、**默认开启的可调播放/暂停平滑淡入淡出（50–1000ms，默认 200ms，支持 MediaSession / 线控 / 蓝牙全链路）**、**ReplayGain** 响度平衡、**Crossfade** 淡入淡出、倍速/变调、睡眠定时器、可持久化恢复的播放队列与 **Android Auto** 车载媒体浏览。

### 5. 120Hz 零重组动态逐字歌词
- 支持 **TTML / ELRC / YRC / QRC / LRC** 及插件多轨 `structuredTracks` 逐字/多声部歌词（主唱、和声、背景人声、翻译与音译分离），并支持用户按需开启 **LRCLIB** 与 **AMLL (`amll-dev/amll-ttml-db`)** 外部在线歌词源（仅运行时拉取，不内置歌词资产）。
- **120Hz 零重组渲染与精雕排版**：切行零额外重组、PLL 平滑锁相时钟、动态规划均衡换行与中英文微距排版、点击行乐观预览跳转、节奏自适应弹簧滚动、长音节柔和辉光、单曲时间偏移微调、双 5 秒自动隐藏焦点模式与歌词分享卡片。
- 可选状态栏歌词广播（默认关闭，支持 Lyricon / Lyric-Getter / SuperLyricApi）。

### 6. Mochi Compose iOS 26 界面、Liquid Glass 光学与 120Hz 动效体系
- **全量 iOS 26 控件与连续几何**：基于 [`feice11/mochi-compose`](https://github.com/feice11/mochi-compose) 构建全应用 iOS 26 控件与 G2 同心圆角几何（`MochiContinuity` / `MochiConcentric`）、全局 **Cresto** 越界阻尼回弹、**16 段防色带平滑渐变**（`MochiSmoothGradient`）、顶部灵动岛提示（Dynamic Island Toast）、四态主题平滑揭开动效与 **Ionicons** 图标基线。
- **共享 `0.5x` 液态玻璃光学与 120Hz 流畅度**：Android 14+ 实时光学液态玻璃折射透镜与背景深浅自适应反色（保留关闭模糊时的内部静态磨砂回退）、底栏多胶囊共享单条 `0.5x` 离屏融合模糊带、单 Pass 解析式 `erfc()` AGSL 封面无缝高斯投影、AGSL 封面流体渐变背景，以及高频列表硬件圆角裁切快路径。
- **Apple Music 风格动态专辑封面、1:1 响应式主页与 iOS 27 艺人页**：支持本地目录 sidecar（含 Android 11+ SAF `content://`）、插件 `getAnimatedArtwork`（MP4/MOV/WebM/HLS `.m3u8` 与自定义请求头）及默认关闭的可选外部元数据端点，经单解码器零音频焦点池、硬件 `DST_IN` 边缘渐融、纯白封面顶部状态栏护目蒙版与功耗/减少动态效果门禁呈现无缝动态封面；1:1 响应式主页（3:4 Hero 轮播 + 60fps 长按预览）、默认 iOS 27 艺人详情页（含 iOS 26 样式切换与实时视差缩放）、全底栏根页统一大标题高度以及应用内更新成功摘要弹窗。
- **独立果冻弹性物理与交互细节**：**MiniPlayer 长按直开滑选快捷菜单**与单容器连续果冻形变、分体底栏双弹簧拖尾滑块与 4 态搜索无缝变形、卡片锚点原位齐边展开液态菜单、沉浸式专辑/艺人详情页与悬浮设置中心。

### 7. 隔离音源插件运行时（纯开源宿主，零内置第三方音源）
- **多文件模块化 `.zip` / `.wlxplugin` 插件包与单文件脚本双兼容**：原生支持模块化 `.zip` / `.wlxplugin` 插件包（含 `plugin.json` 声明式清单、`icon.png` 自定义光栅图标、`locales/*.json` 外置多语言与**零构建原生相对 `require('./...')`**，支持从旧单文件 `.js` 同名原地无损升级并 100% 保留登录态），同时完全向后兼容存量单文件 MusicFree `.js` 与 LX Music v2.0+ 脚本。
- **系统级进程隔离、强制网络白名单、通用 TOFU 与跨通道流量预算**：用户按需导入的插件运行于独立 `isolatedProcess`（`:source_sandbox`）QuickJS 沙箱进程（按模块内容 SHA-256 预编译字节码 LRU 缓存，仍保持每次调用纯净隔离 VM），内核剥离网络与文件权限；受单次 3 秒 / 总计 20 秒双看门狗、32 MiB 堆 / 1 MiB 栈、`.zip` 解压安全红线（`<= 4 MiB` / `64` 文件 / 禁二进制与 Zip Slip / 图标 `<= 128 KiB`）、强制 `networkPolicy` 静态或动态端点派生域名白名单（`deriveHostsFromEndpointVariables`）与逐跳重定向/SSRF 防护、通用 TOFU TLS 证书指纹钉扎、跨主机敏感头剥离、更新增权差异确认、跨通道四级 `PerSourceTrafficBudget`（`PLAYBACK > INTERACTIVE > DOWNLOAD > BACKGROUND`）与 HTTP 429 `Retry-After` 退避、匿名请求 Cookie 隔离及同曲单飞去重保护。
- **全量 63 主钩子、多实例自建服、一级播客与灵活声明式扩展**：覆盖 63 项一级音源钩子 + 2 项 LX 增强器动作（共 65 项），支持 `supportsMultiInstance` 多服务器/账号实例隔离（`plugin:<pkg>@<inst>`）、原生 `endpoint_list` 路由变量与 `env.endpoints`/`env.network`/`env.reportEndpointOutcome`、能力门控全库镜像同步（`CatalogSyncFacet`，仅显式导出 `syncCatalogPage` 的自建插件写入宿主清洗后的 Room 镜像，常规在线插件保持 0 Room 写入）、可选 `scrobblePolicy` 回传策略与完整元数据/来源上下文/播客进度回传、可选 `getAnimatedArtwork` 动态封面钩子、无损 `sourcePayloadJson` 透传、声明式 `requestHeaders` 与 `{size}` 封面缩放、HTTP 403/410 自动刷新、多轨 `structuredTracks` 逐字歌词、`fetch` / `AbortController`、`locales/*.json` / 内联 `i18n`、可选 LX Music v2.0+ 高音质增强器挂载与原生 Mochi 三态登录；支持账号资料库同步、艺人详情多页全量专辑分页与 `getArtistSectionItems`、主页首卡官方每日推荐、搜索联想与双向收藏/歌单/评分/云队列/公开分享管理；**原生支持一级播客（Podcast & Episode）**与**灵活插件扩展框架**（自定义资料库栏目/隐藏内置分类/自定义搜索标签/声明式主页货架）；支持 24 小时节流检查更新、确认式 `weilox://install-plugin` Deep Link 及播放页液态玻璃音质上限菜单。
- **零泄漏安全存储与版本化原子安装**：插件安装包采用版本化目录原子切换与启动期未完成事务恢复；插件 Cookie（自动去重与父域收敛）、`userVariables` 与加密 KV `env.storage`（`kv_storage.enc`）按实例隔离并经 Android Keystore AES-256-GCM 加密存放于 `noBackupFilesDir`，绝不纳入云同步或 Backup v6 备份。插件开发模板、契约与工具请前往 [**WeiloX-Plugin-SDK**](https://github.com/KevinChen222/WeiloX-Plugin-SDK)。

### 8. 桌面小组件、四款图标切换与可选分项备份 v6
- 提供 **Glance 2×2 / 4×2** 桌面小组件、App Shortcuts、**四款自适应与主题桌面图标切换**（默认 **`8MAN-W2`**，可选 `8MAN-N` / `8MAN-W` / `8MAN`，支持升级自动收敛防双图标），以及基于系统存储访问框架（SAF）的**五大分类可选备份与恢复（v6）**：导出与恢复均支持按需勾选「外观与界面偏好 / 音频、音质与 Hi-Fi / 音乐服务器与多实例插件配置 / 本地曲库目录 / 已安装插件清单（可选包含无凭据本地 `.zip` / `.js` 插件包，默认关闭）」，完整兼容 v1–v5（自动忽略历史听歌画像字段），且绝不导出任何插件 Cookie、Token、密码或加密变量凭据。

---

## 模块架构（20 个 Gradle 模块）

项目按领域与依赖方向严格分层，契约接口、ADB 自动化引擎、隔离插件运行时、容器解析、音视频播放、歌词解析、本地扫描与底层物理引擎均保持清晰的边界隔离：

| 模块 | 职责说明 |
| :--- | :--- |
| `:app` | 纯本地优先应用主壳、导航与页面、ViewModel、多实例插件管理与三态登录 UI、ADB 自动化宿主 SPI 与设置页、Glance 小组件、App Shortcuts 与 SAF 备份 v6 |
| `:core:common` | 0-Compose 跨模块共享协程限定符、安全挂起捕获（`runSuspendCatching`）与零开销诊断门控（`DiagnosticsGate`） |
| `:core:automation` | 0-Compose 原生 ADB 自动化与可观测性框架：会话/预授权与防自提权、五大可扩展注册表、页面发现与导航引擎、诊断时间轴与流式 ZIP、插件测试编排器与零依赖 Loopback MCP 桥接 |
| `:core:model` | 纯 Kotlin JVM 领域模型（0 Android 依赖），包含曲库、多实例服务器/插件标识、音质、Hi-Fi、播放队列与歌词值对象 |
| `:core:source` | 纯 Kotlin JVM 音源与插件测试抽象契约（0 Android 依赖），定义 `MusicSource`、`CatalogSyncFacet`、`AnimatedArtworkFacet`、`PluginScrobblePolicy`、`PluginManager`、`SourceRegistry`、三态认证与 63+2（共 65 项）插件测试共享 Schema |
| `:core:plugin-runtime` | 0-Compose 隔离插件运行时：`isolatedProcess` QuickJS 沙箱、多实例生命周期、版本化原子热装、宿主 OkHttp 代理、流控与限流状态库、MusicFree/LX 适配器、Keystore AES-256-GCM 存储及离线契约校验 CLI |
| `:core:media-container` | 纯 Kotlin JVM 媒体容器解析（0 Android 依赖），包含 ISO BMFF、WAV 内嵌封面、FLAC `CUESHEET`/`PICTURE` 与 DSD 头部读取 |
| `:core:network` | 0-Compose 宿主网络基础设施：通用 TOFU TLS 证书指纹钉扎、多端点路由与故障转移、动态域名白名单、跨通道四级 `PerSourceTrafficBudget`、Keystore 凭据加密、共享/插件 OkHttp 池与封面磁盘缓存 |
| `:core:database` | Room v18 本地数据库（SSOT，含 `sourcePayloadJson`、`source_migration_ledger` 无损迁移账本与扩展 `pending_scrobbles` 完整元数据补传队列）、Paging 3 `RemoteMediator`、FTS4 全文检索、能力门控全库同步镜像与本地歌单兜底 |
| `:core:playback` | 0-Compose 的 Media3 `MediaLibraryService`、插件/本地复合流解析与多端点容灾、AAudio/Bit-Perfect、低功耗后台播放、DSP、DSD/WavPack/APE 与 FFmpeg 解码 |
| `:core:local-scanner` | 0-Compose 本地多文件夹扫描、4 路并行元数据解析、Poweramp 风格分隔/编码规则与 `.cue`/`.m3u`/`.dsf`/`.dff` 解析 |
| `:core:lyrics` | 0-Compose 歌词解析器（多轨 `structuredTracks`/TTML/ELRC/YRC/QRC/LRC）、多源提供者链路（插件/内嵌/AMLL/LRCLIB）、Room 缓存与 `PluginLyricsParseInspector` |
| `:core:jelly` | Layer-0 纯果冻弹簧物理、时间缩放与弹性散开数学内核（无业务与 UI 框架依赖） |
| `:core:liquidglass` | 底层液态玻璃光学折射透镜、自适应顶部渐进模糊、量化模糊池与触控物理封装（统一隔离外部 backdrop 实现） |
| `:core:liquidmenu` | 独立可复用液态玻璃浮层菜单引擎（触发泛光、水滴形变、拖拽滑动胶囊与橡皮筋回弹） |
| `:core:designsystem-am` | 主题色板、自定义字体、AGSL 流体背景与 `erf()` 封面阴影、分体底栏、Coil 3 去盐封面管线与动效配置 |
| `:core:miniplayer` | 独立迷你播放器、长按滑选菜单回调契约与单容器连续形变展开宿主 |
| `:core:contextmenu` | 面向 WeiloX 的上下文液态玻璃菜单薄适配层与顶部快捷操作栏 |
| `:core:lyrics-ui` | 独立 60Hz/120Hz 零重组动态逐字歌词渲染界面、DP 均衡换行、焦点模式与歌词分享卡片 |
| `:benchmark` | 自插桩 Macrobenchmark 与 Baseline Profile 生成模块（不进入正式 APK） |

---

## 技术栈与构建要求

| 项目 | 版本 / 要求 |
| :--- | :--- |
| **JDK** | JDK 17（推荐 Eclipse Temurin 17） |
| **Android SDK** | `compileSdk = 36` · `targetSdk = 35` · `minSdk = 34`（Android 14+） |
| **Gradle / AGP** | Gradle `8.13` · AGP `8.13.2`（已启用 R8 Full Mode） |
| **Kotlin / KSP** | Kotlin `2.3.21` · KSP `2.3.14` |
| **UI 框架** | Jetpack Compose BOM `2026.05.01` · Mochi Compose `0.3.0`（Apache-2.0/MIT Composite Build）· Glance `1.2.0` |
| **音频与网络** | Media3 `1.11.1` · FFmpeg `8.1.2` · OkHttp `5.3.2` · Retrofit `3.0.0` · Ktor `3.4.4` · Coil `3.5.0` |
| **数据与注入** | Room `2.8.5` · Paging `3.4.2` · DataStore `1.3.0` · WorkManager `2.11.2` · Dagger Hilt `2.58` |
| **插件沙箱** | QuickJS (`quickjs-kt` `1.0.5`) · Jsoup `1.24.1` · Android `isolatedProcess` |

---

## 本地构建指南

1. 克隆仓库并准备 **JDK 17** 与 **Android SDK（含 API 36）**，设置环境变量 `JAVA_HOME` 与 `ANDROID_HOME`（或在根目录创建本地 `local.properties` 指定 `sdk.dir=...`）。
2. 为 Gradle Wrapper 赋予执行权限（Linux / macOS）：
   ```bash
   chmod +x ./gradlew
   ```
3. 运行全模块 JVM 单元测试（聚合模块边界检查、代码卫生与文档守卫及全部 20 个测试模块）：
   ```bash
   ./gradlew verifyJvm --no-daemon
   ```
4. 一键交付校验与构建 APK（默认按 ABI 拆分为 `arm64-v8a` 与 `x86_64`）：
   ```bash
   # 一键跑全量单测 + lintVitalRelease + Release 打包并校验 arm64-v8a < 30 MB
   bash scripts/verify-delivery.sh --with-apk

   # 单独构建 Debug / Release APK（Release 已启用 R8 Full Mode 与资源压缩）
   ./gradlew :app:assembleDebug --no-daemon
   ./gradlew :app:assembleRelease --no-daemon
   ```
   构建产物位于：
   - Debug：`app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`、`app-x86_64-debug.apk`
   - Release：`app/build/outputs/apk/release/app-arm64-v8a-release.apk`、`app-x86_64-release.apk`

> 如需校验或从对应源码重新编译内置 LGPL-2.1 FFmpeg 音频解码器 `.so`，请参阅 [`core/playback/third_party/ffmpeg/README.md`](./core/playback/third_party/ffmpeg/README.md) 与 `scripts/build-ffmpeg-android.sh`。

---

## GitHub Actions 自动构建与双通道发布

本仓库的 `.github/workflows/android-build.yml`（**Build & Release APK**）支持 **推送 `main` 自动发布测试版（Pre-release）** 与 **手动工作流晋升正式版（Stable）**：

### 自动与手动触发方式
- **推送 `main` 自动构建测试版**：向 `main` 推送后自动执行隐私/密钥检查 → `verifyJvm` 全模块单测 → `demo-plugin-pkg` 沙箱校验 → `assembleRelease`（校验 `arm64-v8a < 30 MB`）→ `lintVitalRelease` → 正式证书签名与指纹校验 → 自动发布 `WeiloX v<versionName> (Test)` Pre-release（附 `arm64-v8a` / `x86_64` Release APK 与 `SHA256SUMS.txt`）。仅修改文档无需构建时，可在提交说明附 `[skip ci]`。
- **手动触发（`workflow_dispatch`）**：在仓库 **Actions → Build & Release APK → Run workflow** 中支持 3 种模式：
  - `promote_stable`（默认，零重编）：直接将最新或指定 `promote_tag` 的已验证 Pre-release 晋升为置顶 **Latest Stable**，不改动 APK 与签名；
  - `prerelease` / `stable`：按需重编并发布测试版或正式版（可选 `run_unit_tests` 与自定义 `release_notes`）。
- **2-Release 留存策略**：仓库 Releases 页自动保持 **1 个置顶 Latest Stable + 最多 1 个最新 Test Pre-release**（保留历史 Git Tag）。

### 正式签名 Secrets 配置
为保证覆盖安装签名一致性，工作流**拒绝发布未签名的 Debug 证书 Release APK**。需在仓库 **Settings → Secrets and variables → Actions** 中配置以下 4 项必填 Secrets（及可选指纹校验）：
- `SIGNING_KEYSTORE_BASE64`：Base64 编码后的 `.jks` / `.keystore` 文件内容
- `SIGNING_KEYSTORE_PASSWORD`：Keystore 密码
- `SIGNING_KEY_ALIAS`：密钥别名
- `SIGNING_KEY_PASSWORD`：密钥密码
- `EXPECTED_RELEASE_CERT_SHA256`（可选 Secret / Variable）：强制比对签名证书 SHA-256 指纹

配置后，工作流会自动使用 Android SDK `apksigner` 完成正式签名与证书指纹双重验签。

---

## 问题反馈与 Issue 提交规范

> [!WARNING]
> **直接关闭与拒收条款**
> 本项目为个人业余维护，为保证排查与迭代效率，**凡过于简略、缺少关键上下文或不符合以下规范的 Issue，将直接标记并关闭，不予跟进**：
> - **一句话反馈 / 缺少上下文**：如仅写「闪退」「放不了」「很卡」「加个 XX 功能」而未提供环境信息、复现路径或具体说明。
> - **重复提单**：提交前未在现有 Open / Closed Issues 或讨论中搜索同类问题。
> - **多问题混杂**：在单条 Issue 中堆砌多个互不相关的 Bug 与功能诉求（原则上 **1 个 Issue 仅聚焦 1 个问题或 1 个主题**）。
> - **缺少必要佐证**：UI、排版、配色或动效问题未附清晰截图/录屏；崩溃、播放异常或插件故障未提供复现步骤及应用内导出的脱敏诊断日志。
> - **超出宿主边界或含敏感凭据**：索要内置第三方音源/盗版资源、要求绕过 DRM/付费限制，或在正文/日志中直接粘贴含真实服务器地址、账号密码、Cookie、Token 等未脱敏凭据。

### 标题格式与分类必填项

建议在标题前使用 `[Bug]`、`[Feat]` 或 `[Plugin]` 前缀概括核心问题（例如：`[Bug] 播放页切换歌词后顶部模糊区域闪烁`），并按以下分类补全必填信息：

| 分类 | 适用范围 | 必填信息 | 必备佐证 |
| :--- | :--- | :--- | :--- |
| **`[Bug]` 缺陷反馈** | 崩溃、卡顿、音频播放/解码异常、UI/动效错位、同步或备份异常 | 1. **WeiloX 版本号**（如 `v2.0.x`）<br>2. **设备型号与系统版本**（如 Android 15 / 定制系统版本）<br>3. **音源类型与插件版本**（本地曲库 / 独立 Navidrome 插件或其他社区插件名称与版本）<br>4. **详细复现步骤与复现概率**（必现 / 偶现频率）<br>5. **实际表现 vs 预期表现** | - **UI / 视觉 / 动效问题**：附完整截图或短录屏<br>- **崩溃 / 播放 / 插件 / DRM / SABR 故障**：附应用内脱敏导出的诊断日志 |
| **`[Feat]` 功能建议** | 新交互、新设置项、体验优化与动效增强 | 1. **具体使用场景与痛点**（为什么需要该功能）<br>2. **期望的交互方式与边界行为**（说明在本地曲库 / 自建全库同步插件 / 在线插件下的预期表现）<br>3. **是否影响现有默认行为** | - 涉及 UI 或动效调整时，附参考图、草图或短视频 |
| **`[Plugin]` 插件与播放兼容** | **仅受理宿主侧问题**：插件宿主契约、`:source_sandbox` 沙箱、登录捕获、自适应流 / DRM / SABR 宿主链路（第三方插件自身接口变动或风控请联系对应插件作者） | 1. **WeiloX 宿主版本号**<br>2. **插件名称、版本号与包类型**（`.zip` / `.wlxplugin` / `.js`）<br>3. **触发的钩子或场景与具体错误表现** | - 必附应用内脱敏导出的诊断日志，必要时附最小复现片段 |

### 提交前自查清单

提交 Issue 前请先逐项确认：

- [ ] 已更新至最新 Release 版本，确认问题在最新版中仍可复现。
- [ ] 已在仓库 Issues（含已关闭）中搜索，确认没有重复提单。
- [ ] 本条 Issue 仅聚焦单一明确的问题或需求，标题清晰且包含 `[Bug]` / `[Feat]` / `[Plugin]` 前缀。
- [ ] 已按上表补齐版本环境、复现步骤（或场景说明）以及对应的截图、录屏或脱敏诊断日志。
- [ ] 已检查正文、截图与日志，确保不包含真实服务器地址、账号密码、Cookie、Token 等隐私凭据，且不涉及第三方音源索要或 DRM 绕过诉求。

---

## 开源许可与第三方致谢

- 本项目基于 **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)** 开源，完整许可文本见 [`LICENSE`](./LICENSE)。
- 第三方依赖许可、上游项目致谢与合规边界详见 [`NOTICE.md`](./NOTICE.md)，同时亦可在应用内「设置 → 开源许可与致谢」页面中直接查看（由 `AboutLibraries` 生成）。
- 内置 **FFmpeg 8.1.2** 音频解码动态库采用 **LGPL-2.1-or-later** 许可，对应完整上游源码、签名校验及重新构建/替换指南位于 [`core/playback/third_party/ffmpeg/README.md`](./core/playback/third_party/ffmpeg/README.md)。
