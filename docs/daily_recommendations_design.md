# WeiloX 每日推荐（Daily Recommendations）设计

本文定义首页入口、单来源推荐引擎、Room v11 数据契约与上线验收。下文中的新增模块、表和接口均为实施方案；「现状」仅指已核对的代码。目前不改变 WeiloX 的播放队列语义、曲库同步策略或版本发布流程。

## 1. 产品契约

- 「每日推荐」为当前来源生成一份最多 24 首、有固定顺序的设备端歌单。不是服务器歌单，不调用创建歌单接口，不上传画像、近期跳过或排名。正常播放仍走现有 Scrobble 规则。
- 「当前来源」由 `serverId` 定义：每个新建在线服配置、每份本地曲库配置有独立身份。同名歌曲、相同曲目 ID、相同账号名、相同设备下载目录、相同后端的不同配置均不构成共享条件。主备线路仅是同一配置内的传输路径，不是新来源。
- 选中在线服的音乐文件夹时，推荐进一步锁定到该目录；Local 以一份本地曲库配置下启用的根目录合集为范围。不把在线服的离线下载当作 Local 曲目，也不为每个 SAF 根伪造独立的服务器身份。
- 有已生成数据时，不等网络即可显示；没有时只显示目标来源的占位或空态。离线可查看并不表示每首均已下载。普通播放、红心或后台同步不会令已展示的列表持续洗牌。
- 首版不做后台唤醒、全库候选拉取、跨服混合、外部音乐推荐服务或画像同步。算法常数为首版可测试默认值，随 `algorithmVersion` 管理；优化不应静默改写当天已生成的正式列表。

## 2. 源码核对与模块落位

以下路径均相对于仓库根目录；模块路径缩写仅用于定位，不代表当前已存在每日推荐实现。

| 边界 | 当前代码和限制 | 接入决策 |
| --- | --- | --- |
| Room | `core/database/src/main/kotlin/com/amplayer/navidrome/core/database/AmPlayerDatabase.kt` 为 v10，`exportSchema = true`；`di/DatabaseModule.kt` 注册显式迁移；`repository/OfflineFirstLibraryRepository.kt` 的远程目录写入使用 `catalogGeneration`，`clearServerDataInRoom` 按服事务删除；`entity/SongEntity.kt` 的主键为 `(serverId, id)` | 常态只查询 Room；在同一数据库增加派生快照和有界的本机事件，不建立第二份曲库；可选探索的目录写入复用现有世代栅栏和批量合并语义 |
| OpenSubsonic | `core/subsonic/src/main/kotlin/com/amplayer/navidrome/core/subsonic/SubsonicApiClient.kt` 已有 `getRandomSongs`、`getSimilarSongs2`、`getStarred2`、`getAlbumList2`、`search3`，其中已有专辑/搜索后台变体，但不能假设推荐端点默认也是后台流量；`network/DefaultSubsonicApiClient.kt` 经 `SubsonicHttpExecutor` 认证与容灾；`network/SubsonicRequestBudget.kt` 在同服、跨线路统一限流 | 不复制 Retrofit/OkHttp 或鉴权；扩展推荐用后台变体，复用已存在的协议能力、错误类型和优先级 |
| Local | `core/model/src/main/kotlin/com/amplayer/navidrome/core/model/ServerConfig.kt` 区分 `ServerKind.LOCAL_FOLDER` 与 `SUBSONIC`，`ServerId` 有 `local:` 命名空间；`core/local-scanner/src/main/kotlin/com/amplayer/navidrome/local/LocalRootScanner.kt` 只发布可读的扫描结果；`core/database/src/main/kotlin/com/amplayer/navidrome/core/database/repository/RoomLocalRootCatalog.kt` 以 `(serverId, rootId)` 管理已发布快照与条目，断连保留快照，禁用/移除收敛到存活曲目 | 推荐只读已提交的目录和根归属，不读文件树，不触发扫描，不创建任何远程请求 |
| 播放与收藏 | `core/playback/src/main/kotlin/com/amplayer/navidrome/core/playback/PlaybackEngine.kt` 的 `onActiveTrackBecameCurrent` 可写 `durationPlayedMs = 0` 的近期历史；`sync/ScrobbleTracker.kt` 有真实收听采样、Seek 重定位、阈值和远程提交；`core/database/src/main/kotlin/com/amplayer/navidrome/core/database/dao/PlaybackPersistenceDao.kt` 用 `(serverId, songId)` 关联历史；星标存在 `songs` 与离线待同步变更流程 | v10 历史不等于完成播放；新增本机收听结果，不从 Scrobble 队列推断收听/跳过，不改现有历史卡和远端提交语义 |
| 首页与会话 | `app/src/main/kotlin/com/amplayer/navidrome/ui/ListenNowScreen.kt` 已有 `MochiPullRefresh`、横滑专区和近期卡；`AppShellBrowseHost.kt` 的 `ListenNowTabHost` 负责收集并绑定回调；`LibraryBrowseViewModel.kt` 以服务器、音乐文件夹、Local 清单和类型切换会话，管理资料库同步并转发既有播放意图；`ServerSessionCoordinator.kt` 在切服持久化前同步使旧会话失效 | 独立 `DailyRecommendationsViewModel` 管理推荐状态；资料库 VM 不承担推荐计算，不把推荐塞进重型 `libraryOverview` 或首页列表刷新器 |
| Mochi 与转场 | `third-party/mochi-compose/mochi-compose/src/main/java/ui/feice/mochi/` 的 `basic/MochiPullRefresh.kt`、`effect/overscroll/MochiOverscroll.kt`、`effect/mask/MochiSmoothGradient.kt`、`anim/MochiMotionTokens.kt`、`list/MochiListRow.kt` 和 `basic/menu/` 已提供布局、手势、弹簧及菜单基线；iOS 外观由 `third-party/mochi-compose/mochi-ios` 和 WeiloX 桥接层提供；真实专辑缩放由 `app/src/main/kotlin/com/amplayer/navidrome/ui/navigation/AlbumZoomTransitionState.kt`、`AlbumZoomTransitionHost.kt` 负责 | 先通过 `:core:designsystem-am` 和 `:core:contextmenu` 复用既有逻辑与效果，不复制控件、不改第三方目录、不为推荐页伪造专辑模型 |

建议新增纯 JVM 模块 `:core:recommendations`，使用 `amplayer.jvm.library`，仅依赖 `:core:model`（或仅 Kotlin/JDK），放入候选融合、归一化、评分、去重、配额及日期纯逻辑。引擎入口可形如 `rank(RankInput): RankedSnapshot`：显式接收 `scope`、时点、候选、画像、近期曝光、策略版本、种子；同输入同输出。不读系统时间、不访问 Room/网络、不引入 Android、Compose、Media3 或 UI 类型。供业务共享的 `RecommendationScope` / `SnapshotRef` 等小模型放 `:core:model`，需要直接传入 Compose 的模型按现有稳定性配置登记。

`:core:database` 承载投影、事件持久化、快照读写与目录写入守卫；`:core:playback` 只生产收听结果；`:core:subsonic` 只提供可限流的协议原语。应用数据层 `app/src/main/kotlin/com/amplayer/navidrome/data/recommendations/` 编排会话、Room、时钟、策略和网络适配器，所有编排类仍为 0 Compose；应用 UI 层只收集状态、导航、发出播放意图。核心模块不反向依赖应用，也不为了推荐引入 `playback → recommendations` 或 `local-scanner → recommendations`。

```text
Play history / 本机收听事件 / Room 收藏 / 已同步曲库 ──→ scoped projections ──┐
Local 已发布根目录归属 ────────────────────────────────────────────────────┤
可选：同服 OpenSubsonic 补充 ──→ 验证 ──→ Room 目录合并 ──────────────────────┤
                    纯 JVM 排序 ← bounded RankInput ──────────────────────┘
                              └─→ Room 原子发布 ─→ 首页 / 专页 / 播放意图
```

## 3. 来源隔离、瞬切与并发写入

### 3.1 身份与范围

`TrackKey = (serverId, songId)`；`ScopeKey = (serverId, folderKey)`。`folderKey` 为非空带类型编码，例如 `all`、`local`、`folder:<opaque-id>`，禁止将空字符串、远端恰好名为 `all` 的目录与全服混同。来源类型通过已登记配置验证：`LOCAL_FOLDER` 必须具有 `local:` ID，远程适配器拒绝 Local ID；不能仅凭 URI、主机、用户输入字符串或远端返回的媒体 ID 判定来源。所有 DAO、JOIN、候选流、画像、负缓存、内存映射及 UI 事件携带作用域；不允许 `songId` 单键读写、不允许「找不到就用上一服」。

- 在线全服可以使用同服目录；在线指定目录只接受 Room 中有同服独立归属凭证的曲目。`OfflineFirstLibraryRepository.normalizeSongsFolder()` 会把请求目录补入缺失的 `songs.musicFolderId`，所以 v10 的值不能一律视为已验证，也不能直接回填归属。推荐的归属凭证来自 DTO 在归一化之前明确返回的音乐文件夹 ID，或经核对能确定实际目录归属的响应；在现有同步/可选补充的保守写入事务内更新凭证。目录请求参数只是意图，兼容实现可能忽略；不靠路径、专辑标签或当前目录猜测。没有可信凭证就不进入此目录，提示等待索引或改看全服（必须由用户主动切换，绝不自动跨目录填充）。目录专用画像也联结该凭证，不消费全服画像兜底。
- Local 按 `serverId` 从稳定的根归属查询；同曲目仍归属任一启用根则保留。新扫描只在事务成功后改善冷启池；断连/枚举不完整保留已发布元数据并标注可能不可播，显式禁用或移除后从投影过滤。清单变更时同步废弃旧播放许可，等当前启用根的查询结果，不在清单切换期间重用未复核的内存曲目。历史旧记录若没有可信根归属，待扫描补证，不为推荐强制迁移 URI 或重新读盘。
- 联机配置语义必须区分「更换传输线路/同账号更新凭据」和「更换账号或曲库」。普通线路切换继续用原 `serverId`，但取消旧请求并重新验证能力；备线路必须经用户配置为同一逻辑曲库，探测不到稳定实例 ID 时不猜测等价性。换账号、换逻辑后端或无法确认身份的同 ID 恢复不得沿用原 ID 和目录：新建来源，或阻止覆盖并提示以新来源导入；密码轮换且确认同账号时才保留身份。现有 `DataStoreServerRepository.restoreBackupServers` 有同 ID 替换行为，身份检查必须在公开入口和实际提交前覆盖，包括未激活来源，而不能只靠首页 VM 发出清理通知。

### 3.2 切换时序和校验令牌

1. 用户选 B，沿用 `ServerSessionCoordinator.prepareSwitch(B)` 同步使 A 失效；推荐的隔离监听立即停用 A 的点击、菜单、封面飞行、Room 收集及生成任务。切换状态先于稍后到达的 DataStore 状态；持久化失败则重新附着真实激活来源，不能继续使用失效的 A 令牌。A 的慢回调、解码图和已有导航栈都不能在 B 显示。
2. 推荐状态持有 `effectiveScope`（切换意图 + 已确认配置）；优先从已加载的 `servers` 配置表同步取得 B 的目录与类型，不等待 `activeServer` 二次发射。B 的目录尚未确认时仅显示中性占位；已确认时，同一帧选择 B 的有界内存镜像（Room 已提交投影，且 `scope/day/lifecycleToken/catalogEpoch` 匹配），否则发起按键 Room 读取。作用域用 `flatMapLatest` / 会话代次收集；发布 UI 前再次对比身份，防止 `StateFlow` replay 或迟到查询冒出 A。冷切换先显示 B 的占位再到 B 的数据，目标不是把磁盘查询做成主线程阻塞。
3. 只维护少量近期访问作用域的首页镜像（建议 LRU 4 份，每份不超过 24 个轻量投影，不存位图）；受 Room 失效与来源/目录变更保护，时间切换按新 `day` 匹配。详页只在可见时订阅完整投影。旧页的状态、滚动位置和动画锚点不穿越来源；回到 A 可直接读 A 当日快照。
4. 生成捕获 `scope + sessionEpoch + lifecycleToken + catalogEpoch + day + requestSeq`，可选远程调用还捕获配置/路由版本；作用域单飞，远程按服另外串行。取消是节省资源，不是正确性条件。每个事务在目录写入或快照发布前复核当前来源、数据世代、当前自然日和请求序号；使用 CAS/条件写判定胜者。目录重置/撤销与发布的持久化校验走同一事务顺序，已先提交的旧来源结果仍是旧来源数据，UI 代次立即屏蔽；主线程不等待 Room 写锁。范围回收须避开活动和在途范围，重建后不得重用旧请求许可。全新的 DataStore 配置由已确认生命周期入口登记，不允许普通事件、旧任务或 `upsert` 自动重新创建已删除来源。失败时保留已经提交的正确来源快照。
5. 「换源」与「删源」是不同操作：切服不丢数据；删一个未激活的服也先撤销该来源生命周期令牌，禁止新任务、销毁镜像/能力缓存、封闭写入口。撤销可持久化；删服流程按 `REVOKED → 移除配置 → Room 清理` 顺序可重入。App 启动对账续做已撤销删除，清掉已不存在的来源；在状态未核对前不展示/写入。数据库事务内的生命周期行删除负责真正级联。曲库重建推进目录世代并使快照重算，但保留同来源用户信号；本地事务发布后只唤醒必要的冷启或缺曲补建，不触发滚动式重排。不要跨 Room/DataStore 假设有原子事务。

切服验收定义：自切换意图起 0 帧显示错误来源；热命中目标同帧或下一帧呈现，冷命中只需索引直读，建议在参考真机热进程 P95 不超过 150 ms（包含渲染，不含首次启动/Room 升级），全程不等网络。快速 A→B→Local→A 和 A→B→A 分别验证：后者即使 ID 又相同，也拒绝旧 epoch 回调。

## 4. 数据输入与个性化算法

### 4.1 取数：有界候选池

| 通道 | 优先从 Room 读取 | 最大初始配额与说明 |
| --- | --- | --- |
| 喜爱 | 曲目红心，星标的专辑/艺人仅给少量加分 | 96；维护 existing star overlay，不以远程返回的 `false` 覆盖待同步收藏 |
| 回访 | 本机有效收听、同服已同步 `playCount`、近期真实收听曲目 | 96；分开查询本机频次和远端累计频次，归并时避免双计 |
| 亲和 | 前 8 艺人、前 6 流派，走 `song_artist_cross_ref` / `song_genre_cross_ref` 的同服索引；合辑用曲艺人而不是「Various Artists」 | 共 112；轮转取样，各桶设上限，不给热门艺人填满池 |
| 探索 | 入库时间可用时取少量最新轨，其余从作用域按曲目主键游标轮取 | 共 160；用有序键游标、到尾回绕，成功时才保存进度；冷启用同服稳定起点。不是全库均匀抽样，不把字典序当作相关度；大库实测偏斜后再决定是否增加稳定 hash 桶 |
| 可选远程 | 仅在线同服，在目录内容不足或确实需要补探索时 | 单个调用最多接受 40 首；整个排序输入按 `(serverId, songId)` 合并后最多 512，先保留各桶最低配额再截断 |

在 SQLite 上分别写 `ALL`、指定目录、Local 三种可索引路径，避免用可空 OR 混合关键查询。现有 `SongWithRelations` 的 Room `@Relation` 是单列关联，推荐画像不依赖它做隔离；艺人、流派与本地根使用显式复合键查询。Local 根用 `local_root_entries` 的 `(serverId, kind, itemId)` 查全部合格归属，不复用只返回一个根的 `findSongDirectoryLocation()`，也不复用会返回整棵子树的遍历 DAO。对超过 400k 曲目的库禁止 `ORDER BY RANDOM()`、全库拉入 JVM、全库 `GROUP BY`、深偏移分页和逐曲读取。`isStarred`、`playCount`、`createdAtEpochMs` 等已有前缀索引；最终查询按 `(value, id)` 进行稳定 tie-break，绑定批次建议不超过 200。指定目录走归属表索引，不把 `musicFolderId IS NULL` 当作「所有目录」。对按目录过滤且同时排序的热点，用 `EXPLAIN QUERY PLAN` 审核；必要时宁可先按目录有界取样再排序，也不做大目录全量排序。关联需要的艺人/流派、下载可用性和历史，一次/分块抓取，避免全实体反复装载。排序和聚合在工作线程进行；不持有写事务跑排名或等网络。

### 4.2 收听、红心与画像

- 红心取 Room 合并后的当前状态，考虑本地乐观收藏与 `pending_star_mutations`。取消红心只移除奖励，不视为负反馈。专辑/艺人红心不等价于所有子曲目红心，且只对当前作用域候选生效。
- `listening_history` 记录近期到达的歌曲，v10 常为零时长；可在无新事件时取最近最多 128 条，作为弱「曾打开」/避免立即重复信号，不能回填为已听、跳过或完成次数。升级不回写和伪造历史。`songs.playCount` 是可缺失的已同步累计值（通常不保证与本机统计独立，也不是受控时间窗口）；Local 仅用本机有效事件判断真实频次。
- `ScrobbleTracker` 达到半首或至多 240 秒的提交阈值后，由 `ScrobbleReporter` 先写 `pending_scrobbles` 再异步发送；成功送达会删待发项，`submission=false` 的 Now Playing 不入该表。它既不是可长期查询的频次来源，也没有 Local 或用户主动跳过语义，不能代替推荐事件。
- 在 `PlaybackEngine` 音频侧引入独立的 `RecommendationListenTracker`（可提取与 `ScrobbleTracker` 共用的实际进度记账原语，先为 Scrobble 保留现有行为）。以播放器 looper 上的队列项身份、逻辑播放轮次和 `Song.serverId` 绑定会话；沿用既有采样与事件，无新帧/毫秒轮询。累加 `min(正常媒体进度增量 / 播速, 单调时钟增量)`，Seek 跳变仅重定基，缓冲和暂停不累计，重建媒体项不自动成为新一轮。真实 Repeat 或回访才生成新轮次；从队列快照恢复不能把恢复的位置计为已听。
- 每轮最多一个结果：实际收听达到 `min(30s, max(1s, 50% 已知时长))` 时异步持久化 `QUALIFIED`；时长未知用 30s。只在明确用户主动离开曲目（首版成功的「下一首」及已可明确标记的用户选曲操作），在已有至少 1s 可听样本、尚未达到正阈值且少于 `min(15s, 20% 时长)` 时写 `EARLY_SKIP`，时长未知上限 15s。不误把 seek、上首重播、暂停、自动连播、交叉淡化预载、失败、焦点丢失、切服、关闭服务判为跳过；不能证明意图的 Media3 回调为中性。事件先绑定原曲目来源与令牌，再沿 `PlaybackIoCoordinator` 的异步 I/O 边界写入独立 DAO；每轮生成一次随机 `eventId` 并以 `INSERT IGNORE` 去重，重投沿用同一 ID，写入时要求来源令牌仍有效，独立于网络提交和当前 UI 选择。无结果轮次不写。保留合格事件独立写入的好处是进程突然退出最多损失尚未达阈值/尚未提交的那一轮。
- 生成时基于同一作用域内近 90 天有界结果（最多最近 4096 条），以 30 天半衰期对正反馈、7 天半衰期对跳过衰减；按每曲/每天额外限权（建议最多 3 次正反馈、2 次跳过），避免单曲循环扭曲画像。把正反馈及低量红心映射到曲艺人/流派，多标签分摊总权重。真实 ID 优先；缺 ID 时采用 NFKC、去首尾空白、`Locale.ROOT` 大小写折叠，限定在当前作用域。没有元数据的标签不设共享「未知艺人」桶。亲和权重用带平滑的累计强度归一化（例如 `x / (x + 4)`）；只持久化 Top 64 艺人和 Top 32 流派，是当天可重建派生值，不是用户数据的第二真相源。

### 4.3 评分、配额与顺序

各输入在 `[0,1]`，缺失为 `0`，不以「未知」作负面信号。首版评分（系数是相对权重，不是概率）：

```text
score = 2.40 * star + 0.35 * parentStar
      + 1.30 * frequency + 1.20 * artistAffinity + 0.75 * genreAffinity
      + 0.45 * freshness + 0.60 * explore + 0.20 * remoteAffinity
      - 1.80 * earlySkip - 0.90 * recentListen - 0.55 * recentExposure
      + 0.10 * seededJitter
```

- `frequency = max(normalize(deviceQualified), 0.6 × normalize(serverPlayCount))`，用 `log1p` 后以固定上限（如 20 次/100 次）归一，不能把同一次 Scrobble 和本机事件相加。`freshness` 基于可信入库时间按 30 天衰减，无时间时不奖励。`earlySkip` 聚焦最近 14 天衰减计数且封顶，`recentListen` 聚焦最近 48 小时，`recentExposure` 来自同一作用域前 3 个自然日的已发布结果（不等同用户实际播放）；`explore` 奖励未听及少曝光曲目，低置信 legacy history 只给轻量近期抑制。`remoteAffinity` 只奖励经验证的相似候选，不让远端顺序盖过本机星标。
- 从 24 个目标位置中，为熟悉、相邻发现、探索分别保留 10/8/6，按固定模板交织；一个候选可以进入多个通道，但只消费一次。排序稳定得分并以稳定 hash、曲目 ID 断平；seed 使用明确编码的 `(serverId, folderKey, localEpochDay, algorithmVersion, manualOrdinal)`，不依赖进程、设备随机数或集合迭代顺序。手动刷新成功增加 `manualOrdinal`，并轻罚上个版本中过量重复的曲目；小库无新组合可以返回原序并提示，不需要制造伪变化。
- 第一层硬去重是 `(serverId, songId)`。曲目已有可信 recording MBID 时可过滤同录音；没有时仅在归一化标题+主艺人+合理时长近似、且版本标记不冲突时保守折叠，不把 live/remaster、不同 CUE 切片或相同标题的不同艺人粗暴归并。采用可信可用性、正反馈/收藏、评分和稳定 ID 依次选代表；不删除 Room 目录数据。
- 初始同主艺人不超过 3 首，同专辑不超过 2 首，同流派不超过 6 首且相邻避免同艺人；默认不选近日反复早跳的曲目（如 7 天内 2 次）。小库按「通道配额 → 流派上限 → 专辑/艺人上限 → 相邻规则 → 弱近期惩罚」分轮放宽；来源、目录归属、曲目硬去重和明确强负反馈不放宽，不重复填充，允许 1–23 首或为空。正常库同时验收艺人覆盖、前五首重复、三日重合率，冷启不对未知标签设不可满足的门槛。

### 4.4 冷启动

有曲库无历史：红心优先但保留探索；没有红心则以最新、游标轮转和可得的艺人/流派分布生成，不将新版空历史解释为不喜欢。Local 新配置等待首个成功扫描；有旧快照但根断连依旧显示可识别的元数据，并按播放许可标记。在线新配置先用已同步目录/红心和现有首页同步的已落库小集合，不另拉完整曲库；在线仍不足 8 首可尝试一次有界远程补充。没有可信候选且目录正在同步或请求失败，保持 `WaitingForCatalog` / `Unavailable`，不能写入一个长期遮蔽真实数据的「今日空」；只有可信的目录完成信号且证实为零时才显示 `Empty`。现有后台同步在空查询不兼容时可能以随机样本结束分页；分页完成标记、随机样本为空或没有可信目录归属均不能证明目录为空。冷启生成不到 8 首可记 `PROVISIONAL`，等目录首次跨过 8 首或首次完成且候选确实增加时最多自动升格一次；正式快照在当天不因歌曲增多而变化。若切午夜过渡时仅有同作用域旧快照，可标明日期展示，绝不将旧日期改名为今日。

## 5. 在线适配、能力缓存与请求预算

| 情况 | 策略 |
| --- | --- |
| 共同基础 | 先读 Room。`getStarred2` 与 `getAlbumList2(NEWEST/RECENT/FREQUENT/STARRED)` 可为已有同步提供曲目或专辑种子，不能把专辑频次当作曲目频次；不按专辑逐一抓详情。复用现有结果和目录同步游标，不重复跑两套首页/全库同步。 |
| Navidrome | 如已有 `PingResult.type` 或可信握手返回 Navidrome，仅作为候选策略提示；有高置信种子且全服范围时可以低成本尝试一次 `getSimilarSongs2`，具体服务配置/版本可能不支持或返空。冷启优先 `getRandomSongs`，必要时传服务已存在的流派字面值；不调用 Navidrome 私有管理 API，不依赖额外的服务插件。 |
| 通用 OpenSubsonic / 旧兼容服 | 复用既有 `ping` 与 `getOpenSubsonicExtensions` 协商 `formPost` 等协议特性；扩展列表不能证明基础 REST 端点可用。先用本地；必要时一次 `getRandomSongs(size, genre?, musicFolderId?)`，指定目录只收可信归属。该方法明确不可用且在剩余请求预算内时，可尝试 `search3Background` 的有界单页（非空、已有同服的艺人/流派种子优先；空查询兼容性不能假定）。`getSongsByGenre`/`getTopSongs` 不是现有客户端推荐能力或首版依赖。非 Navidrome 不禁止相似端点，仅在已有正向能力记录且作用域允许时启用。 |
| Local / 应用离线模式 / 无网 | 0 推荐网络请求；取消已在途可选补充。无外部个性化服务；本地信号照常入库，网络恢复只唤醒当前可见且仍待补的范围。不以手动刷新绕过离线模式或静默开启整库同步。 |

- 探测即真实的小量数据请求，不为每次切服额外打 `ping` 或扫扩展。能力记录 `UNKNOWN / WORKS / UNSUPPORTED`，用 `(serverId, lifecycleToken, configCapabilityRevision, routeId, method)` 缓存（只存不透明 ID 与过期时间，不存 URL 或凭据；正向建议 7 天，明确不支持 24h）。主备返回来源不能准确归因时，不将负结果推广到整个服务器；路由改变/重配/删服取消在途并使有关能力失效。空列表是成功但无结果，不证明不支持；缺少种子或 ID 不存在也不是能力失败。仅明确、可归因的「未实现/方法不存在/协议不兼容」才负缓存，不能将任意 HTTP 404、Subsonic 70 或错误文本直接等同于不支持。对鉴权/证书错误按现有状态提示，不私自重试、探测其他能力或绕过校验。
- 429 或任意 `Retry-After` 使用 `HttpRetryAfter` 解析结果，按服设置推荐 `nextRemoteEligibleAt`，当次停止（不切线路绕过限流、不改用其他方法）；IO、超时、5xx 交给既有执行器按路由策略处理，推荐不再套重试循环；失败时只用 Room，同服下一次前台资格检查有冷却（建议 15 分钟）。取消向上传递，不写错误缓存、不记空快照。服务端更长的退避优先于默认冷却。建议跨进程保留推荐冷却截止点，不在日志打印主机、路径、歌曲或用户行为。
- 推荐默认纯 Room。一次可选补充最多 2 个逻辑调用、同一时刻同服最多 1 个推荐逻辑调用；给首屏不计数据库渲染的补充链统一可取消截止时间（建议 4s），有本地可用数据不等网络。逻辑调用的线路尝试/协商仍由共享执行器管理。新增显式 `BACKGROUND` 变体，不能直接拿当前默认为 `INTERACTIVE` 的 `getRandomSongs` / `getSimilarSongs2` 充当后台，也不能为手动刷新升级为播放流量。继承同服跨主备、REST、封面、流和下载的 `SubsonicRequestBudget`：总物理并发 `≤4`，非播控 `≤3`，第 4 槽留给播放；优先级 `PLAYBACK > INTERACTIVE > BACKGROUND/DOWNLOAD`。不用私人客户端、另一套网络信号量或未带预算标签的请求，不跨服补满名额。现有拦截器实际按 authority 与线路别名组记账，同 authority 的多个配置可以共享更保守的预算，但不共享数据。线路拓扑编辑时别名组可能合并已有活跃计数，验收必须覆盖重配竞态；若现状不能保证合并瞬间上限，先让共享调度器接管合并前停发/排空，不能另建推荐预算掩盖问题。长时间排队按超时丢弃补充，不阻塞现有目录同步或推荐展示。
- 将远端 DTO 转为有作用域的候选，校验曲目 ID/来源、目录归属及音频类型，仅在来源/目录世代仍有效时调用 Room 现有批量保守写入模式；不以列表摘要覆盖详情、星标或归属。先提交 Room 再以数据库投影参与排序；裸网络结果不进入 ViewModel。远端 transient 空返不清缓存、不重建目录、不把相似结果作为可访问目录的证明。

## 6. 自然日、刷新与离线行为

`day = Instant(clock).atZone(ZoneId).toLocalDate()`；主键写 `LocalDate.toEpochDay()`，不使用服务器时区、UTC 日期截断或固定 24 小时加法。保存生成时的 `zoneId` 便于诊断，时区不是快照分区键：切时区仍是同一日就复用当天；跨日期读取对应日条目；回拨到历史日期，只要仍有该日快照就复用。只按当前日期校验新发布，不让未来快照冒充昨天。前台可见时计算**下一个本地日的 `atStartOfDay(zone)`** 单次挂起，到点重新读系统时钟/时区，正确处理夏令时 23/25 小时及午夜偏移。退后台取消该计时；前台恢复、系统时间/时区变化、日切、当前来源就绪与本地目录有效发布为事件源。无 WorkManager 周期任务、无精确闹钟、无常驻帧时钟。

| 事件 | 处理 |
| --- | --- |
| 首次打开/切回/日期变化 | Room 先选当天；没有则优先显示 7 天内同作用域最近的有效历史快照，标明实际日期并开始构建当天。旧快照不可覆盖今天已提交列表。没有缓存则显示目标来源占位。 |
| 普通回页/收藏/播放/同步 | 已发布顺序不变；可播、歌曲名和收藏态是 Room 即时投影。更新数据用于次日或手动刷新。扫描新增只触发待建或允许一次的临时升格。明确删除、移出作用域则立即过滤，快照大幅失效（如原列表大于 8 首、剩余不足 8 首）可对同日执行一次修复，不为每条目录变更洗牌。 |
| 首页现有下拉、底栏复点刷新 | 保留正常资料库刷新规则；仅 `ensureToday` 合并到推荐构建，不当作「换一批」；不因为三个横滑区重组串发网络。 |
| 专页「换一批」 | 使用同一单飞。前台点击 2 秒防抖；同作用域成功换批冷却 10 分钟，建议每天最多 3 次；从该日快照的 `manualOrdinal` 算次数并原子推进，失败不消费成功次数但仍有短退避。时区或手动改时导致再次进入已见日期时，继续使用当天历史次数，不从零开始。进程内用单调时钟，重启用已保存 UTC 时点/日期核对；系统回拨时不无限锁死（本地冷却上限按策略钳制、服务端退避按接收时间重算但不被手动动作绕过）。防抖是防重入，不用每秒倒计时动画。网络补充是可选项，Room 足够时离线也能换批。不对自动午夜更新增加 `manualOrdinal`。 |
| 刷新失败、日期再变或来源切换 | 取消并保留可用快照，清理刷新态；拒绝向旧日期/旧来源发布。紧接午夜的用户操作须重新校验；新自然日使用新的每日次数。 |

离线时只显示来自 Room 的信息；播放走既有 Local/下载/完全缓存策略，不能假设所有已同步曲目具备音源。队列提交前按现有下载状态与播放层完整缓存判定过滤，不把仅有部分字节的流判为可离线播放；对于不能廉价证实可播的条目显示「未缓存」或「重新连接来源」，不要逐条访问 SAF 或在 Compose 预探测。下载文件已丢失等最终失败由播放器处理。无可播条目保持现有队列，给出短反馈；若用户点的是不可播条目，不静默播放下一首。

## 7. Room v10 → v11 持久化契约

采用加法迁移。以下为逻辑列定义；`TEXT/INTEGER/REAL` 为 SQLite 亲和类型，未标 `?` 则 `NOT NULL`，布尔、枚举用约定整数或稳定文本，不能用 Kotlin ordinal 作为持久协议。时间戳为 UTC epoch 毫秒，天键为相对自然日，令牌为不含账号信息的不透明值。

| 表 | 主键和字段 | 关系 / 索引 |
| --- | --- | --- |
| `daily_reco_sources` | `serverId TEXT` PK；`kind TEXT`、`lifecycleToken TEXT`、`state TEXT` (`ACTIVE/REVOKED`)、`remoteNotBeforeMs INTEGER?` | 仅记录推荐写入许可；不是服务器配置 SSOT，不含 URL、清单、密钥、账号；来源配置仍由服务器仓库持有 |
| `daily_reco_scope_state` | PK `(serverId, folderKey)`；`samplingCursor TEXT?`、`lastManualAtMs INTEGER?`、`lastAccessAtMs INTEGER`、`algorithmVersion INTEGER`、`requestSeq INTEGER`、`catalogEpoch INTEGER` | FK `serverId → sources`，级联；按来源读取少量范围即可清理，不为小表增加全局扫描索引 |
| `daily_reco_snapshots` | PK `(serverId, folderKey, day)`；`revision INTEGER`（用推进的 `requestSeq`）、`state TEXT` (`READY/PROVISIONAL`，可选经证实的 `EMPTY`)、`algorithmVersion INTEGER`、`generatedAtMs INTEGER`、`zoneId TEXT`、`manualOrdinal INTEGER`、`itemCount INTEGER`、`coldUpgradeUsed INTEGER`、`repairUsed INTEGER`、`catalogEpoch INTEGER` | FK `(serverId, folderKey) → scope_state`，级联；PK 支持精确日查与历史按日倒序最近一条 |
| `daily_reco_folder_membership` | PK `(serverId, songId)`；`folderId TEXT` | 仅保存有可信直接依据的在线曲目归属；索引 `(serverId, folderId, songId)`，FK `(serverId, songId) → songs(serverId, id)` `ON DELETE CASCADE`。来源撤销后不可用，重建清该服凭证；同服同步给出明确新归属时原子替换，缺失字段不构成新归属。 |
| `daily_reco_items` | PK `(serverId, folderKey, day, position)`；`songId TEXT`、`lane TEXT`、`reasonCode TEXT?` | FK `(serverId, folderKey, day) → snapshots` 级联；唯一 `(serverId, folderKey, day, songId)`；不保存全部得分信号、URL、SAF URI、歌词或队列。通过 `(serverId, songId)` 关联 `songs` |
| `daily_reco_listen_events` | PK `(serverId, eventId)`；`songId TEXT`、`occurredAtMs INTEGER`、`outcome TEXT`、`heardMs INTEGER` | FK `serverId → sources` 级联；索引 `(serverId, occurredAtMs, eventId)` 供范围/清理，`(serverId, songId, occurredAtMs)` 供逐曲窗口。事件只归原来源；生成目录画像时联表判断归属，缺归属则丢弃该输入 |
| `daily_reco_affinity` | PK `(serverId, folderKey, dimension, affinityKey)`；`weight REAL`、`computedAtMs INTEGER`、`algorithmVersion INTEGER` | FK `(serverId, folderKey) → scope_state` 级联。维度仅 `ARTIST/GENRE`，索引一般由前缀主键覆盖，快照发布时替换有界 profile。不允许对全库跑观察式聚合 |

不为 `items/events → songs` 添加外键：现有目录重建或局部移除/重插不应连带删除整套推荐行为。展示和播控都必须用带作用域的 `INNER JOIN` 屏蔽缺失/无权曲目，不展示孤立 ID；显式删源仍由推荐父行强级联。快照只有一个当日版本可见；版本切换用 `UPDATE/UPSERT` 加显式替换子行，禁止对存活父行用 SQLite `INSERT OR REPLACE`（可能先删后插而级联清空画像/子数据）。

DAO 接口与查询形态：

```text
observeToday(scope, day), observePrevious(scope, beforeDay, minGeneratedAt)
  → 读有序快照+曲目投影；校验来源、目录、Local 根归属及 revision
prepare(scope, day, trigger, lifecycleToken) → Claim?        // 短事务推进 requestSeq
readRankInput(claim, bounds) → RankInput                   // 一致的有界读取
insertListenEventIfActive(event, lifecycleToken) → Boolean
publishIfCurrent(claim, sortedTrackKeys, affinity, cursor) → Committed | Rejected
readForPlayback(scope, day, revision, lifecycleToken) → OrderedTracks?
pruneBySource(serverId, cutoff), deleteRecommendationSource(serverId)
```

查询要点示例（指定文件夹用独立查询；此处略去轻量列投影中的其他字段）：

```sql
SELECT i.position, s.id, s.title, s.coverArtId
FROM daily_reco_snapshots AS h
JOIN daily_reco_items AS i
  ON i.serverId = h.serverId AND i.folderKey = h.folderKey AND i.day = h.day
JOIN songs AS s ON s.serverId = i.serverId AND s.id = i.songId
JOIN daily_reco_folder_membership AS m
  ON m.serverId = s.serverId AND m.songId = s.id AND m.folderId = :folderId
JOIN daily_reco_sources AS r ON r.serverId = h.serverId AND r.state = 'ACTIVE'
JOIN daily_reco_scope_state AS p
  ON p.serverId = h.serverId AND p.folderKey = h.folderKey AND p.catalogEpoch = h.catalogEpoch
WHERE h.serverId = :serverId AND h.folderKey = :folderKey AND h.day = :day
  AND r.lifecycleToken = :token AND h.revision = :revision
ORDER BY i.position;
```

头和子项一次投影或 `@Transaction` 一致读；头已存在但无可投影条目，可产生「缺曲/待重建」，不要在 UI 端临时再查其他来源。首页只观察预览投影（建议最多 6 首）；Room 表级 invalidation 不代表另一服更新可产生 UI 帧，以 scoped SQL + 稳定模型 `distinctUntilChanged` 抑制；如全库同步时重查过于频繁，按测量将快照读取与目录可用性订阅分开/合并失效事件，仍以 Room 验证最终投影。发布事务内依次（1）核对令牌、日键、请求序号和目录世代；（2）复核最终最多 24 条曲目均可归属；（3）替换头、条目及画像并推进游标/手刷计数。CAS 失败直接丢弃，目录变化导致结果大幅缩水则捕获新令牌按规则重试，不提交跨代数据。

迁移实施：

1. 在 `core/database/src/main/kotlin/com/amplayer/navidrome/core/database/migration/DatabaseMigrations.kt` 定义 `MIGRATION_10_11`，以先父表后子表顺序建表和索引；Room 列名、默认值、全部复合外键与导出 schema 必须一致。新表为空，不扫描既有 400k 曲目、不回填播放历史、不迁移歌词/队列。若需新增大表索引，先量化升级开销并确认基线；没证明必要前，不在首次升级同步加多个大索引。
2. 在 `AmPlayerDatabase.kt` 登记 Entity/DAO、升到 11，保持 `exportSchema = true`；纳入 `DatabaseMigrations` 的全量注册列表，经 `di/DatabaseModule.kt` 既有 `.addMigrations` 生效；禁止 `fallbackToDestructiveMigration` 和双写另库。导出 `core/database/schemas/com.amplayer.navidrome.core.database.AmPlayerDatabase/11.json`，保留 `10.json` 及历史文件。进程升级后，以已确认配置列表惰性登记合法来源，无需读取 v10 配置秘密。
3. 在 `clearServerDataInRoom()` 现有单服事务删推荐父行，由 FK 级联清 `scope_state`/快照/条目/事件/画像；删除时通知现有缓存和后续任务，归属凭证随该服 `songs` 删除，亦可在事务中显式清理。目录单服重建只失效该服快照/采样游标/归属凭证/派生画像，不删自己的历史结果，亦不碰其他来源；当日头保留 `manualOrdinal`，旧目录世代不展示，重算沿用当天已用次数。授权变化先撤销旧范围许可。推荐的目录世代在重建与权限收缩时于同一 Room 事务递增；Local 普通根发布仍沿用现有原子快照，不为推荐改变 `scanId` 语义或强行回填扫描代次。新增推荐数据不改变曲库 `OtherCacheSql` 的保护集合，不因推荐曝光而无期限保留远程目录；设置中「其他缓存」与持久曲库索引既有语义不变。
4. 每来源/范围保留最近 14 日且至多 14 份（日快照 ≤24 曲）；可展示的旧快照最多 7 天。保留 90 日推荐行为，按来源再封顶最近 20,000 条，分批清理（如每次最多 512 行），用成功发布/前台进入触发低优先级维护，远离播放/滚动关键路径。过期范围允许运行维护删除；最近范围上限可设 8，有超过上限的真实目录时最久未访问者按需重建，绝不可复用其他范围快照。时间调整到未来不导致覆盖当前日，清理依据日期窗口与安全的 UTC 年龄/数量上限。
5. 不加入 WeiloX 导出备份：生成列表、画像、缓存随目标设备重算；本机近期跳过/收听结果是敏感行为也不导出。保持现有服务器配置与用户备份类型，不扩展 `app/src/main/kotlin/com/amplayer/navidrome/backup/BackupManager.kt` 的备份负载；恢复同一身份且未删库可继续用本机资料，跨设备无画像。系统备份需单独处理：`app/src/main/AndroidManifest.xml` 现为 `allowBackup=true`，主源集未配置 `fullBackupContent` / `dataExtractionRules`。推荐落地时为 API 29–30 的 Auto Backup 和 API 31+ 的云备份/设备迁移同时排除 Room 数据库文件及相关 SQLite sidecar，保留其他备份域与既有 SAF 导出；Room 无法仅排除几张表。此选择影响整个 Room 文件的系统级迁移（包括队列/历史/本地设备歌单等），进入实现前需与产品确认；隐私验收通过前不启用推荐事件采集，不宣称已有系统备份豁免。

## 8. 首页、专页与播控

### 8.1 首页状态与专页导航

- 在 `ListenNowScreen` 的 `LazyColumn` 增加独立 key/contentType 区块，默认作为首个核心区块，放在 Hero 与其他内容区块之前，首页只显示「每日推荐」入口和最多 6 首来源一致的预览。保留 `ListenNowScreen` 的 `MochiPullRefresh`、横滑状态与复点逻辑，由 `ListenNowTabHost` 绑定刷新回调；如采用横滑预览，复用 `mochiContainedScroll`、`HomeCarouselCardLayoutMetrics`、现有封面 loader 和状态按 `ScopeKey` 隔离；不改变现有三组横滑的几何/节奏。
- 首页的稳定状态模型区分 `LoadingTarget`、`WaitingForCatalog`、`Ready(snapshotRef, preview)`、`Previous(snapshotRef, date)`、`Empty`、`Unavailable`，刷新态是附加属性而非替换所有内容。无可信内容时占位不呼吸、不自动播放；有旧列表显示生成日期以及更新提示，离线提示只说明能播放已下载/可用曲目。来源名由已配置 UI 模型提供，不用 URL 代替。不展示算法权重、协议名或调试 chip。
- 扩展 `ui/navigation/BrowseBackStack.kt` 的 `BrowseRoute.DailyRecommendations`，保存 `ScopeKey`（不是歌曲列表或 URI）；入口使用 `AppShellBrowseHost` 现有 `IosParallaxNavTransition` push/pop 与顶部返回手势，恢复时验证作用域和来源存活。打开详情时绑定当前作用域的当天/可显示历史快照，每个点击携带当时的 `SnapshotRef`；当前页面可以接收同作用域今日正式更新，但在滑动手势/打开菜单时不强制跳顶，更新落地前检查操作引用。切服、目录切换、删除、活动根清单变化按作用域规则收回不可用的推荐栈/菜单和锚点；手势取消后回到原位，不因日期更新或网络失败回退出页面。
- 专页建议有标题、日期/必要离线说明、播放/随机播放、曲目列表和一个「换一批」溢出动作。先核对 Mochi `navigation/MochiLargeTitle.kt`、`MochiBackButton.kt` 的大标题/返回键与手势基线，能在当前壳层通过 WeiloX 适配重用就重用，但不嵌套第二个 `MochiNavHost`。使用现成 `WeiloMochiButton`、`WeiloMochiIconButton`、`WeiloMochiListRow` 或现有歌曲行；曲目详情仍是现有专辑/艺人/曲目信息路径。用稳定不可变小投影、`Modifier.Node` 与按需计算锚点；只在点击/长按/转场时读 `boundsInRoot()`，高频动画值延迟到布局/绘制。列表按 `TrackKey` 稳定键，容器按 `ScopeKey` 键控，长按选择与滚动没有双宿主竞争。按钮可键盘/无障碍触发，语义区分「打开每日推荐」「播放每日推荐」「换一批」；排名不以纯颜色表达，日期本地化，触控区域满足项目标准。

### 8.2 复用动效，不引入第二套玻璃或缩放系统

| 场景 | 复用路径与规则 |
| --- | --- |
| 封面与卡片 | 复用 `AmArtworkRadii` 的 G2 几何、`AmHardwareShapes` / `Shape.toHardwareClipShape()` 与 `AmCoverArtwork` 的缩略请求。高频滚动走 HWUI 快路径和缓存描边；不用每帧分配的 G2 路径。首页以同服已有封面作为非实时封面图层，可用静态占位；不为每张卡开启独立流体/模糊，不在首帧批量预取原图。 |
| 背景与滚动 | 继承 `ProvideMochiOverscroll`、`MochiSmoothGradient`、`AmPinnedGlassTopBar`/现有渐隐及底栏 `LocalSharedBlurredBackdrop`，不自建第二份背景录制。当前 `ListenNowPinnedTopBar` 传入 `backdrop = null`，本功能保持主页这个静态路径；专页可用现有宿主允许的采样能力，不借推荐入口改造主页吸顶栏。只在现有罩层允许时采样，沿用 API 33+ 玻璃与 API 29–32 静态回退；横滑不触发底栏亮度回读，不在每行铺玻璃或全屏模糊。 |
| 菜单 | 复用 `AppleMusicContextMenus` 的歌曲动作装配和 `AmContextMenuHost` / `amContextMenuAnchorTrigger`，继续通过 `:core:liquidmenu` 保持按住、同指滑选、取消与触觉节奏。沿用现有 G2 面板/高亮、原位展开、防误触和局部材质，不在推荐区另起一个 Mochi Popover 或 Material 菜单与其抢手势。可用现有 `AmTrackMoreButton` 给 TalkBack 与键盘提供非长按路径。 |
| 导航与相册 | 推荐封面/拼贴不是专辑锚点，首页到推荐页走现有视差页面导航。真正打开列表曲目的 `Album` 时，若有可见且匹配的封面，才用 `albumZoomSourceArtwork` 与现有 `AlbumZoomController`，共享 G2 半径、首尾帧、底栏极性预览和拖退门控；没有合法锚点或相册未索引时使用普通专辑路由或既有不可用提示。不造 `Album` 或虚构专辑 ID，不修改全局弹簧参数。 |
| 内容提交 | 用稳定 key 或现成 Mochi 有限 `Fade/FadeOut`/Press token；推荐刷新不驱动列表逐行弹跳和持续亮度采样；换来源绝不 crossfade 出上一服的内容。沿用减少动态效果策略和主题切换机制。新的视觉尺寸、手势细节或动效若既有组件无法确定，实施前请用户提供短参考视频，并逐帧对齐关键转场；本文不为未确认动效发明新参数。 |

### 8.3 播放动作和作用域校验

| 动作 | 行为 |
| --- | --- |
| 播放 / 随机播放 | 以 `SnapshotRef(scope, day, revision, lifecycleToken)` 一次直读可用歌曲；点击后重新核对来源、队列意图代次和快照版本。按已展示顺序开始；随机走既有 `shuffle` 参数，不改快照。允许直接播放同来源的已标明旧列表，不把它改写为今日。 |
| 点曲目 | 从该曲目开始播放可用快照顺序，用 `songId` 在过滤后的列表中重新找位置；一首单播仍可通过现有 `playSingleSongOnly`。切换列表导致曲目过期时提示重试，不混填别处歌曲。 |
| 下一首 / 稍后播放、收藏、专辑/艺人、媒体信息 | 按曲目的 `serverId` 和当前作用域校验，复用 `LibraryBrowseViewModel.playNext/playLater/toggleFavorite` 及已有菜单与媒体页。与现有队列的来源不一致时禁止插入，并说明需先切换；不因推荐另启播放服务、改写下载文件或强制替换已有队列。 |

替换队列接入 `LibraryBrowseViewModel.playSongs` / `LibraryPlayIntentCoordinator` 已有「新意图获胜」纪律：不要在 UI 先异步查 Room、随后不经协调器就提交导致抢过用户更新的播放操作。给推荐的异步查询分配现有意图令牌，在最终 `PlaybackController` 边界（含异步挂起或服务未连接排队）再次确认身份，禁止旧 UI 命令晚到重开 A 队列。若添加 `QueueSourceType.DAILY_RECOMMENDATIONS`，同时核对类型穷举、`QueueSourceContext`、Room 字符串转换和恢复缺省值，`sourceId` 为不透明快照引用，不伪装成服务器歌单；快照过期不破坏已经提交的队列。节目播放由常规音频链记录，后台编排绝不发送 `nowPlaying`/`scrobble`。

## 9. 实施顺序、开关与风险

| 阶段 | 工作与合入门槛 |
| --- | --- |
| 0 · 契约与夹具 | 固化 `ScopeKey`、身份变更/恢复入口、离线和目录成员判定；构建两个同 ID 曲目的模拟在线服与一份 Local 测试数据。记录 v10 首页与大库基线。 |
| 1 · 数据与纯算法 | 先合入引擎、v11 迁移、DAO 与清理/删服栅栏；测试真实 schema 与保留数据；应用级开关默认不触发推荐任务或事件收集。先实现仅 Room 的候选与临时快照逻辑。 |
| 2 · 真实信号和编排 | 接入播放 looper 结果、来源会话、日期和防抖；Local 扫描提交联动；先验收双服/Local 和撤销/重启；仍保持网络补充关闭。 |
| 3 · 首页、专页、队列 | 复用 Mochi/WeiloX 组件和浏览栈，接收必要视觉参考后确定未覆盖的外观细节。做四态主题、触摸/无障碍与 120Hz 验收，测有/无目录同步与正在播放两组。 |
| 4 · 网络补充与发布验证 | 用 MockWebServer 验证 Navidrome/兼容服能力、超时/主备/429 与共享预算；远程补充使用独立可关闭的开关。通过整仓构建、版本升级和真机测试后再评估默认开启。 |

回滚优先关远程补充，其次关闭入口与编排/事件采集；保留已升级的 Room v11 和标准清理能力，不以安装旧 schema 应用或破坏性迁移作为回滚手段。正式实施后的版本与开发指南同步走项目交付流程，本设计不占用现有版本发布。

| 关键风险 | 防护与观察 |
| --- | --- |
| 串服、同 ID 恢复置换或目录参数被服务器忽略 | 操作及查询双键、作用域标记、会话代次、身份恢复检查、缺证明时不入池；对称做 A→B 和 B→Local 的竞态测试。 |
| Room 首次升级阻塞、全库同步引发无效刷新 | 加法空表、小事务、有界查询和索引计划审核；稳定投影，只有冷启/修复必要事件参与生成；对启用进度/下载/目录同步的组合做 trace。 |
| 短曲、Seek、换轨和离线提交造成错误画像 | 使用真实增量、明确意图、每轮幂等；Scrobble 队列是网络送达而非行为来源。上线可单独关闭行为采集。 |
| 冷启动、数据稀疏和听感单一 | 预留探索、同实体去重、适度退限并允许少于 24 首；验收独立曲目数、艺人覆盖、次日重合率；不依赖外部榜单或外部画像。 |
| 抢占流媒体或失去离线可用性 | 共享预算与短截止时间，缓存先行；可播明确验证，网络补充失败/关闭不影响 Room 日单或本地音频。 |
| 时间回拨、夜间刷新与程式化动画 | 系统时间/时区事件与一次性前台午夜调度；放弃过期发布，无后台唤醒/倒计时；跑静置关键帧/CPU 验收。 |

## 10. 测试与交付验收清单

| 层 | 验收内容 |
| --- | --- |
| 纯 JVM | 注入时钟与固定 seed：同输入多次完全相同、字典迭代顺序扰动不改结果、手刷和不同日有受控变化。逐一验收红心/正负信号、缺标签、未知服务频次、重复录音及不同 live/CUE 版本、少于 24 首放宽顺序、非候选不入选。跨时区日期相同/不同、DST 23/25 小时、时钟回拨、午夜提交、进程重启冷却，断言不重发或卡死。 |
| Room / 迁移 | 沿用 `core/database/src/test/kotlin/com/amplayer/navidrome/core/database/migration/DatabaseMigrationsTest.kt`，另加 `MigrationTestHelper` 真库保留测试：从 v10 和支持的旧版链路升级，覆盖用户收藏、近期历史、下载、队列、Local 树、FTS、歌词/偏移及待同步变更，校验导出 schema/索引外键。读写事务竞态（同日双写、崩溃恢复、父级删除与迟到写、目录重建、作用域清理）；400k 曲目夹具上审核查询计划、查询返回及峰值堆，不能靠 SQL 退化为整库排序。 |
| 网络 / 类型适配 | 参考 `core/subsonic/src/test/kotlin/com/amplayer/navidrome/core/subsonic/SubsonicRequestBudgetTest.kt` 与 `SubsonicFullCatalogSyncApiTest.kt`。验证成功/空返、明确不支持、不同主备能力、错误目录参数/未知归属、429 `Retry-After`、401、TLS、IO、取消。推荐+播放+同步+下载+封面混合时测同服实际峰值 ≤4、非播控 ≤3、播放槽不被推荐挤占；Local 和离线模式请求数恒为 0。 |
| 播放 | 扩展 `core/playback/src/test/kotlin/com/amplayer/navidrome/core/playback/PlaybackEngineTest.kt` 与 `sync/ScrobbleTrackerTest.kt`（后者在同测试包目录下）。事件写入独立于网络，Local 可记结果但 0 Scrobble；Pause/Seek/缓冲/倍速/自然结束/自动跳转/用户跳过/循环/交叉淡化/服务解绑/恢复不误计；取消队列意图时推荐不能覆盖用户后来选择，下载不完整/授权失效不误播。 |
| App / 数据隔离 | 延续 `app/src/test/kotlin/com/amplayer/navidrome/ui/ServerSessionCoordinatorTest.kt` 与 `ui/navigation/AppShellNavigationStateTest.kt` 夹具思路。两在线服与 Local 均放同曲目 ID 和同名曲目，分别收藏、产生收听和早跳，验证快照/画像/缓存完全隔离。断网 A↔B↔Local 切换、飞行转场/菜单中切换、切到新服正在写快照、删未激活服、同 ID 恢复、同服目录切换/Local 根移除、切回热命中和进程恢复均不出现旧帧或错误动作。 |
| UI / 性能 | 首页纵向与横向、专页列表 120Hz，比较变更前后参考真机 `framestats` 和 FrameTimeline 分位/掉帧：120Hz 帧预算约 8.33ms，不得出现新增的持续 `>16.67ms` 大尖刺、位图上传尖刺或滚动期坐标扫描。静置 3–5s 看 `gfxinfo` 接近 0 帧、逐线程 CPU 归低；停采封面/玻璃、0 崩溃、0 ANR、0 `SQLiteConnectionPool` 阻塞警告，`dumpsys meminfo` 无常驻膨胀。测返回打断、主题四态、减少动态效果、API 29–32 回退和 API 33+ 玻璃；关键过渡按录屏原帧率抽帧核对连续性。 |
| 隐私 / 构建 | 验证导出与恢复不含推荐行为、画像或快照，日志与夹具不包含真实服务信息；`:core:recommendations` 与相关 `:core:*` 运行时依赖树无 Compose；落地后先跑相邻模块单测与 Room 仪器测试，再跑 `verifyJvm`、`arm64-v8a` Debug/Release、`:app:lintVitalRelease` 与设备原位升级。设备命令显式绑定目标序列号，按 [开发指南](../DEVELOPER_GUIDE.md) 运行。 |

发布门槛：来源错显/错播、可触发跨服写入、v10 升级丢数据、单服并发突破 4、静置持续产帧任一不达标即关闭功能并修复；推荐多样性可用匿名固定测试夹具迭代，不能以收集或上传真实用户播放画像换取验收。
