# WeiloX 图标包 · 8MAN + 红色 W

- **8MAN（默认）**：灰蓝波形、近黑耳机、白底。方形 SVG 忠实保留原构图；Android 桌面版按图标遮罩留出边距，防止截断波形。
- **Red（备用）**：上一版的红底白 W，图稿与 Android 资源不变。白底黑色的像素 W 已从本包移除。

两款各有 SVG、1024 PNG、Google Play 512 PNG，以及 Android 普通、圆形、自适应和主题图标资源。预览在 `8MAN/preview/`。不需要同时把两张 PNG 设为默认。

## 接入 Android
合并 `android/res/` 到 `app/src/main/res/`。在应用的 `<application>` 上使用：

| 选项 | `android:icon` | `android:roundIcon` |
| --- | --- | --- |
| 8MAN | `@mipmap/weilox_8man_launcher` | `@mipmap/weilox_8man_launcher_round` |
| 备用红 W | `@mipmap/weilox_launcher` | `@mipmap/weilox_launcher_round` |

如果项目以前已经合并旧图标包，覆盖复制不会自动移除旧文件。请清掉旧包里的 `weilox_04b_pixel_*` 资源、旧 `.LauncherPixel04b` 别名和设置页上的黑白 W 选项，再构建。没有用过旧版的项目不必做这步。

## 可选：设置里切换图标
把 `optional-switch/launcher-aliases.xml` 中两个别名合进 Manifest 的 `<application>`，放在实际 Activity 声明之后，把 `.MainActivity` 改为实际启动类。仅移走原 Activity 的 MAIN/LAUNCHER 入口，其他入口保留。应用默认图标维持 8MAN。

复制 `LauncherIconSwitcher.java`，改第一行的包名。设置页调用 `LauncherIconSwitcher.useRedIcon(context, true)` 切换到备用红 W，传 `false` 切回 8MAN。代码用到 Android 13 API，需 compileSdk 至少 33。安装旧版后已主动切换过的用户，组件启停状态可能被系统保留，升级后要实测是否出现重复入口；如有，调用同一方法重新设置当前选择。部分桌面会缓存旧图标，已固定的快捷方式可能要重新添加。

资源与示例代码已按 Android API 35 做静态编译检查。未改 WeiloX 工程，也未在真机测试切换。
