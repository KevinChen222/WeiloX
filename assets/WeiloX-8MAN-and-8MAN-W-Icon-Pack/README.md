# WeiloX 图标包 · 8MAN + 8MAN-W（81%）

- **8MAN（默认）**：上一版的耳机和波形。SVG、导出 PNG 和 Android 资源不变。
- **8MAN-W（备用）**：相对上版，从原中心等比将主体宽高缩至 **81%**（缩小 19%）。原色、四块切面、白底、透明区域和图标画布尺寸不变。白底 SVG 和透明底 SVG 都是路径，不含位图。
- 原来的红底白 W 和黑白像素 W 不在这个包里。

两款都有 1024 PNG、Google Play 512 PNG、Android 五档密度的普通及圆形图标、API 26 自适应图标和 API 33 主题图标。圆形效果以手机桌面实际遮罩为准。

## 接入 Android

合并 `android/res/` 到 `app/src/main/res/`。

| 选项 | `android:icon` | `android:roundIcon` |
| --- | --- | --- |
| 8MAN | `@mipmap/weilox_8man_launcher` | `@mipmap/weilox_8man_launcher_round` |
| 8MAN-W | `@mipmap/weilox_8man_w_launcher` | `@mipmap/weilox_8man_w_launcher_round` |

**从上一版 8MAN + 8MAN-W 包更新**：直接覆盖同名 8MAN-W 资源即可，Launcher 名称和切换接口没有变化。已上线的备用入口如果仍叫 `.LauncherRed`，可以保留组件名，只把其图标资源和设置页显示改为 8MAN-W，以保留已有用户的启停状态。不要因本次缩小图标而改名。

### 可选：切换示例

把 `optional-switch/launcher-aliases.xml` 的两个别名合入 Manifest 的 `<application>`。它们必须位于真实启动 Activity 声明之后；换成实际的 `targetActivity` 并避免留下第三个 MAIN/LAUNCHER 入口。把 Java 示例第一行改成项目包名。设置页调用 `LauncherIconSwitcher.useWIcon(context, true)` 切到 8MAN-W，传 `false` 切回 8MAN。示例需要 compileSdk ≥ 33。

从旧版升级时，若旧红色选项已保存，可迁移到默认 8MAN（或按产品决定映射到 8MAN-W）。系统会保留已存在组件的启停状态；至少测试旧版在 8MAN 和红底 W 两种状态下升级，确认恰有一个有效桌面入口。必要时先保留带迁移用图标的旧别名和资源，直到组件状态已迁移，再移除旧别名，以免旧备用已开启而默认入口仍然关闭。不要直接假设安装新版会自动重置状态。

包内资源与示例做了 Android API 35 静态编译检查。没有修改 WeiloX 工程或在真机安装。
