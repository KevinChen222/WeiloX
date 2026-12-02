# WeiloX 可维护性审计核查与分轮优化计划

> **基线说明**：本计划基于 WeiloX 可维护性审计报告（基线版本 `v1.22` / `4b6531d`），并已对照当前主干 `v1.23`（`bcf4339`）逐项完成源码实查、并发时序复核与真机验证安全边界评估。
> **v1.23 差异影响**：`bcf4339` 共变更 12 个文件（集中于迷你播放器飞行封面等比缩放与原子可见性交接），未改动任何待审计的构建脚本、队列持久化、歌词偏移、播放页队列/歌词面板过渡、专辑音质探测、ISO 遍历或 SAF 扫描代码；仅 `AppShellOverlayHosts.kt` 中 `NowPlayingFullScreenHost` 行号后移 13 行（当前位于 `L866`）。

---

## 1. 审计基线与现行源码核查总览

下表汇总全部 **7 个审计 PR** 与 **6 个独立问题**在 `bcf4339` 中的实码核查结果、额外发现的根因/约束及排期归属：

| 编号 | 审计项 | 实码核查状态 | 额外挖出的根因 / 架构与设备约束 | 归属轮次 |
| :--- | :--- | :--- | :--- | :--- |
| **PR 1** | 统一全模块 JVM 验证入口 (`verifyJvm`) | **确认** | `run-emulator-test.sh` 仅列 7 个任务，漏掉 7 个核心模块；AGP 8.x 中不可在 `withPlugin` 同步调用 `tasks.named("testDebugUnitTest")`，须用懒路径字符串；须保留 `workflow_dispatch` 触发与 `--no-daemon` | **Round 1 (R1-1)** |
| **PR 2** | 播放页帧时间基准确实进入播放页 | **确认（高约束）** | 全仓未设置 `testTagsAsResourceId = true`，UiAutomator `By.res` 无法命中 Compose `testTag`；`:app` 未配置 `baselineprofile` / benchmark 变体及 `<profileable android:shell="true" />`；三星真机已有正式签名 Release 与用户数据，严禁直接跑 Debug/Benchmark 覆盖 | **Round 3 (R3-3)** |
| **PR 3** | 宽屏与窄屏共用队列/歌词面板切换规则 | **确认（含差异）** | `NowPlayingDetailSwitchMath` 已内置 `0.004f`/`0.996f` 阈值却未被 `NowPlayingFullScreen` 复用；宽屏 `isActive` 为 `isExpanded && isWideLyricsTarget`，窄屏为 `isExpanded && subView == LYRICS`（不可混用）；须严守 120Hz `derivedStateOf` + `graphicsLayer` 红线 | **Round 2 (R2-1)** |
| **PR 4** | 队列快照与位置写入顺序化 | **确认（多处扩展缺陷）** | `PlaybackEngine` 为 `@Singleton` 且 `ioScope` 不随 `PlaybackService.onDestroy` 取消，writer 必须挂在 `ioScope` 而非 `serviceScope`；另挖出 `RoomPlaybackPersistenceRepository.loadQueueSnapshot` 缺事务防撕裂、A→B→A 切服读未走写队列屏障、自动切歌未落盘节区状态 | **Round 1 (R1-3)** |
| **PR 5** | 歌词偏移并发丢更新修复 | **确认（含静默丢写）** | 偏移 RMW 须同时受 `DefaultLyricsRepository.cacheWrites` 与 DAO `@Transaction` 保护，避免被 `saveTrack` 覆盖；另挖出无缓存行时 `UPDATE` 返回 0 被静默丢弃，需复用 `restoreUserOffsets` 既有 `formatVersion = 0` 占位行约定 | **Round 1 (R1-2)** |
| **PR 6** | 从专辑详情提取音质探测 | **确认** | `AlbumDetailRouteHost` 是 `AlbumDetailScreen` 唯一调用方；仓库未引入 Robolectric/MockK，提取 `rememberAlbumQualityBadge` 时应配合纯 Kotlin 协调函数保证 5 字段身份键、`!isZoomTransitioning` 门控与缓存零闪烁可纯 JVM 单测 | **Round 2 (R2-2)** |
| **PR 7** | 复用本地扫描与播放探测的 ISO BMFF 遍历 | **确认（模块落位修正）** | **不可放入 `:core:model`**（`:core:model` 为纯领域值对象且整包标记 Compose-Stable）；建议随下次容器格式改动新建零 Android 依赖的纯 JVM 模块 `:core:media-container`，先补齐共享二进制回归夹具 | **Round 4 (R4-1)** |
| **Issue #1** | `LyricsShareExporter` MediaStore Pending 泄漏 | **确认** | `openOutputStream == null`、`compress == false`、写异常、`update == 0` 均未删除 pending URI；无 Robolectric，需抽内部纯 Kotlin 协作函数并保留根因异常（`addSuppressed`） | **Round 1 (R1-4)** |
| **Issue #2** | SAF 逻辑切片边界（`LocalAudioMetadataReader`） | **确认（波及范围更广）** | `readEmbeddedContainerCopyright` 及其兄弟方法 `readEmbeddedContainerLyrics` / `readWavTags` 均用 `openFileDescriptor` + 从物理 0 读；大子文件回退 4 MiB 流会漏读非 faststart MP4/WAV 尾部版权，`WavRiffTagReader` 同样会重置物理位置 0 | **Round 1 (R1-5)** |
| **Issue #3** | 快捷播放 vs 加入歌单残缺缓存不一致 | **确认（已拍板：方案 A）** | `PlaylistEditor.addAlbum` 在远端省略 `songCount`（`0`）时会误判缓存不可用；`playAlbumByFetch` 失败时静默播放残缺缓存；已确认采用方案 A（提示后播放已缓存曲目） | **Round 3 (R3-1)** |
| **Issue #4** | 分页 `RemoteMediator` TTL 语义分歧 | **需权衡（防滚动回退）** | `AlbumReleaseYearRemoteMediator` 属于目录顺序扫描，若盲目改为首屏 TTL 会在用户浏览 5 分钟后重置 `nextOffset = 0` 引发严重回退；另挖出其缺少 `loadLock`、`ensureActive()` 与 `serverId` 校验 | **Round 3 (R3-2)** |
| **Issue #5** | 服务器 URL 校验与归一化不一致 | **确认（已拍板：方案 A + 保留 `:443`）** | `ServerBackupValidation` 拒绝 `?`/`#` 且不 `.trim()`，`SubsonicUrlNormalizer` 原先静默剥离 `?`/`#` 且因 OkHttp `HttpUrl.toString()` 删去显式 `:443` 端口；另挖出 `restoreBackupServers` 校验后直接落盘未归一化 URL 及 `AddServerScreen.httpsAuthority` 经 `java.net.URI` 对比导致显式/省略 `:443` 失配；须保留 v2 单备用地址兼容 | **Round 2 (R2-3)** |
| **Issue #6** | `BackdropLuminanceSampler` PixelCopy 位图竞态 | **确认** | 协程取消后重新采样会复用仍在途的同一 `Bitmap`；`release()` 会立即 `recycle()` 仍在途的 `Bitmap` 并提前关闭 `HandlerThread`，存在 API 29–32 / 回退路径原生崩溃风险 | **Round 1 (R1-4)** |

---

## 2. 真机验证边界与安全矩阵

当前可用物理设备为 **三星 USB 真机 SM-S926U / Android 17 / 120Hz**（`user` 非 root 构建，`ro.debuggable=0`，1440×3120 LTPO VRR 10–120Hz）。该设备已安装**正式发布证书签名的 `v1.23`（`versionCode=24`）Release 包**并存有真实用户数据。

| 验证类型 | 三星 USB 真机 SM-S926U | 无头模拟器 (`emulator-5554`) | 说明与安全约束 |
| :--- | :--- | :--- | :--- |
| **全模块 JVM 单测 (`./gradlew verifyJvm`)** | 本机执行（不触碰设备） | 本机执行 | 覆盖全部 14 个测试模块，零设备风险 |
| **`:core:database:connectedDebugAndroidTest`** | **可安全执行** | **可安全执行** | 独立测试包名（`com.amplayer.navidrome.core.database.test`），不覆盖、不清理主应用数据 |
| **同签 Release `arm64-v8a` 原位升级冒烟** | **可安全执行** | 不适用（模拟器用 `x86_64`） | 本地存在正式签名配置时，`adb install -r` 同签覆盖升级，零数据丢失，可验证冷启、核心播放与 0 崩溃/0 ANR |
| **`:app:connectedDebugAndroidTest`（含 M4/M5）** | **禁止执行** | **可安全执行** | Debug 包与真机 Release 签名冲突（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`），且 M4/M5 依赖全新引导态 |
| **`:benchmark:connected*AndroidTest`（PR 2）** | **禁止直接执行** | 功能旅程可测（帧时数据仅作参考） | Macrobenchmark 依赖非冲突签名与 `am force-stop`/清态，且当前 `:app` 缺少 `testTagsAsResourceId`、`<profileable android:shell="true" />` 与 benchmark 变体 |

---

## 3. 分轮详细优化计划（Round 1 ~ Round 4）

### Round 1（本轮立即实施 — 高确定性、低风险、全纯 JVM 可验证）

#### R1-1 · 统一全模块 JVM 验证入口（PR 1）
- **涉及文件**：`build.gradle.kts`、`scripts/run-emulator-test.sh`、`.github/workflows/android-build.yml`
- **根因**：本地脚本仅执行 7 个测试任务，与 CI/开发指南中的 14 模块清单漂移，后续修改 UI/扫描模块时本地脚本会漏测。
- **改造设计**：
  - 在根 `build.gradle.kts` 注册 `verifyJvm` 聚合任务，通过 `subprojects { pluginManager.withPlugin(...) }` 对 `com.android.application` 与 `com.android.library` 懒绑定 `"${path}:testDebugUnitTest"`，对 `org.jetbrains.kotlin.jvm` 懒绑定 `"${path}:test"`（自动跳过 `com.android.test` 的 `:benchmark` 与无插件的 `:core`）。
  - `scripts/run-emulator-test.sh` 与 `.github/workflows/android-build.yml` 统一调用 `./gradlew verifyJvm --no-daemon`。
- **架构红线**：严格保持 CI 仅 `workflow_dispatch` 触发；保持 `JAVA_HOME`（JDK 17）与 `--no-daemon`。
- **验收标准与命令**：
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew verifyJvm --dry-run --no-daemon` 精准解析出 14 个模块测试任务（不含 `:benchmark`）；
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew verifyJvm --no-daemon` 全绿。

#### R1-2 · 歌词偏移原子读写与有序命令通道（PR 5）
- **涉及文件**：`app/.../ui/lyrics/LyricsViewModel.kt`、`core/lyrics/.../data/LyricsRepository.kt`、`core/database/.../LyricsCacheRepository.kt`、`core/database/.../RoomLyricsCacheRepository.kt`、`core/database/.../LyricsCacheDao.kt` 及对应单测。
- **根因**：`LyricsViewModel.adjustOffsetMs` 在启动写协程前读取尚未回流的 `lyricsState.value.userOffsetMs` 计算绝对值，连点产生丢更新；无缓存行时 `UPDATE` 返回 0 被静默吞掉。
- **改造设计**：
  - 在 `LyricsCacheDao` 新增 `@Transaction` 原子读改写 `adjustUserOffsetMs(serverId, songId, deltaMs)`：存在行则叠加并按 `±2,000ms` 限幅更新；不存在行且限幅结果非 0 时复用 `formatVersion = 0` 占位行落库（结果为 0 则不插空行）。
  - `DefaultLyricsRepository.adjustUserOffsetMs` 经 `cacheWrites.withLock` 串行化，防止与 `saveTrack` 全行 `@Upsert` 互相覆盖。
  - `LyricsViewModel` 以 `Channel<OffsetCommand>(UNLIMITED)` + 单消费者协程按点击顺序串行处理 `Adjust(serverId, songId, deltaMs)` / `Reset(serverId, songId)`，在点击当下冻结 `(serverId, songId)`。
- **架构红线**：`:core:lyrics` 与 `:core:database` 保持严格 0 Compose 依赖；不改变 Room Schema 版本。
- **验收标准与命令**：延迟首次写入与 Flow 回流下 `+100, +100 -> +200`；`+100, reset, -100 -> -100`；`±2,000ms` 边界钳位；切歌 A→B 后挂起命令只影响 A；无缓存行 `+100` 建占位行且 `saveTrack` 后保留、`reset` 不插空行。运行 `./gradlew :core:database:testDebugUnitTest :core:lyrics:testDebugUnitTest :app:testDebugUnitTest --no-daemon`。

#### R1-3 · 队列快照与位置写入严格顺序化及防撕裂读取（PR 4）
- **涉及文件**：`core/playback/.../QueuePersistenceWriter.kt`（新增）、`core/playback/.../PlaybackEngine.kt`、`core/database/.../RoomPlaybackPersistenceRepository.kt` 及对应单测。
- **根因**：`persistSnapshotAsync` 与 `flushPositionAsync` 分别启动并发 `ioScope.launch`，在多线程 IO 调度下旧快照或旧位置可能晚于新快照提交；`loadQueueSnapshot` 未包在 Room 事务内存在撕裂读；自动切歌未落盘更新后的节区状态。
- **改造设计**：
  - 在 `:core:playback` 新增内部 `QueuePersistenceWriter(repository, scope, onError)`，基于 `Channel<Command>(UNLIMITED)` 与 `PlaybackEngine` 的 `@Singleton` `ioScope` 单消费者按 FIFO 顺序执行 `SaveSnapshot`、`UpdatePosition`、`LoadSnapshot`（切服读屏障）与 `AwaitIdle`（测试同步）。
  - 主线程调用方同步冻结 `serverId`、快照、`currentIndex`、`positionMs` 后 `trySend` 入队；单笔写入异常通过 `onError` 上报（不吞 `CancellationException`），后续命令继续执行。
  - 将 `RoomPlaybackPersistenceRepository.loadQueueSnapshot` 包裹在 `database.withTransaction` 中消除撕裂读；自动切歌推进索引后同步持久化队列快照。
- **架构红线**：`:core:playback` 保持 0 Compose；writer 绑定 `PlaybackEngine.ioScope`（不随 `serviceScope` 取消，不阻塞 `onDestroy` 主线程）；不改 Room Schema。
- **验收标准与命令**：可控挂起 fake 仓库验证 A→B 快照冷恢复为 B、A 旧位置不覆盖 B、跨服隔离与 A→B→A 读屏障、解绑 flush 落盘、单笔失败后继写入继续；运行 `./gradlew :core:playback:testDebugUnitTest :core:database:testDebugUnitTest --no-daemon` 与真机 `:core:database:connectedDebugAndroidTest`。

#### R1-4 · 歌词分享 Pending 回滚 + 玻璃采样 PixelCopy 位图租约（独立问题 #1 & #6）
- **涉及文件**：
  - `core/lyrics-ui/.../share/LyricsShareExporter.kt` + `LyricsShareExporterTest.kt`
  - `core/liquidglass/.../optics/BackdropLuminanceSampler.kt` + `BackdropLuminanceSamplerLeaseTest.kt`
- **根因**：
  - `#1`：插入 `IS_PENDING = 1` 后，空输出流、压缩失败、写异常或 `update == 0` 均未删除未发布行；
  - `#6`：可取消协程退出后 `PixelCopy` 回调仍在途，后续采样会复用同一 `Bitmap`，且 `release()` 立即 `recycle()` 并提前结束 `HandlerThread`。
- **改造设计**：
  - `#1`：抽取内部纯 Kotlin 协作函数 `savePendingMediaStoreEntry(...)`，统一承接插入、打开流、写入、发布（校验 `updatedRows > 0`）与异常回滚 `deleteEntry`（清理异常用 `addSuppressed` 挂到主异常）。
  - `#6`：抽取内部纯 Kotlin `PixelCopyBitmapLeasePool<B>`，维护在途租约集合；在途位图绝不复用、绝不提前回收；取消后新请求分配新位图，迟到回调自动回收被取代位图；`release()` 仅立即回收空闲位图，在途位图与 `HandlerThread.quitSafely()` 延后至所有在途回调（或同步提交失败）完成后执行。
- **架构红线**：保持 `:core:liquidglass` 0 业务/0 Hilt/0 M3 边界；`:core:lyrics-ui` 0 `:core:lyrics`/Playback/Hilt 边界。
- **验收标准与命令**：纯 JVM 覆盖 `#1` 全部 5 条路径与 `#6` 全部 4 条并发/生命周期路径；运行 `./gradlew :core:lyrics-ui:testDebugUnitTest :core:liquidglass:testDebugUnitTest --no-daemon`。

#### R1-5 · SAF 逻辑切片边界统一（独立问题 #2）
- **涉及文件**：`core/local-scanner/.../LocalAudioMetadataReader.kt`、`LocalContainerCopyrightReader.kt`、`WavRiffTagReader.kt`（及兄弟读取路径核对）与新增单测。
- **根因**：版权/歌词/WAV 标签读取使用 `openFileDescriptor` 并从物理偏移 0 读至物理末尾，对带前后缀偏移的 SAF 子文件存在串读、漏读（大文件回退 4 MiB 流）与越界读取。
- **改造设计**：
  - 抽取纯 Kotlin `resolveLogicalFileSlice(startOffset, declaredLength, physicalSize)` 统一处理有界长度、`UNKNOWN_LENGTH (-1L)` 与越界钳位。
  - 在 `LocalAudioMetadataReader` 统一改用 `openAssetFileDescriptor(uri, "r")` 并在不可 seek 管道上平滑回退 `openInputStream(uri)`。
  - `LocalContainerCopyrightReader.ChannelSource` 与 `WavRiffTagReader` 全部支持 `(channel, startOffset, length)` 逻辑边界映射，绝不访问 `[startOffset, startOffset + length)` 之外字节，并在 `finally` 恢复调用方 `channel.position()`。
- **架构红线**：`:core:local-scanner` 保持严格 0 Compose，与在线服隔离。
- **验收标准与命令**：构造前后带干扰版权标签的 FLAC、超 4 MiB `mdat` 的非 faststart MP4、WAV 切片及非 seek 流回退单测；运行 `./gradlew :core:local-scanner:testDebugUnitTest --no-daemon`。

---

### Round 2（UI 结构去重与服务器配置一致性）

#### R2-1 · 宽/窄屏队列与歌词面板切换宿主抽取（PR 3）
- **涉及文件**：`app/.../ui/player/NowPlayingFullScreen.kt`、`NowPlayingDetailMotionMath.kt`、`NowPlayingDetailMotionMathTest.kt` 及新增 Compose 面板测试。
- **改造要点**：
  - 在 `NowPlayingDetailSwitchMath` 统一收口挂载阈值常量（`0.004f` / `0.996f`）与边界辅助方法；
  - 在 `app/ui/player` 提取内部队列/歌词叠放过渡组件，仅承载挂载判定、`zIndex`、`blockPointersWhenOutgoing` 与逐帧 `graphicsLayer`；
  - 严格保留宽屏 `isActive = isExpanded && isWideLyricsTarget` 与窄屏 `isActive = isExpanded && subView == NowPlayingSubView.LYRICS` 差异、窄屏队列底部留白、窄屏歌词视口测量与非 `clickable` 点击唤醒；
  - 严守 120Hz 红线：进度 `() -> Float` 仅在 `remember { derivedStateOf { ... } }` 与 `graphicsLayer { ... }` 内读取，禁止顶层每帧重组。
- **验收**：JVM 边界/中途反向单测 + 模拟器运行 `M4NowPlayingPhysicsUiTest`、`M5LiveLyricsUiTest` 及宽/窄屏双布局测试。

#### R2-2 · 专辑详情音质探测提取（PR 6）
- **涉及文件**：`app/.../ui/AppShellBrowseHost.kt`、`app/.../ui/AlbumDetailScreen.kt`、`app/.../ui/player/PlayerSourceProbeViewModel.kt`、`AlbumMetadataFormatterTest.kt` 及新增纯 JVM 探测状态测试。
- **改造要点**：将 `PlayerSourceProbeViewModel` 获取提升至 `AlbumDetailRouteHost`，抽取 `rememberAlbumQualityBadge` + 纯 Kotlin 探测门控协调器；严格保留 `(serverId, songId, path, sizeBytes, offlineMode)` 身份键、`!isZoomTransitioning` 转场门控与缓存命中初始值零闪烁。
- **验收**：计数 fake 覆盖转场门控、快速切专辑、双服同 `songId`、离线切换 + `AlbumMetadataFormatterTest`。

#### R2-3 · 服务器 URL 校验与归一化统一 + 保留显式 `:443` 端口与备份规范化落盘（Issue #5）
- **涉及文件**：`core/subsonic/.../SubsonicExceptions.kt`、`SubsonicUrlNormalizer.kt`、`ServerBackupValidation.kt`、`DataStoreServerRepository.kt`、`app/.../backup/BackupManager.kt`、`app/.../ui/AddServerScreen.kt`、`ServerSessionViewModel.kt`、`strings_server_settings.xml` 及参数化单测。
- **改造要点**：
  - 手工添加/编辑服务器与备份校验/恢复统一复用 `SubsonicUrlNormalizer` 内核，按确认策略统一**拒绝**含 `?query` / `#fragment` 的 URL 并输出明确中英文提示；
  - 保留用户显式填写的默认端口（如 `https://host:443/...` 不再被 OkHttp `HttpUrl.toString()` 删去 `:443`），同时通过 `canonicalEndpointKey` 与 OkHttp `HttpUrl` 版 `httpsAuthorityOrNull` 保证去重判定、TOFU 证书固定匹配与编辑已有服务器线路登录在显式 `:443` 与省略端口间完全一致；
  - 保留 `InsecureHttpNotAllowedException`、反向代理子路径与 v2 遗留单备用地址向后兼容；
  - 修复 `restoreBackupServers` 未持久化规范化 URL 的问题。
- **验收**：覆盖 `?`/`#`、显式 `:443` 保留、省略端口正常解析与编辑登录、首尾空白、凭证、HTTP 开关、代理子路径、多备用去重、v2 遗留单备用与恢复后规范化的矩阵 JVM 单测。

---

### Round 3（产品语义对齐、分页健壮性与 Benchmark 基础设施）

#### R3-1 · 快捷播放与加入歌单的残缺缓存判定对齐（Issue #3）
- **涉及文件**：`app/.../ui/LibraryBrowseViewModel.kt`、`app/.../ui/playlists/PlaylistEditor.kt` 及单测。
- **改造要点**：抽取共享专辑缓存完整性判定，修复 `PlaylistEditor` 对 `songCount == 0` 未知曲数的误判并始终视本地库为完整；按产品拍板落地 `playAlbumByFetch` 在刷新失败且缓存残缺时的提示或中止行为。

#### R3-2 · 分页 RemoteMediator TTL 分层与并发补齐（Issue #4）
- **涉及文件**：`core/database/.../paging/AlbumRemoteMediator.kt`、`AlbumReleaseYearRemoteMediator.kt` 及新增虚拟时钟单测。
- **改造要点**：区分「动态头部列表（`NEWEST`/`RECENT`/`FREQUENT`，沿用首屏刷新时间戳）」与「目录扫描列表（`AlbumReleaseYearRemoteMediator`/`ALPHABETICAL_*`/`BY_GENRE`，沿用滑动时间戳以防重开重置 `nextOffset`）」；为 `AlbumReleaseYearRemoteMediator` 补齐 `loadLock`、`ensureActive()` 与 `serverId` 校验。

#### R3-3 · Macrobenchmark 基础设施与可验证播放页旅程（PR 2）
- **涉及文件**：`app/build.gradle.kts`、`app/src/main/AndroidManifest.xml`、`app/.../AppleMusicAppShell.kt`、`benchmark/.../BenchmarkJourneys.kt`、`StartupAndMotionBenchmark.kt`、`BaselineProfileGenerator.kt`。
- **改造要点**：在应用根语义启用 `testTagsAsResourceId = true`，为 `:app` 补齐 `<profileable android:shell="true" />` 与 benchmark 变体；拆分测量路径（强断言播放页/歌词/队列/收起 4 终态，空数据明确报缺失步骤）与 BaselineProfile 路径；在隔离环境建立同机同温同刷新率基线。
- **模拟器 UI 测试遗留语义清理（随 R3-3 一并收口）**：Round 2 在无头模拟器 (`emulator-5554`) 运行既有 `v1.22`/`v1.23` 仪器化测试时，暴露两处既有合并语义树问题：`M4NowPlayingPhysicsUiTest.kt:178`（`queue_drag_sg-m4-3` 子节点位于可点击父 `Row` 内导致合并语义树不可见）与 `M5LiveLyricsUiTest.kt:136`（`now_playing_compact_more` 位于可点击父 `Row` 内未开启 `useUnmergedTree` 或子语义隔离），将在 Round 3 随 PR 2 在无头 `emulator-5554` 一并修复验证。

---

### Round 4 / 随后续需求落地

#### R4-1 · ISO BMFF 顶层容器遍历复用（PR 7）
- **落位决策**：随下次容器格式需求新建纯 JVM 模块 `:core:media-container`（`amplayer.jvm.library`，0 Android 依赖，仅被 `:core:local-scanner` 与 `:core:playback` 依赖），绝不放入 `:core:model`。
- **前置条件**：先为两套现有调用方补充共享二进制回归夹具（多音轨含 Atmos、非零偏移、截断/EOF、64 位 box、分片 MP4、超限 `moov`），保证 HTTP 端不突破现有 32 次请求 / 1 MiB 预算。

#### R4-2 · `PlaybackEngine` 次级 `ioScope.launch` 并发收口
- 视后续播放/设置改动一并收口：`toggleFavorite*` 排队与 `StarSyncManager` 本地库加锁、`updateStreamCacheQuotaMb` 消除与设置观察器的重复并发调用、播放设置高频滑块（倍速）有序写入与 `recordPlayHistory` 时间戳冻结。

---

## 4. 已确认的产品 / 工程决策清单

以下 **3 项**决策已获用户确认，作为 Round 2 / Round 3 实施基线：

1. **Issue #3（残缺缓存快捷播放体验）**：**已确认采用方案 A**。当远端专辑刷新失败且本地仅缓存部分曲目（例如摘要 12 首、缓存 1 首）时，`playAlbumByFetch` 播放已缓存曲目并弹出明确提示（如「网络不可用，仅播放已缓存曲目 (1/12)」），兼顾离线体验与可感知性。
2. **Issue #5（服务器地址含 `?` / `#` 策略与 `:443` 端口保留）**：**已确认采用方案 A + 保留显式 `:443` 端口**：
   - 手工添加/编辑服务器与备份校验/恢复统一**拒绝**含 `?query` 或 `#fragment` 的地址并给出明确提示（避免误粘贴网页登录链接 `/app/#/login` 或携带 token 静默连错路径）；
   - **禁止删去用户显式输入的 `:443` 端口**（`https://host:443/...` 规范化及落盘后完整保留 `:443`），并确保编辑已有服务器线路时在显式 `:443` 与省略端口下均可正常匹配 TOFU 固定证书并完成连接测试与保存登录。
3. **PR 2（Macrobenchmark 120Hz 帧时间采集环境）**：**已确认采用方案 A（无头模拟器 `emulator-5554`）**。功能旅程与强断言在无头模拟器 (`emulator-5554`) 验证，不干扰真机正式签名 Release 包与用户数据；若后续需真机 120Hz 帧时间采样，再以独立 `applicationIdSuffix` 或备用测试机执行。

---

## 5. Round 1 ~ Round 4 实施完成态与基线记录

| 轮次 | 涵盖项 | 状态 | 核心验证结论 |
| :--- | :--- | :--- | :--- |
| **Round 1** | R1-1 (`verifyJvm`)、R1-2 (PR 5 歌词偏移原子/有序通道)、R1-3 (PR 4 队列 FIFO 写入与事务读取)、R1-4 (Issue #1 Pending 回滚 & #6 PixelCopy 位图租约)、R1-5 (Issue #2 SAF 逻辑切片) | **已完成** (`v1.24`) | 14 模块 `verifyJvm` 全绿、纯引擎 0 Compose 边界通过、真机原位升级冒烟 0 崩溃/0 ANR |
| **Round 2** | R2-1 (PR 3 宽/窄屏 `NowPlayingDetailPanelHost` 去重)、R2-2 (PR 6 `AlbumQualityBadgeProbe` 提取)、R2-3 (Issue #5 `SubsonicUrlNormalizer` 统一与显式 `:443` 保留) | **已完成** (`v1.25`) | 14 模块 `verifyJvm` 全绿、`NowPlayingDetailPanelUiTest` 6/6 通过、真机原位升级冒烟 0 崩溃/0 ANR |
| **Round 3** | R3-1 (Issue #3 `AlbumCacheCompleteness` 共享判定与残缺缓存提示)、R3-2 (Issue #4 分页 TTL 分层与发行年分页并发/校验加固)、R3-3 (PR 2 Macrobenchmark 基础设施、严格 4 终态播放页旅程与 M4/M5 测试收口) | **已完成** (`v1.26`) | 14 模块 `verifyJvm` 全绿；无头模拟器 `NowPlayingDetailPanelUiTest` (6/6) + `M4NowPlayingPhysicsUiTest` (1/1) + `M5LiveLyricsUiTest` (1/1) 全绿；`BenchmarkJourneyContractTest` + `StartupAndMotionBenchmark` 2/2 通过 |
| **Round 4** | R4-1 (PR 7 纯 JVM 模块 `:core:media-container` 共享 ISO BMFF 顶层遍历与回归夹具)、R4-2 (`PlaybackIoCoordinator` 4 通道 FIFO 并发收口与 `StarSyncManager` 本地库按服互斥加锁) | **已完成** (`v1.27`) | 15 模块 `verifyJvm`（169 套件 / 1,077 单测）全绿、`:core:media-container` 0 Android/0 Compose 与 `:core:model` 零改动通过；全部 7 个审计 PR、6 个独立问题及次级 `PlaybackEngine` IO 并发加固 100% 完成 |

### 无头模拟器 Macrobenchmark 播放页基线（PR 2）
- **环境**：无头模拟器 `amplayer_api35`（API 35，60Hz VSync，`:benchmark:connectedBenchmarkReleaseAndroidTest`，5 次热启动迭代，`StartupAndMotionBenchmark#playerSheetExpandAndLyrics120Hz`）
- **空数据防静默契约**：`BenchmarkJourneyContractTest#nowPlayingJourneyFailsWithStepNameWhenDataIsEmpty` 验证通过（空态明确抛 `AssertionError` 并报告缺失步骤 `EXPAND_PLAYER` 与 `mini_player_bar`）
- **记录帧时基线**：
  - `frameCount`：中位数 `79.0`（范围 `58.0` ~ `89.0`）
  - `frameDurationCpuMs`：**P50 `4.68 ms`** / **P90 `19.30 ms`** / **P95 `25.69 ms`** / **P99 `49.76 ms`**
  - `frameOverrunMs`：**P50 `-10.93 ms`** / **P90 `3.34 ms`** / **P95 `11.13 ms`** / **P99 `35.85 ms`**
