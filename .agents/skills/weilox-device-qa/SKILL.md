---
name: weilox-device-qa
description: >-
  Use when verifying WeiloX on a headless Android emulator or authorized physical
  device, including Release APK delivery checks, `install -r` upgrade verification,
  end-to-end ADB Automation QA, `androidTest` instrumentation runs, 120Hz motion
  and frame-rate review, or power/memory/crash inspection.
---

# WeiloX Device QA & Verification Entrypoint

> 按需读取验收文档与脚本；若本机存在私有设备与投递配置，一并遵守其中授权设备、签名与投递约束，但绝不将私有信息写入受控文件。

## 文档与脚本路由（按任务按需读取）

| 场景 | 文档 / 脚本 |
| :--- | :--- |
| 构建、校验、无头模拟器与性能功耗命令清单 | [DEVELOPER_GUIDE.md](../../../DEVELOPER_GUIDE.md) |
| ADB Automation 会话、导航、断言、诊断采集（`trace`/`shots`/`video`） | [ADB_AUTOMATION_GUIDE.md](../../../docs/ADB_AUTOMATION_GUIDE.md) |
| 120Hz 零掉帧、液态玻璃、转场不白闪与低发热不变量 | [ARCHITECTURE_INVARIANTS.md](../../../docs/ARCHITECTURE_INVARIANTS.md) |
| 插件热重载安装与 `plugin.*` 实机测试套件 | [PLUGIN_TESTING_GUIDE.md](../../../docs/PLUGIN_TESTING_GUIDE.md) |
| 交付一键校验脚本（`verifyJvm` + `lintVitalRelease` + APK 体积门禁） | [verify-delivery.sh](../../../scripts/verify-delivery.sh) |
| 无头模拟器守护与自检脚本 | [run-emulator-test.sh](../../../scripts/run-emulator-test.sh) |

## 设备操作安全铁律

1. **严禁裸 `adb`**：先执行 `adb devices -l` 核对序列号，后续每条 `adb` 命令必须显式带 `-s <SERIAL>`；未获明确授权的设备严禁触碰。
2. **真机数据零破坏**：仅用同正式签名的 `arm64-v8a` Release APK 执行 `install -r` 覆盖安装；**严禁**卸载、`pm clear`、在真机执行 `connectedDebugAndroidTest` 或篡改个人收藏/歌单/下载/设置；测毕暂停播放（`input keyevent 127`）并清理临时测试文件；QA 期间可临时保亮屏并在测毕恢复。
3. **无头模拟器规范**：固定 `-s emulator-5554` 且必带 `-no-window`（优先复用 [run-emulator-test.sh](../../../scripts/run-emulator-test.sh)）；切勿在 `:app:minifyReleaseWithR8` 高内存期并行运行 SwiftShader 模拟器。

## 端到端验收闭环

0. **GitHub Actions 构建 / 本机只测分工**：原则上不在本地构建 APK，统一推送到 GitHub 由 Actions 构建（不编 Debug，Release 已内置完整 `content://com.amplayer.navidrome.debug` Automation 能力）：**非 `main` 分支**推送自动触发 `branch-qa-apk.yml` 产出与正式版同签名的草稿 QA APK Artifact（不创建 Release/Tag、不改版本号）；**`main` 分支**仅在用户明确验收通过后递增版本号并推送，触发 `android-build.yml` 构建发布 test release。交付给本机 Windows 时，仅需提供 PowerShell 可直接执行的 `gh run download`、`adb -s <SERIAL> install -r` 与 Automation 测试命令。
1. **构建与静态门禁优先**：末改后先跑交付脚本确认零回归与 `arm64-v8a` Release APK `< 30 MB`：
   ```bash
   JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash scripts/verify-delivery.sh --with-apk
   ```
2. **Release R8 冷启动与字节码冒烟（P0 必过）**：因 `verifyJvm` 与 `assembleDebugAndroidTest` 均不跑 R8 Full Mode，凡新增/大改复杂 `suspend fun` 或启动单例链，交付前必先对 Actions 产出的 Release APK 做 `dexdump -d` 复核（零 `Undefined` 寄存器拷贝）；实机/模拟器安装后**第一步**先执行 `am start -W` + `content read .../v1/capabilities` + `logcat -d -b crash`，确认 `0 VerifyError` 且宿主进程与 Provider 正常存活后再跑全量套件。
3. **Automation 全流程闭环**：优先经 `content://com.amplayer.navidrome.debug` 走完所有受影响用户路径（含首启引导、多实例切换、错误与空态恢复、备份/导出真实产物核验），而非仅做单点截屏；测插件优先经 `content://com.amplayer.navidrome.plugins` 流式安装并跑 `plugin.*` 套件。
4. **仪器化测试（`androidTest`）**：统一在 `ANDROID_SERIAL=emulator-5554` 运行，严格区分既有基线漂移与本次回归，禁靠跳过测试刷绿。
5. **动效与可视化复核**：涉及转场、交接帧、闪烁、阴影、遮挡或反色时，对关键过渡窗（约 0.3–0.8s）按 **30–60fps** 高帧率抽帧核查，不可仅凭低帧率截屏下结论。
6. **性能、功耗与稳定性指标**：按 [DEVELOPER_GUIDE.md](../../../DEVELOPER_GUIDE.md) 第 4 节采集冷启动 `am start -W`、静置 `dumpsys gfxinfo`、`top -H`、`dumpsys meminfo` 与 `logcat -d`（确认 `FATAL EXCEPTION` / `Fatal signal` / `ANR` / `SQLiteConnectionPool` / `VerifyError` 为 0）。

## 交付回执要求

- 汇报实际执行的命令、目标设备类型（不泄漏私有路径或未授权标识）、真实退出码/关键指标与未覆盖项；若存在高风险改动，遵循可撤销基准与逐项实测闭环后再推进。
