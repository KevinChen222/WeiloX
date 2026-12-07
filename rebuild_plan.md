# WeiloX × Mochi Compose（iOS 26 基线）一周重构方案

> **重构进度（✅ 全部 7 轮已完工交付，`v2.0.0` / `versionCode = 65`）**：第一轮（Day 1，`v1.58` / `versionCode = 59`，§1.3 **选项 1 已拍板锁定**）、第二轮（Day 2，`v1.59` / `versionCode = 60`，全局 iOS 26 圆角/弹簧/主题/图标/高光形变底座与 0 裸字符图标）、第三轮（Day 3，`v1.60` / `versionCode = 61`，全仓原子控件 Mochi 化与 `AmElasticSlider` 橡皮筋升级、0 M3 原子控件残留）、第四轮（Day 4，`v1.61` / `versionCode = 62`，全仓 Mochi 按钮/分段/芯片收口与 0 M3 按钮残留、底栏双弹簧拖尾升级、`Ios27Menu` `32dp`/`22dp` 与 5 重防误触对齐、漏网长按菜单补齐）、第五轮（Day 5，`v1.62` / `versionCode = 63`，全仓弹窗 Mochi 化与 `holdToConfirm` 危险确认、全局灵动岛 `WeiloMochiToastHost` 与切服/切线连切变形、7 大分组列表统一 `26dp` `WeiloMochiListSection`/`52dp` `WeiloMochiListRow`、0 `AlertDialog`/0 `Toast.makeText`/彻底删除 `AmM0Theme`）、第六轮（Day 6，`v1.63` / `versionCode = 64`，资料库 `26dp` G2 编辑卡与 `MochiCheckCircle` 保留拖拽排序、`MochiIndexBar` 全量替换并扩展至单曲页 400k 级 SQLite 偏移秒跳、主页 `MochiPullRefresh` 彻底移除 M3 `PullToRefreshBox`、全仓按压高光补漏与 `:core:lyrics-ui` 浮卡/分享卡 Mochi 对齐）与第七轮（Day 7，**`v2.0.0` / `versionCode = 65`**，全局分级 `ProvideMochiOverscroll` 与移除 6 页旧 `amElasticPullStretch`、#19 `MochiSmoothGradient` 与局部 `mochiScrollFadeMask` 升级、#20 `WeiloThemeRevealHost` 四态主题揭开与第 2 帧系统栏极性同步、分段胶囊固定槽位几何防文字漂移、设置开关行无阴影框与全仓硬件圆角/惰性高光/设置页零离屏重录深度性能优化）均已全部完成 ✅。
>
> 本文档为 **WeiloX** 全面引入 [`feice11/mochi-compose`](https://github.com/feice11/mochi-compose) 作为 iOS 26 组件与动效统一开发基线的 **7 天可执行重构方案**。全案基于 WeiloX 现行 16 模块代码库（基线 `1.57` / `versionCode = 58`）与 `mochi-compose`（`v0.3.0` / `0.4.0-SNAPSHOT`）源码逐项盘点编制，覆盖架构边界、合规决策、全局规范、20 项核心需求、16 项隐性遗漏点、7 天排期与质量红线验收标准。

---

## 1. 重构总览与架构基线决策（iOS 26 × Mochi Compose 标准）

### 1.1 依赖与接入策略对比与推荐

`mochi-compose` 发布 4 个 Android Library 模块（组 ID `io.github.feice11`，均开启 `explicitApi()`，内置 `consumer-rules.pro` 与 `baseline-prof.txt`，**零 `material3` 依赖**，可与现有 Material 3 代码渐进共存）：
- `io.github.feice11:mochi-compose:0.3.0`（核心组件、G2 几何、弹簧、液态玻璃、融球、越界回弹、遮罩）
- `io.github.feice11:mochi-ios:0.3.0`（iOS 26.5 UIKit 语义色板 `IosPalette`、`MochiIosTheme`、`iosMaterials`）
- `io.github.feice11:mochi-icons:0.3.0`（Ionicons 8.1.0 MIT，515 基础图标，约 612 KB 压缩文本资产）
- `io.github.feice11:mochi-nothing`（Nothing OS 外观，WeiloX **不引入**）

| 接入策略 | 核心优势 | 局限与风险 | 适用定位 |
|---|---|---|---|
| **方案 A：Maven Central 直接依赖**（`mochi-compose` / `mochi-ios` / `mochi-icons`） | 接入成本最低、自带 R8 规则与 Baseline Profile；减少仓库源码体积。 | 无法直接向内部注入自定义补丁（如 `DropdownOverlay.kt` Cover 模式原按钮防误触补丁）；若 `0.3.0` 预编译字节码与 Compose `1.11.2` 出现 ABI 差异无法源码重编；需前置确认 GPLv3 与专有着色器合规性（见 §1.3）。 | **Day 1 快速验证原型**（尤其 `mochi-icons` 与 `mochi-ios`） |
| **方案 B：固定 Commit 的 Composite Build**（`includeBuild("third-party/mochi-compose")` 或 Git Submodule） | **直接使用 WeiloX 的 Kotlin `2.3.21` + Compose `1.11.2` 源码编译**，彻底消除跨 BOM ABI 风险；可维护极薄的定制补丁（如 #6 菜单锚点防误触、#1 专有着色器净室替换）；独立 Git 目录保持清晰版权与协议边界。 | 首次冷编译增加约 150 个 Kotlin 文件（受 Gradle 构建缓存保护，增量构建影响极小）；需自行定期同步上游 tag。 | **推荐生产基线**（尤其需打 #6 菜单补丁或处理 §1.3 许可裁剪时） |
| **方案 C：整库源码拷贝入 `:core:*`** | 表面可任意删改。 | 150+ 高度耦合文件（`MochiBackdrop.kt` 1373 行、`DropdownOverlay.kt` 1187 行、`MochiEdgeBlur.kt` 1251 行）维护成本极高，且**严禁将专有许可的 `liquid.refract.im` 着色器源码混入 GPLv3 主源码树**。 | **否定**（仅允许参考轻量纯数学思想） |

**推荐落地架构（薄适配层 + 严守 16 模块 DAG 边界）**：
1. **依赖落位**：
   - 将 `mochi-compose`、`mochi-ios`、`mochi-icons` 统一接入 **`:core:designsystem-am`**（`implementation` 封装内部实现，仅对跨模块必需的极少类型显式导出或通过 WeiloX 门面类型暴露），**绝不**污染 0-Compose 纯引擎模块（`:core:model`、`:core:media-container`、`:core:subsonic`、`:core:database`、`:core:playback`、`:core:lyrics`、`:core:local-scanner`）及 Layer-0 数学核 `:core:jelly`。
   - **`:core:liquidglass`** 继续作为全仓唯一直接接触 `io.github.kyant0:backdrop:1.0.6` 与底层共享模糊带（`SharedBlurredBackdrop`、`FreezableLayerBackdrop`、`BackdropLuminanceSampler`）的模块；避免 `:app` 出现裸 `com.kyant.backdrop.*` 或双套并发 `Backdrop` 录制源。
   - 在 `:core:designsystem-am` 内新建 `mochi/` 薄适配子包（`WeiloMochiThemeBridge.kt`、`WeiloMochiControls.kt`、`WeiloMochiIcons.kt`、`WeiloMochiToast.kt`），统一收口品牌红、自定义字体、`OLED_BLACK`、`LocalJellyTimeScale` 慢放桥接、以及 API 29–32 降级策略。
2. **依赖形态选择**：Day 1 先以 Maven `0.3.0` 跑通编译与冒烟测试；确认需要 #6 锚点防误触补丁或 §1.3 专有着色器替换后，当日即切换为固定 commit 的 Composite Build（`settings.gradle.kts` 增加 `includeBuild("third-party/mochi-compose")` + 依赖替换）。

---

### 1.2 工具链与兼容性核查表

| 核查项 | WeiloX 锁定版本 (`gradle/libs.versions.toml`) | `mochi-compose` 版本 | 兼容结论与 Day 1 核查动作 |
|---|---|---|---|
| **AGP / Gradle** | AGP `8.13.2` / `configuration-cache=false` | AGP `8.13.2` / Gradle `8.14.3` | **完全一致（绿灯）** |
| **SDK / JDK** | `compileSdk 36` / `targetSdk 35` / `minSdk 29` / JDK 17 | `compileSdk 36` / `targetSdk 35` / `minSdk 23` / JDK 17 | **完全一致（绿灯）**，不会触发 SDK 37 / AGP 9 连锁升级 |
| **Kotlin / KSP** | Kotlin `2.3.21` / KSP `2.3.14` | Kotlin `2.3.0` | **同 2.3 主版本兼容（绿灯）**，Hilt `kotlin-metadata-jvm:2.3.21` 无冲突 |
| **Capsule / Backdrop** | `kyant0:capsule:2.1.3` / `kyant0:backdrop:1.0.6` | `kyant0:capsule:2.1.3` / `kyant0:backdrop:1.0.6` | **版本完全一致（绿灯）**，不触发 `backdrop 2.x` 的 SDK 37 硬依赖 |
| **Compose BOM** | `2026.05.01`（Compose `1.11.2`） | `2025.04.01`（Compose `1.8.0`） | **黄灯需实测**：越界回弹已使用 1.8+ `LocalOverscrollFactory`（合法）；`MochiAnimatedLazyItems.kt` 已规避 Compose 1.10+ `RectList` 崩溃；重点实测 `gesture/MochiPressRhythm.kt:121` 反射读取 `androidx.compose.foundation.gestures.ScrollableContainerNode.TraverseKey` 在 Compose `1.11.2` 中是否依然有效（源码有 `runCatching` 兜底不崩，但失效会退化为无 90ms 延迟按压） |
| **`kotlinx-collections-immutable`** | `0.4.0` | `0.5.2`（`api` 传递） | **需对齐**：将 `gradle/libs.versions.toml` 的 `kotlinxCollectionsImmutable` 升级为 `0.5.2` 并全量跑通 `verifyJvm` |
| **新增传递依赖** | 已有 `activity-compose:1.13.0` | `androidx.graphics:graphics-shapes:1.1.0`、`com.materialkolor:material-color-utilities:4.1.1` | 均为纯工具库，无版本冲突 |
| **API 29–32 降级** | `minSdk = 29`（`FEATHER_STATIC` 回退） | 全 12 个 AGSL `RuntimeShader` 严格受 `SDK_INT >= 33` 守卫 | **绿灯**：API 29–30 具备硬件软阴影、`LinearExtendedSrgb`、`PixelCopy` 主题揭开（G2 Path + `BlurMaskFilter`）、纯色/羽化玻璃降级；API 31–32 具备 `RenderEffect` 模糊与物理屏幕圆角；API 33+ 全量 AGSL；支持 `MochiGraphics.level = Mid` 主动省电降级 |
| **R8 Full Mode & APK 体积** | `arm64-v8a` Release `< 30 MB` | 自带 `consumer-rules.pro` 保留反射符号；`mochi-icons` 文本资产 612 KB | **需 Day 1 / Day 7 实测体积增量**：预计增量约 `0.9 ~ 1.4 MB`，需检查 `app-arm64-v8a-release.apk` 仍在 30 MB 红线内且 Release R8 不误删 `ScrollableContainerNode` 字段 |

---

### 1.3 重要合规风险提示（开工前必拍板）

> [!CAUTION]
> **GPLv3 与第三方专有液态玻璃着色器许可冲突风险（高优先级阻断项）**
>
> - **WeiloX 开源协议**：`GPL-3.0-or-later`（内置 FFmpeg 8.1.2 为 `LGPL-2.1-or-later`）。GPLv3 要求整个组合作品以兼容 GPLv3 的开源条款分发完整对应源码，**不允许与专有/非开源闭源组件静默混编分发**。
> - **`mochi-compose` 许可分层**（核查自上游 `LICENSE` 与 `THIRD_PARTY_NOTICES.md`）：
>   1. **完全兼容 GPLv3（绿灯）**：`mochi-compose` 其余全部框架与组件（**Apache-2.0**）、`mochi-ios`（**Apache-2.0**）、Cresto 越界回弹（**Apache-2.0**）、`kyant0:capsule` / `kyant0:backdrop`（**Apache-2.0**）、`mochi-icons`（Ionicons 8.1.0，**MIT**）。
>   2. **存在专有许可限制（红灯）**：`mochi-compose` 中以下 **5 个文件**移植自 `liquid.refract.im`，`THIRD_PARTY_NOTICES.md` 明文声明其为 **Proprietary / 非开源**（仅原作者授权 `mochi-compose` 发布）：
>      - `mochi-compose/src/main/java/ui/feice/mochi/effect/glass/engine/LiquidShaders.kt`
>      - `mochi-compose/src/main/java/ui/feice/mochi/effect/glass/engine/LiquidRecipe.kt`
>      - `mochi-compose/src/main/java/ui/feice/mochi/effect/glass/engine/LiquidPress.kt`
>      - `mochi-compose/src/main/java/ui/feice/mochi/effect/glass/engine/LiquidTracks.kt`
>      - `mochi-compose/src/main/java/ui/feice/mochi/effect/glass/MochiGlassGroup.kt`（绽放编排部分）
> - **受影响范围**：仅涉及 Mochi 内置液态玻璃着色器渲染管线与 `MochiGlassGroup`；其余 19 项（G2 圆角、弹簧、开关、滑块、输入、菜单结构、弹窗、Toast、分组列表、索引条、下拉刷新、加载器、图标库、按压高光、橡皮筋形变、越界回弹、渐进遮罩、主题切换揭开动画）**全部为 Apache-2.0 / MIT 开源合规**。
> - **开工前可执行拍板选项（已拍板锁定：选项 1）**：
>   - **选项 1（✅ 已拍板锁定，最彻底且长期稳健）**：采用 **方案 B（Composite Build `third-party/mochi-compose`）**，在裁剪目录中彻底移除上述 5 个专有着色器文件，以纯 Apache-2.0 的 `kyant0:backdrop:1.0.6` 净室实现 Mochi 玻璃渲染管线并暴露 `LocalMochiGlassTuning` 与 `:core:liquidglass` 做参数级视觉对齐（折射强度、边光、按压形变曲线与 `masterBrightnessScale` 对齐，且关闭 `250ms` 轮询亮度采样），实现 **100% Apache-2.0 / MIT 开源合规 + 复用 WeiloX 4 槽单 Pass 共享模糊带性能红利**。
>   - **选项 2（联络授权）**：联系 `feice11` 与 `liquid.refract.im` 作者，书面确认 WeiloX（GPL-3.0-or-later）通过 Maven 二进制依赖消费 `mochi-compose` 是否获得授权豁免，或在 WeiloX 许可声明中增加明确的 GPLv3 Additional Permission（链接例外条款）。
>   - **选项 3（先验证后决策）**：Day 1–Day 6 开发分支先以 Maven 依赖完成全功能对齐与视觉验收，但在**公开推送 Release APK / 打 GitHub Release Tag 前必须二选一落定选项 1 或选项 2**。

---

### 1.4 不可回退的 WeiloX 硬红线清单

以下 8 条为 WeiloX 既有 120Hz 流畅度、低功耗与升级兼容的生命线，**本次重构任何改造不得突破**：

1. **底栏 4 槽单 Pass 共享模糊带 + 单 Pass 录制**：必须保留 `core/liquidglass/.../optics/LiquidSharedBlurredBackdrop.kt`（`LocalSharedBlurredBackdrop` 最多 4 槽不相交胶囊、单条 `0.5x` 离屏模糊 + 单 Pass `LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL`，将离屏层 4→1）及 `FreezableLayerBackdrop`（单 Pass 录制回放 + `layer0DrawEpoch` 活跃门控 + 原地切换 `enabled` 不断手势）。**严禁**将底栏三胶囊退化为各自独立的 `drawBackdrop` 离屏 Pass。
2. **事件驱动零滚动采样的动态极性系统**：必须保留 `core/liquidglass/.../optics/BackdropLuminanceSampler.kt`（滚动停 320ms 去抖 + 650ms 冷却 + `24×8` ROI 探针 + WCAG 对比度 + `[0.46, 0.55]` 迟滞 + `760ms` 渐变 + `BackdropTransitionPreviewSession` 零回读预览 + API 29–32 异步 `PixelCopy`）。**严禁**替换为 `MochiGlass(adaptive = true)` 的 `250ms` 周期性轮询采样。
3. **API 29–32 优雅回退与持久化枚举兼容**：`LiquidGlassTier`（`BALANCED_HAZE`、`ULTRA_LIQUID_GLASS`、`FEATHER_STATIC`）与 `AmThemeMode`（`SYSTEM`、`LIGHT`、`DARK`、`OLED_BLACK`）枚举名持久化于 DataStore 与 `BackupManager`（`encodeBackupThemeMode`/`decodeBackupThemeMode`），**严禁改名或删除**；API 29–32 必须保持 `FEATHER_STATIC` 半透玻璃兜底与零崩溃。
4. **零重组热路径**：保留 `AmElasticSlider` 的 `value: () -> Float` 绘制期读取、`MiniPlayerMorphEngine` 的 `MorphFrameMemo`、`LyricsLineRow` 延迟读取状态、列表卡片 `Modifier.Node` 零 `composed{}` 与按需 `boundsInRoot()`、底栏跨 IME 常驻挂载（`offset` 零重组跟随键盘）。
5. **液态菜单锚点防误触与复点关闭协议**：完整守住 `REOPEN_SUPPRESSION_MS = 280L`、`LiquidMenuTapPolicy`、`0.85x` 宽触发器排除的物理窄锚点保留关闭区、`shouldClaimDragFromReservedAnchor`、开启动画 `0.45f` 门控与零全屏模糊/暗幕。
6. **底栏单流触控连续性与静止零采样**：保留 `AmLiquidGlassPrimaryTabCapsule` 跨展开/滚缩态单一持久 `pointerInput`（滚缩态长按 `160ms` 或右滑 `>= 10dp` 不抬手直接展开并进入实时滑选）与 `externalRestingMask` 静止态 0 背景采样。
7. **Apple Music 领域专属资产**：保留 22+ 枚 Apple Music 播控/无损/杜比/歌词专属图标、`AmPlayPauseMorphIcon`/`AmSkipRibbonIcon` 亚像素几何变形、`LocalAmCustomFontFamily` 字体传递、`AmImmersiveColorBackdrop` 主题无关专辑封面沉浸背景。
8. **性能、功耗与体积验收红线**：前台静置 3–5s `dumpsys gfxinfo` 帧数 `≈ 0`、`top -H` 逐线程 CPU 归零、`logcat` `0` 崩溃 / `0` ANR / `0` 条 `SQLiteConnectionPool` 阻塞警告、主页上下/横滑 `framestats` 无退化、Release `arm64-v8a` APK `< 30 MB`、单服跨线路并发 `<= 4`。

---

## 2. 全局 iOS 26 统一开发规范（后续所有功能与重构的强制基线）

本规范自本次重构起成为 WeiloX 全部现有页面与未来新功能的强制设计开发标准。

### 2.1 圆角与连续曲率规范（`MochiContinuity` + `MochiConcentric`）

- **底层曲线统一**：全仓废止非连续 `RoundedCornerShape` 用于圆角卡片/封面/面板（特别是 `ListenNowScreen.kt:651-652` 的 `HeroCardShape = RoundedCornerShape(16.dp)` 与 `HomeArtworkCardShape = RoundedCornerShape(10.dp)`），统一使用 **`MochiContinuity` 驱动的 G2 连续曲率形状**（`MochiRoundedRectangle(radius)` / `MochiCapsule`）。
  - *性能收益*：`MochiContinuity` 将圆弧拆为 `≤ 90°` 三次贝塞尔并对共线点微推 `1e-4` 保证 `isConvex = true` 走 Skia GPU 凸多边形快路径，叠加 128 槽 0.5px 量化 LRU 缓存，消除原生 G2 `Path` 滚动期 CPU 遮罩上传开销。
  - *硬件快路径例外*：列表海量封面小图与高速形变底栏胶囊仍可按需保留硬件 `setClipToOutline` / `drawRoundRect` 快路径，视觉半径与 G2 Token 严格对齐。
- **同心嵌套圆角公式**：所有容器与子元素强制遵守 `MochiConcentric` 规范：
  $$\text{innerRadius} = \max(\text{outerRadius} - \text{inset},\ 4\text{dp})$$
  在容器层使用 `MochiConcentricContainer(corner, padding)`，内部子块/按钮使用 `MochiConcentric.shape()` 或 `MochiConcentric.inner(outer, inset)` 自动求值，禁止拍脑袋硬写内圆角。

| 界面层级 / 控件角色 | 现行 WeiloX 半径（散落值） | 统一 iOS 26 / Mochi 标准半径 | 同心 / 同步约束说明 |
|---|---|---|---|
| **对话框卡片 (`MochiDialog`)** | M3 默认 `28.dp` / `18.dp` | **`38.dp`**（G2） | `ButtonHeight(48dp)/2 + ButtonInset(14dp) = 38dp`，与底部胶囊按钮严格同心 |
| **底部弹窗 / Sheet 顶角** | `SettingsCenterSheet` `28.dp` / `LyricsControlsSheet` `24.dp` | **`32.dp`**（屏幕圆角内缩） / 独立浮卡 **`26.dp`** | 内部卡片遵循 `32 - inset` 同心收缩 |
| **液态玻璃菜单面板** | `ContextMenuHost` `34.dp` / `AmShapes.ContextMenu 18.dp` | **`32.dp`**（G2） | 面板内边距 `10.dp`，行高亮与顶部快捷块同心 **`22.dp`**（同步废弃混乱的 `AmShapes.ContextMenu = 18.dp`） |
| **分组设置卡片 (`MochiListSection`)** | `14 / 16 / 18 / 20.dp`（5 套混用） | **`26.dp`**（`MochiListDefaults.SectionCorner`） | 列表行内图标块 `28.dp` 对应 **`6.25.dp`**（`22.37%`） |
| **提示卡 / 选择预览卡 / Popover** | `14 / 18 / 20.dp` | 弹出层 **`26.dp`**，提示/预览卡 **`22.dp`** | 对应 `MochiPopoverDefaults` / `MochiSelectFrameDefaults` |
| **主页 Hero 专辑卡** | `ListenNowScreen` `RoundedCornerShape(16.dp)` | **`16.dp`**（`AmArtworkRadii.HeroCard`，G2） | 与 `AlbumZoomTransition` 源角严格绑定 |
| **专辑页大图 / 最新发行卡** | `JellyZoomTransitionMath.DEFAULT_HERO_CORNER_DP = 12f` | **`12.dp`**（`AmArtworkRadii.DetailHero`，G2） | 专辑详情封面、`artist_latest_release_card` 共用同一常量 |
| **专辑网格卡 / 横滑卡** | `10.dp`（`HomeArtworkCardShape` / `LIBRARY_ALBUM_CARD_CORNER_DP` / `ARTIST_ALBUM_CARD_CORNER_DP`） | **`10.dp`**（`AmArtworkRadii.GridCard`，G2） | 维持高密度 Apple Music 网格比例，升级为 G2 连续曲率 |
| **列表封面缩略图 / 队列 / MiniPlayer 封面** | `6.dp` / `8.dp` / `6.5.dp` | 列表小图 **`6.dp`**、队列 **`8.dp`**、MiniPlayer 封面 **`6.5.dp`** | 保留现有紧凑视觉比例，升级 G2 |
| **按钮 / 底栏胶囊 / 搜索栏 / 开关 / 分段选择器 / Toast** | `ContinuousCapsule` / `10.dp` | **`MochiCapsule`**（全胶囊） | 单行输入框 `MochiCapsule`（`48.dp` 高），多行撑高时锁定半径 **`24.dp`**；分段控件外轨与内滑块均为 `MochiCapsule` |
| **音质小徽标（无损/Hi-Res）** | `5.dp` | **`5.dp`**（G2 `extraSmall` 级） | 保持播放页精致比例 |

**`AlbumZoomTransition` 源封面圆角强同步规范（消除交接跳变）**：
- 在 `:core:designsystem-am/.../theme/AmShapesAndSpacing.kt` 新增单一真相源 `object AmArtworkRadii`（`HeroCardDp = 16f`、`DetailHeroDp = 12f`、`GridCardDp = 10f`、`ListThumbDp = 6f`），并令 `JellyZoomTransitionMath.DEFAULT_HERO_CORNER_DP` 对齐 `12f`。
- 全量替换所有硬编码字面量，确保视觉裁剪 Shape 与 `boundsRef.toAnchor(cornerRadiusDp = ...)` 读取**同一个 Float 常量**：
  - `app/src/main/kotlin/.../ui/ListenNowScreen.kt`（`HeroAlbumCard` `16f`、`AlbumHorizontalCarousel` `10f`）
  - `app/src/main/kotlin/.../ui/LibraryAlbumBrowseSection.kt`（`LibraryGridAlbumCard` `10f`、`LibraryListAlbumRow` `10f` → `AmArtworkRadii.GridCardDp` / `ListThumbDp` 保持裁剪与锚点一致）
  - `app/src/main/kotlin/.../ui/ArtistDetailScreen.kt`（`ARTIST_ALBUM_CARD_CORNER_DP` 与 `artist_latest_release_card` `12f`）

---

### 2.2 动画速度与弹簧规范（`MochiSprings` / `MochiMotionTokens` × `:core:jelly`）

所有新老组件的位移动效**严禁手写孤立 `spring(...)` 魔数**，一律从以下 iOS 26 / Mochi 编排档位选取（位置与尺寸走弹簧，透明度独立走短时长 `Fade`/`FadeOut`；同一交互中的多个子组件通过 `ProvideMochiTransition` 同起同停）：

#### A. 全局标准弹簧与时长参数表

> 刚度换算公式：$k = \left(\dfrac{2\pi}{\text{response}}\right)^2$，`bounce ≥ 0` 时 $\zeta = 1 - \text{bounce}$。

| 档位 / 符号 | 来源文件 (`mochi-compose`) | `response` / 时长 | 精确刚度 `stiffness (k)` | 阻尼比 `dampingRatio (ζ)` | 适用场景 |
|---|---|---|---|---|---|
| **`MochiMotionTokens.Page`** | `anim/MochiMotionTokens.kt` | `0.42s` | **`223.80`** | **`1.00`**（临界阻尼） | 页面侧推、标签页切换、进度条生长、下拉刷新收回 |
| **`MochiMotionTokens.Present`** | `anim/MochiMotionTokens.kt` | `0.42s` | **`223.80`** | **`0.86`**（~1% 过冲） | Sheet 升起、灵动岛 Toast 展开、搜索框展开 |
| **`MochiMotionTokens.Pop`** | `anim/MochiMotionTokens.kt` | `0.36s` | **`304.62`** | **`0.78`** | 对话框、字母索引气泡、清除按钮、小浮层弹出 |
| **`MochiMotionTokens.Control`** | `anim/MochiMotionTokens.kt` | `0.34s` | **`341.51`** | **`0.86`** | 编辑模式展开、拖动排序让位、滑动行吸附、取消按钮 |
| **`MochiMotionTokens.Settle`** | `anim/MochiMotionTokens.kt` | `0.28s` | **`503.55`** | **`1.00`**（临界阻尼） | 关闭收起、卡片高度变化、折叠箭头旋转、勾选描绘 |
| **`MochiMotionTokens.Bounce`** | `anim/MochiMotionTokens.kt` | `0.34s` | **`341.51`** | **`0.55`** | 选中框弹跳、角标冒出、收藏星标弹性 |
| **`MochiMotionTokens.PressDown`** | `anim/MochiMotionTokens.kt` | `0.22s` | **`815.67`** | **`0.62`** | 通用控件稳压按下 |
| **`MochiMotionTokens.PressRelease`** | `anim/MochiMotionTokens.kt` | `0.38s` | **`273.40`** | **`0.62`** | 通用控件松手回弹 |
| **`MochiMotionTokens.Fade` / `FadeOut`** | `anim/MochiMotionTokens.kt` | **`150ms` / `120ms`** | `FastOutSlowIn` / `FastOutLinearIn` | — | 所有透明度独立显隐（不跟弹簧拖尾） |
| **`MochiSprings.snappy(300ms)`** | `anim/MochiSprings.kt` | `0.30s` | **`438.65`** | **`0.85`** | 内容模糊切换（`MochiBlurText`）、数字滚轮、图标变形 |
| **`MochiSprings.smooth(500ms)`** | `anim/MochiSprings.kt` | `0.50s` | **`157.91`** | **`1.00`** | 大面积平滑过渡、无过冲复位 |
| **`MochiMotions.Ios27Menu`** | `anim/MochiMotion.kt` | 开/关 `0.30s` | **`438.65`** | 开 **`0.80`** / 关 **`0.90`** | 液态玻璃菜单展开/收起（`contentAt = springProgress(0.3f, 0.8f, 0.03f)`，按 `30ms` 对应弹簧进度阈值显影，跟进度不跟计时器） |
| **FlClash Dropdown Morph** | `basic/menu/DropdownMorph.kt` | 开 `450ms` / 关 `500ms` | 托盘 **`400`** / 圆角 **`324`** / 关 **`165`** | **`0.754`** / **`0.75`** / **`0.80`** | 液态菜单水滴-托盘无缝融球形变（内容 `100ms` 淡出） |
| **`TabBarState` 分段胶囊** | `basic/TabBarState.kt` | 主 `0.42s`（按住 `0.22s`） / 残影 `0.24s`（按住 `0.16s`） | **`223.80`** (`815.67`) / **`685.39`** (`1542.12`) | **`0.72`** (`0.86`) / **`0.90`** | 分段选择器与底栏双胶囊拖尾切换 |
| **`MochiFollowSpring`** | `effect/elastic/MochiElastic.kt` | 240Hz 子步长积分 | 按钮缩放 `0.26s(584)` / 跟手 `0.30s(438.65)` / 高光 `0.32s(385.5)` | `0.60` / `0.70` / `0.78` | 连续拖动与按压跟手（不断速、不跳帧） |

#### B. 与 `:core:jelly` 及 `AmMotion` 的协同定位

- **保留 `:core:jelly` 作为 Layer-0 纯数学核**（0 业务/0 M3/0 `backdrop` 依赖）：继续承担 `MiniPlayerMorphEngine`、`AlbumZoomTransitionMath`（Open `1.20/759`、Close `1.20/327`、Fling `0.95/160`）、`JellyBloomMath` 与唯一慢放缩放公式 `JellyTimeScale`（$k' = \max(k \cdot f^2,\ 0.5)$）。
- **门面对齐改造**：
  1. 在 `core/designsystem-am/.../motion/AmMotion.kt` 将通用控件弹簧对齐 Mochi 档位：`TactilePressSpring` → `PressDown/PressRelease`、`LayoutDpSpring` → `Control(0.86, 341.5)`、`SoftFadeSpring` → `Fade(150ms)/FadeOut(120ms)`、`TabLensSpring` → 对齐 `TabBarState(0.72, 223.8)`、`PagePushSpring` 保持 `0.98/310`（iOS 视差体验已深度校准）。
  2. 提供 `scaledMochiSpring(response, damping)` 辅助桥接，自动乘以 `LocalJellyTimeScale.current`（让 Debug Motion Lab `0.25x/0.5x/1.0x` 慢放同时覆盖 Mochi 控件），并统一响应 `LocalMochiReduceMotion`（系统减弱动态效果时关闭过冲、果冻、橡皮筋与揭开动画）。

---

### 2.3 光学、材质与色彩规范（`MochiIosTheme` × WeiloX 品牌红 × `OLED_BLACK`）

`mochi-ios` 内置实测自 iOS 26.5 的 `IosPalette`（默认 `tint` 为系统蓝 `#0088FF` / `#0091FF`）。在 `core/designsystem-am/.../theme/AppleMusicTheme.kt` 中构建 **`WeiloMochiThemeBridge`**，以 `IosPalette` 为中性阶层骨架，注入 **WeiloX 品牌红** 与 **`OLED_BLACK` 第四态**：

| 色彩 / 材质角色 | Light（浅色） | Dark（深色） | OLED_BLACK（纯黑 OLED） | 桥接规则与注意点 |
|---|---|---|---|---|
| **主强调色 (`primary` / `IosPalette.tint`)** | **`#FA233B`**（`brandPrimary`），文字用 **`#CC1429`**（`brandText`，满足 AA 对比度） | **`#FB5C74`** | **`#FB5C74`** | 覆盖 `iosColorScheme().primary` 与 `LocalIosPalette.tint`，替换默认 iOS 蓝为 Apple Music 品牌红 |
| **开关激活轨道 (`MochiControlPalette.switchTrack`)** | **`#34C759`**（iOS 26 原生系统绿，或经配置切品牌红） | **`#30D158`** | **`#30D158`** | **推荐保留 iOS 26 系统绿**（`IosPalette.green`），与设置页苹果原生一致性最高；危险/破坏性操作统一用 `#D70015` / `#FF4245` |
| **画布 / 分组底色 (`background` / `groupedBackground`)** | `#FFFFFF` / `#F2F2F7` | `#000000` / `#000000` | **`#000000` / `#000000`** | 与 `IosPalette` 完全对齐 |
| **分组卡片 (`surfaceContainer` / `surfaceCard`)** | `#FFFFFF` | `#1C1C1E` | **`#0C0C0E`**（保留 WeiloX OLED 深度，严禁压回 `#1C1C1E`） | 针对 `OLED_BLACK` 定制 `oledColorScheme()` 覆盖 `surfaceContainer` 与 `surfaceContainerLow` |
| **二级抬升 / 弹出层 (`surfaceElevated` / `DarkElevated`)** | `#F2F2F7` | `#2C2C2E`（浮层 `#1C1C1E`→`#2C2C2E`） | **`#16161A`** | 弹窗/菜单/Sheet 在 `OLED_BLACK` 下保持微弱层次可见度 |
| **四级标签文字 (`onSurface` / `secondaryLabel`…)** | `#000000` / `#993C3C43` / `#4C3C3C43` | `#FFFFFF` / `#99EBEBF5` / `#4CEBEBF5` | 同 Dark | 半透明标签自动叠加底色；`AmTypography` 同步桥接 `LocalAmCustomFontFamily` 至 `MochiTextStyles` |
| **分隔线与填充 (`separator` / `fill`)** | `#1F3C3C43` / `#33787880` | `#80545458` / `#5C787880` | `#2EFFFFFF` / `#3D787880` | 直接复用 `IosPalette` 半透明阶梯 |
| **材质路由 (`MochiMaterials`)** | `iosMaterials(glass = api33+, blur = true)` | 同左 | 同左 | **禁止**把 `AmImmersiveColorBackdrop`（专辑页封面取色沉浸背景）受主题色彩覆写；底栏与详情页仍消费 `:core:liquidglass` 统一亮度极性管线 |

---

## 3. 20 项核心重构需求逐项详细方案（#1 – #20 全覆盖）

### #1 液态玻璃表面 / 效果 & 按钮（按压、按压拖动、高亮）

- **Mochi 对标组件与 API**：
  - `MochiGlassSurface(material, backdrop, cornerRadius, interactionSource)`、`MochiGlassGroup` + `Modifier.mochiGlassItem`
  - `MochiButton(style = Filled | Tonal | Outlined | Text | Glass | ProminentGlass, minHeight = 48.dp, behavior)`、`MochiIconButton(size = 48.dp)`、`MochiButtonGroup(spacing = 8.dp)`、`MochiBarButton` / `MochiBarIconButton` / `MochiBarGroup`（`44.dp`）
  - 形变内核：非玻璃 `ButtonCore`（`MochiFollowSpring` `0.26s/0.60`、`pressScale = 1.08f`、`follow = 4.dp`、`yieldToScroll = true`）；玻璃按钮 `GlassFlex`（按长短边在 44dp/160dp 间插值，横向拉宽纵向压扁，配 `GlassGlowState` 14ms/60ms 光晕散开）。
- **WeiloX 现状全量盘点**：
  - `:core:liquidglass`：`LiquidGlassTuning.kt`（统一 `4.dp` 模糊、`chromaticAberration = false`）、`LiquidGlassSurface.kt`、`LiquidGlassButton.kt`、`LiquidTouchMath.kt`、`LiquidButtonGesture.kt`、`LiquidSharedBlurredBackdrop.kt`（4 槽共享模糊带）。
  - `:core:designsystem-am`：`AmPillButton`、`AmTintedPillButton`（`AmFoundationComponents.kt`）。
  - `:app`：7 处 `LiquidGlassButton`/`LiquidGlassCircleButton`、8 处 `liquidInteractiveGlass`、3 处 `liquidBackdropSurface`（`DetailCornerGlassControls.kt`、`NowPlayingGlassOverlayHost.kt`）、5 处 `liquidGlassSurface`、1 处 `onArtworkGlassPill`、**35 处 M3 `Button`/`OutlinedButton`/`TextButton`**（分布在 `AddServerScreen.kt` ×5、`LocalScannerSettingsSection.kt` ×9、`SettingsBackupSection.kt` ×7、`ServerEndpointsEditor.kt` ×3、`LocalSourceDetailScreen.kt` ×2、`SettingsCenterSheet.kt` ×2、`ServerConnectionFormSection.kt` ×2、`AppleMusicContextMenus.kt` ×2、`PlaylistEditorDialog.kt` ×1、`SettingsCacheQuotaBlock.kt` ×1、`SettingsValueControls.kt` ×1），以及 ~15 处手写扁平按钮（`ArtistDetailScreen.kt:463-537` 英雄三键与最新发行播放钮、`LibrarySongsScreen.kt:614-650` `LibrarySongsActionButton`、`ListenNowScreen.kt:965-979` Hero 播放圆钮、`AlbumDetailScreen.kt:1997,2059` 重试按钮、`CustomFontSettingsSection.kt` 导入/重置按钮）。
- **改造策略与保留红线**：
  1. **按钮全量收口**：在 `:core:designsystem-am` 提供 `WeiloButton` / `WeiloIconButton` 门面封装 `MochiButton` / `MochiIconButton`，替换上述全部 **35 处 M3 按钮**与 `AmPillButton`/`AmTintedPillButton`；列表/表单内统一开启 `behavior.yieldToScroll = true`。
  2. **补齐关键页面玻璃质感**：将 `ArtistDetailScreen.kt:463-537` 的 `[Shuffle | Play | Favorite]` 圆形三键与 `LibrarySongsScreen.kt:614-650` 的「播放全部 / 随机播放」胶囊升级为支持按压/拖拽形变与高光的液态玻璃 / `MochiButton(Tonal/Glass)`。
  3. **光学与按压对齐**：在 `core/liquidglass/.../LiquidButtonState.kt` 与 `LiquidTouchMath.kt` 对齐 Mochi `GlassFlex` 尺寸自适应形变比例与 `GlassGlowState` 光晕释放节奏；若采用 §1.3 选项 1（净室开源方案），所有 `MochiGlassSurface` 底层均路由至 `:core:liquidglass` 渲染内核，杜绝双 Backdrop 录制。
  4. **不可回退项**：严格保留 `LocalSharedBlurredBackdrop` 底栏 4 槽单 Pass、`DetailCornerGlassControls.kt` 180ms 动态极性平滑反色、`AlbumDetailScreen.kt:911` 深色封面 `BlendMode.DstOut` 镂空播放胶囊、`NowPlayingGlassOverlayHost.kt` 120Hz 绘制期光学与 API 29–32 `FEATHER_STATIC` 回退；严禁对任何玻璃表面外层套 `Modifier.clip(...)`。

---

### #2 分段选择器、底栏双胶囊与 `:core:jelly` 协同

- **Mochi 对标组件与 API**：
  - `MochiSegmentedControl(selectedIndex, onSelect, items: ImmutableList<String>, behavior = MochiSegmentedBehavior(height = 36.dp, gel = 0.6f, trail = 0.55f, pressScale = 1.14f))`
  - `TabBarState`（主弹簧 `0.42s/0.72`、按住 `0.22s/0.86`；尾随残影 `0.24s/0.90`、按住 `0.16s/0.90`；拖尾 `trail = 0.55f` + 拉伸收窄 `thin <= 16%` + 轨道微移 `4dp × 2dp` + 两端 `rubberBand(..., 0.35f)` + 静止单层/过渡双层字重交叉淡化）
  - 列表/卡片选中反馈：`MochiListRow`（滚动容器 `70ms` 防误闪 + 同步淡出上下分隔线）、`MochiSelectFrame(cornerRadius = 22.dp)` + `MochiSelectionCheck`。
- **WeiloX 现状全量盘点**：
  - **底栏双胶囊**：`AmSplitGlassBottomDock` / `AmLiquidGlassPrimaryTabCapsule` / `AmLiquidGlassSearchCapsule`（`core/designsystem-am/.../components/AmBottomChrome.kt`, `AmBottomTabCapsule.kt`, `AmBottomChromeMath.kt`），由 `AppShellBottomDockHost`（`app/src/main/kotlin/.../ui/AppShellOverlayHosts.kt:464`）承载。
  - **4 处 `AmSegmentedControl`**：`ServerConnectionFormSection.kt:239, 384`（认证方式：密码/API Key）、`ServerEndpointsEditor.kt:195, 323`（路由策略：自动/优先/锁定）。
  - **7 组手写自定义分段/芯片 + 选择卡片**：`SearchScreen.kt:541-568`（`SearchScopeFilter` 全部/艺人/专辑/歌曲）、`DownloadsScreen.kt:231, 307`（`DownloadPill` 音质/缓存配额）、`LocalTechFilterBar.kt:65-169`（`TechFilterChip`）、`LocalFolderBrowserScreen.kt:90, 299`（面包屑与 `BrowserActionPill`）、`HifiDspSheet.kt:206, 491, 593, 639`（`DspPill` 滤波器类型/外设分类/安全音量）、`PlayerExtrasSheet.kt:192, 329, 400, 463`（`ExtrasPill` 定时/淡入/倍速/EQ 预设）、`ServerEndpointsEditor.kt:653, 813`（`RouteChoiceChip`）、`SettingsValueControls.kt:48-80`（`SettingsChoices` 标签编码）、`NowPlayingFullScreen.kt:978-994`（横屏 `WidePanelPill`）、`LauncherIconSwitcher.kt:260-337`（`AppLauncherIconSelector` 3 枚图标卡）。
- **改造策略与保留红线**：
  1. **底栏双胶囊升级（增强而非推倒重写）**：保留 `AmSplitGlassBottomDock` 的 `SharedBlurredBackdrop`、4 态搜索变形与滚缩态 `44.dp` 单流长按/右滑无缝搓选；将其内部的 `AmTabLensMath` 滑块弹簧与形变算法对齐 `TabBarState`——引入双弹簧前/后沿拖尾（`trail = 0.55f`）、拉伸交叉轴收窄（`<= 16%`）、按住 `lift` 放大与越界 `rubberBand(0.35f)`、以及文字 Normal/SemiBold 连续交叉淡化，保留静止态 `externalRestingMask` 零背景采样门控。
  2. **分段控件收口**：
     - 将 4 处 `AmSegmentedControl` 以及 `SearchScopeFilter`（4 项单选）、`HifiDspSheet` PEQ 滤波器类型（`PK`/`LS`/`HS`）与外设 Tab（4 项）、`NowPlayingFullScreen` 横屏「歌词/待播清单」切换，直接迁移至 `MochiSegmentedControl`（文本单选即刻获得点击 + 按住拖拽 + 果冻拖尾）。
     - 将多选项/多行筛选组（`TechFilterChip`、`DownloadPill`、`ExtrasPill`、`RouteChoiceChip`、`SettingsChoices`）迁移至 `MochiChipGroup` / `MochiChip`（水平行自动带边缘渐隐遮罩）；`AppLauncherIconSelector` 迁移至 `MochiSelectFrame` + `MochiSelectionCheck`。
  3. **`:core:jelly` 更新方案**：不替换 `:core:jelly`，保留其 Layer-0 数学核；仅在 `AmMotion.kt` 与 `AmBottomChromeMath.kt` 中同步弹簧刚度/阻尼至 Mochi iOS 26 标准，确保所有弹簧经 `JellyTimeScale.scaleStiffness` 兼容 Motion Lab。

---

### #3 开关（Switch）与单选组（RadioButton）

- **Mochi 对标组件与 API**：
  - `MochiSwitch(checked, onCheckedChange, modifier, enabled = true, colors = MochiSwitchDefaults.colors(), gel = 0.6f, hapticProfile = MochiHapticProfile.IosLike)`
  - 特性：精确 iOS 26 `64×28.dp` 轨道 + `38×24.dp` 胶囊拇指；按住拇指放大 `1.22x × 1.34x` + `MochiGlowState`；拖动跟手 `0.12s/1.0` + 两端 `rubberBand(0.12f)` + 过中线 `haptics.tick()` + 松手 `0.36s/0.68` 回弹；静止态 `SwitchStaticGeometry` 零协程零路径分配。
- **WeiloX 现状全量盘点（共 27 处逻辑 M3 `Switch` / 11 处调用点（7 文件） + 2 处 M3 `RadioButton` 组）**：
  1. `app/src/main/kotlin/.../ui/SettingsCenterSheet.kt:944`（`SettingsToggleRow`，共驱动 **11 处**开关）：
     - `SettingsCenterSheet.kt` ×8：后台曲库同步（L832）、歌词翻译（L400）、歌词音译（L407）、状态栏歌词（L414）、锁屏歌词（L425）、LRCLIB 词库（L436）、AMLL 词库（L443）、离线播放（L460）
     - `ui/settings/AudioSettingsSections.kt:156` ×1：音频直通（Direct Bypass）
     - `ui/local/LocalScannerSettingsSection.kt:189, 197` ×2：`.m3u` 强制 UTF-8、解析 CUE 文件
  2. `app/src/main/kotlin/.../ui/downloads/DownloadsScreen.kt:206, 266`（×2）：纯离线模式、仅 Wi-Fi 下载
  3. `app/src/main/kotlin/.../ui/local/LocalFolderManagerSection.kt:481`（×1）：本地目录启用/停用
  4. `app/src/main/kotlin/.../ui/server/ServerEndpointsEditor.kt:514`（×1）：服务器线路启用/停用
  5. `app/src/main/kotlin/.../ui/ServerConnectionFormSection.kt:528`（×1，`ServerHttpToggleRow`）：允许明文 HTTP
  6. `app/src/main/kotlin/.../ui/player/HifiDspSheet.kt:165, 721`（×8）：32 段 PEQ 总开关、Mono、Limiter、TPDF Dither、ReplayGain 防削波、按外设独立配置、外设直通、外设 PEQ
  7. `app/src/main/kotlin/.../ui/player/PlayerExtrasSheet.kt:313, 432, 455`（×3）：交叉淡入淡出、锁定原音高、5 段均衡器开关
  - **顺手收口 2 处 M3 `RadioButton` 组**：`AddServerScreen.kt:480-499, 673-691`（Subsonic 音乐目录单选）、`ui/playlists/PlaylistEditorDialog.kt:264-267, 296-324`（歌单可见性：服务器私密 / 仅本设备）。
- **改造策略与保留红线**：
  - 100% 清除全仓 `androidx.compose.material3.Switch`，统一替换为 `MochiSwitch`（在 `:core:designsystem-am` 提供 `WeiloSwitch` 适配暗底透明玻璃页如 `HifiDspSheet`/`PlayerExtrasSheet` 的轨道对比度）；保留全部既有 `testTag`（如 `settings_direct_bypass`、`hifi_peq_enable_switch` 等）与 `Role.Switch` 无障碍语义。
  - 将 2 处 `RadioButton` 组替换为 `MochiListRow(checked = selected, onClick = ...)`（勾选描绘动画 + 无 Material 圆形单选框违和感）。

---

### #4 滑块（Sliders — 丝滑连续 vs 刻度步进 + 块体策略）

- **Mochi 对标组件与 API**：
  - `MochiSlider(value, onValueChange, valueRange, steps = 0, origin = null, detents = emptyList(), gel = 0.6f, hapticProfile)` & `MochiListSliderRow`：`6.dp` 轨道 + `38×24.dp` 白色胶囊拇指、相对拖动不跳值、按住变粗 `1.35x`、拇指放大 `1.20x×1.25x`、越界轨道拉长 `10.dp`、支持双向中心原点 `origin` 与磁性吸附点 `detents`、纵向滑让位滚动。
  - `MochiStepSlider(value, onValueChange, count, colors)`：`56.dp` 高粗胶囊分档滑条，支持点击直达 + 拖动换档轻震 + `SnapSpring(0.62, 420)` 弹吸（最适合 `2..8` 档清晰离散刻度）。
- **WeiloX 全仓 15 处逻辑滑块逐一分类与改造矩阵**：

| # | 位置（文件与行号） | 范围与步进 | 分类 | 目标方案与滑块块体决策 |
|---|---|---|---|---|
| 1 | `ui/player/NowPlayingControlsView.kt:739`（音量条） | `0f..1f` 连续 | 丝滑连续 | **保留 `AmElasticSlider` 无大块原生极简样式**（Apple Music 标志性细条拉粗 `7→12dp`），注入 `MochiElastic` 橡皮筋曲线与 `MochiHaptics`，**严守 `value: () -> Float` 零重组** |
| 2 | `ui/player/NowPlayingControlsView.kt:817`（播放进度条） | `0f..1f` 连续 | 丝滑连续 | **保留 `AmElasticSlider` 无大块原生极简样式**（`7→13dp` + 时间戳同步 `1.045x` 放大），注入 `MochiElastic` 与 `MochiHaptics`，**严守高频毫秒 `positionMs` 零重组** |
| 3 | `ui/settings/AudioSettingsSections.kt:186` → `SettingsValueControls.kt:114`（ReplayGain 前置增益） | `-6..+6 dB`，`0.5 dB` 步进（25 档） | 刻度步进 + 中心零点 | **`MochiListSliderRow` / `MochiSlider(steps = 23, origin = 0f, detents = listOf(0f))`**（25 档太密不适合 `56dp` 粗条，带刻度与 `0 dB` 磁吸最贴合 iOS 26） |
| 4 | `ui/settings/AudioSettingsSections.kt:195` → `SettingsValueControls.kt:114`（设置页交叉淡入） | `0..12 s`，`1 s` 步进（13 档） | 刻度步进 | **`MochiStepSlider`**（精简为常用档位如 `0/2/4/6/8/10/12s` 时）或 **`MochiListSliderRow` + `MochiSlider(steps = 11)`**（保留逐秒 13 档精确控制，推荐保留逐秒 `steps = 11` 以免回退用户既有配置值） |
| 5 | `ui/player/PlayerExtrasSheet.kt:223`（自定义定时关闭） | `5..120 min` | 丝滑连续 | **`MochiSlider`**（暗色玻璃面板配色，加 `detents = listOf(15f, 30f, 45f, 60f, 90f)`） |
| 6 | `ui/player/PlayerExtrasSheet.kt:353`（交叉淡入时长） | `1..12 s`，`steps = 10` | 刻度步进 | **`MochiSlider(steps = 10)`**（与 #4 行为一致，暗色玻璃配色） |
| 7 | `ui/player/PlayerExtrasSheet.kt:414`（播放倍速） | `0.5x..2.0x`，`0.05x` 步进 | 丝滑连续 + 磁吸 | **`MochiSlider(detents = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f))`**（`1.0x` 原速磁吸轻震手感极佳） |
| 8 | `ui/player/PlayerExtrasSheet.kt:495`（5 段 EQ ×5） | `minLevelMb..maxLevelMb` | 丝滑连续 + 中心零点 | **`MochiSlider(origin = 0f, detents = listOf(0f))`** |
| 9 | `ui/player/HifiDspSheet.kt:187`（PEQ 前级增益） | `-24..+24 dB`，`0.5 dB` | 丝滑连续 + 中心零点 | **`MochiSlider(origin = 0f, detents = listOf(0f))`** |
| 10 | `ui/player/HifiDspSheet.kt:281`（Crossfeed） | `0..100%`，`5%` | 丝滑连续 | **`MochiSlider`**（`20` 步轻阻尼） |
| 11 | `ui/player/HifiDspSheet.kt:296`（左右声道平衡） | `-1..+1`，`5%` | 丝滑连续 + 中心零点 | **`MochiSlider(origin = 0f, detents = listOf(0f))`**（中心 `C` 强磁吸） |
| 12 | `ui/player/HifiDspSheet.kt:336`（Limiter 阈值） | `-24..0 dB`，`0.5 dB` | 丝滑连续 | **`MochiSlider`** |
| 13–15 | `ui/player/HifiDspSheet.kt:521, 536, 551`（PEQ 最多 32 段 × 3：`Freq`/`Gain`/`Q` = 最多 **96 个滑块**） | Log `20..20kHz` / `-24..+24dB` / `0.1..10.0` | 丝滑连续（高频密度） | **`MochiSlider`**（`Gain` 启用 `origin = 0f, detents = listOf(0f)`；因 `MochiSlider` 天然纵向让位外层滚动，直接根治 `HifiDspSheet` 滚动误拖滑块痛点；注意仅对当前展开/可见段实例化，避免 96 个滑块一次性全量组合） |

> *补充*：可在后续音质/缓存档位（如 4 档缓冲或 5 档缓存配额）可选引入 `MochiStepSlider`（`56.dp` 粗胶囊分档滑条）体现 iOS 26 离散分档特色。

---

### #5 文字输入（TextField & SearchBar）

- **Mochi 对标组件与 API**：
  - `MochiTextField(value, onValueChange, placeholder, singleLine, secure, error, supportingText, maxLength, clearButton = true, shakeTrigger = error)`（`48.dp` 无边框填充胶囊，多行平滑长高 `24.dp` 圆角，内置中文 IME `composition != null` 保护、斜杠眼睛密码显隐、错误红底 + 抖动 + `MochiBlurVisibility` 错误文、`mochiFieldBringer` 顶出软键盘）
  - `MochiListTextFieldRow` / `MochiListFormRow`（表单对齐行）、`MochiDialogTextField`（弹窗内自动外扩对齐胶囊按钮）、`MochiInlineTextField`（原地重命名）、`MochiSearchBar(height = 36.dp)`。
- **WeiloX 现状全量盘点（6 处输入调用点 + 底栏搜索）**：
  1. `ui/ServerConnectionFormSection.kt:464`（`ServerFormTextField`：服务器名称、用户名、主地址、备用地址、线路标签，被 `OnboardingServerScreen`、`AddServerScreen`、`ServerEndpointsEditor` 复用）
  2. `ui/ServerConnectionFormSection.kt:262, 407`（密码 / API Key 输入，`PasswordVisualTransformation`）
  3. `ui/playlists/PlaylistEditorDialog.kt:251`（新建歌单名称 M3 `OutlinedTextField`）
  4. `ui/local/LocalScannerSettingsSection.kt:282`（`EditRuleDialog` 自定义分隔符/不拆分艺人 M3 `OutlinedTextField`）
  5. `ui/player/HifiDspSheet.kt:430`（`AutoEqImportCard` 多行 `BasicTextField`）
  6. `core/designsystem-am/.../AmBottomTabCapsule.kt:1766`（`AmDockSearchInput`）+ `ui/AppShellOverlayHosts.kt:421-455`（`AmDockSearchConfig` 4 态底栏搜索变形）。
- **改造策略与保留红线**：
  - 表单输入（#1、#2）全部替换为 `MochiListTextFieldRow` / `MochiTextField`（密码直接用 `secure = true` 内置斜杠眼睛；校验失败传 `error` 自动抖动提示，保留原有 `testTag`）。
  - 弹窗输入（#3 歌单名称、#4 本地扫描规则）全部替换为 `MochiDialogTextField`（自带 `autoFocus` 与错误校验反馈）。
  - AutoEQ 多行导入（#5）替换为 `MochiTextField(singleLine = false, maxLines = 6)`（暗底玻璃配色，自动获得多行 `24.dp` 平滑长高与一键清除按钮）。
  - 底栏搜索（#6）：保留 `AmSplitGlassBottomDock` 4 态搜索变形与常驻挂载防键盘闪烁机制，将 `AmDockSearchInput` 的清除按钮动画、光标/占位符过渡、以及 `SearchScreen` 内独立搜索入口样式对齐 `MochiSearchBar`（`MochiMotionTokens.Control` 弹簧 + `Fade`/`FadeOut`）。

---

### #6 液态菜单 / 下拉菜单（重点：防误触 + 复点原按钮关闭补丁设计）

- **Mochi 对标组件与 API**：
  - `MochiDropdown` / `MochiIconDropdown` / `MochiBarIconDropdown` / `MochiItem(label, destructive, icon, divider, submenu, checked, onClick)`
  - 内核：`InWindowOverlay`（挂在 `DecorView`，打开期 `AlwaysFreezeBackdrop`，关闭首帧 `leaving = true` 立即透传下层点击）、`Ios27Menu`（`0.30s/0.80` 开、`0.30s/0.90` 关、`32.dp` 圆角）、FlClash Morph（`450ms/500ms` 水滴融球 + 收起中途无缝反向重开）、`MenuLens`（AGSL 透镜位移折射）、长列表自动滚边 + 滑出面板橡皮筋。
- **WeiloX 现状全量盘点（全仓 0 M3 `DropdownMenu`，共 15 类/处液态菜单入口）**：
  - **经 `AmContextMenuState`（10 类）**：`AppleMusicContextMenus.kt`（`showSongMenu` / `showAlbumMenu` / `showPlaylistMenu` / `showMiniPlayerQuickMenu`）、`AlbumDetailScreen.kt:971`（专辑缓存确认）、`ArtistDetailScreen.kt:860`、`PlaylistDetailScreen.kt:291, 563`、`LibraryScreen.kt:1583` + `LibraryAlbumBrowseSection.kt:434`（排序/视图）、`LibrarySongsScreen.kt:251, 580`（单曲排序）、`SettingsLiquidMenuRow.kt:153-317`（9 处设置选择/操作行）。
  - **直连 `LiquidMenuOverlayHost`（5 处）**：`NowPlayingGoToSheet.kt:353, 430`、`QuickSourceSwitcher.kt:150`、`QuickRoutePickerOverlay.kt:62`、`ServerManagementSheet.kt:739`（添加来源）、`ServerManagementSheet.kt:982`（危险操作确认）。
  - **复用触发器**：`AmTrackMoreButton.kt`（`48dp`）以及 2 处重复的 `36dp` 内联按钮（`LibrarySongsScreen.kt:499`、`LibraryAlbumBrowseSection.kt:586` — 本次一并收口为 `AmTrackMoreButton`）。
- **核心补丁设计：展开后原按钮区域防误触 + 再次点击原按钮关闭菜单**：
  - **缺口诊断**（经核查 `mochi-compose/.../basic/menu/DropdownOverlay.kt`）：
    - Mochi `DropdownOverlay` 的 Z 轴为 `Z0 根背景点击层 < Z1 按钮克隆层(button.topLeft) < Z2 菜单面板内容层(target.topLeft)`。
    - 在 **Detach 模式**（按钮露在面板外）下，点击原按钮命中 `Z1` 的 `wasOpen && !moved -> cb.close()`（实现位于 `gesture/PressSlideGesture.kt:177`，由 `DropdownOverlay.kt:680` `mochiButtonGesture` 挂载），可安全收起；
    - 但在 **Cover 模式**（iOS 26/27 液态菜单默认从按钮原位齐边覆盖展开，如播放页右上角 `•••`、专辑页顶栏 `•••`、曲目行 `•••`）下，**`Z2` 面板覆盖在 `Z1` 之上**！此时若用户展开菜单后**再次点击原按钮位置**，触摸会直接命中被盖住的顶部菜单项（例如误触「分享歌词」或第一项），而不是关闭菜单！此外 Mochi 未内置跨快速连点的 `280ms` 几何邻近重开抑制窗口。
  - **精确嫁接补丁（将 WeiloX `:core:liquidmenu` 5 重防线完整接入）**：
    1. **窄触发器物理边界记录与 `0.85x` 宽触发过滤**：在 `AnchorTracker` / 触发器层记录精确物理按钮矩形 `activeTriggerButtonBoundsInRoot`（不取外层合并胶囊如 `[Share | •••]`）；采用 `LiquidMenuTapPolicy.resolveEffectivePanelDismissZone` 规则，当 `trigger.width >= 0.85f * panelWidthPx`（如整行歌曲）时返回 `null`（不屏蔽顶部菜单项），仅对紧凑按钮（`•••`、排序胶囊、圆钮）激活保留关闭区。
    2. **Z2 面板顶层 `PointerEventPass.Initial` 拦截层**：在 `DropdownOverlay.kt` 面板内容层（Z2）或 `:core:liquidmenu` 统一宿主内，对落在 `effectiveDismissZone` 内的 `DOWN` 事件在 `PointerEventPass.Initial` 阶段标记 `startedInAnchor = true`，**压制该坐标下方的菜单行 `previewHover` 高亮与 `.clickable` 触发**。
    3. **防微抖转滑选判据 (`shouldClaimDragFromReservedAnchor`)**：当 `startedInAnchor == true` 时：
       - 若手指原地抬起（未满足拖拽门槛）→ 直接执行 `callbacks.close()` 收起菜单回原按钮，**绝不触发下方面板项**；
       - 仅当累计位移 `>= max(6.dp, touchSlop)` **且**指针物理离开 `activeTriggerButtonBoundsInRoot` 边界后，才允许切换为滑选追踪（避免手指在 `•••` 按钮内微抖误选顶部项）。
    4. **`280ms` 重开抑制窗口 (`REOPEN_SUPPRESSION_MS = 280L`)**：关闭触发时记录 `(anchorId, triggerToken, center, maxDim, dismissTimeMs)`，遮罩抬手时延长窗口；下一次 `Trigger-Down` 若在 `280ms` 内命中相同 ID 或几何距离 `<= max(24px, maxDim * 0.6f)`，返回 `SUPPRESS_REOPEN` 吞掉整段 `down..up`，杜绝「点原按钮关闭又瞬间重开」。
    5. **展开动画初期防误点门控**：沿用 `SCRUB_READY_PROGRESS = 0.45f`（等价 Mochi `contentReady()` 加强版），面板未成形前拒绝轻点提交。
  - **落地路径**：
    - 设置页 9 处 `SettingsLiquidOptionMenuRow` 直接切换为 `MochiListPickerRow`（天然 Detach 语义 + 上下箭头胶囊 + 勾选态）；
    - 其余 14 处液态菜单采用「**`:core:liquidmenu` / `:core:contextmenu` 交互内核保留 + 视觉/物理升级对齐 Mochi `Ios27Menu`（`32dp` 圆角、`22dp` 同心高亮、FlClash Morph 450/500ms 曲线、`MenuLens` 折射高光与 `MochiShadows.floating`）**」，或在 Composite Build 中给 `DropdownOverlay.kt` 打上述 5 重防线补丁并统一收口。两路径均保证 **100% 保留零全屏暗幕/零全屏模糊与复点原按钮关闭体验**。

---

### #7 专辑长按菜单与滑动选择（含 `AlbumZoomTransition` 协同）

- **Mochi 对标组件与 API**：
  - `MochiContextMenu(items: List<MochiItem>, onItemClick: (Int) -> Unit = {}, shape, cornerRadius, menuWidth = 232.dp, accessory = { close -> ... }) { cardContent }`
  - 机制：`PointerEventPass.Initial` 无侵入监听，按住期间平滑缩至 `0.95f`；中途滑动超 `touchSlop` 立即 `0.3s/0.7` 弹回交还滚动；按满轻震 → 浮层接管卡片预览（`0.95f → 1f` 无跳帧）→ 菜单从卡片靠近一侧 `36dp` 种子带融球/液态玻璃长出 → **不松手直接下滑选择**；支持 `accessory` 顶部快捷条（正好对应 WeiloX 顶部三列快捷动作：`添加 / 喜爱 / 共享`）。
- **WeiloX 现状全量盘点（13 处长按 + 2 处漏网缺口）**：
  - 已有长按：`ListenNowScreen`（`HeroAlbumCard`、`AlbumHorizontalCarousel`、`RecentSongsCarousel`）、`LibraryAlbumBrowseSection`（`LibraryGridAlbumCard`、`LibraryListAlbumRow`）、`ArtistDetailScreen`（专辑网格）、`SearchScreen`（专辑/歌曲行）、`LibraryScreen`（歌单/红心行）、`LibrarySongsScreen`（单曲行）、`AlbumDetailScreen` & `PlaylistDetailScreen`（曲目行 `combinedClickable`）、`MiniPlayerBar`（`showMiniPlayerQuickMenu`）。
  - **补齐漏网卡片**：
    1. `ArtistDetailScreen.kt:558-580`：`artist_latest_release_card` 已有 `AlbumZoomTransition`（`cornerRadiusDp = 12f`）但**缺失长按菜单** → 补齐长按与滑选；
    2. `LocalFolderBrowserScreen.kt` & `LocalTechFilterBar.kt`：`LocalTechSongRow` 与目录曲目行**缺失长按菜单** → 补齐 `showSongMenu`。
- **改造策略与关键耦合约束**：
  - 将专辑/歌曲卡片长按视觉升级对齐 `MochiContextMenu`（按住微缩 `0.95f` + 卡片预览浮起 + 顶部快捷 `accessory` + 不松手滑选）。
  - **与 `AlbumZoomTransition` 手势与圆角强耦合处理**：
    1. 保持「长按预览中点击“查看专辑”仍触发共享封面 `openAlbumTile` 缩放转场」的现有行为；
    2. `MochiContextMenu` 预览会在浮层中二次组合 `content`，因此卡片内 Coil 请求必须复用确定性内存缓存键（WeiloX `SubsonicCoverRequest` 已具备），**禁止**在卡片内部持有会触发重新加载或副作用的独立 `LaunchedEffect`；
    3. 统一将 `ListenNowScreen`、`LibraryAlbumBrowseSection`、`ArtistDetailScreen` 的圆角绑定至 §2.1 `AmArtworkRadii`，避免长按预览弹回或缩放交接时圆角闪变；
    4. 曲目行（`AlbumDetailScreen` / `PlaylistDetailScreen`）保留行体长按与行尾 `AmTrackMoreButton` 分离的手势通道，避免 Main-pass 吞掉行尾按钮短按。

---

### #8 对话框 / 警告框 / 确认框

- **Mochi 对标组件与 API**：
  - `MochiDialog(visible, onDismissRequest, title, actions: ImmutableList<MochiDialogAction>, message, icon, dismissOnOutsideTap, dismissOnBack, content)`（`38.dp` 同心圆角、2 键横排 / `≥3` 键竖排、底部按钮连滑切换高亮与轻震、图标逐笔描绘出场、`holdToConfirm = true` 长按确认防误删、`PredictiveBackHandler` 预测性返回、内置 `imePadding`）
  - `MochiDialogScrollContent`（长内容边缘渐隐）、`MochiConfirmationDialog`（无源按钮居中确认框，`dismissOnOutsideTap = true`）、`MochiSheet`（多档位底部面板 + `mochiSheetBackdrop` 底层微缩压暗）。
- **WeiloX 全仓 15 处弹窗逐一迁移映射表**：

| # | 现状位置（文件与行号） | 现行实现 | 目标 Mochi 组件与精确配置 |
|---|---|---|---|
| 1 | `SettingsCenterSheet.kt:693-732`（重建曲库索引） | M3 `AlertDialog` | **`MochiDialog`**（图标 `refresh`，主操作 `Destructive` + 可选 `holdToConfirm = false`，取消 `Cancel`） |
| 2 | `ServerConnectionFormSection.kt:547-622`（`ServerTofuConfirmDialog` 自签证书） | M3 `AlertDialog` | **`MochiDialog`** + 自定义 `content`（等宽 SHA-256 指纹卡，同心圆角 `20dp`）+ `Destructive("信任并继续")` + `Cancel` |
| 3 | `SettingsBackupSection.kt:57-80`（确认恢复备份） | M3 `AlertDialog` | **`MochiDialog`**（`Primary/Destructive` 恢复 + `Cancel`） |
| 4 | `SettingsBackupSection.kt:84-124`（导出 v2 兼容降级警告，**3 按钮**） | M3 `AlertDialog` | **`MochiDialog`**（传入 3 个 `MochiDialogAction`，**自动竖排三胶囊**：`Primary("导出 v3（推荐）")`、`Default("仅导出兼容主线 (v2)")`、`Cancel`） |
| 5 | `SettingsBackupSection.kt:215-234`（服务器页导入恢复确认） | M3 `AlertDialog` | **`MochiDialog`**（复用 #3 共享组件） |
| 6 | `LocalScannerSettingsSection.kt:109-131`（重置扫描规则） | M3 `AlertDialog` | **`MochiDialog`**（`Destructive("恢复默认")` + `Cancel`） |
| 7 | `LocalScannerSettingsSection.kt:265-324`（`EditRuleDialog`，输入 + **3 键**） | M3 `AlertDialog` + `OutlinedTextField` | **`MochiDialog`** + **`MochiDialogTextField`**（实时 `error` 抖动校验）+ 2/3 个竖排操作键（含可选 `Destructive("移除条目")`） |
| 8 | `AppleMusicContextMenus.kt:732-789`（`MediaInfoDialog` 曲目元数据） | M3 `AlertDialog` | **`MochiDialog`** + **`MochiDialogScrollContent`**（边缘渐隐键值列表）+ `Primary("好")` |
| 9 | `AppleMusicContextMenus.kt:792-849`（`MultiArtistPickerDialog` 多艺人选择） | M3 `AlertDialog` | **`MochiConfirmationDialog`** 或 **`MochiSheet`**（内嵌 `MochiListSection` + 矢量右箭头，清除裸 `"›"`） |
| 10 | `ui/playlists/PlaylistEditorDialog.kt:85-156`（添加/新建歌单） | 跨窗口 `Dialog`（无背景玻璃） | 升级为同窗口 **`MochiSheet`**（或 `MochiDialog` + `MochiDialogTextField`），消除跨窗口 `LocalLiquidBackdrop provides null` 割裂感，内部列表切 `MochiListRow` |
| 11 | `ui/common/NativeArtworkViewerOverlay.kt:171-360`（全屏封面缩放查看器） | 全屏 `Dialog` | **保留全屏双指缩放查看器结构**，仅将加载圈切 `MochiActivityIndicator`、关闭按钮切 `MochiBarIconButton`、保存提示切 `MochiToastHost` |
| 12 | `ServerManagementSheet.kt:947-1084`（删除服务器/移除本地目录/清空下载） | `ServerConfirmationHost`（液态菜单） | 统一升级为 **`MochiConfirmationDialog`** / **`MochiDialog`**（在对应危险动作上配置 `MochiDialogAction(..., role = Destructive, holdToConfirm = true)`，删除服务器与清空全部离线下载可启用长按确认防误触，与设置页弹窗范式彻底统一） |
| 13 | `AlbumDetailScreen.kt:974-1017`（是否缓存当前专辑） | 锚定液态菜单确认 | 保留锚定轻确认体验，对齐 **`MochiConfirmationDialogBox`**（从下载按钮原位融球弹出「是 / 否」） |
| 14 | `NowPlayingAnchoredGlassOverlay`（`AudioQualityDialog` / `PlayerExtrasSheet` / `HifiDspSheet`） | `:core:jelly` 锚定玻璃浮层 | **保留 120Hz `NowPlayingGlassOverlayHost` 宿主架构**，内部控件与标题栏对齐 `MochiSheet` / `MochiListSection` 风格（保留 `AudioQualityDialog` 点击主体关闭与零首帧闪隐逻辑） |
| 15 | `NowPlayingFullScreenAnimatedOverlay`（`LyricsShareCardSheet`） | 全屏 Jelly 浮层 | 保留宿主转场，内部按钮与配色选项对齐 `MochiButton` / `MochiChip` |

---

### #9 提示体系（Toast / 灵动岛胶囊 Notice & 内联横幅）

- **Mochi 对标组件与 API**：
  - `val toastState = rememberMochiToastState()` + `MochiToastHost(state, modifier, colors)`
  - `toastState.show(title, subtitle = null, icon = ..., durationMillis = 2200, onClick = null)`
  - 特性：顶部 `statusBarsPadding() + 6.dp` 灵动岛胶囊（`120×36.dp` 弹簧展开、`lifted` 软影、`haptics.tick()`）；**连续调用 `show` 原位平滑变形 + `MochiBlurText` 切换不先关再开**（完美适配切换音乐服务器/备用线路！）；按住放大暂停倒计时，上滑飞出关闭，点击外部完全透传。
- **WeiloX 现状全量盘点**：
  - **22 处 `android.widget.Toast.makeText`**（8 文件）：`AlbumDetailScreen.kt` ×5（L944, L1014, L1234, L1249, L1434）、`AppleMusicAppShell.kt` ×2（L518 封面反馈, L542 专辑播控提示）、`AppleMusicContextMenus.kt` ×4（L391, L398, L406, L468）、`SettingsCenterSheet.kt` ×4（L347, L353 桌面图标切换, L557 ColorOS 电池提示, L717 重建索引）、`NowPlayingFullScreen.kt` ×3（L660, L699, L1463）、`CustomArtworkComponents.kt` ×2（L153, L160）、`NativeArtworkViewerOverlay.kt` ×1（L228 保存封面）、`PlaylistEditorHost.kt` ×1（L52 歌单创建/添加结果）。
  - **10 处内联横幅/状态区**：`ListenNowScreen` `home_offline_banner`、`AlbumDetailRefreshErrorBanner`、`NowPlayingFullScreen` 播放报错胶囊、`HifiDspSheet` 直通警告、`ServerFormError`、`AddServerScreen` 测通提示、`SettingsBackupSection` 备份状态、`LocalFolderManagerSection` 目录提示、`CustomAvatar`/`CustomFont` 状态、`SettingsCacheQuotaBlock` 释放字节提示。
- **改造策略**：
  1. **建立全局 `LocalWeiloToastController`**：在 `AppleMusicAppShell.kt` 最顶层（高于导航、底栏与播放页，位于 `MochiThemeRevealHost` 内部）挂载唯一 `MochiToastHost`，向全应用提供 `showInfo / showSuccess / showError / showServerSwitch(serverName, routeLabel)` 语义接口。
  2. **100% 替换全仓 22 处 `Toast.makeText`**，并**新增高频交互反馈场景**：
     - 切换服务器 / 切换备用线路（`ServerSessionCoordinator` / `QuickSourceSwitcher` / `QuickRoutePickerOverlay`）：灵动岛展示服务器图标 + 名称 + 当前线路副标题，连切平滑变形；
     - 收藏/取消收藏歌曲或专辑、加入「下一首播放」/「随后播放」、开始离线下载、缓存清理完成（展示释放 MB 数）。
  3. **明确边界区分（Toast vs 内联横幅）**：上述 10 处**持续状态或需携带重试按钮的横幅**（如纯离线模式常驻提示、音频直通旁路 DSP 警告、专辑刷新失败重试栏、表单校验报错）**保留内联形态不改成自动消失的 Toast**，视觉统一对齐 `MochiTipCard` / 胶囊风格并清理其中的裸 `"›"`。

---

### #10 设置页与分组列表样式

- **Mochi 对标组件与 API**：
  - 静态/中小分区：`MochiListSection(header, footer, animateHeight = true)`、`MochiListCard`
  - 长列表懒加载：`LazyListScope.mochiListSection(key, header, footer) { rows(items) { ... } }`（逐行独立回收，首末行自动绘制 `26.dp` 连续圆角高光，滚动不触发整卡 G2 Path 裁切）
  - 行族：`MochiListRow`（最小行高 `52.dp`，按压自动淡出上下分隔线，内置矢量右箭头 `chevron`、`checked`、`loading`、`destructive`、`Tile(28dp)`/`Symbol(24dp)` 图标模式）、`MochiListPickerRow`、`MochiListDisclosure`（折叠箭头 + 高度 `Settle` 同步）、`MochiListSliderRow`、`MochiListTextFieldRow`、`MochiListStatusChip`。
- **WeiloX 现状全量盘点（7 大页面/Sheet）**：
  1. `SettingsCenterSheet.kt`（13 个分组卡片：音乐来源与线路、备份与恢复、本地扫描规则、外观、用户头像、字体、在线音质、Hi-Fi 输出、播放效果、歌词、存储与缓存、系统、关于）；存在 5 种混杂圆角（`14/16/18/20dp` 与 `AmShapes.ContextMenu`）、裸 `"›"`（`SettingsNavigationRow:902`）与 `"收起 ▴"/"展开 ▾"`（`SettingsCacheQuotaBlock:178,295`）。
  2. `ServerManagementSheet.kt`、`AddServerScreen.kt`、`LocalSourceDetailScreen.kt`、`OnboardingServerScreen.kt`（前三个仍使用遗老 `ServerPageTopBar` + `LocalAmM0Colors` + `MaterialTheme.typography`）。
  3. `DownloadsScreen.kt`（3 个分组 `AmCard(16dp)` + 下载任务 `AmCard(14dp)`）。
  4. `HifiDspSheet.kt`、`PlayerExtrasSheet.kt`（暗底玻璃面板内手动 `AmHairlineDivider` 分段）。
  5. `OpenSourceLicensesScreen.kt`（全页仍停留在 `LocalAmM0Colors` + 裸 `"‹ 返回"`）。
- **改造策略**：
  - 将 `SettingsCenterSheet` 13 个分区全面迁移为 `MochiListSection` / `MochiListRow` / `MochiListPickerRow` / `MochiListDisclosure`（`SettingsCacheQuotaBlock` 与 `SettingsCacheRefreshPolicyBlock` 的明细展开直接换用 `MochiListDisclosure`，外层注意关闭 `animateHeight = false` 避免双高度动画冲突）。
  - 统一 `ServerManagementSheet`、`DownloadsScreen`、`LocalSourceDetailScreen`、`AddServerScreen`、`OnboardingServerScreen` 为 `MochiListSection` 卡片（`26.dp` 圆角），并将 `HifiDspSheet`/`PlayerExtrasSheet` 分区对齐暗底 `MochiListCard`。
  - 彻底清除 `ServerPageTopBar` 与 `OpenSourceLicensesScreen` 中的 `LocalAmM0Colors`（改用 `DetailCornerTopBar` + `AmTheme.colors`），完成后删除遗老 `ui/AmM0Theme.kt`。

---

### #11 资料库列表编辑（分类编辑视觉升级 + 严格保留拖拽排序）

- **Mochi 对标组件与 API**：
  - 编辑多选：`MochiListEditState` + `MochiSelectableRow`（`MochiMotionTokens.Control` 弹簧平滑滑出 `40.dp` 勾选槽、分隔线起点同步右移、`MochiCheckCircle` 一笔画出对勾 + 轻震）、`MochiSwipeRow`（左/右滑胶囊操作 + 删除塌缩）。
  - 排序：`MochiReorderState` + `Modifier.mochiReorderable`（行浮起 `1.03x` + `12.dp` 柔影 + 邻居平滑让位）。
- **WeiloX 现状全量盘点**：
  - **资料库分类编辑**（`ui/LibraryScreen.kt:333-339, 376-378, 467-567, 1842-1977`）：`editMode` 切换、`workingCategoryOrder`、`draggedCategory`、`draggedCategoryOffsetY`、`LazyColumn(userScrollEnabled = draggedCategory == null)`、`threshold = categoryRowHeightPx * 0.5f` 循环交换 + `haptics.tick()`、行尾 `40.dp` 拖拽手柄（`testTag = "library_cat_drag_${name}"` + `detectDragGestures` + `AmIcons.DragHandle`）、行首 `22.dp` 显隐圆圈（裸 `"✓"`，最少保留 1 项可见）。
  - **播放队列排序**（`ui/player/NowPlayingQueueView.kt:280-308, 1010-1080`）：支持上百首曲目的 `LazyColumn` 手柄拖拽 + 边缘自动滚动 + 左滑删除（`NowPlayingQueueSwipe.kt`）。
- **改造策略与硬保留说明**：
  1. **资料库分类编辑**：引入 Mochi 编辑态视觉——编辑开关切换时使用 `MochiMotionTokens.Control` 弹簧平滑滑入行首勾选槽与行尾拖拽手柄；行首显隐圆圈替换为 `MochiCheckCircle`（清除裸 `"✓"`）；分类容器升级为 `MochiListSection`（`26.dp` 卡片 + 按压行高光 + 浮起时使用 `MochiShadows.lifted`）。
  2. **100% 保留原有拖动排序逻辑**：**不得破坏** `detectDragGestures` 手柄即时拖动、`workingCategoryOrder` 实时交换、`userScrollEnabled = draggedCategory == null` 滚动锁、`hideDividerForDrag` 隐藏上下线、触觉 `haptics.tick()` 与 `library_cat_drag_*` `testTag`。
  3. **为何不直接用 `MochiReorder` 替代长队列排序**：核查 `mochi-compose/.../list/MochiReorder.kt` 可知，`MochiReorder` 仅面向静态 `Column`/`MochiListCard`（整行长按触发，不支持 `LazyColumn` 跨屏回收与贴边自动滚），因此 `NowPlayingQueueView` 必须保留现有 Lazy 手柄拖拽与自动滚边，仅对齐浮起阴影与让位弹簧（`MochiMotionTokens.Control`）。

---

### #12 字母快速索引条（Alphabet Fast Index Bar）

- **Mochi 对标组件与 API**：
  - `MochiIndexBar(labels: ImmutableList<String>, onSelect: (Int) -> Unit, modifier)`（`MochiIndexBarDefaults.Width = 20.dp`，内置 `Modifier.systemGestureExclusion()` 防 Android 全面屏侧滑返回冲突，内侧偏移 `12.dp` 弹出 `56.dp` `MochiMotionTokens.Pop` 圆形气泡，气泡内字母经 `MochiBlurText` 平滑切换且独立组合零整条重组，支持 RTL）。
- **WeiloX 现状全量盘点**：
  - 唯一实现：`AlphabetFastIndexBar`（`ui/LibraryScreen.kt:1663-1761`，`24.dp` 宽单 `Canvas` 绘制 27 字母 + 屏幕居中 `64.dp` 红色方块气泡），仅在 `LibrarySubPage.ALL_ARTISTS` 与按字母排序的 `ALL_ALBUMS` 中使用；`LibrarySongsScreen` 与本地目录页均未配备。
- **改造策略与扩展建议**：
  1. **全量替换**：用 `MochiIndexBar` 替换 `AlphabetFastIndexBar` 与居中方块气泡（获得 `systemGestureExclusion` 侧滑防误触、手指旁跟随弹出气泡与 `MochiBlurText` 动效），列表右侧预留 `20.dp` 安全距，保持点击/拖选触发 `LazyListState.scrollToItem` 与 `haptics.tick()`。
  2. **扩展覆盖**：
     - **`LibrarySongsScreen.kt`**（当排序为「歌曲名」或「艺人名」时）：新增字母快速索引条。鉴于 `LibrarySongsScreen` 采用 Room Paging 3 支持 400k 单曲，在 `SongDao` 增加轻量 `SELECT initial, MIN(row_index)` 或按首字母分页锚点查询，使超长曲库亦可秒跳字母（若单曲量 > 10k 则以 DAO 偏移直达，避免遍历内存列表）。
     - 同步保留 `testTag("az_index_bar")` 兼容既有 UI 测试。

---

### #13 主页下拉刷新（Pull-to-Refresh）

- **Mochi 对标组件与 API**：
  - `val overscroll = rememberMochiOverscrollEffect()`
  - `val refresh = rememberMochiRefreshState(overscroll, listState = lazyListState, onRefresh = ...)`
  - `Modifier.mochiRefreshHold(refresh)` + `MochiRefreshIndicator(refresh, modifier, color)`
  - 物理特性：`Trigger = 96.dp`、`Hold = 56.dp`、`Rearm = 16.dp`、`IndicatorSize = 24.dp`；仅认手指主动拉过阈值（高速上甩撞顶的惯性越界绝不误触！）；拉满即刻触发 `haptics.threshold()` 不等松手；8 根菊花辐条按 `pullFraction()` 从 12 点顺时针逐根显现；刷新完成 `MochiMotionTokens.Page` 收回并自动归顶防新条目藏在视口上方。
- **WeiloX 现状全量盘点**：
  - 仅 1 处屏幕实现手势下拉刷新：`app/src/main/kotlin/.../ui/ListenNowScreen.kt:257, 332-346`（M3 `PullToRefreshBox` + `PullToRefreshDefaults.Indicator`，带 `padding(top = 48.dp)` 与底栏复点 `450ms` 防抖刷新联动）。
- **改造策略**：
  - 在 `ListenNowScreen.kt` 移除 M3 `PullToRefreshBox` 与 `PullToRefreshDefaults.Indicator`，将 `LazyColumn` 绑定独立 `rememberMochiOverscrollEffect()` + `rememberMochiRefreshState(overscroll, listState)` + `Modifier.mochiRefreshHold(refresh)`；
  - `MochiRefreshIndicator` 精确对齐 `statusBarsPadding() + AmTopChromeMetrics.TopOffset`（与 `AmLargeTitleHeader` 及 `ListenNowPinnedTopBar` 渐隐高度严格衔接，不与头像按钮重叠）；
  - 保持底栏主页复点 `tabReselectEvents` 回顶与顶态 `450ms` 防抖刷新逻辑完整无损。

---

### #14 加载图标 / 进度指示器

- **Mochi 对标组件与 API**：
  - `MochiActivityIndicator(size = 20.dp, color, reveal = null)`（8 根 G2 胶囊辐条，`1000ms` 线性循环）
  - `MochiProgressRing(progress: Float?, size = 28.dp, strokeWidth = 3.dp, sweep = 360f, content)`（不确定态 `900ms` 旋转 90° 弧；确定态 `MochiMotionTokens.Page` 弹簧生长）
  - `MochiProgressBar(progress: Float, height = 6.dp)`（连续胶囊进度条）
  - 可选增强：`MochiDownloadButton`（`Idle → Waiting → Loading(progress) → Done`）、`MochiSkeleton`（零布局跳动斜向扫光骨架屏）。
- **WeiloX 现状全量盘点（17 处 M3 `CircularProgressIndicator` + 2 处 M3 `LinearProgressIndicator` + 1 处自定义）**：
  - **17 处 `CircularProgressIndicator`**（13 文件）：
    1. `AddServerScreen.kt:533`（`16dp` 测试/保存中）
    2. `OnboardingServerScreen.kt:444`（`16dp` 按钮内连接中）
    3. `AlbumDetailScreen.kt:1089`（`18dp` 加载曲目）
    4. `ArtistDetailScreen.kt:683`（`18dp` 加载艺人专辑）
    5. `PlaylistDetailScreen.kt:412`（`18dp` 加载歌单曲目）
    6. `LibraryAlbumBrowseSection.kt:250, 376`（×2，`18dp` 加载专辑/流派专辑）
    7. `LibrarySongsScreen.kt:330, 378, 535`（×3，`16/22/20dp` 顶栏/空态/分页脚标）
    8. `SearchScreen.kt:598`（`16dp` 检索中）
    9. `LocalFolderManagerSection.kt:337`（`14dp` 扫描中）
    10. `PlaylistEditorDialog.kt:342`（`18dp` 保存/读取中）
    11. `QuickRoutePickerOverlay.kt:315`（`14dp` 探测中）
    12. `ServerEndpointsEditor.kt:139, 560`（×2，`14/12dp` 全量探测/单线路测速）
    13. `NativeArtworkViewerOverlay.kt:261`（大图解码中）
  - **2 处 `LinearProgressIndicator`**：`DownloadsScreen.kt:584`（单曲下载确定进度）、`SettingsBackupSection.kt:259`（备份导入导出不确定进度）。
  - **1 处自定义**：`core/miniplayer/.../MiniPlayerBar.kt:1015`（`MiniPlayerBufferingSpinner` 18dp 弧）。
- **改造策略**：
  - 100% 清除全仓 M3 `CircularProgressIndicator` 与 `LinearProgressIndicator`：上述 17 处菊花加载全部切换为 **`MochiActivityIndicator`**（按原尺寸 `14/16/18/20/24dp` 传入；按钮内/深色封面用自适应 `LocalContentColor`）；
  - `DownloadsScreen.kt:584` 切换为 **`MochiProgressBar`**（或在下载行右侧同步升级为 **`MochiProgressRing`** 呈现 App Store 式圆环进度）；`SettingsBackupSection.kt:259` 切换为 `MochiActivityIndicator` + 状态文或 `MochiProgressRing(progress = null)`；
  - `MiniPlayerBufferingSpinner` 保持现有轻量 0 分配 `Canvas` 或直接切换为 `MochiProgressRing(progress = null, size = 18.dp, strokeWidth = 2.dp)`（需确认静置暂停态 0 帧不启动动画）。

---

### #15 图标库全面梳理与 `mochi-icons` 映射表

- **Mochi 能力与加载机制**：
  - `mochi-icons` 打包 Ionicons 8.1.0（MIT，515 图标，**421 组完整具备 `Outline` + `Filled` + `Sharp` 三态**），采用 612 KB 文本资产按需解析进 `LruCache<VectorKey, ImageVector>(1024)`，不产生海量 Kotlin 类；支持 `MochiIonicons.preload(context)` 在 `AmPlayerApp.onCreate` 后台 `Dispatchers.IO` 预热、SF Symbols 级光学重心归一（`optical = true`）、随 `LocalMochiSymbolWeight` 自动缩放描边粗细与 `LocalMochiIconDraw` 逐笔描绘；通过 `ProvideMochiIcons` 支持自定义图标覆盖。
- **WeiloX 现状**：全仓 **0 处 `material.icons` 导入**，使用 `AmIcons.kt`（29 枚）+ `:core:lyrics-ui`（3 枚）+ `:app` 内 8 个局部 `ImageVector` 对象（存在多处重复定义如 4 份 Star、3 份 ChevronLeft、3 份 Checkmark）+ 9 类裸 Unicode/Emoji 字符。

#### 清单 A：建议替换为 `mochi-icons`（含未选中 Outline / 选中 Filled 成对状态）

| 语义用途 | WeiloX 现有符号 / 重复点 | 目标 `mochi-icons` 名称（未选中 Outline / 选中 Filled） |
|---|---|---|
| 返回 / 展开箭头 | `AmIcons.ChevronLeft/Right`、`DetailCornerIcons.ChevronLeft`、`AlbumDetailIcons.ChevronLeft`、`ArtistPageIcons.ChevronLeft`、`SettingsLiquidMenuIcons.ChevronUpDown` | `chevron-back` / `chevron-forward` / `chevron-expand`（纯线条统一光学粗细） |
| 搜索 / 关闭 / 加 / 减 | `AmIcons.Search`, `Close`, `Plus`, `Minus` | `search` / `close` / `add` / `remove`（及 `add-circle-outline` ↔ `add-circle`） |
| 更多菜单 / 信息 / 分享 | `AmIcons.MoreHorizontal`, `InfoCircle`, `Share`, `ShareSquareFilled`、`ArtistPageIcons.Ellipsis` | `ellipsis-horizontal` / `information-circle-outline` ↔ `information-circle` / `share-outline` ↔ `share` |
| 喜爱星标 / 红心 | `AmIcons.StarOutline/StarFilled`（及 `NowPlayingIcons`/`DetailCornerIcons`/`ArtistPageIcons` 4 份重复）、`LibraryCategoryIcons.HeartOutline` | `star-outline` ↔ `star`；`heart-outline` ↔ `heart`（与 `rememberFavoritePopScale` 配合） |
| 勾选 / 确认 | `ArtistPageIcons.Checkmark`、`SettingsLiquidMenuIcons.Checkmark`、`AlbumDownloadedCheckmarkIcon`（raw Canvas） | `checkmark` / `checkmark-circle-outline` ↔ `checkmark-circle` |
| 资料库分类与本地 | `LibraryCategoryIcons`（`Download`, `Artist`, `Genre`, `Folder`）、`AmIcons.DragHandle` | `cloud-download-outline` ↔ `cloud-download`、`people-outline` ↔ `people`、`musical-notes-outline` ↔ `musical-notes`、`folder-outline` ↔ `folder`、`reorder-three` |
| 通用操作 | `QueueSwipeIcons.TrashOutline`、`CustomArtworkIcons.Photo/ResetPhoto`、`RefreshLyricsIcon`（`:core:lyrics-ui`） | `trash-outline` ↔ `trash`、`image-outline`、`refresh` |
| 新增状态/Toast/设置图标 | 服务器/线路/网络/主题/定时/音质开关行首图标 | `server-outline` ↔ `server`、`wifi`、`bluetooth`、`moon`、`sunny`、`contrast`、`timer-outline`、`options-outline`、`funnel-outline`、`swap-vertical`、`sync` |

#### 清单 B：全仓裸 Unicode / Emoji 清除清单（100% 替换为矢量图标）

| 裸字符 / Emoji | 所在文件与行号 | 替换目标 |
|---|---|---|
| `"📁"` | `ui/local/LocalFolderBrowserScreen.kt:243` | `mochi-icons` `folder`（`Tile` 或 `Symbol` 风格） |
| `"›"` | `SettingsCenterSheet.kt:902`、`ListenNowScreen.kt:391`、`PlayerExtrasSheet.kt:275`、`AppleMusicContextMenus.kt:832`、`LocalFolderBrowserScreen.kt:125` | `MochiListRow(chevron = true)` / `chevron-forward` |
| `"✓"` | `LibraryScreen.kt:1461, 1484, 1898`、`QuickSourceSwitcher.kt:417`、`QuickRoutePickerOverlay.kt:190` | `MochiCheckCircle` / `checkmark` |
| `"⌄"` | `QuickSourceSwitcher.kt:129` | `chevron-down` |
| `"✕"` | `HifiDspSheet.kt:507` | `close` |
| `"▶"` | `ListenNowScreen.kt:976`（Hero 卡片快捷播放） | `AmIcons.Play`（保持与播放体系一致） |
| `"‹ 返回"` | `OpenSourceLicensesScreen.kt:66`、`ServerManagementSheet.kt:1122` | `DetailCornerBackButton`（统一返回圆钮） |
| `"收起 ▴" / "展开 ▾"` | `SettingsCacheQuotaBlock.kt:178, 295` | `MochiListDisclosure` 自带平滑旋转 `chevron-forward` |
| `"♫"` | `ListenNowScreen.kt:876, 1011, 1116`、`PlaylistDetailScreen.kt:309`、`OnboardingServerScreen.kt:192` | `musical-notes` 矢量占位图标 |

#### 清单 C：Apple Music 规范冲突 / 领域专属图标（明确保留不替换）

> 这些图标在 Ionicons 中无准确对应，或与 WeiloX 几何变形动画强绑定，**严禁替换**；通过 `WeiloMochiIcons` 统一导出并注入 `ProvideMochiIcons` 覆盖层：
- **播控变形绑定（5 枚）**：`AmIcons` / `NowPlayingIcons` 的 `Play`、`Pause`、`SkipTriangle`（与 `AmSkipRibbonIcon` 3 三角形 Hermite 变形亚像素强绑定）、`SkipNext`、`SkipPrevious`。
- **音质与输出品牌徽标（3 枚）**：`NowPlayingIcons.DolbyDoubleD`、`Lossless`（Apple Lossless 重叠波形）、`AirPlayOutput`。
- **底栏核心图标（2 枚）**：`AmIcons.ListenNow`（Apple Music 实心房）、`AmIcons.Library`（堆叠专辑+音符）。
- **歌词专属控制（4 枚）**：`LyricsBubble`、`LyricsBubbleFilled`（反白镂空圆盘）、`LyricsTranslationIcon`（`A/文` 双气泡，`:core:lyrics-ui`）、`LyricsPronunciationIcon`（`ā` 声波气泡，`:core:lyrics-ui`）。
- **音乐队列与播放模式（9 枚）**：`QueueList`、`PlayNextQueue`、`PlayLaterQueue`、`Shuffle`、`Repeat`、`RepeatOne`（带 `1` 角标）、`Infinity`（自动播放）、`ShareLyrics`、`AudioTune`；以及 `AlbumNote`、`ArtistMic`、`PlaylistAdd`、`VolumeLow/High`（与播放页 `AmElasticSlider` 精确对齐）。
- **桌面图标资源**：`app/src/main/res/drawable/weilox_8man*_icon_*.xml`（3 套自适应启动图标，保持原样）。

---

### #16 按压高光（Press Highlight）

- **Mochi 对标组件与 API**：
  - `rememberMochiGlowState(spec, pointer)` + `Modifier.mochiGlow(state, shape, origin)` + `Modifier.mochiPressGlow(state, shape, radius)`
  - 机制：12 色标径向渐变 `0.85·exp(-r³·1.6)` + `BlendMode.Plus`（`0.28f` 权重不发灰）、ThreadLocal 单位圆缓存仅更新 `Matrix` 零分配、`MochiFollowSpring(0.32s, 0.78)` 指尖追随、滚动容器自动 `90ms` 延迟防误闪、快点保底 `90ms` 闪亮回弹、静止零协程、API 34+ HDR 叠加高光。
- **WeiloX 现状与缺口**：
  - 现有 8 处 `liquidInteractiveGlass` + `DetailCornerBackButton`/`DetailCornerActionCapsule` 泛光；仅 4 处页面用了 `amTrackRowPressIndication`（`AlbumDetailScreen`、`PlaylistDetailScreen`、`NowPlayingQueueView`、`DetailCornerGlassControls`）。
  - **7 类页面缺失统一按压反馈（裸 M3 Ripple 或无反馈）**：`LibraryScreen` 分类/艺人/流派行、`LibrarySongsScreen` 单曲行、`SearchScreen` 结果行、`LocalFolderBrowserScreen` 与 `LocalTechSongRow`、`SettingsCenterSheet` 行、`DownloadsScreen` 行、`ServerManagementSheet` 行。
- **改造策略**：
  - **卡片/按钮/胶囊**：全面应用 `Modifier.mochiPressGlow(shape = ...)`（配合 `clickable(indication = null)` + `mochiPressDeform()`），将非玻璃按钮与英雄卡片按压统一为「指尖按哪亮哪」。
  - **列表行**：设置/表单/管理页接入 `MochiListRow`（内置 `70ms` 滚动防误闪 + 同步淡出分隔线）；音乐曲目行（`AlbumDetail`/`PlaylistDetail`/`LibrarySongs`/`Search`/`LocalFolderBrowser`/`NowPlayingQueue`）统一封装 `WeiloTrackRowModifier`，合并 `amTrackRowPressIndication` 语义并按需叠加轻量 `mochiPressGlow`，彻底清除全仓残留 M3 灰色波纹。
  - **玻璃按钮与底栏**：在 `:core:liquidglass` 内将 `LiquidInteractiveHighlight` 的高光半径与释放衰减参数对齐 `MochiGlow`，保持 `LiquidGlassOutlineCache` 缓存与零帧内分配。

---

### #17 橡皮筋与形变（Rubberband & Press Deformation）

- **Mochi 对标组件与 API**：
  - `rubberBand(overshoot, dimension, max)`（UIScrollView `c = 0.55` + 软封顶）、`rubberBandPull`、`Modifier.mochiRubberBand(state)`（拉出 `0.24s/0.86`、弹回 `0.36s/0.70`）
  - `Modifier.mochiPressDeform(scale = 0.96f, follow = 3.dp)`（按压微缩 + `tanh` 跟手 + 朝手指拉长 ~2%，静止零硬件层、滚动容器自动 `90ms` 延迟防误闪）
  - `Modifier.mochiJelly(velocity, gel = 0.6f, vertical, origin)`（体积守恒交叉轴收窄 `1/(1 + s·0.6)`）。
- **WeiloX 现状与整合策略**：
  1. **专辑卡片 / 歌单卡片 / 功能卡片**：全面挂载 `Modifier.mochiPressDeform(scale = 0.96f, follow = 3.dp)`（注意确认父容器不紧贴 `clipToBounds()` 裁切微偏移，如横向 `LazyRow` 留足上下 `contentPadding`）。
  2. **6 页顶部下拉拉伸（`amElasticPullStretch`）去重**：`AlbumDetail`、`ArtistDetail`、`Library`、`LibrarySongs`、`PlaylistDetail`、`Search` 当前各自挂有 `AmLargeTitleCollapseState.overscrollConnection` + `amElasticPullStretch`。接入 #18 `ProvideMochiOverscroll` 后，**统一交由 `MochiOverscrollEffect`（Cresto）驱动顶底双向原生级越界回弹，移除旧 `amElasticPullStretch` 避免双层拉伸叠乘与垂直比例畸变**；仅保留 `AmLargeTitleCollapseState` 读取 `overscroll.offset.y` 联动大标题微缩放。
  3. **保留特化物理域**：`TrackSwipeActionRow` / `NowPlayingQueueSwipe`（左右滑选队列操作）、`UnifiedMiniPlayerHost` / `MiniPlayerMorphEngine`、`AlbumZoomTransitionHost` 与 `AppleMusicLyricsView` 保持各自成熟的特化物理引擎（`:core:jelly`）。

---

### #18 越界回弹（Overscroll Rebound — `ProvideMochiOverscroll` 全仓分级矩阵）

- **Mochi 对标组件与 API**：
  - `ProvideMochiOverscroll(spec = MochiOverscrollSpec(rubberBand = 0.65f, stiffness = 150f, dampingRatio = 1f))`（基于 Apache-2.0 Cresto `OffsetOverscrollEffect`，覆盖 `LocalOverscrollFactory`；`isInProgress = false` 回弹中点列表立即响应不吃首击；正常滚动零 `RenderNode` 图层开销）
  - `rememberMochiOverscrollEffect(spec)`（独立可观测实例）、`Modifier.mochiContainedScroll(overscroll)`（内层撞边不冒泡外层）、`MochiScrollDefaults.flingBehavior(decelerationRate = 0.998f)`（iOS 惯性减速曲线）。
- **WeiloX 全仓滚动容器（15 垂直 Lazy + 3 水平 LazyRow + 11 `verticalScroll` + 11 `horizontalScroll`）精确分级决策**：

| 策略分级 | 涉及容器清单 | 精确接入方式与防冲突措施 |
|---|---|---|
| **A. 全局默认启用**（根节点 `ProvideMochiOverscroll` + iOS `flingBehavior`） | `LibraryScreen`（根页/专辑网格/艺人/歌单/流派/红心/本地目录）、`LibrarySongsScreen`、`SearchScreen`（浏览+结果）、`ArtistDetailScreen`、`PlaylistDetailScreen`、`DownloadsScreen`、`ServerManagementSheet`、`OnboardingServerScreen`、`AddServerScreen`、`LocalSourceDetailScreen`、`PlaylistEditorDialog`、`MediaInfoDialog`、`AudioQualityDialog`、`QuickSourceSwitcher`、`QuickRoutePickerOverlay` | 自动覆盖原生 Android 拉伸光晕为 iOS 26 弹簧位移回弹；同步移除原 6 页 `amElasticPullStretch` 防止双拉伸叠加。 |
| **B. 显式实例联动**（共享 `rememberMochiOverscrollEffect`） | 1. **`ListenNowScreen.kt:351`**（主页 `LazyColumn`）<br>2. **`AlbumDetailScreen.kt:469`**（专辑页 `LazyColumn`）<br>3. **`SettingsCenterSheet.kt:272`**（设置 Sheet `LazyColumn`） | 1. `ListenNowScreen` 将同实例 `overscroll` 同时传给 `LazyColumn` 与 `rememberMochiRefreshState(overscroll)`，实现原生下拉刷新与越界回弹一体融合；<br>2. `AlbumDetailScreen` 在 `AlbumZoomTransition` 下拉关闭手势激活期间停用/重置顶部 `overscroll`，避免与缩放拖退打架；<br>3. `SettingsCenterSheet` 在顶部越界超过阈值后移交给 Sheet 下拉关闭手势，底部正常弹性回弹。 |
| **C. 内层隔离（`mochiContainedScroll`）** | 3 处水平 `LazyRow`（`ListenNowScreen` Hero/专辑/单曲横滑）+ 11 处 `horizontalScroll` 芯片/面包屑栏（`Search`/`Downloads`/`LocalFolderBrowser`/`LocalTechFilterBar`/`HifiDspSheet`/`PlayerExtrasSheet`） | 对每处横向滚动容器挂载独立 `overscroll` + **`Modifier.mochiContainedScroll(overscroll)`**，防止横向拉到头把剩余位移冒泡给 `IosParallaxNavTransition` 侧滑返回手势！ |
| **D. 禁用或动态门控** | 1. **`NowPlayingQueueView.kt:435`**（拖拽排序期间）<br>2. **`PlayerSheetScaffold` 播放页主手势区**<br>3. **`HifiDspSheet.kt:122` / `PlayerExtrasSheet.kt:162`**（滑块交互期） | 1. 队列空闲浏览启用越界回弹，**拖拽排序开始时动态锁死滚动与越界**；<br>2. 播放页主手势容器不挂 `ProvideMochiOverscroll`（保留 `MiniPlayerSheetState` 专属果冻手势）；<br>3. `HifiDspSheet`/`PlayerExtrasSheet` 外层垂直滚动使用 `mochiContainedScroll`，内部 `MochiSlider` 天然纵向让位，消除 PEQ 滑块误触。 |

---

### #19 渐变遮罩与边缘渐进模糊（Gradient Masks & Progressive Blur）

- **Mochi 对标组件与 API**：
  - `Modifier.mochiScrollFadeMask(state, extent = 24.dp, vertical = true)`（局部边缘条带 `saveLayer` + `BlendMode.DstOut`，中间区域直绘 **减少 80–90% FBO 像素**，距尽头 `25%` 才柔和淡出）
  - `Modifier.mochiProgressiveBlur(edges, blur = 4.dp)`、`Modifier.mochiScrollEdgeBlur(top, alpha)`（支持 `ScrollEdgeBlurHost` 自动与 `mochiBackdropSource` 融合防双录，API 33+ 变半径 AGSL，API 29–32 自动退化 `SolidFade`）
  - `MochiSmoothGradient.vertical/horizontal/stops`（16 段 smoothstep + API 29+ `LinearExtendedSrgb` 彻底消除 8-bit 暗部色带）。
- **WeiloX 全仓 9 处渐变/遮罩逐项处理方案**：

| # | 现状位置 | 现状实现 | 重构决策与性能约束 |
|---|---|---|---|
| 1 | **`AmTopProgressiveScrim` & `AmPinnedGlassTopBar`**（`AppleMusicCollapsingTopBar.kt`） | 常驻零模糊 4 段渐隐 + 可选 4dp 吸顶模糊 | **守住防双录红线**：在参与 `AlbumZoomTransitionHost` Layer D/C4 复用的页面（`ListenNow`/`Library`/`AlbumDetail`/`ArtistDetail`）保持零模糊高帧率 `AmTopProgressiveScrim`，将其 4 段色标升级为 `MochiSmoothGradient` 消色带；在独立设置/下载/子页可按 `MochiTopBarStyle` 启用 `mochiScrollEdgeBlur`（依赖 `ScrollEdgeBlurHost` 单录）。 |
| 2 | **`HeroAlbumCardBottomBlurBackdrop`**（`ListenNowScreen.kt:660-804`） | 按封面加载一次烘焙的 `0.5x` 离屏高斯模糊条 + `DstIn` 遮罩 | **严格保留 `0.5x` 离屏缓存策略**（与 `AlbumZoomTransitionHost` Sub-layer C3 像素严格一致，严禁替换为逐帧实时模糊），仅用 `MochiSmoothGradient` 升级其遮罩过渡平滑度。 |
| 3 | **`NowPlayingQueueView.kt:441-457`** | 全视口 `DstIn` 顶 12dp / 底 42dp 渐隐 | **替换为 `Modifier.mochiScrollFadeMask(listState, extent = 28.dp)`**（局部边缘 `saveLayer`，大幅降低播放页队列滚动 FBO 带宽）。 |
| 4 | **`AlbumDescriptionBlock`**（`AlbumDetailScreen.kt:1598`） | `78.dp` 水平 `DstOut` 截断渐隐 | 升级为 `MochiSmoothGradient.horizontal`（消除深色背景色带）。 |
| 5 | **`ArtistDetailScreen.kt:272-290`** | `112dp` 顶部 + `220dp` 底部融合渐变 | 升级为 `MochiSmoothGradient.vertical`（`LinearExtendedSrgb` 无折线过渡，封面融底更自然）。 |
| 6 | **`AmBottomChrome` 底栏边缘渐隐**（`BottomEdgeScrimBrushCache`） | 5 段自适应渐变缓存 | 保留 `drawWithCache` 缓存架构，色标升级为 `MochiSmoothGradient`。 |
| 7 | **水平芯片/筛选条（11 处 `horizontalScroll`）** | 当前硬边裁切无渐隐 | 统一外层加 **`Modifier.mochiScrollFadeMask(scrollState, extent = 20.dp, vertical = false)`**（须加在 `horizontalScroll` 外侧）。 |
| 8 | **弹窗滚动区（`MediaInfoDialog` / `PlaylistEditorDialog`）** | 无边缘渐隐 | 接入 **`MochiDialogScrollContent`** / `mochiScrollFadeMask`。 |
| 9 | **`AmFadingMarqueeText` / `AppleMusicLyricsView` 溶解 / `IosParallaxNavTransition` 阴影** | 各自高度特化（零离屏/96 槽景深模糊） | **保留现有高性能实现**，不破坏歌词 120Hz 渲染管线。 |

---

### #20 浅色 / 深色模式切换动效（`MochiThemeRevealHost` × 四态 `AmThemeMode`）

- **Mochi 对标组件与 API**：
  - `val revealState = rememberMochiThemeRevealState()`
  - `MochiThemeRevealHost(state = revealState) { ... }`
  - 三套协同机制：
    1. `revealState.reveal(origin)` / `revealIfShadeChanges(fromDark, toDark, origin)`：`PixelCopy`（API 26+，覆盖 WeiloX 全部 `minSdk = 29`）硬件位图截屏 → 盖截图 1 帧 → 执行主题重组 2 帧 → **`640ms`**（连点衔接 `500ms`）`CubicBezier(0.3, 0, 0.12, 1)` 单 Pass AGSL `REVEAL_HOLE_AGSL` 从点击点圆形展开并按 `smoothstep` 自动贴合设备物理屏幕圆角 + `20.dp` 边缘羽化柔光 + 新画面 `0.97f→1f` 微浮；API 29–32 自动回退 G2 Path + 量化 `BlurMaskFilter`；旋转折叠屏 `abortOnResize()` 防撕裂。
    2. `revealState.crossfade { ... }`：`500ms` 单次烘焙 `18.dp` 静态模糊旧截图淡出（零新页实时模糊）。
    3. `animateMochiColorScheme(target, animate = !revealState.isRevealing)`：`420ms` Oklab 色彩空间插值不发灰（**关键规则：揭开期必传 `animate = !revealState.isRevealing`**，否则圆洞内露出半旧过渡色）。
- **WeiloX 精确接入设计**：
  1. **宿主挂点**：在 `app/src/main/kotlin/.../ui/AppleMusicAppShell.kt` 最外层（紧贴 `MainActivity` `setContent` 根部，包裹 `AppleMusicTheme`、`MochiToastHost` 与全部浮层）挂载 `MochiThemeRevealHost(revealState)`，并通过 `LocalThemeRevealState` 向下透传。
  2. **`AmThemeMode` 四态（`SYSTEM`/`LIGHT`/`DARK`/`OLED_BLACK`）切换路由**：
     - 在 `SettingsCenterSheet.kt:320` 切换主题时，比较切换前后的实际解析极性 `fromDark` vs `toDark`：
       - **极性翻转**（`LIGHT ↔ DARK`、`LIGHT ↔ OLED_BLACK`、`SYSTEM` 触发深浅翻转）→ 调用 **`revealState.reveal(origin = null)`**（自动取 `MochiThemeRevealHost` 在 `PointerEventPass.Initial` 记录的最近点击坐标作为圆心，从设置项点击处扩散揭开全屏！）。
       - **同暗极性色阶切换**（`DARK ↔ OLED_BLACK`）→ 调用 **`revealState.crossfade { onSetThemeMode(mode) }`**（500ms 柔焦切换，比硬圆洞更符合纯黑微调气质）。
       - **系统昼夜自动触发**（`AmThemeMode.SYSTEM` 随系统切换）→ 走 `animateMochiColorScheme` 420ms Oklab 平滑插值，不强弹全屏圆洞。
  3. **`AdaptiveAppShellSystemBarEffect` 系统栏极性同步时机**：
     - 现有 `AppleMusicAppShell.kt:455-511` → `MainActivity.kt:75-101` 独立控制状态栏与底部手势条极性。在 `reveal` 触发时，将状态栏/导航条极性切换推迟至 `change()` 落盘后的同一重组帧（第 2 帧，即截图已完成且新内容已就位、挖洞刚启动时），避免截图前系统栏提前反色穿帮；全屏播放页与专辑页 `AlbumBackdropPolarityRegistry` 优先级不变。
  4. **持久化与减弱动效**：`AppUiPreferences` `theme_mode` 与 `BackupManager` 编解码零修改；系统关闭动画（`LocalMochiReduceMotion`）时自动静默瞬切。

---

## 4. 用户未提及但实际代码高度相关的遗漏 / 顺带清理清单

深度盘点 `:app` 104 个 UI 文件与 `:core:*` 后，识别出 **16 项高隐蔽性遗漏面**。若仅按顶层页面改造而忽略这些深水页面，会导致应用内出现强烈的 Material 3 / 遗老风格断层：

### 4.1 本周内必改清单（已纳入 Day 3 – Day 6 排期）

| # | 遗漏模块 / 页面 | 精确路径与现存问题 | 本周顺带收口动作 |
|---|---|---|---|
| 1 | **Hi-Fi DSP 专业面板** | `app/src/main/kotlin/.../ui/player/HifiDspSheet.kt`：隐藏在两级菜单下，却含 **8 个 M3 Switch**、**7 处 M3 Slider（最多 96 个 PEQ 滑块）**、**1 个裸 `BasicTextField`**、4 组手写 `DspPill`、裸 `"✕"` | 全部切换为 `MochiSwitch`/`MochiSlider`/`MochiTextField`/`MochiSegmentedControl`/`MochiChip` + 矢量关闭图标 |
| 2 | **播放页工具箱 Sheet** | `app/src/main/kotlin/.../ui/player/PlayerExtrasSheet.kt`：含 **3 个 M3 Switch**、**4 处 M3 Slider**（含步进淡入与 5 段 EQ）、4 排手写 `ExtrasPill`、裸 `"›"` | 统一切换为 Mochi 暗底玻璃控件体系 |
| 3 | **本地扫描规则与目录管理** | `ui/local/LocalScannerSettingsSection.kt` & `LocalFolderManagerSection.kt`（仅切到本地源才可见）：含 **2 个 M3 `AlertDialog`**（含 `OutlinedTextField` 规则编辑器）、**3 个 M3 Switch**、`SettingsChoices`、扫描圈 | 全部切换为 `MochiDialog` + `MochiDialogTextField` + `MochiSwitch` + `MochiChip` + `MochiActivityIndicator` |
| 4 | **本地文件夹浏览器与发烧筛选条** | `ui/local/LocalFolderBrowserScreen.kt` & `LocalTechFilterBar.kt`：使用 **裸 `"📁"` Emoji**、裸 `"›"`、`LocalTechSongRow` **缺失按压高光与长按菜单** | 替换矢量 `folder` 图标、补齐行按压反馈与 `showSongMenu`、筛选条加 `mochiScrollFadeMask` |
| 5 | **首次引导 / 新增服务器 / 备用线路 / 本地源详情** | `OnboardingServerScreen.kt`、`AddServerScreen.kt`、`ui/server/ServerEndpointsEditor.kt`、`ui/local/LocalSourceDetailScreen.kt`：M3 输入框、按钮、RadioButton、Switch、加载圈与 TOFU 证书 `AlertDialog` 集中地 | 全套迁移为 Mochi 表单卡片、输入行、开关、按钮与 `MochiDialog` |
| 6 | **残留遗老 `AmM0Theme` 页面** | `ui/OpenSourceLicensesScreen.kt:46` 与 `ui/ServerManagementSheet.kt:865, 1000, 1113`（`ServerPageTopBar`）：仍在读 `LocalAmM0Colors` + `MaterialTheme.typography` + 裸 `"‹ 返回"` | 迁至 `AmTheme.colors` + `DetailCornerTopBar`，彻底删除 `ui/AmM0Theme.kt` |
| 7 | **备份与恢复 3 键弹窗（双挂载点）** | `ui/settings/SettingsBackupSection.kt`：含 **3 个 M3 `AlertDialog`**（含 3 按钮 v2 降级弹窗）与 `LinearProgressIndicator`，且 `rememberBackupImportTrigger` 独立挂载在 `ServerManagementSheet` 中 | 统一迁至 `MochiDialog` + `MochiActivityIndicator`，核查设置页与服务器管理页双入口 |
| 8 | **歌单添加 / 新建跨窗口弹窗** | `ui/playlists/PlaylistEditorDialog.kt` & `PlaylistEditorHost.kt`：独立 `Dialog`（无玻璃背景）、M3 输入框/RadioButton/加载圈/`Toast.makeText` | 改为同窗口 `MochiSheet` / `MochiDialog`，反馈接入 `MochiToastHost` |
| 9 | **全局 `MediaInfoDialog` 与 `MultiArtistPickerDialog`** | `ui/AppleMusicContextMenus.kt:732, 792`（挂载于 `AppShellGlobalDialogsHost`）：M3 `AlertDialog` + 裸 `"›"` | 迁至 `MochiDialog` + `MochiDialogScrollContent` / `MochiSheet` |
| 10 | **离线下载管理页** | `ui/downloads/DownloadsScreen.kt`：2 个 M3 Switch、`LinearProgressIndicator`、`DownloadPill`，清空弹窗范式与设置页不统一 | 统一 `MochiSwitch`、`MochiProgressBar`/`Ring`、`MochiChip`、`MochiConfirmationDialog` |
| 11 | **艺人页非玻璃三键与漏网最新发行卡** | `ui/ArtistDetailScreen.kt:463-537`（扁平无玻璃无按压物理三键）、L558-580（`artist_latest_release_card` 缺失长按菜单） | 升级为液态玻璃交互圆钮并补齐最新发行卡长按滑选 |
| 12 | **`AlbumZoomTransition` 源圆角与非 G2 形状同步** | `ListenNowScreen.kt:651-652` 仍用 `RoundedCornerShape(16/10dp)`，各页 `cornerRadiusDp` 字面量未统一 | 统一收口至 `AmArtworkRadii` + `MochiContinuity` G2 形状 |
| 13 | **单曲 / 专辑行尾 `•••` 按钮重复实现** | `LibrarySongsScreen.kt:499` 与 `LibraryAlbumBrowseSection.kt:586` 手写 `36.dp` 内联触发块（热区偏小、泛光不一致） | 统一替换为标准 `48.dp` `AmTrackMoreButton` |
| 14 | **自定义头像/字体/大图查看器** | `CustomAvatarSettingsSection.kt`、`CustomFontSettingsSection.kt`、`NativeArtworkViewerOverlay.kt` | 统一按钮、加载指示器与 `MochiToastHost` 反馈 |
| 15 | **歌词控制与分享卡片（`:core:lyrics-ui`）** | `core/lyrics-ui/.../LyricsControlsSheet.kt`、`share/LyricsShareCardSheet.kt`：手写 `24dp` 卡片、`14dp` 按钮与无动画提示文 | 按钮与圆角对齐 Mochi 同心规范，保留 `AppleMusicLyricsView` 120Hz 排版核不动 |

### 4.2 明确排除边界（不纳入本次 Mochi 重构范围）

- **16. 桌面微件 (`app/src/main/kotlin/.../widget/AmGlanceWidget.kt`)**：基于 Jetpack Glance（RemoteViews），非标准 Compose 渲染树，不在 Mochi 适用范围。
- **核心特化引擎不重写**：`AppleMusicLyricsView` 60/120Hz 物理排版与景深模糊、`UnifiedMiniPlayerHost` 单容器果冻形变、`:core:playback` / `:core:database` / `:core:subsonic` / `:core:local-scanner` 零 UI 引擎模块。

### 4.3 高价值加分项（Day 6–7 有余力或二期优先落地）

| Mochi 组件 | 所在模块路径 | 对 WeiloX 的直接体验增益 |
|---|---|---|
| **`MochiDownloadButton`** | `mochi-compose/.../basic/MochiDownloadButton.kt` | 完整建模 `Idle → Waiting → Loading(progress) → Done`（App Store 风格进度圆环 + 停止方块），直接提升专辑页与下载页离线缓存质感 |
| **`MochiHoldButton`** | `mochi-compose/.../basic/MochiHoldButton.kt` | 长按填充确认防误触，极适合「删除服务器」「清空全部离线缓存」「重建曲库索引」高危动作 |
| **`MochiBlurText` / `MochiCounterText`** | `mochi-compose/.../effect/content/` | 播放页/MiniPlayer 歌名歌手模糊切换、缓存占用 MB 数值与曲库计数滚轮跳变 |
| **`MochiSkeleton`** | `mochi-compose/.../basic/MochiSkeleton.kt` | 专辑详情与主页首屏零布局跳动斜向扫光骨架屏（替代单调居中文字+转圈） |
| **`MochiWheelPicker`** | `mochi-compose/.../picker/MochiWheelPicker.kt` | `PlayerExtrasSheet` 睡眠定时分钟滚筒选择器 |

---

## 5. 7 天（一周）可执行开发排期表（Day 1 – Day 7）

> **执行原则**：前置排雷（Day 1 解决许可、依赖与 Compose 1.11.2 兼容）→ 底座统一（Day 2）→ 原子控件全换血（Day 3）→ 核心交互玻璃/底栏/菜单（Day 4）→ 弹窗/Toast/分组列表（Day 5）→ 深水页面与专项能力（Day 6）→ 全局动效联动、压测抽帧与交付缓冲（Day 7）。每日结束均须保持主干可编译、JVM 单测全绿。

### Day 1（周一）：前置排雷、合规拍板与适配层脚手架

- **核心目标**：落定 §1.3 许可策略；接入 `mochi-compose`/`mochi-ios`/`mochi-icons`；实测 Compose `1.11.2` + `kotlinx-collections-immutable:0.5.2` + R8 Full Mode 兼容；搭建 `:core:designsystem-am` 薄适配层与图标预热。
- **涉及模块与文件**：
  - `gradle/libs.versions.toml`、`settings.gradle.kts`、`core/designsystem-am/build.gradle.kts`
  - 新增 `core/designsystem-am/src/main/kotlin/.../mochi/`（`WeiloMochiThemeBridge.kt`、`WeiloMochiIcons.kt`、`WeiloMochiControls.kt`）
  - `app/src/main/kotlin/.../AmPlayerApp.kt`（后台 `Dispatchers.IO` 调用 `MochiIonicons.preload(this)`）
- **可并行轨道**：轨道 A（构建接入 + Compose 1.11.2 反射实测 `ScrollableContainerNode.TraverseKey`）；轨道 B（`WeiloMochiThemeBridge` `OLED_BLACK` + 品牌红映射与 `WeiloMochiIcons` 覆盖表编写）。
- **完成标准（DoD）**：
  - 全模块编译通过，`arm64-v8a` Debug/Release APK 均成功产出且 Release 增量体积 `< 2 MB`（总包 `< 30 MB`）；
  - 0-Compose 纯引擎校验通过；Motion Lab 第 7 场景成功渲染首个 `MochiSwitch` + `MochiButton` 对照样品；
  - §1.3 许可方案落板（若选选项 1，完成 Composite Build 目录挂载与 5 个专有着色器文件替换桥接桩）。
- **必跑验证命令**：
  ```bash
  JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew verifyJvm :app:assembleDebug :app:assembleRelease :app:lintVitalRelease --no-daemon
  JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew :core:playback:dependencies :core:lyrics:dependencies :core:local-scanner:dependencies :core:subsonic:dependencies :core:database:dependencies --configuration releaseRuntimeClasspath --no-daemon | grep -i compose || echo "ZERO_COMPOSE_VERIFIED"
  ```

### Day 2（周二）：全局 iOS 26 规范底座（圆角 / 弹簧 / 主题 / 图标 / 高光形变）

- **核心目标**：落地 §2 全部全局规范（`MochiContinuity`/`MochiConcentric`、`AmArtworkRadii`、`AmMotion` 对齐、`MochiIosTheme` 融合、`mochi-icons` 中心替换与裸字符清理、按压高光与形变原语）。
- **涉及模块与文件**：
  - `:core:designsystem-am`：`AmShapesAndSpacing.kt`、`AmColors.kt`、`AppleMusicTheme.kt`、`AmTypography.kt`、`AmMotion.kt`、`AmIcons.kt`、`AmFoundationComponents.kt`
  - `:core:jelly`：`JellyZoomTransitionMath.kt`（同步 `DEFAULT_HERO_CORNER_DP` 注释与常量一致）
  - `:app` 同步源圆角与清理局部重复图标：`ListenNowScreen.kt`、`LibraryAlbumBrowseSection.kt`、`ArtistDetailScreen.kt`、`DetailCornerGlassControls.kt`、`SettingsLiquidMenuRow.kt`、`CustomArtworkComponents.kt`、`NowPlayingQueueSwipe.kt`
- **可并行轨道**：轨道 A（主题/圆角/弹簧底座 + `AlbumZoomTransition` 源圆角同步）；轨道 B（`mochi-icons` 替换 15 枚通用图标 + 删除重复 `ImageVector` 定义 + 清理 9 类裸 Unicode/Emoji）。
- **完成标准（DoD）**：
  - 全仓 0 处 `RoundedCornerShape` 用于专辑/Hero 卡片，`AlbumZoomTransition` 进退页抽帧无圆角跳变；
  - Light / Dark / OLED_BLACK 三套主界面色值准确，自定义字体正常透传；
  - 全部 9 类裸 Unicode/Emoji（含 `"📁"`、`"›"`、`"✓"`、`"▶"` 等）清零，22 枚 Apple Music 专属图标完好无损。
- **必跑验证命令**：`verifyJvm` + `:core:designsystem-am:testDebugUnitTest` + `:app:assembleDebug`。

### Day 3（周三）：全仓原子控件大换血（#3 开关 + #4 滑块 + #5 输入 + #14 加载）

- **核心目标**：一次性清除全仓所有 Material 3 `Switch`（27 处）、`RadioButton`（2 组）、`Slider`（13 处）、`OutlinedTextField`/`BasicTextField`（6 处）、`CircularProgressIndicator`（17 处）与 `LinearProgressIndicator`（2 处）。
- **涉及模块与文件**：
  - **开关与单选**：`SettingsCenterSheet.kt`、`AudioSettingsSections.kt`、`LocalScannerSettingsSection.kt`、`DownloadsScreen.kt`、`LocalFolderManagerSection.kt`、`ServerEndpointsEditor.kt`、`ServerConnectionFormSection.kt`、`HifiDspSheet.kt`、`PlayerExtrasSheet.kt`、`AddServerScreen.kt`、`PlaylistEditorDialog.kt`
  - **滑块**：`core/designsystem-am/.../AmElasticSlider.kt`（物理对齐保持无拇指与零重组）、`SettingsValueControls.kt`、`AudioSettingsSections.kt`、`PlayerExtrasSheet.kt`、`HifiDspSheet.kt`
  - **输入与加载**：上述表单页 + `AlbumDetailScreen.kt`、`ArtistDetailScreen.kt`、`PlaylistDetailScreen.kt`、`LibraryAlbumBrowseSection.kt`、`LibrarySongsScreen.kt`、`SearchScreen.kt`、`QuickRoutePickerOverlay.kt`、`NativeArtworkViewerOverlay.kt`、`SettingsBackupSection.kt`
- **可并行轨道**：轨道 A（开关 + 加载指示器全仓替换）；轨道 B（13 处滑块 + 6 处文本输入迁移与手势回归）。
- **完成标准（DoD）**：
  - `grep` 核查 `:app` 中 Material 3 `Switch` / `RadioButton` / `Slider` / `OutlinedTextField` / `CircularProgressIndicator` / `LinearProgressIndicator` 残留数全部归 **0**；
  - 所有既有 `testTag` 保持原名；`NowPlayingControlsView` 播放进度条拖动重组计数为 0；`HifiDspSheet` 多段 PEQ 垂直滚动不误拖滑块。
- **必跑验证命令**：`verifyJvm` + `:app:testDebugUnitTest` + `:app:assembleDebug` + `grep` 残留扫描。

### Day 4（周四）：核心交互攻坚（#1 液态按钮 + #2 底栏/分段 + #6 液态菜单补丁 + #7 长按）

- **核心目标**：收口全部按钮为 Mochi 风格；升级底栏双胶囊与全仓分段/芯片；完成 #6 液态菜单动效对齐与「原按钮防误触 + 复点关闭」核心补丁；补齐 #7 漏网卡片长按。
- **涉及模块与文件**：
  - **#1 按钮**：`:core:liquidglass`（`LiquidButtonState.kt`、`LiquidTouchMath.kt`）、全仓 35 处 M3 按钮所在 11 个文件、`ArtistDetailScreen.kt`（英雄三键升级玻璃）、`LibrarySongsScreen.kt`（播放/随机胶囊 + 统一 `AmTrackMoreButton`）、`LibraryAlbumBrowseSection.kt`（统一 `AmTrackMoreButton`）
  - **#2 底栏与分段**：`core/designsystem-am/.../AmBottomTabCapsule.kt` & `AmBottomChromeMath.kt`、`ServerConnectionFormSection.kt`、`ServerEndpointsEditor.kt`、`SearchScreen.kt`、`DownloadsScreen.kt`、`LocalTechFilterBar.kt`、`LocalFolderBrowserScreen.kt`、`HifiDspSheet.kt`、`PlayerExtrasSheet.kt`、`SettingsValueControls.kt`、`LauncherIconSwitcher.kt`、`NowPlayingFullScreen.kt`
  - **#6 & #7 菜单与长按**：`:core:liquidmenu` / `:core:contextmenu`（对齐 `Ios27Menu` `32dp`/`22dp`/Morph/透镜 + 5 重防误触补丁）、`SettingsLiquidMenuRow.kt`（切 `MochiListPickerRow`）、`ArtistDetailScreen.kt`（补 `artist_latest_release_card` 长按）、`LocalFolderBrowserScreen.kt`（补长按）
- **可并行轨道**：轨道 A（#1 按钮 + #2 分段芯片收口）；轨道 B（#2 底栏双胶囊拖尾增强 + #6/#7 菜单补丁与单测补强）。
- **完成标准（DoD）**：
  - 全仓 M3 `Button`/`OutlinedButton`/`TextButton` 归 **0**；
  - 底栏 4 槽单 Pass `SharedBlurredBackdrop` 未退化（验证 0 新增每胶囊离屏层），滚缩态单流搓选完整无损；
  - 菜单防误触 JVM 单测全绿，实机验证：**Cover 菜单展开后复点 `•••` 原按钮区域 100% 关闭且 0 误触顶部项、280ms 内连点不闪重开、按住滑出原按钮区可无缝滑选**。
- **必跑验证命令**：`verifyJvm` + `:core:liquidmenu:testDebugUnitTest` + `:core:liquidglass:testDebugUnitTest` + `:app:assembleDebug`。

### Day 5（周五）：弹窗全迁移、灵动岛 Toast 与分组列表统一（#8 + #9 + #10）

- **核心目标**：完成全仓 15 处弹窗迁移；建立全局 `MochiToastHost` 并替换 22 处 `Toast.makeText` + 补齐服务器切换提示；统一 7 大设置/管理/详情分组列表并彻底移除 `AmM0Theme`。
- **涉及模块与文件**：
  - **#8 弹窗**：`SettingsCenterSheet.kt`、`ServerConnectionFormSection.kt`（TOFU）、`SettingsBackupSection.kt`（含 3 键降级）、`LocalScannerSettingsSection.kt`（含 `EditRuleDialog`）、`AppleMusicContextMenus.kt`（`MediaInfoDialog`/`MultiArtistPickerDialog`）、`PlaylistEditorDialog.kt`、`ServerManagementSheet.kt`、`DownloadsScreen.kt`、`AlbumDetailScreen.kt`
  - **#9 Toast**：`AppleMusicAppShell.kt`（挂载 `MochiToastHost`）、`ServerSessionCoordinator.kt` / `QuickSourceSwitcher.kt` / `QuickRoutePickerOverlay.kt`（切服/切线提示）、全仓 8 个含 `Toast.makeText` 文件
  - **#10 分组列表与遗老清理**：`SettingsCenterSheet.kt`、`ui/settings/*`、`ServerManagementSheet.kt`、`AddServerScreen.kt`、`LocalSourceDetailScreen.kt`、`OnboardingServerScreen.kt`、`DownloadsScreen.kt`、`OpenSourceLicensesScreen.kt`，删除 `ui/AmM0Theme.kt`
- **可并行轨道**：轨道 A（#8 弹窗 + #9 全局 Toast）；轨道 B（#10 7 大分组列表页面 + 清除 `AmM0Theme`）。
- **完成标准（DoD）**：
  - 全仓 M3 `AlertDialog` 与 `android.widget.Toast.makeText` 归 **0**；`AmM0Theme.kt` 已移除；
  - 切换服务器/备用线路时顶部灵动岛平滑变形播报，连续切换不闪关；
  - 设置页 13 个分区统一 `26.dp` 卡片、`52.dp` 行高、按压高亮同步淡出分隔线、预测性返回生效。
- **必跑验证命令**：`verifyJvm` + `:app:assembleDebug` + `grep` 检查 `AlertDialog`/`Toast.makeText`/`AmM0Theme` 归零。

### Day 6（周六）：专项交互与深水区收口（#11 + #12 + #13 + #16 + `:core:lyrics-ui`）

- **核心目标**：完成资料库分类编辑升级（严守拖拽排序）、字母索引替换与单曲页扩展、主页下拉刷新替换、全仓按压高光补漏以及歌词控制/分享卡片视觉对齐。
- **涉及模块与文件**：
  - **#11 编辑列表**：`ui/LibraryScreen.kt`（接入 `MochiCheckCircle`、`MochiMotionTokens.Control` 与 `MochiListSection`，严守 `detectDragGestures` + `workingCategoryOrder`）
  - **#12 字母索引**：`ui/LibraryScreen.kt`（替换 `AlphabetFastIndexBar` → `MochiIndexBar`）、`ui/LibrarySongsScreen.kt` + `core/database/.../SongDao.kt`（按需扩展字母跳转）
  - **#13 主页刷新**：`ui/ListenNowScreen.kt`（替换 M3 `PullToRefreshBox` → `MochiPullRefresh` + `MochiOverscrollEffect`）
  - **#16 按压高光补漏与深水区**：`LibraryScreen.kt`、`LibrarySongsScreen.kt`、`SearchScreen.kt`、`LocalFolderBrowserScreen.kt`、`DownloadsScreen.kt`、`core/lyrics-ui/.../LyricsControlsSheet.kt`、`share/LyricsShareCardSheet.kt`
  - **可选加分项**（若当日提前收尾）：`AlbumDetailScreen` / `DownloadsScreen` 引入 `MochiDownloadButton`；高危确认引入 `MochiHoldButton`。
- **可并行轨道**：轨道 A（#11 + #12 + #13 资料库与主页专项）；轨道 B（#16 按压高光全页补齐 + `:core:lyrics-ui` 视觉对齐）。
- **完成标准（DoD）**：
  - 资料库分类拖拽排序、顺序持久化、触觉刻度与最小 1 项可见校验 100% 通过；
  - `MochiIndexBar` 贴边滑动不触发系统侧滑返回；
  - `ListenNowScreen` 仅主动下拉触发刷新，高速甩顶不误触，刷新结束自动对齐首项；
  - 全仓音乐行、列表行与卡片均具备统一按压反馈，无残留 M3 灰色波纹。
- **必跑验证命令**：`verifyJvm` + `:core:lyrics-ui:testDebugUnitTest` + `:app:assembleDebug`。

### Day 7（周日）：全局动效联动（#17/#18/#19/#20）、性能功耗压测、抽帧验收与交付缓冲

- **核心目标**：启用全仓分级 `ProvideMochiOverscroll` 与 9 处渐变遮罩升级；接入 `MochiThemeRevealHost` 浅/深/OLED 切换动效；完成模拟器/真机 60/120fps 抽帧验收、API 29–32 降级复核、性能功耗红线压测与文档同步。
- **涉及模块与文件**：
  - **#17 & #18 越界与形变**：`AppleMusicAppShell.kt`（根部 `ProvideMochiOverscroll`）、6 页移除旧 `amElasticPullStretch`、横滑容器加 `mochiContainedScroll`、卡片挂载 `mochiPressDeform`
  - **#19 渐变遮罩**：`AppleMusicCollapsingTopBar.kt`、`NowPlayingQueueView.kt`、`AlbumDetailScreen.kt`、`ArtistDetailScreen.kt`、`AmBottomChrome.kt`、11 处 `horizontalScroll`
  - **#20 主题切换**：`AppleMusicAppShell.kt`（挂载 `MochiThemeRevealHost` + `AdaptiveAppShellSystemBarEffect` 极性同步）、`SettingsCenterSheet.kt`（触发 `reveal` / `crossfade`）
  - **版本与文档**：`app/build.gradle.kts`（递增 `versionName` `1.57` → `1.58`，`versionCode` `58` → `59`）、`DEVELOPER_GUIDE.md`（同步最新架构与依赖表，删去过时旧述，控制全文 `<= 300` 行）
- **预留缓冲**：Day 7 下午预留 3–4 小时专门处理真机抽帧暴露的手势冲突、边角视觉对齐或 R8 细节修复。
- **必跑终验命令（严禁省略）**：
  ```bash
  # 1. 全量 15 模块 JVM 单测 + 0-Compose 纯引擎校验
  JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew verifyJvm --no-daemon

  # 2. 编译 Debug + Release + lintVitalRelease，核查 arm64-v8a Release < 30 MB
  JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew :app:assembleDebug :app:assembleRelease :app:lintVitalRelease --no-daemon

  # 3. 模拟器 / 真机性能与功耗红线核查（多设备必带 -s <serial>，严禁裸 adb）
  adb -s <serial> install -r app/build/outputs/apk/release/app-arm64-v8a-release.apk
  adb -s <serial> shell am start -W -n com.amplayer.navidrome/.Launcher8ManN
  adb -s <serial> shell "dumpsys gfxinfo com.amplayer.navidrome reset && sleep 4 && dumpsys gfxinfo com.amplayer.navidrome | head -n 30"
  adb -s <serial> shell "PID=\$(pidof com.amplayer.navidrome); top -b -n 2 -d 1 -H -p \$PID | head -n 20; dumpsys meminfo com.amplayer.navidrome | head -n 25"
  adb -s <serial> logcat -d | grep -cE 'FATAL EXCEPTION|Fatal signal|ANR in com\.amplayer\.navidrome|SQLiteConnectionPool'
  ```

---

## 6. 风险矩阵、回滚方案与质量验收标准

### 6.1 Top 8 技术与合规风险矩阵及回滚预案

| 风险项 | 严重度 | 触发信号 / 症状 | 缓解与工程对策 | 回滚预案 |
|---|---|---|---|---|
| **1. GPLv3 vs 专有液态玻璃着色器许可冲突** | **高（阻断发版）** | `THIRD_PARTY_NOTICES.md` 中 5 个 `liquid.refract.im` 文件无法以 GPLv3 开源再分发 | 开工前按 §1.3 拍板；优先走 Composite Build 裁剪并桥接至 WeiloX 自有 `:core:liquidglass` 渲染后端 | 保留纯 `:core:liquidglass` 玻璃实现，仍可 100% 合规享用其余全部 Apache-2.0 / MIT 组件与图标 |
| **2. Compose `1.11.2` ABI 或反射失效** | **高** | Day 1 编不过或运行抛 `NoSuchMethodError`；或列表内按钮失去 90ms 延迟按压 | Day 1 切换 Composite Build 用本地 Compose `1.11.2` 源码重编；实测 `ScrollableContainerNode.TraverseKey` 字段名并按需打 1 行 patch | 固定 `mochi-compose` 子模块源码编译，绝不降级 WeiloX Compose BOM |
| **3. 底栏多胶囊模糊帧率退化 / 双重整屏录制** | **高** | 主页滑动 `framestats` P95 突增、`gfxinfo` 出现掉帧或静置帧数 `> 0` | 严格禁止替换 `SharedBlurredBackdrop`；全仓保持唯一 Layer-0 `FreezableLayerBackdrop`，绝不同时挂载 `mochiBackdropSource` 与 `liquidGlassSource` | 立即回退底栏改动至原 `AmSplitGlassBottomDock` 4 槽单 Pass 提交点 |
| **4. 液态菜单 Cover 模式原按钮误触或连点闪重开** | **高** | 展开后复点 `•••` 误执行顶部菜单项，或关闭瞬间再次弹出 | 强制落地 #6 5 重防线补丁，补充 `LiquidMenuTapPolicy` 边界单测，并在播放页/专辑页/曲目行三场景实机录屏复核 | 回退菜单宿主至 `:core:liquidmenu` 既有实现，仅保留视觉圆角/弹簧参数升级 |
| **5. `HifiDspSheet` 96 个 PEQ 滑块卡顿或手势冲突** | **中** | 打开 DSP Sheet 首帧掉帧或纵向滚动频繁误改增益 | 启用分组延迟展开（默认折叠未启用频段）+ `MochiSlider` 纵向让位 + 外层 `mochiContainedScroll` | 单页独立回退 `HifiDspSheet` 滑块或改用轻量紧凑自定义滑条 |
| **6. 越界回弹与侧滑返回 / PTR / Sheet / Zoom 手势冲突** | **中** | 横滑专辑触发返回、主页拉刷与越界打架、专辑页下拉关不动 | 严格按 #18 分级矩阵：横滑挂 `mochiContainedScroll`、主页共享 `overscroll` 实例、专辑页与设置页在关闭手势激活期门控越界 | 在根部增加单行布尔开关 `ENABLE_MOCHI_OVERSCROLL`，出现未预期手势冲突可按页局部豁免 |
| **7. API 29–32 降级外观异常或崩溃** | **中** | Android 10–12 出现纯黑块、`RuntimeShader` 崩溃或主题揭开闪屏 | 全量核查 `SDK_INT >= 33` 守卫；在 API 29/31 模拟器验证 `FEATHER_STATIC`、顶栏 `SolidFade` 与 `PixelCopy` + `BlurMaskFilter` 主题揭开 | 触发 API < 33 开关将 `MochiGraphics.level` 锁定为 `Low` 并对主题切换回退 `420ms` Oklab 渐变 |
| **8. `AlbumZoomTransition` 源圆角跳变 & APK 体积超标** | **低–中** | 专辑放大/回缩首尾帧圆角瞬间突变；或 Release APK 逼近 30 MB | 全量收口 `AmArtworkRadii` 共享常量；R8 Full Mode 核对 `mochi-icons` 资产压缩与无用资源裁剪（不引入 `mochi-nothing`） | 按 `apkanalyzer` 定位体积大户；抽帧核查对应源卡片 `cornerRadiusDp` |

- **Git 分阶段回滚纪律**：严格按 **Day 1 ~ Day 7 每日至少 1 个原子可编译提交**（分支 `feat/ios26-mochi-refactor`），高风险项（#6 菜单补丁、#18 全局越界、#20 主题揭开）单独成 Commit，任何单项出现不可解回退均可 `git revert <sha>` 分钟级止损，不影响其余已验收模块。

---

### 6.2 最终交付验收标准（Checklist）

#### A. 架构与代码清理验收
- [x] §1.3 合规方案已明确落板且在仓库 `NOTICE` / 开源许可页如实披露 `mochi-compose`、`Cresto`、`Ionicons` 归属。
- [x] 全仓 0-Compose 纯引擎校验输出 `ZERO_COMPOSE_VERIFIED`。
- [x] `:app` 中 Material 3 `Switch`、`RadioButton`、`Slider`、`OutlinedTextField`、`AlertDialog`、`CircularProgressIndicator`、`LinearProgressIndicator`、`Button`/`OutlinedButton`/`TextButton`、`PullToRefreshBox` 与 `Toast.makeText` 全部归 **0**；遗老 `AmM0Theme.kt` 已清除。
- [x] 全仓 9 类裸 Unicode/Emoji（`"📁"`, `"›"`, `"✓"`, `"⌄"`, `"✕"`, `"▶"`, `"‹ 返回"`, `"收起 ▴/展开 ▾"`, `"♫"`）清零；22+ 枚 Apple Music 专属图标与 `AmPlayPauseMorphIcon`/`AmSkipRibbonIcon` 保持 100% 一致。

#### B. 交互与动效抽帧验收（60/120fps）
- [x] **#1/#2 底栏**：单点、按压拖拽与滚缩态单流搓选顺滑无跳变，4 态搜索跨 IME 零闪烁。
- [x] **#6/#7 菜单与长按**：Cover 模式展开后复点原按钮关闭且 0 误触顶部项；280ms 防闪重开生效；专辑卡（含 `artist_latest_release_card`）长按预览与不松手滑选正常，选择「查看专辑」无缝衔接 `AlbumZoomTransition` 且圆角零跳变。
- [x] **#8/#9 弹窗与 Toast**：15 处弹窗（含 3 键备份降级、TOFU 证书、`EditRuleDialog`）预测性返回与按钮连滑正常；切服/切线触发顶栏灵动岛平滑变形播报。
- [x] **#11/#12/#13**：资料库编辑勾选动画流畅且拖拽排序/持久化 100% 保留；`MochiIndexBar` 贴边滑选不误触系统返回；主页 `MochiPullRefresh` 仅主动下拉触发且刷新结束自动顶对齐。
- [x] **#18/#19/#20**：全仓列表越界回弹不与横滑/返回/下拉刷新/Sheet/PEQ 滑块冲突；浅色/深色 `MochiThemeRevealHost` 屏幕圆角展开与状态栏/导航条极性同步零穿帮，`OLED_BLACK` 纯黑卡片深度完好。

#### C. 构建、测试与性能功耗红线验收
- [x] `verifyJvm` 全 15 模块单元测试全绿（含新增 `LiquidMenuTapPolicy` 防误触、分段胶囊几何、主题四态映射与圆角一致性单测）。
- [x] `:app:assembleDebug`、`:app:assembleRelease`、`:app:lintVitalRelease` 零错误通过；`arm64-v8a` Release APK `< 30 MB`。
- [x] 模拟器/真机实测：前台静置 4s `dumpsys gfxinfo` 新增帧数 `≈ 0`、`top -H` 逐线程 CPU 归零、`dumpsys meminfo` 无常驻堆泄漏、`logcat` `0` 崩溃 / `0` ANR / `0` `SQLiteConnectionPool` 阻塞。
- [x] API 29–32 降级路径实测通过（无 `RuntimeShader` 异常，玻璃/顶栏/主题切换表现优雅）。
- [x] `app/build.gradle.kts` 最终发布版本锁定为 **`2.0.0`**（`versionCode = 65`），`DEVELOPER_GUIDE.md` 同步更新并保持在 300 行以内；确认仓库内 0 本机路径、0 端口、0 密钥泄露。
