---
name: weilox-motion-taste
description: >-
  Use when designing, tuning, or reviewing Jetpack Compose animations, gestures,
  micro-interactions, Liquid Glass surfaces, typography polish, or 120Hz motion
  fluidity in WeiloX. Synthesizes universal motion-craft principles with
  `third-party/mochi-compose`, `AmMotion`, and `ARCHITECTURE_INVARIANTS.md`
  to audit easing, timing, interruptibility, restraint, and 8.3ms frame budgets.
---

# WeiloX Motion & UI Taste Review (Jetpack Compose / 120Hz Liquid Glass)

> 面向 Jetpack Compose 与 120Hz 液态玻璃界面的动效与 UI 审美评审准则。立场：**默认严格审视，放行靠证据赢得**——“能跑通”但发粘、起手慢、来源错位、不可打断或掉帧的动效均视为体验回归。
> 深入架构不变量与源码 Token 请按需查阅：[ARCHITECTURE_INVARIANTS.md](../../../docs/ARCHITECTURE_INVARIANTS.md) · [AmMotion.kt](../../../core/designsystem-am/src/main/kotlin/com/amplayer/navidrome/core/designsystem/theme/AmMotion.kt) · [AmSheetReboundPhysics.kt](../../../core/designsystem-am/src/main/kotlin/com/amplayer/navidrome/core/designsystem/motion/AmSheetReboundPhysics.kt) · [MochiMotionTokens.kt](../../../third-party/mochi-compose/mochi-compose/src/main/java/ui/feice/mochi/anim/MochiMotionTokens.kt) · [MochiSprings.kt](../../../third-party/mochi-compose/mochi-compose/src/main/java/ui/feice/mochi/anim/MochiSprings.kt) · [MochiMotion.kt](../../../third-party/mochi-compose/mochi-compose/src/main/java/ui/feice/mochi/anim/MochiMotion.kt) · [MochiReduceMotion.kt](../../../third-party/mochi-compose/mochi-compose/src/main/java/ui/feice/mochi/anim/MochiReduceMotion.kt)。

---

## 1. 先问“该不该动”：频率门控与视觉克制

任何动效落地或评审，必须先过**频率门**与**目的门**，再谈曲线与参数：

| 使用频次 | 动效策略 | WeiloX 典型场景 |
| :--- | :--- | :--- |
| **高频（日均 100+ 次 / 快捷键 / 反复切换）** | **零动画或近乎无感**，绝不让动画拖慢操作 | 根底栏切换（复用 `RootTabLargeTitleMetrics` 保大标题 `0 dp` 跳动）、列表快速扫过、连续切歌 |
| **中频（日均数十次）** | 克制、利落、无多余回弹 | 设置开关、展开箭头、行按压反馈（`AmMotion.Settle` / `Fade`） |
| **偶发（有明确空间转场）** | 标准物理动效 | 播放页展开/收起、上下文菜单、弹窗、专辑/歌单容器缩放、Toast |
| **低频 / 首次** | 可保留克制的愉悦感 | 首启引导、收藏微弹（`AmMotion.Bounce`）、播放/暂停封面呼吸 |

- **目的门控**：每个动效必须明确归属以下之一——**按压/操作反馈**、**空间连续性**、**状态显性化**、**消除突兀跳变**、或低频**愉悦感**。仅“看着炫”或对正在阅读的曲库/播放数据反复重播入场动画，一律删减。
- **视觉与排版克制**：
  - 跳动数字（播放计时、计数、步进器）必须使用等宽数字（`fontFeatureSettings = "tnum"`）或 `MochiCounterText`，消除横向抖动。
  - 字号与字距/行高联动：大标题（如 `34sp ExtraBold`）收紧字距与行高，小字号保持清晰字距；用字重、对比度与半透明层次建层级，而非堆叠实线边框。
  - 纯色到透明的边缘渐隐（顶底栏、封面底缘、滚动边界）统一用平滑 S 曲线多段渐变（`MochiSmoothGradient` 或 `FeatheredAnimatedArtworkView` 26% `DST_IN` 羽化），消除两段线性渐变的硬折线。
  - 全仓圆角遵循 G2 连续曲率（`MochiContinuity` / `ContinuousRoundedRectangle`）；卡片阴影用解析式高斯投影（`AmGaussianShadowPainter`）替代高开销实时模糊阴影。
  - 液态玻璃层级不可把浅色半透明层再叠到浅色半透明层上；滚动内容与悬浮顶/底栏之间用边缘渐隐/渐变模糊代替生硬 1dp 分割线。

---

## 2. 缓动曲线、弹簧物理与时长节奏

### 2.1 空间运动与透明度解耦（核心规律）
- **位置 / 尺寸 / 形变走可打断弹簧**：优先复用 `AmMotion` / `MochiMotionTokens` / `MochiSprings`，并通过 `rememberScaledMochiSpring(...)` / `rememberScaledFadeSpec(...)` 自动衔接 `LocalJellyTimeScale` 与 `mochiReduceMotion()`，**禁止在组件内散落手写魔法弹簧参数**。
- **透明度 / 颜色 / 模糊走独立短 `tween`**：透明度绝不跟欠阻尼弹簧过冲——`AmMotion.Fade`（`150ms`, `FastOutSlowInEasing`）与 `AmMotion.FadeOut`（`120ms`, `FastOutLinearInEasing`），**退场快于进场**让旧内容先让开。

| 语义场景 | 推荐 Token / 物理原语 | 物理特征与适用边界 |
| :--- | :--- | :--- |
| 页面侧推 / Tab 级位移 | `AmMotion.Page` / `AmMotion.PagePushSpring` | 临界阻尼（`damping ≈ 0.98–1.0`），不过冲、稳重落位 |
| 浮层 / 面板 / 搜索展开 | `AmMotion.Present`（`0.42s / 0.86`） | 约 1% 轻微呼吸感，用于浮层与大容器呈现 |
| 小浮层 / 对话框 / 气泡 | `AmMotion.Pop`（`0.36s / 0.78`） | 源点弹出、利落收束 |
| 控件位移 / 排序 / 分段滑块 | `AmMotion.Control` / `AmMotion.LayoutDpSpring`（`0.34s / 0.86`） | 跟手回弹与编辑态切换 |
| 关闭 / 高度变化 / 箭头 / 勾选 | `AmMotion.Settle`（`0.28s / 1.0`） | 临界阻尼零过冲，收起绝不“翻面” |
| 玻璃上下文菜单 | `MochiMotions.Ios27Menu`（开 `0.3s / 0.8`，收 `0.3s / 0.9`） | 收起阻尼高于展开，内容随形状进度而非死计时显影 |
| 按钮按压 / 松开回弹 | `AmMotion.PressDown`（`0.22s / 0.62`）/ `PressRelease`（`0.38s / 0.62`） | 迅速压下、柔和回弹，缩放幅度克制在 `0.95–0.97` |
| 播放页容器与越界软弹 | `AmSheetReboundPhysics`（`decomposeOvershoot` 隔离 `[0f, 1f]`） | 仅手势赋予动量时允许适度回弹（`bounce 0.1–0.3`）；按钮触发收起保持无弹或极克制 |

### 2.2 固定时长缓动与时长预算
- **缓动选型顺序**：进场/退场/UI 响应 → 强 `ease-out`（`CubicBezierEasing(0.23f, 1f, 0.32f, 1f)` 或 `FastOutSlowInEasing`）；屏内位移动效 → 强 `ease-in-out`（`CubicBezierEasing(0.77f, 0f, 0.175f, 1f)`）；非弹簧全屏抽屉参考曲线 → `CubicBezierEasing(0.32f, 0.72f, 0f, 1f)`；纯进度/跑马灯/长按蓄力 → `LinearEasing`。
- **严禁在 UI 进场使用 `ease-in`**：起手慢会在用户最关注的瞬间制造“卡顿/迟钝”错觉。
- **时长预算**：
  - 按压反馈：`100–160ms`；小浮层/图标切换：`125–200ms`；下拉菜单/选择器：`150–250ms`；**常规 UI 严格 `< 300ms`**。
  - 全屏 Sheet、容器缩放转场、模态框与 Toast 为例外，上限 `200–500ms`；小型悬浮弹层回收到 `~200ms`。
- **非对称时机**：用户深思决策阶段慢且线性诚实（如 `MochiHoldButton` 危险确认 `1200ms` `LinearEasing` 进度填充 + 十分位轻震），松手取消或系统响应一律 `ease-out` / `Settle` 立刻弹回。
- **物理真实与源点意识**：
  - **严禁从 `scale = 0f` 凭空放大**：所有缩放入场从 `0.90f–0.97f` + `alpha = 0f` 起步（如 `MochiBlurTransition` 默认 `scale = 0.9f`）。
  - 锚定型菜单/气泡/卡片必须从触发源点展开（`TransformOrigin`、`MochiAnchoredMenuOverlay`、`AnchorCardTransition`、`AlbumZoom`）；仅居中模态弹窗保持居中锚点。
  - 两态原地切换出现“重影感”时，使用 `MochiBlurCrossfade` / `MochiBlurTransition` 施加轻量模糊桥接（`<= 8.dp`，严禁超过 `20.dp`；包裹玻璃外阴影时传 `mochiGlassOverflow` 防切阴影）。

---

## 3. 手势可打断性、微交互与编排秩序

### 3.1 双阶段手势模型（不可混用）
1. **Track 阶段（手指未离屏）**：位置与手指 **1:1 刚性跟随**，尊重抓取偏移（grab offset），**禁止叠加弹簧或缓动**（否则像拖在糖浆里）；严禁每帧触发 Composable 重组，直接驱动 `Animatable.snapTo` 或在 `graphicsLayer` / `offset` lambda 中读取。
2. **Release 阶段（手指离屏）**：将松手瞬时速度经 `AmSheetReboundPhysics.clampInterruptionVelocity` 钳位后传入弹簧 `initialVelocity`，实现零接缝速度交接。
3. **动量投影与软边界**：
   - 关闭/翻页判定须同时支持**位移阈值 OR 速度/动量投影**（参考 `MochiScrollDefaults.DecelerationNormal = 0.998f` / `DecelerationFast = 0.99f` 指数衰减），轻甩即可完成，不可只看拖过半屏。
   - 越界拖动使用渐进阻尼橡皮筋（`AmSheetReboundPhysics.applyDragRubberBand`、`MochiOverscrollEffect`），绝不撞死墙；嵌套滚动弹层必须加 `Modifier.mochiContainedScroll(overscroll)` 防止内层回弹拖走底层页面。

### 3.2 可打断性 5 条铁律
1. **永远从当前渲染值起跳**：中途反向触发时从 `Animatable.value` 接续，严禁重置到 `0f` 或先跳到上一目标再折返。
2. **绝不因动画锁死输入**：禁止用 `isAnimating` 拦截点击或禁用按钮；状态在点击瞬间切换，动画只追随状态。
3. **退场瞬间交还触控与语义**：关闭期弹层立刻停止拦截底层点击并清理语义遮挡（同时遵守自动化/无障碍屏蔽规范）。
4. **单源联动防漂移**：背景暗化、缩放、玻璃强度与封面形变必须从**同一个进度值**派生，禁止多条独立动画计时器在中途打断时错拍。
5. **取消旧协程再启新动效**：快切 5 次最终态必须严格收敛到最后一次点击；无卸载延迟残留。

### 3.3 触摸节奏、多模态与群体编排
- **触摸节奏分流（`MochiPressRhythm` / `mochiPressDeform`）**：非滚动容器内按钮在 `pointerDown` 当帧立刻反馈（绝不拖到 `onClick` 抬手）；滚动容器内卡片遵循 `90ms` 延迟防误闪 + 快速轻点补 `90ms` 脉冲反馈；跟踪首个 `down.id` 防多指跳变；热区 `>= 44–48.dp`。
- **视触同帧**：视觉状态切换与 `rememberMochiHaptics()` / `AmHaptics` 必须在同一因果帧触发，仅用于关键落位/越阈/确认，禁止泛滥。
- **群体编排克制**：
  - **每容器单入场**：面板/抽屉滑入时内部元素已就位，严禁外层入场后再对子项做 Stagger。
  - **共享时间族**：父容器通过 `ProvideMochiTransition(MochiTransition(...))` 下发，子控件读 `MochiTransition.current` 保证同起同停。
  - **角色分工**：Lead（主视觉，先动）→ Support（次要信息，小幅跟随）→ Decoration（仅淡入或静止）→ Static（容器与背景不动）。
  - **Stagger 限制**：仅用于偶发/首次页面，严禁用于高频菜单/列表/Tab；项间 `30–80ms` 非均匀递减间隔、总长 `<= 300ms`、绝不阻塞点击；退场全部同步且短于进场；方向与前进/后退心理模型一致（`IosParallaxNavTransition`）。

---

## 4. WeiloX 120Hz（8.3ms）与液态玻璃深水区红线

以下任一违背在 120Hz 真机均会直接引发掉帧、白闪或发热（详规见 [ARCHITECTURE_INVARIANTS.md](../../../docs/ARCHITECTURE_INVARIANTS.md) §1.5 & §2）：

1. **零高频重组**：进度、弹簧、亮度采样与 IME 高度必须经稳定 lambda 延迟到 `graphicsLayer` / `offset` / `drawBehind` 读取；快照入 `compose_stability_config.conf`。
2. **零 `composed` 源锚点**：卡片/菜单源锚点用无状态 `Modifier.Node` 且空闲零 `graphicsLayer`，仅点击/转场瞬间算 `boundsInRoot()`，并在 `onDetach()` 清理注册表。
3. **单 Pass 与 `Offscreen` 顺序**：Layer 0 Backdrop 禁自递归；`topBarBackdrop` 必带滚停门控 + `rememberTopChromeBackdropMaxRecordHeightPxProvider` 限高；关闭动画的 `CompositingStrategy.Offscreen` **必须在变换 `.graphicsLayer` 之前**；动态裁剪用不可变 `Shape`，动画渐变禁跨帧复用可变 `ShaderBrush`。
4. **液态玻璃零降级白闪与缓存复用**：形变/转场期严禁把液态玻璃降级为纯白实心块；模糊 `RenderEffect` 复用 `rememberQuantizedBlurEffectPool()`，`mochiBlur` 守住 `minDownsample = 4`；`AmSplitGlassBottomDock` 跨 IME 常驻仅位移；转场期间暂停 `toImageBitmap()` 亮度采样。
5. **静置零功耗与动态封面门禁**：遮挡、后台、暂停或开启减弱动态效果时彻底停跑马灯、均衡器柱、流体时钟与 `AnimatedArtworkVideoPool`（`activeDecoders = 0`），确保前台静置 3–5s `dumpsys gfxinfo` 渲染帧数 `≈ 0`；`HighRefreshBurstController` 仅突发期投票 120Hz；动态封面仅在 `pageTransitionSettled && firstFrameRendered && edgeGradientReady` 后单次淡入交接。
6. **减弱动态效果（`mochiReduceMotion()`）**：非零反馈而是去前庭刺激——折叠位移、弹簧过冲、Stagger 与动态视频封面为 `snap()` 或短透明度渐隐（`150ms`），保留状态可读性。

---

## 5. 审美评审流程与输出格式

### 5.1 修复优先级（先减法、后调优）
1. **删除多余动效**（高频/无明确目的/干扰数据阅读）→ 2. **缩短与减幅**（收敛到 `< 300ms` 与克制缩放）→ 3. **换用项目标准 Token 与正确缓动**（去 `ease-in`、去手写魔法值）→ 4. **修正源点与物理真实**（去 `scale = 0f`、改锚点展开）→ 5. **补齐可打断与单源联动** → 6. **迁至绘制层/GPU 与补齐液态玻璃/120Hz 红线** → 7. **补齐非对称时机、`MochiBlurCrossfade` 与 `mochiReduceMotion()`**。

### 5.2 自动阻断项（命中即判 Block）
- 高频/重复操作上的延迟动画或列表 Stagger；UI 进场使用 `ease-in`；无正当理由超 `300ms` 的常规 UI 动效。
- `scale = 0f` 入场；锚定菜单/气泡从居中弹出；手势未 1:1 跟手或松手无速度交接；`isAnimating` 锁输入或中途打断跳变。
- 顶层 Composable 读每帧动画状态引发整树重组；`Offscreen` 顺序错误或转场把液态玻璃降级成白块；静置空转耗电；忽略 `mochiReduceMotion()`。

### 5.3 必须输出的评审结构
1. **问题清单表**（单表，每行一项，明确 `file:line`）：
   `| 位置 | 现状 (Before) | 建议 (After) | 原因 (Why) |`
2. **分级结论**：按「阻断回归 / 建议删减 / 120Hz 与液态玻璃性能 / 可打断与手势 / 物理与视觉克制 / 无障碍」输出非空项，并明确给出 **Block** 或 **Approve**。
3. **慢放与真机复核指引**：明确区分“代码层已核实”与“需真机确认”的项——代码/调试期可用 `AmMotionConfig.slowMotionFactor`（`0.25f` 四倍慢放 / `0.5f` 两倍慢放，自动按 `k' = k * f^2` 保阻尼比）检查交接同步；120Hz 真机复核须对关键转场/交接窗（`0.3–0.8s`）按 **30–60fps** 高帧率抽帧并抽查静置 `dumpsys gfxinfo` 与 `mochiReduceMotion` 开关两态。
