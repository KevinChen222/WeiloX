<div align="center">

# [WeiloX](https://github.com/KevinChen222/WeiloX)

<img src="docs/logo.png" width="120px" alt="WeiloX Logo" />

### 高仿 Apple Music 体验的原生 Android 音乐播放器（Navidrome / OpenSubsonic · 本地无损 · 隔离插件宿主）

![Platform](https://img.shields.io/badge/Platform-Android%2014%2B%20(API%2034%2B)-3DDC84?style=flat-square&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.3.21-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Compose](https://img.shields.io/badge/Jetpack%20Compose-Mochi%20iOS%2026-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white)
![Media3](https://img.shields.io/badge/Media3-ExoPlayer%201.11.1-0F9D58?style=flat-square)
![License](https://img.shields.io/badge/License-GPLv3%2B-blue?style=flat-square)
[![Plugin SDK](https://img.shields.io/badge/Plugin%20SDK-WeiloX--Plugin--SDK-FF2D55?style=flat-square&logo=github&logoColor=white)](https://github.com/KevinChen222/WeiloX-Plugin-SDK)
[![插件开发指南](https://img.shields.io/badge/%E6%8F%92%E4%BB%B6%E5%BC%80%E5%8F%91%E6%8C%87%E5%8D%97-Plugin%20Guide-FA243C?style=flat-square)](./docs/PLUGIN_DEVELOPMENT_GUIDE.md)
[![ADB 自动化](https://img.shields.io/badge/ADB%20Automation-Diagnostics%20%26%20Testing-5856D6?style=flat-square)](./docs/ADB_AUTOMATION_GUIDE.md)

</div>

---

**WeiloX** 是一款**高仿 Apple Music 视觉与交互体验**的原生 Android 音乐播放器，支持 **Navidrome / OpenSubsonic** 音乐服务器、**本地无损音频库**以及**按需导入的隔离音源插件运行时**。项目采用 **Kotlin + Jetpack Compose + Mochi Compose（iOS 26 设计基线）+ AndroidX Media3** 独立构建，专注于 120Hz 高刷新率手感、Liquid Glass 液态玻璃质感、流体背景逐字歌词与离线优先（Offline-First）日常主力听歌体验。

> [!NOTE]
> **项目说明、净室宿主定位与灵感来源**
> - 本项目旨在原生 Android 平台上还原高质感、流畅细腻的 **Apple Music 风格**界面排版、转场动效与播放体验；部分视觉与交互细节灵感亦来源于 **MeiloX**，在此向 MeiloX 致敬。
> - **纯开源播放器宿主定位**：**WeiloX 仅作为纯开源播放器宿主，不内置、不提供、不托管任何第三方平台脚本或音源接口；所有音源插件均由社区或用户自主开发并按需导入。** 插件开发推荐使用独立工具包 [**WeiloX-Plugin-SDK**](https://github.com/KevinChen222/WeiloX-Plugin-SDK)（无需克隆宿主工程），完整宿主契约见 [《WeiloX 音源插件开发指南》](./docs/PLUGIN_DEVELOPMENT_GUIDE.md)。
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

## 核心特性

### 1. Navidrome / OpenSubsonic 完整支持
- **OpenSubsonic REST 协议与双鉴权**：支持传统随机盐 MD5 (`u` / `t` / `s`) 与 OpenSubsonic `apiKey` 鉴权，敏感凭据通过 Android Keystore AES-GCM 本地加密存储。
- **家庭 NAS 与反代友好**：支持局域网 HTTP、自签 HTTPS 证书首次信任指纹钉扎（TOFU TLS）、反向代理子路径规范化，以及「内网直连 + 外网备选」双地址自动故障转移。
- **多服务器与可靠同步**：支持多服务器数据隔离、歌单读写与权限校验（远端只读或 403/50 时自动降级为设备本地歌单兜底）、星标同步，以及持久化优先的 Scrobble / Now Playing 断网补发队列。

### 2. 离线优先曲库与可定制资料库
- **Room v15 单一可信源（SSOT）**：结合 **Paging 3 (`RemoteMediator`)** 分页加载与 **FTS4** 本地全文检索，曲库浏览与搜索即时响应。
- **可编辑分类与多视图浏览**：支持资料库分类自由排序与显隐（含「已下载与缓存」入口）、专辑网格/列表视图切换、常驻贴边字母快速索引条与本地文件夹目录树直览。
- **双层缓存隔离与按音源精细管控**：严格区分「边听边存 `SimpleCache`」与「永久离线下载文件」，支持跨音源完整曲目字节缓存复用、按音源查看缓存占用明细及「仅清理当前音源 / 清理全部音源」按需清理，清理或限容时 100% 保护离线曲目、设备本地歌单与歌词偏移。

### 3. 本地无损曲库扫描器
- **独立 0-Compose 扫描引擎**：支持多文件夹扫描、4 路并行元数据解析与增量缓存复用。
- **Poweramp 风格扫描规则**：支持多值艺人词边界分隔符、`UnSplit` 艺人白名单、非 Unicode 旧标签编码自动/手动切换，以及散落单曲归类与封面回退。
- **无损、DSD 与分轨支持**：支持 `.cue` 虚拟分轨切片、FLAC 内嵌 `CUESHEET`、`.m3u` 歌单与 `.dsf`/`.dff` 发现解析；内置基于 **Media3 `decoder_ffmpeg` + FFmpeg 8.1.2 (LGPL-2.1-or-later)** 的软件音频解码器，覆盖 FLAC、ALAC、WavPack、APE、Opus、Vorbis、AAC、MP3、AC-3 / E-AC-3、DTS 与 TrueHD 等格式，并支持纯 Kotlin DSD-to-PCM / DoP v1.1 与原生 WAV/PCM 管线。

### 4. Media3 高保真音频引擎与低功耗后台播放
- 前台 `MediaLibraryService` 与 Compose UI 严格解耦，支持 **AAudio / AudioTrack / Android 14+ Bit-Perfect** 输出与 **Direct 模式 S24→S32 无损整型位深与采样率保留**，兼顾 32 段 PEQ / Crossfeed / Limiter / TPDF Dither DSP 链与外设独立配置。
- **低功耗息屏后台播放**：息屏自动切换 5 秒合并时钟轮询、智能路由低功耗 `AudioTrack` 并在暂停时释放副播放器唤醒锁，长时间后台听歌低发热省电。
- 支持 **Gapless 无缝播放**、**ReplayGain** 响度平衡、**Crossfade** 淡入淡出、倍速/变调、睡眠定时器、可持久化恢复的播放队列与 **Android Auto** 车载媒体浏览。

### 5. 120Hz 零重组动态逐字歌词
- 支持 **TTML / ELRC / YRC / QRC / LRC** 及 OpenSubsonic `songLyrics` v2 逐字/多声部歌词（主唱、和声、背景人声分离），并支持用户按需开启 **LRCLIB** 与 **AMLL (`amll-dev/amll-ttml-db`)** 外部在线歌词源（仅运行时拉取，不内置歌词资产）。
- **120Hz 零重组渲染与精雕排版**：切行零额外重组、PLL 平滑锁相时钟、动态规划均衡换行与中英文微距排版、点击行乐观预览跳转、节奏自适应弹簧滚动、长音节柔和辉光、单曲时间偏移微调、双 5 秒自动隐藏焦点模式与歌词分享卡片。
- 可选状态栏歌词广播（默认关闭，支持 Lyricon / Lyric-Getter / SuperLyricApi）。

### 6. Mochi Compose iOS 26 界面、Liquid Glass 光学与 120Hz 动效体系
- **全量 iOS 26 控件与连续几何**：基于 [`feice11/mochi-compose`](https://github.com/feice11/mochi-compose) 构建全应用 iOS 26 控件与 G2 同心圆角几何（`MochiContinuity` / `MochiConcentric`）、全局 **Cresto** 越界阻尼回弹、**16 段防色带平滑渐变**（`MochiSmoothGradient`）、顶部灵动岛提示（Dynamic Island Toast）、四态主题平滑揭开动效与 **Ionicons** 图标基线。
- **共享 `0.5x` 液态玻璃光学与 120Hz 流畅度**：Android 14+ 实时光学液态玻璃折射透镜与背景深浅自适应反色（保留关闭模糊时的内部静态磨砂回退）、底栏多胶囊共享单条 `0.5x` 离屏融合模糊带、单 Pass 解析式 `erfc()` AGSL 封面无缝高斯投影、AGSL 封面流体渐变背景，以及高频列表硬件圆角裁切快路径。
- **独立果冻弹性物理与交互细节**：**MiniPlayer 长按直开滑选快捷菜单**与单容器连续果冻形变、分体底栏双弹簧拖尾滑块与 4 态搜索无缝变形、卡片锚点原位齐边展开液态菜单、沉浸式专辑/艺人详情页与悬浮设置中心。

### 7. 隔离音源插件运行时（纯开源宿主，零内置第三方音源）
- **多文件模块化 `.zip` / `.wlxplugin` 插件包与单文件脚本双兼容**：原生支持模块化 `.zip` / `.wlxplugin` 插件包（含 `plugin.json` 声明式清单、`icon.png` 自定义光栅图标、`locales/*.json` 外置多语言与**零构建原生相对 `require('./...')`**，支持从旧单文件 `.js` 同名原地无损升级并 100% 保留登录态），同时完全向后兼容存量单文件 MusicFree `.js` 与 LX Music v2.0+ 脚本。
- **系统级进程隔离、强制网络白名单与流控保护**：用户按需导入的插件运行于独立 `isolatedProcess`（`:source_sandbox`）QuickJS 沙箱进程（按模块内容 SHA-256 预编译字节码 LRU 缓存，仍保持每次调用纯净隔离 VM），内核剥离网络与文件权限；受单次 3 秒 / 总计 20 秒双看门狗、32 MiB 堆 / 1 MiB 栈、`.zip` 解压安全红线（`<= 4 MiB` / `64` 文件 / 禁二进制与 Zip Slip / 图标 `<= 128 KiB`）、强制 `networkPolicy` 域名白名单与逐跳重定向/SSRF 防护、跨主机敏感头剥离、更新增权差异确认、按插件并发与 HTTP 429 `Retry-After` 退避、匿名请求 Cookie 隔离及同曲单飞去重保护。
- **全功能曲库同步、一级播客与灵活声明式扩展**：兼容 MusicFree CommonJS 一级音源插件（含无损 `sourcePayloadJson` 透传、声明式 `requestHeaders` 与 `{size}` 封面缩放、HTTP 403/410 自动刷新、结构化逐字歌词 JSON / YRC、`fetch` / `AbortController` 与 `locales/*.json` / 内联 `i18n`）、可选 LX Music v2.0+ 高音质增强器挂载与原生 Mochi 三态登录（匿名扫码与相册保存 / 隔离 WebView / 类型化 `userVariables` 表单与 `SETUP_REQUIRED` 一键跳转）；支持纯内存零 Room 污染的账号资料库同步（我喜欢的音乐 / 自建与收藏歌单 / 收藏专辑 / 关注艺人 / 最近播放）、艺人详情多页全量专辑分页、主页首卡官方每日推荐、搜索联想与双向收藏/歌单重命名/曲目排序；**原生支持一级播客（Podcast & Episode）**——覆盖播客/单集搜索、播客详情与最新/最早排序、双向订阅与资料库/收藏同步、单集断点续播、`-15s / +30s` 跳跃、最高 `3.0×` 倍速、无歌词自动展示 **Show Notes 单集简介**，并自动绕过 LX 增强器与音乐推荐隔离；提供**灵活插件扩展框架**，允许插件通过声明式清单与钩子自由扩展自定义资料库栏目（17 枚安全策划 Mochi 图标、最多 12 栏、支持挂入「收藏」）、隐藏多余内置资料库分类、追加自定义搜索标签（最多 6 栏）及组合声明式主页货架；支持 24 小时节流检查更新与确认式 `weilox://install-plugin` Deep Link，并在正在播放页「信号路径」顶置**液态玻璃音质上限菜单**（`Hi-Res` / 无损 / 极高 / 标准 / 流畅，与设置页 1:1 双向同步并支持原位无缝切流）。
- **零泄漏安全存储与版本化原子安装**：插件安装包采用版本化目录原子切换与启动期未完成事务恢复；插件 Cookie（自动去重与父域收敛）、`userVariables` 与加密 KV `env.storage`（`kv_storage.enc`）按插件隔离并经 Android Keystore AES-256-GCM 加密存放于 `noBackupFilesDir`，绝不纳入云同步或 Backup v5 备份。完整规范与工具见独立仓库 [**WeiloX-Plugin-SDK**](https://github.com/KevinChen222/WeiloX-Plugin-SDK)、[《WeiloX 音源插件开发指南》](./docs/PLUGIN_DEVELOPMENT_GUIDE.md) 与 [`docs/plugin-sdk/demo-plugin-pkg/`](./docs/plugin-sdk/demo-plugin-pkg/plugin.json)。

### 8. 桌面小组件、四款图标切换与可选分项备份 v5
- 提供 **Glance 2×2 / 4×2** 桌面小组件、App Shortcuts、**四款自适应与主题桌面图标切换**（默认 **`8MAN-W2`**，可选 `8MAN-N` / `8MAN-W` / `8MAN`，支持升级自动收敛防双图标），以及基于系统存储访问框架（SAF）的**六大分类可选备份与恢复（v5）**：导出与恢复均支持按需勾选「外观与界面偏好 / 音频、音质与 Hi-Fi / 音乐服务器配置 / 本地曲库目录 / 已安装插件清单（可选包含无凭据本地 `.zip` / `.js` 插件包，默认关闭） / 每日推荐与听歌画像」，完整兼容 v1–v4，且绝不导出任何插件 Cookie、Token 或变量凭据。

### 9. 原生 ADB 自动化、可观测性诊断与插件接口测试框架（`:core:automation`）
- **默认关闭、正式版可用、零额外静置开销**：通过应用内「设置 → 系统 → ADB 测试会话」显式开启，仅接受 `adb shell`（UID `2000`）调用，支持 12 项独立细粒度权限、私密 `noBackupFilesDir` 按需预授权、防自提权守卫（`SelfElevationGuard`，禁止自动化自行扩大权限或预授权高危写/播放/桥接作用域）及关闭期零帧回调。
- **UI 自动发现、导航与多维诊断采集**：提供 `/v1/capabilities`、`/v1/targets`、`/v1/actions`、`/v1/tools`、`/v1/diagnostics/sources` 能力自描述发现接口（电脑端无需安装专用 CLI），支持 `plan` / `goto` / `act` / `wait` / `assert` 语义化操作，以及 `trace`（结构化增量帧/步骤/日志时间轴）、`shots`（关键节点无损截图）与 `video`（无弹窗 `screenrecord` + `MediaExtractor` 零解码 PTS 对齐）64 KiB 流式诊断 ZIP 打包。
- **面向插件开发者与 AI Agent 的插件自测闭环**：内置二进制 `ContentProvider` 干跑预览与同版本热重载安装，提供 12 项 `plugin.*` 自动化测试工具（`contract` / `runtime` / `integration` 三层严格分离、覆盖全量 49 项主钩子 + 2 项 LX 动作、9 套内置套件、不透明 `entityRef` 链式实体流转、宿主歌词解析核对、带自动队列/进度恢复的真实 Media3 起播/Seek 测试、限流熔断与脱敏报告导出），以及可选本地 Loopback MCP 协议桥接。详见 [《ADB 自动化与诊断指南》](./docs/ADB_AUTOMATION_GUIDE.md) 与 [《插件自动化测试指南》](./docs/PLUGIN_TESTING_GUIDE.md)。

---

## 音源插件扩展与社区开发

> [!IMPORTANT]
> **WeiloX 仅作为纯开源播放器宿主与隔离脚本运行时，不内置、不提供、不托管任何第三方平台脚本或音源接口；所有插件均由社区或用户自主开发并按需导入。**

如果你希望为自建音频服务、开源曲库或自定义数据源编写适配插件，**强烈建议直接使用官方独立插件工具包（无需克隆整个 Android 宿主工程）**：

### 官方独立插件 SDK（推荐）

- **[WeiloX-Plugin-SDK（`KevinChen222/WeiloX-Plugin-SDK`）](https://github.com/KevinChen222/WeiloX-Plugin-SDK)** — 面向插件开发者与 AI Agent 的独立插件开发、校验、打包与真机测试工具包：
  - **6 套开箱即用模板**：`standard`（标准 ZIP）、`minimal`（精简搜索）、`advanced`（认证与分页）、`typescript`、`podcast`（一级播客）与 `lx-enhancer`（LX 增强器），配专项示例（`examples/recipes`）、JSON Schema、TypeScript 声明与 AI Agent 协作检查点手册（`AGENTS.md`）。
  - **一键脚手架、离线 QuickJS 校验、契约测试与打包**：从 [WeiloX-Plugin-SDK Releases](https://github.com/KevinChen222/WeiloX-Plugin-SDK/releases) 下载带运行库的发行包（需 Python 3.10+ 与 JDK 17），即可完成全流程离线开发与原生 ADB 真机热更新联调：
    ```bash
    python3 tools/sdk.py new standard ../my-plugin --id org.example.myplugin
    python3 tools/sdk.py verify ../my-plugin/plugin
    python3 tools/sdk.py contract ../my-plugin/plugin --json
    python3 tools/sdk.py pack ../my-plugin/plugin ../my-plugin/my-plugin.zip
    ```

### 宿主仓库内置规范与开发工具

- **[WeiloX 音源插件开发指南（`docs/PLUGIN_DEVELOPMENT_GUIDE.md`）](./docs/PLUGIN_DEVELOPMENT_GUIDE.md)** · **[English Guide](./docs/PLUGIN_DEVELOPMENT_GUIDE.en.md)**（100% 独立自包含宿主契约规范）：
  - **模块化 `.zip` / `.wlxplugin` 插件包（推荐）**：`plugin.json` 清单规范、自定义 `icon.png`、`locales/*.json` 外置多语言、零构建原生相对 `require('./...')`（`.js`/`.cjs`/`.json` 与循环引用）、`4 MiB / 64 文件 / 禁二进制` 安全红线，以及单文件 `.js` 同名无损原地升级保留登录态。
  - **沙箱边界与网络安全**：`:source_sandbox` 隔离进程、按模块 QuickJS 字节码缓存与双看门狗、强制 `networkPolicy` 逐跳重定向/SSRF 校验、更新增权确认、Keystore AES-256-GCM 凭据与 `env.storage` 加密 KV 隔离。
  - **全量 49 项主音源钩子 + 2 项 LX 增强器动作**：涵盖搜索、歌单/专辑/艺人多页分页、`getMediaSource`（progressive / HLS / DASH / SABR v1 点播音频 + MediaDrm `acquireDrmLicense`）、`audioByteCachePolicy` 与 URL `cacheControl` 解耦、结构化逐字歌词 JSON / YRC、一级播客与声明式资料库/搜索/主页扩展、账号资料库与三态认证（`userVariables` / `webAuth` / `qrAuth`）、完整沙箱 Shims 及 10 项标准 `PluginErrorCode`。
- **[插件自动化测试指南（`docs/PLUGIN_TESTING_GUIDE.md`）](./docs/PLUGIN_TESTING_GUIDE.md)** 与 **[ADB 自动化与诊断指南（`docs/ADB_AUTOMATION_GUIDE.md`）](./docs/ADB_AUTOMATION_GUIDE.md)**：原生 ADB 干跑预览、同版本热更新、12 项 `plugin.*` 接口测试、不透明 `entityRef` 串联、脱敏日志/诊断包与 Loopback MCP 完整协议。
- **仓内净室契约与 Gradle 校验 CLI（`docs/plugin-sdk/`）**：
  - **[`plugin.manifest.schema.json`](./docs/plugin-sdk/plugin.manifest.schema.json)** & **[`weilox-plugin.d.ts`](./docs/plugin-sdk/weilox-plugin.d.ts)**：Draft-07 清单 Schema 与完整 TypeScript / JSDoc 类型声明。
  - **[`demo-plugin-pkg/`](./docs/plugin-sdk/demo-plugin-pkg/plugin.json)**（`v1.2.0`，12 文件，完整导出全部 49 项主钩子）及 **[`demo-plugin.js`](./docs/plugin-sdk/demo-plugin.js)**：100% 合成数据、零网络依赖，支持宿主仓库内直接运行真实 JVM QuickJS 校验、离线契约测试与打包：
    ```bash
    # 离线 QuickJS 静态与沙箱校验（支持目录、.zip/.wlxplugin 或单文件 .js）
    ./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin-pkg --no-daemon

    # 离线 JVM 契约测试（输出与设备端共享的 PluginTestRunReport JSON）
    ./gradlew :core:plugin-runtime:testPluginContract -PpluginFile=docs/plugin-sdk/demo-plugin-pkg --no-daemon

    # 校验并一键打包为干净的 .zip 插件包
    ./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=docs/plugin-sdk/demo-plugin-pkg -PoutputZip=/tmp/demo-plugin.zip --no-daemon
    ```

---

## 模块架构（21 个 Gradle 模块）

项目按领域与依赖方向严格分层，契约接口、ADB 自动化引擎、隔离插件运行时、容器解析、音视频播放、歌词解析、本地扫描与底层物理引擎均保持清晰的边界隔离：

| 模块 | 职责说明 |
| :--- | :--- |
| `:app` | 应用主壳、导航与页面、ViewModel、插件管理与三态登录 UI、ADB 自动化宿主 SPI 与设置页、Glance 小组件、App Shortcuts 与 SAF 备份 v5 |
| `:core:common` | 0-Compose 跨模块共享协程限定符、安全挂起捕获（`runSuspendCatching`）与零开销诊断门控（`DiagnosticsGate`） |
| `:core:automation` | 0-Compose 原生 ADB 自动化与可观测性框架：会话/预授权与防自提权、五大可扩展注册表、页面发现与导航引擎、诊断时间轴与流式 ZIP、插件测试编排器与零依赖 Loopback MCP 桥接 |
| `:core:model` | 纯 Kotlin JVM 领域模型（0 Android 依赖），包含曲库、服务器/插件标识、音质、Hi-Fi、播放队列与歌词值对象 |
| `:core:source` | 纯 Kotlin JVM 音源与插件测试抽象契约（0 Android 依赖），定义 `MusicSource`、`PluginManager`、`SourceRegistry`、三态认证与 49+2 插件测试共享 Schema |
| `:core:plugin-runtime` | 0-Compose 隔离插件运行时：`isolatedProcess` QuickJS 沙箱、版本化原子热装、宿主 OkHttp 代理、流控与限流状态库、MusicFree/LX 适配器、Keystore AES-256-GCM 存储及离线契约校验 CLI |
| `:core:recommendations` | 纯 Kotlin JVM 每日推荐排序器与离线评估器（0 Android 依赖） |
| `:core:media-container` | 纯 Kotlin JVM 媒体容器解析（0 Android 依赖），包含 ISO BMFF、WAV 内嵌封面、FLAC `CUESHEET`/`PICTURE` 与 DSD 头部读取 |
| `:core:subsonic` | OpenSubsonic REST 客户端、动态鉴权、Keystore 凭据加密、TOFU TLS、双地址容灾、共享 OkHttp 池与独立插件媒体池 |
| `:core:database` | Room v15 本地数据库（SSOT，含 `sourcePayloadJson`）、Paging 3 `RemoteMediator`、FTS4 全文检索、迁移脚本与本地歌单兜底 |
| `:core:playback` | 0-Compose 的 Media3 `MediaLibraryService`、Subsonic/插件复合流解析、AAudio/Bit-Perfect、低功耗后台播放、DSP、DSD/WavPack/APE 与 FFmpeg 解码 |
| `:core:local-scanner` | 0-Compose 本地多文件夹扫描、4 路并行元数据解析、Poweramp 风格分隔/编码规则与 `.cue`/`.m3u`/`.dsf`/`.dff` 解析 |
| `:core:lyrics` | 0-Compose 歌词解析器（TTML/ELRC/YRC/QRC/LRC）、多源提供者链路（OpenSubsonic/插件/内嵌/AMLL/LRCLIB）、Room 缓存与 `PluginLyricsParseInspector` |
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
| **`[Bug]` 缺陷反馈** | 崩溃、卡顿、音频播放/解码异常、UI/动效错位、同步或备份异常 | 1. **WeiloX 版本号**（如 `v2.0.x`）<br>2. **设备型号与系统版本**（如 Android 15 / 定制系统版本）<br>3. **音源类型与服务端/插件版本**（Navidrome / OpenSubsonic / 本地曲库 / 插件名称与版本）<br>4. **详细复现步骤与复现概率**（必现 / 偶现频率）<br>5. **实际表现 vs 预期表现** | - **UI / 视觉 / 动效问题**：附完整截图或短录屏<br>- **崩溃 / 播放 / 插件 / DRM / SABR 故障**：附应用内脱敏导出的诊断日志 |
| **`[Feat]` 功能建议** | 新交互、新设置项、体验优化与动效增强 | 1. **具体使用场景与痛点**（为什么需要该功能）<br>2. **期望的交互方式与边界行为**（说明在 Navidrome / 本地曲库 / 插件音源下的预期表现）<br>3. **是否影响现有默认行为** | - 涉及 UI 或动效调整时，附参考图、草图或短视频 |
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
