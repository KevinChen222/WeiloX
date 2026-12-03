# 阶段 3 音频格式与曲界验收

## 测试观察点

API 35 x86_64 模拟器，Media3 1.11.1，Debug 构建。应用 instrumentation 用同一批文件分别走 `file:` 和带 Range 的 HTTP。链路为 `UnifiedAudioDataSourceFactory` → `SubsonicMediaSourceFactory` → `AmRenderersFactory` → `PlaybackPcmSink`（含 `TerminalPaddingAudioSink`）→ `DefaultAudioSink` → `PcmOutputProvider` → Android `AudioTrack`。HTTP 直连禁用流缓存。测试的输出包装器转发真实写入，只记录 `AudioTrack` 已接受的字节和实际输出配置。系统混音器、HAL、DAC 及物理播放没有采样。

夹具是在 48 kHz 生成的双声道连续信号。左声道为 997 Hz 正弦，右声道在拆轨点前后布置有符号脉冲。两轨为 50,173 和 47,291 帧。逐样本检查曲界，并检查完整帧数。`DefaultAudioSink` 在首次启动和另起一轮 Seek 播放时有 20 ms 渐入，样值比较从该段之后开始。曲界没有样本豁免。无损夹具以生成器的原始值为参考。Opus 和 AAC 参考由宿主 FFmpeg 离线解码，AAC 再按编码器的已知 delay/padding 裁剪。播放器实际 PCM 来自上述 Android 链路。

## 格式矩阵

“源码”表示仅审查实现。发现与标签依赖扫描器、系统元数据读取器或 SAF 提供方，本次验收通过已知 URI 直接播放。

| 文件格式 | 发现和标签 | 解封装及解码证据 | 250 ms Seek | 顺序曲界 | 实测写入 AudioTrack |
| --- | --- | --- | --- | --- | --- |
| FLAC 16-bit | `.flac` 在发现白名单，标签依赖系统读取及现有容器补充（源码） | Media3 FLAC，`c2.android.flac.decoder` | 本地、HTTP 均跳至后一个 FLAC 帧起点（实测第 13,824 帧），剩余 PCM 精确 | 通过 | Float32 |
| ALAC 16-bit M4A | `.m4a` 在白名单，ISO 音轨规格读取，文本标签依赖系统（源码） | Media3 MP4，包内 FFmpeg ALAC | 本地、HTTP 实测第 12,288 帧，剩余 PCM 精确 | 通过 | Float32 |
| WAV PCM16 / PCM24 / IEEE Float32 | `.wav` 在白名单，有 RIFF `id3 `/`LIST/INFO` 读取（源码） | Media3 WAV 提取器直接交付 PCM | 通过，始于第 12,000 帧 | 通过 | 分别为 PCM16 / Float32 / Float32 |
| AIFF PCM16 / AIFC Float32 | `.aif`、`.aiff` 在白名单，`.aifc` 依赖提供方 `audio/*` MIME；现有 AIFF copyright 等读取路径（源码） | 应用 AIFF 提取器直接交付 Media3 PCM | 通过，缓冲区内的 Seek 可落在后一个 1,024 帧块，剩余 PCM 精确 | 通过 | 分别为 PCM16 / Float32 |
| Ogg Opus（有损） | `.opus` 在白名单，有 OpusTags 的 copyright 读取（源码） | Media3 Ogg + 应用末页 padding 补充，`c2.android.opus.decoder` | 播完后 Seek 通过，按包和 preroll 恢复 | 曲界及最终 EOS 通过，312 帧 pre-skip 和 395 / 397 帧 padding | PCM16 |
| AAC LC M4A（有损，裁剪对照） | `.m4a` 在白名单，`iTunSMPB` 两组值在运行时已观测 | Media3 MP4，`c2.android.aac.decoder` | 播完后 Seek 通过，按包恢复 | 曲界及最终 EOS 通过，1024 帧 delay 和 3 / 837 帧 padding | PCM16 |
| WavPack `.wv` | 发现白名单无 `.wv`，`audio/*` 可供候选，未测标签 | 本地和 HTTP 均 `UnrecognizedInputFormatException`；包内无 WavPack decoder | 无 | 无 | 无 |
| APE | `.ape` 在白名单，系统元数据能力因设备而异（源码） | 仅本地文件/SAF 可走 Android `MediaExtractor` / `MediaCodec` 桥接，未用真实 APE 验证，包内无 FFmpeg APE decoder | 设备相关，未测 | 未测 | 未测 |
| DSD `.dsf` / `.dff` | 发现白名单无对应扩展；现有源码可在文件描述符上探测 DSF/DSDIFF 规格 | DSF 夹具本地和 HTTP 均 `UnrecognizedInputFormatException`；DFF 播放未测；包内无 DSD decoder | 无 | 无 | 无 |

曲界通过项均覆盖本地和 HTTP，输出为 48 kHz 双声道。无损序列及 Opus、AAC 的两轨 EOS 用例各写入 97,464 帧。另跑带 4,800 帧 WAV 静音尾轨的用例，验证跨至 PCM 下一轨时两次切换都正确裁剪，总计 102,264 帧。两轨 EOS 用例中，Opus 对参考值的最大误差为 9、RMS 为 1.408。AAC 分别为 2,199 和 29.000，单位为 PCM16 LSB。

AIFF 提取器只处理 PCM 型 `AIFF` / `AIFC`，支持的额外编码如 `sowt` 和整数 8/24/32 位没有纳入本轮逐样本验收。Ogg 路径仍由 Media3 负责数据包和 Seek。补丁对有已知长度、单逻辑流且可验证末页的 Opus 补充 `Format.encoderPadding`，探查上限约 128 KiB。跨末页续包、链式 Ogg、无已知长度或缺失末页的文件保留 Media3 原行为。HTTP 夹具包含大 OpusTags，以触发尾部 Range 请求。

## 最终 EOS 裁剪实测

Media3 1.11.1 的 `TrimmingAudioProcessor` 在下一配置到达时裁掉尾部缓冲。基线的末轨进入最终 drain 时，Opus 多写 397 帧，AAC 多写 837 帧。生产 `PlaybackPcmSink` 通过 `TerminalPaddingAudioSink` 在有 `encoderPadding` 的 PCM 流最终 drain 前暂存一份配置，让 Media3 用原有的 PCM 裁剪执行这一步。暂存配置携带相同尾部 padding，把已消费的起始 delay 置零，以便播完后 Seek 回轨内。

默认回归使用本地文件和 Range HTTP 分别播放两轨，末轨自然结束。普通和 Direct 模式均得到下表结果，输出为 48 kHz 双声道 PCM16。Direct 用例先设置 0.5 倍 ReplayGain，再启用旁路并核对 PCM 幅值。

| 格式 | 修复前写入 | 修复后写入 | 修复后末轨多写 |
| --- | ---: | ---: | ---: |
| Ogg Opus | 97,861 帧 | 97,464 帧 | 0 帧 |
| AAC LC | 98,301 帧 | 97,464 帧 | 0 帧 |

Direct 用例还在第一次 EOS 后向末轨发起 250 ms Seek，再比对至末端。两种来源上，Opus 写出末轨第 15,048 帧起的 32,243 帧，AAC 写出第 11,264 帧起的 36,027 帧。压缩 Seek 的起点容差涵盖编码包边界及 Opus 的 80 ms preroll。恢复播放略过开头 100 ms 后，Opus 样值误差峰值为 86 LSB、RMS 为 5.459 LSB，AAC 分别为 1 LSB 和 0.307 LSB。Opus 的 Seek 断言单独使用峰值 128 LSB、RMS 8 LSB 的阈值，以适应重新开始解码时的状态差异。连续播放与曲界断言保留峰值 16 LSB、RMS 2 LSB 的阈值。

## 可选格式与包体

- 阶段 3 格式支持的 arm64 Release APK 实测为 11,364,517 字节，低于 30 MB 预算。基线 arm64 Release 的四个 FFmpeg 共享库 APK 条目合计 2,090,064 字节。用项目固定的 NDK 28.2.13676358 和 FFmpeg 8.1.2 配方额外启用 `wavpack`、`ape` 及四种 DSD 解码器，剥离后的四库共 2,147,296 字节，增量 **57,232 字节**。这组构建未打开 `libavformat`，也未计算提取器、元数据、ABI 分发及最终 APK 对齐。可选解码器实验文件未加入发行链。
- WavPack 需要识别 `.wv`、提供 block/Seek 索引并接入 MIME 和解码器。首个可验收范围为内嵌无损块，`.wvc` 混合模式的校正文件是独立路径。FFmpeg 内置 decoder 属 LGPL-2.1-or-later，独立 WavPack 库为 BSD-3-Clause。[WavPack COPYING](https://github.com/dbry/WavPack/blob/master/COPYING)
- APE 需要覆盖 Android 无平台解封装的设备。FFmpeg 内置 APE decoder 属 LGPL-2.1-or-later，接入时仍需 APE 帧和 Seek 表提取。当前 Monkey’s Audio 官方 SDK 的许可为 BSD-3-Clause，采用时应核对所选版本及附带许可。[Monkey’s Audio 许可](https://www.monkeysaudio.com/license.html)
- DSD 优先定义 DSF 与 DSDIFF 容器、位序及平面布局的支持范围，再用参考序列验证 DSD→PCM 滤波、输出采样率与误差。FFmpeg 的内置 DSD decoder 属 LGPL-2.1-or-later，DFF 内 DST 压缩和 DoP 各需独立验证。
- FFmpeg 继续按项目现有的共享库替换与对应源码交付方式分发。扩展配方后须重新生成配置、二进制校验及对应源码交付材料。[现有 FFmpeg 发行说明](../../core/playback/third_party/ffmpeg/README.md)

## 复现

使用已启动的 API 35 测试模拟器、Python 3 和带 `libopus` 的 FFmpeg 6.1.1。下面以预设 ABI 拆分构建为例。

```sh
bash gradlew :app:assembleDebug :app:assembleDebugAndroidTest :core:playback:testDebugUnitTest
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-x86_64-debug.apk
adb -s emulator-5554 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
ADB_SERIAL=emulator-5554 bash scripts/stage3-formats/run.sh
adb -s emulator-5554 logcat -d -s Stage3Formats:I
```

格式设备用例 22 项通过，含 18 项播放和 4 项不支持断言。播放 JVM 测试 205 项通过，PCM 输出包装器设备测试 2 项通过。同一台模拟器上的 `DirectPlaybackSettingsUiTest` 通过，覆盖启用 Direct 后隐藏旁路控件，以及退出 Direct 后恢复已保存的时长设置。格式回归、PCM 采样、输出包装器和设置 UI 的日志位于 `build/stage3-formats/` 下，文件名分别为 `eos-wired-formats.log`、`eos-wired-pcm.log`、`eos-wired-output.log` 和 `eos-wired-direct-ui.log`。
