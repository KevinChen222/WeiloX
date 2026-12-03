# WeiloX Stage 5: Android USB DAC 独占驱动与 Bit-Perfect 输出架构调研

> 本文档面向 WeiloX（`GPL-3.0-or-later`）阶段 5 Hi-Fi 音频演进，客观评估现有系统通路能力、主流开源/协议级方案的技术与许可证边界，并给出未来可选 `:core:usb-audio` 独占驱动模块的 clean-room 架构接口草案与实机验证矩阵。

---

## 1. 当前架构覆盖面与能力边界（阶段 4–5 已落地底座）

WeiloX 当前在 `:core:playback` 已实现两层系统级 Hi-Fi 输出能力与安全门控 DoP：

| 能力层 | 实现文件 | 适用范围 | 实测可达成能力 | 客观边界 |
| :--- | :--- | :--- | :--- | :--- |
| **AAudio 低延迟直通桥** | `core/playback/src/main/cpp/aaudio/`<br>`AaudioAudioOutputProvider.kt` | Android 10+ (API 29+)<br>已对齐 16 KB ELF 页 | 请求 `LOW_LATENCY` 与 `EXCLUSIVE`（失败降级 `SHARED`），支持 `PCM_FLOAT` / `I16` / `I24_PACKED` / `I32`，`deviceId` 定向绑定，真实采集 MMAP / Burst / Capacity / XRun | 仍经由 Android AudioServer/AudioFlinger；若系统 HAL 未开放 Bit-Perfect 混音或强制重采样，AAudio 本身无法绕过系统重采样 |
| **Android 14+ 混音器协商** | `Android14MixerAttributeNegotiator.kt` | Android 14+ (API 34+)<br>USB DAC / 有线外设 | 调用 `AudioManager.getSupportedMixerAttributes()` + `setPreferredMixerAttributes()`，优先激活 `MIXER_BEHAVIOR_BIT_PERFECT` 或原生采样率匹配 | 依赖设备厂商 USB Audio AIDL HAL 实现；Android 10–13 无此公开 API，部分厂商 Android 14+ 固件亦不返回 Bit-Perfect 候选属性 |
| **安全门控 DoP 封装** | `DopSupport.kt`<br>`DsdExtractor.kt`<br>`PlaybackOutputRoutes.kt` | Android 14+ 认证 Bit-Perfect USB DAC | 仅当 `USB_DAC` + `BIT_PERFECT_ACTIVE` + `Direct` + 1.0x 变速 + 1.0 音量 + `dsdRate/16 >= 176.4 kHz` + `>= 24-bit` 整型 PCM 同时成立时封装 DoP v1.1（`0x05`/`0xFA`）；任一条件破坏当场静音输出并重准备回落至 `DSD → PCM` | 在 Android 10–13 或非 Bit-Perfect HAL 上按 Fail-Closed 原则自动禁止 DoP，避免系统混音/重采样破坏 `0x05`/`0xFA` 标记导致高频爆音 |

### 系统原生路径的硬性缺口
1. **Android 10–13（API 29–33）**：无 `MIXER_BEHAVIOR_BIT_PERFECT` 公开 API；AudioFlinger 往往将 44.1/88.2/176.4 kHz 统一重采样至 48/96/192 kHz，无法可靠直通源码率或 DoP。
2. **Android 14+ 非 AIDL USB HAL 机型**：部分 OEM 仍停留在旧版 HIDL USB Audio HAL，`getSupportedMixerAttributes()` 返回空集或无 `BIT_PERFECT` 标志。
3. **原生 DSD（Native DSD / UAC2 AltSetting `RAW_DATA`）**：Android 公开音频框架仅暴露 PCM 端点（含 DoP 隧道），不支持向 USB 端点直接下发原始 1-bit DSD 数据流或切换 UAC2 Native DSD AltSetting。
4. **外设硬件音量（UAC Feature Unit）**：Android 默认系统音量可能作软件衰减而非直接调节 DAC 硬件衰减器（尽管部分新 HAL 已做透传）。

---

## 2. 开源技术路线与许可证边界评估

### 2.1 Google Oboe（`Apache-2.0`）
- **技术定位**：C++ 对 `AAudio`（API 27+）与 `OpenSL ES`（API 16–26）的高层统一封装，核心目标是降低游戏与交互音频延迟。
- **是否属于用户态 USB 驱动**：**否**。Oboe 不操作 USB 文件描述符，不解析 UAC 描述符，也不能绕过 Android AudioFlinger 重采样器。
- **与 WeiloX 现有底座对比**：WeiloX 已锁定 API 29+ 并自研无锁环形缓冲 `libweilox_aaudio.so`，直接读取 `AAudioStream_isMMapUsed`、XRun 与精确采样率并原生对接 Media3 `AudioOutput`。引入 Oboe 不会补齐 Android 10–13 Bit-Perfect 或 Native DSD 能力，反而增加一层冗余封装，**无需引入**。

### 2.2 `libusb` 用户态 USB 传输层（`LGPL-2.1`）+ Android `UsbManager`
- **工作机制**：
  1. App 通过 `android.hardware.usb.UsbManager` 请求用户授权（`ACTION_USB_PERMISSION`），调用 `openDevice(usbDevice)` 取得文件描述符 `fd`。
  2. 绑定前通过 `UsbDeviceConnection.claimInterface(audioStreamingIface, force = true)` 暂时解绑内核 `snd-usb-audio` 对该音频接口的占用。
  3. 在 Native 层以 `LIBUSB_OPTION_NO_DEVICE_DISCOVERY` 初始化（非 Root Android 禁止枚举 `/dev/bus/usb`），再调用 `libusb_wrap_sys_device(ctx, (intptr_t)fd, &handle)` 接管设备，进而发起 Control 传输（设采样率/时钟源/音量）与 Isochronous 同步传输（音频数据与异步反馈包）。
- **许可证兼容性**：`libusb` 为 **`LGPL-2.1`**，若将其作为独立动态库（如 `libusb1.0.so`）或按 LGPL-2.1 条款构建 `libweilox_usb.so`，与 WeiloX 的 **`GPL-3.0-or-later`** 完全兼容（须保留 LGPL-2.1 声明与可重链接方式）。
- **工程边界**：`libusb` 只负责“把 URB 发到内核 usbfs”，不包含 UAC1/UAC2/UAC3 拓扑解析、异步反馈（Feedback Endpoint `10.14`/`16.16` 定点数）实时调速环路及 DAC 固件兼容性（Quirk）处理。

### 2.3 USB-IF UAC1 / UAC2 / UAC3 规范与 Linux `sound/usb`（**严格许可证红线**）
- **许可证红线警告**：Linux 内核 `sound/usb/`（含 `quirks.c`、`clock.c`、`pcm.c`）主体以 **`GPL-2.0-only`** 授权发布。WeiloX 采用 **`GPL-3.0-or-later`**，二者条款互不兼容——**严禁直接拷贝、翻译或移植任何 `GPL-2.0-only` 内核源码至 WeiloX**。
- **合规 clean-room 方案**：
  - 严格依据公开的 **USB-IF Audio Device Class Specifications（UAC 1.0 / 2.0 / 3.0）** 自行编写 C++20 拓扑解析器与等时调度器：
    - 解析 `CS_INTERFACE` 描述符（Input/Output Terminal、Feature Unit、Clock Source `CLOCK_FREQ_CONTROL`、Clock Selector、Clock Multiplier）；
    - 解析 `AudioStreaming` 接口的各个 `AltSetting`（位宽 `bBitResolution`、`bSubslotSize`、格式标签 `PCM` / `RAW_DATA` / `DSD`）；
    - 处理 **异步同步（Asynchronous Isochronous IN Feedback）**：实时读取 DAC 反馈端点的 `3-byte (10.14)` 或 `4-byte (16.16)` 速率反馈，微调每 1 ms / 125 μs 微帧打包的样本数（避免硬件 FIFO 溢出或欠载）；
    - **Quirk 行为表**：仅参考公开硬件兼容性现象文档/用户实测反馈自行建模（如切换采样率后等待 PLL 锁定延迟、Zero-Bandwidth AltSetting 释放顺序、特定 VID/PID 的反馈包字节序或 Native DSD 封装字节序）。

### 2.4 闭源商业驱动（UAPP / HiBy 等）边界
- **合规红线**：严禁反编译、反汇编或抓包逆向提取第三方闭源驱动的私有数据结构与 Quirk 数据库。WeiloX 若推进 `:core:usb-audio`，只依赖 USB-IF 公开标准、Android 公开 SDK 与真机硬件实测迭代。

---

## 3. 可选独立模块 `:core:usb-audio` 架构与接口草案

> **演进定位**：`:core:usb-audio` 应作为**默认关闭、显式 Opt-in** 的独立 Gradle 模块，绝不影响未连接 USB DAC 或选择系统通道用户的播放稳定性。当系统已具备 Android 14+ `MIXER_BEHAVIOR_BIT_PERFECT` 时优先使用系统通路；仅当用户启用「实验性 USB 用户态直通」且设备命中 Android 10–13 或需 Native DSD / 硬件音量时接管。

### 3.1 模块划分与依赖方向
```text
:core:model          (纯 JVM 枚举/能力模型：UsbDacCapability, UsbAudioMode)
     ▲
     │
:core:usb-audio      (可选独立模块：Android UsbManager + LGPL-2.1 libusb + 自研 C++20 UAC1/2 引擎)
     ▲
     │  (可插拔接口 / 仅在 opt-in 且获 USB 授权时接管)
:core:playback       (AmRenderersFactory / AudioOutputProvider 调度 + 失败无缝回退 AAudio/AudioTrack)
```

### 3.2 Kotlin / JNI 核心接口草案

```kotlin
package com.amplayer.navidrome.core.usbaudio

import android.hardware.usb.UsbDevice

enum class UsbAudioSpecVersion { UAC1, UAC2, UAC3 }

enum class UsbDacStreamFormat {
    PCM_S16LE,
    PCM_S24_3LE,
    PCM_S24_4LE,
    PCM_S32LE,
    DOP_24_OR_32,
    NATIVE_DSD_U32_BE,
    NATIVE_DSD_U32_LE,
}

data class UsbAudioDeviceCapability(
    val vendorId: Int,
    val productId: Int,
    val productName: String?,
    val specVersion: UsbAudioSpecVersion,
    val supportedRatesHz: List<Int>,
    val supportedFormats: List<UsbDacStreamFormat>,
    val supportsHardwareVolume: Boolean,
    val supportsAsynchronousFeedback: Boolean,
)

/**
 * 通过 Android UsbManager 发现并申请 USB Audio Class 设备权限；
 * 仅在用户主动触发独占连接且设备非系统独占受限设备时请求接管。
 */
interface UsbDacDiscovery {
    fun scanConnectedUacDevices(): List<UsbDevice>
    suspend fun requestPermissionAndInspect(device: UsbDevice): UsbAudioDeviceCapability?
}

/**
 * 对应 DAC 的硬件衰减器控制（UAC Feature Unit）。
 */
interface HardwareVolumeController {
    fun getVolumeRangeDb(): ClosedFloatingPointRange<Float>?
    fun setVolumeDb(attenuationDb: Float): Boolean
    fun setMuted(muted: Boolean): Boolean
}

/**
 * 适配 Media3 AudioOutputProvider 的用户态 USB Audio 后端：
 * - 若权限被拒、claimInterface 失败、等时传输连续 XRun 或设备拔出，立即释放 fd 交还内核
 *   snd-usb-audio，并通知上层回退 AaudioAudioOutputProvider / AudioTrackAudioOutputProvider。
 */
interface UsbAudioSession : AutoCloseable {
    val capability: UsbAudioDeviceCapability
    val hardwareVolume: HardwareVolumeController?
    fun openStream(
        sampleRateHz: Int,
        channelCount: Int,
        format: UsbDacStreamFormat,
        bufferFrames: Int,
    ): Long
    fun writeNonBlocking(streamHandle: Long, data: java.nio.ByteBuffer, bytes: Int): Int
    fun getXRunCount(streamHandle: Long): Int
    fun closeStream(streamHandle: Long)
}
```

### 3.3 Native C++20 (`libweilox_uac.so`) 关键职责
1. **Descriptor Parser**：解析配置描述符，枚举所有 AudioControl / AudioStreaming AltSettings、Clock Source ID 与 Feedback Endpoint。
2. **Real-Time Isochronous Pump Thread（`SCHED_FIFO` / 高优先级音频线程）**：
   - 无锁 SPSC Ring Buffer 接收 Kotlin / Media3 写入；
   - 根据 DAC Feedback Endpoint 返回的实际消费速率微调每包帧数，消除时钟漂移导致的咔嗒声（Click/Pop）；
   - 发生 `LIBUSB_TRANSFER_NO_DEVICE` 或连续提交失败时，安全置位 `disconnected` 通知 Java/Kotlin 立即销毁会话，避免阻塞 UI 或播放器线程。
3. **Fail-Closed 退场原则**：任何异常关闭后必须先置 Zero-Bandwidth `AltSetting 0`，随后在 Java 层关闭 `UsbDeviceConnection`，确保内核 `snd-usb-audio` 能立即恢复系统声卡状态。

---

## 4. 物理 USB DAC 实机验证矩阵模板

> Stage 5 代码合并及后续引入物理外设/可选 `:core:usb-audio` 前，可按本矩阵逐项填写实测证据；**未上机实测项严禁标记为“已验证”。**

| 用例编号 | 设备/系统版本 | USB DAC 型号 / 芯片 | 音频输入格式 | 输出设定 | 预期信号路径与行为 | 实测结果 (`PASS`/`FAIL`/`N/A`) | 遥测与现象备注 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `USB-01` | Android 14+ (API 34+) | 小尾巴 / CS43131 / ES9039Q2M | FLAC 44.1 kHz / 16-bit | Direct=ON + Bit-Perfect | `MIXER_BEHAVIOR_BIT_PERFECT` 激活，DAC 指示灯显示 44.1 kHz | `[ ] 待实测` | |
| `USB-02` | Android 14+ (API 34+) | 台机 DAC / XMOS XU316 | FLAC 192 kHz / 24-bit | Direct=ON + AAudio | `AAudio MMAP Exclusive` + `192000 Hz · 24-bit/32-bit` | `[ ] 待实测` | |
| `USB-03` | Android 14+ (API 34+) | 支持 176.4k+ 24/32bit USB DAC | DSF (DSD64, 2.8224 MHz) | Direct=ON + DoP 开启 | `DopSafetyGate` 放行，`DoP 176.4 kHz` 封装，DAC 点亮 **DSD64 / DoP**，无噪音 | `[ ] 待实测` | |
| `USB-04` | Android 14+ (API 34+) | 同 `USB-03` | DFF (DSD128, 5.6448 MHz) | Direct=ON + DoP 开启 | DAC 支持 352.8 kHz 时走 `DoP 352.8 kHz`；不支持则闭锁降级 `DSD → PCM` | `[ ] 待实测` | |
| `USB-05` | Android 14+ (API 34+) | 同 `USB-03` | DSF (DSD64) | **播控中关闭 Direct / 调倍速 / 调软件音量 < 1.0** | 当场输出零静音并重准备切换为 `DSD → PCM`，**绝对无白噪爆音** | `[ ] 待实测` | |
| `USB-06` | Android 14+ (API 34+) | 同 `USB-03` | DSF (DSD64) | **DoP 播放中热拔 USB DAC** | 立即切回扬声器并闭锁降级 `DSD → PCM`，不断流崩溃、无爆音 | `[ ] 待实测` | |
| `USB-07` | Android 10–13 (API 29–33) | 任意 USB DAC | DSF (DSD64) | Direct=ON + DoP 开启 | 因无 API 34 Bit-Perfect 验证，`DopSafetyGate` 强制拦截，走 `DSD → PCM 88.2 kHz` | `[ ] 待实测` | |
| `USB-08` | Android 14+ | 蓝牙耳机 (LDAC / AAC) | DSF (DSD64) | Direct=ON + DoP 开启 | `deviceCategory == BLUETOOTH` 拦截 DoP，走 `DSD → PCM` 并正确观测蓝牙编码 | `[ ] 待实测` | |
| `USB-09` | Android 14+ | UAC1 限制 96 kHz DAC | WavPack / APE / FLAC | `STANDARD` vs `HIRES_RESILIENT` | 高采样正常降/匹配至设备能力；连续播放 30 分钟 XRun = 0 | `[ ] 待实测` | |
