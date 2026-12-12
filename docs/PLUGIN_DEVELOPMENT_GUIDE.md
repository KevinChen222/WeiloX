# WeiloX 音源插件开发指南（独立完整规范 · v2.0.35）

> [!IMPORTANT]
> **项目定位、净室免责声明与文档独立性说明**
> - **纯开源播放器宿主定位**：**WeiloX 仅作为纯开源播放器宿主与隔离脚本运行时，不内置、不提供、不托管任何第三方平台脚本或音源接口；所有插件均由社区或用户自主开发并按需导入。**
> - **100% 独立自包含规范（AI-Ready）**：本文档完整定义了 WeiloX **`v2.0.35`** 插件系统的全部打包格式、清单 Schema、34 项运行时钩子、实体字段与单位、沙箱内置 API 与安全限制。**开发者或 AI 仅凭本单篇文档（无需访问 WeiloX 宿主页源码）即可独立编写、校验并打包完全符合规范的插件。**
> - **官方净室配套文件（仓库内可选参考）**：`plugin.json` Draft-07 JSON Schema 见 [`docs/plugin-sdk/plugin.manifest.schema.json`](./plugin-sdk/plugin.manifest.schema.json)，TypeScript/JSDoc 类型定义见 [`docs/plugin-sdk/weilox-plugin.d.ts`](./plugin-sdk/weilox-plugin.d.ts)，零网络模块化 `.zip` 示例工程见 [`docs/plugin-sdk/demo-plugin-pkg/`](./plugin-sdk/demo-plugin-pkg/plugin.json)，单文件零网络示例见 [`docs/plugin-sdk/demo-plugin.js`](./plugin-sdk/demo-plugin.js)。
> - 文档中所有域名、接口与示例均使用虚构占位地址（如 `https://api.example.com`），不指向任何真实在线音乐平台。开发者与用户应自行确保所编写或导入的插件符合适用法律法规与相关服务条款。

---

## 目录

1. [快速选型与模块化 `.zip` 插件包开发模式（推荐）](#1-快速选型与模块化-zip-插件包开发模式推荐)
2. [安全沙箱边界、网络策略与存储隔离](#2-安全沙箱边界网络策略与存储隔离)
3. [一级独立音源插件契约（34 项钩子与全实体 JSON 规范）](#3-一级独立音源插件契约34-项钩子与全实体-json-规范)
4. [三态认证契约（原生 Mochi 登录 UI）](#4-三态认证契约原生-mochi-登录-ui)
5. [高音质流解析增强器规范（LX Music v2.0+ `globalThis.lx`）](#5-高音质流解析增强器规范lx-music-v20-globalthislx)
6. [并发控制与防风控最佳实践（`requestPolicy`、单飞去重与 429 退避）](#6-并发控制与防风控最佳实践requestpolicy单飞去重与-429-退避)
7. [沙箱内置依赖垫片（Shims）与全局对象完整规范](#7-沙箱内置依赖垫片shims与全局对象完整规范)
8. [完整可直接复制的可运行模板（全净室 `*.example.com`）](#8-完整可直接复制的可运行模板全净室-examplecom)
9. [导入、更新、本地校验工具链与常见故障排查](#9-导入更新本地校验工具链与常见故障排查)
10. [AI / 开发者交付前自检清单（Pre-Flight Checklist）](#10-ai--开发者交付前自检清单pre-flight-checklist)

---

## 1. 快速选型与模块化 `.zip` 插件包开发模式（推荐）

从 WeiloX **`v2.0.35`** 起，宿主原生支持**多文件模块化 `.zip` / `.wlxplugin` 插件包**，同时保持对存量**单文件 MusicFree `.js` 脚本**与 **LX Music v2.0+ 增强器**的 100% 向后兼容。

### 1.1 三种插件形态对比

| 形态 | 文件后缀 | 适用场景 | 特色能力 |
| :--- | :--- | :--- | :--- |
| **模块化插件包（推荐）** | `.zip` / `.wlxplugin` | 中大型插件、多人协作、需要自定义图标与多语言 | `plugin.json` 声明式清单（含 JSON Schema 自动补全）、`icon.png` 自定义图标、`locales/*.json` 外置双语、**零构建原生相对 `require('./...')`**（支持 `.js`/`.cjs`/`.json`）、支持 `primary` 与 `lx_enhancer` |
| **单文件一级音源** | `.js` | 轻量插件、兼容既有 MusicFree 社区脚本 | 单文件 `module.exports = { platform, ... }` 即可运行，支持全部 34 项钩子与三态登录 |
| **高音质流解析增强器** | `.js` 或 `.zip`（`kind: "lx_enhancer"`） | 挂载至任意主音源补充高音质流或歌词解析 | 兼容 LX Music v2.0+ `globalThis.lx` API，失败自动无感回退主音源 |

> [!TIP]
> 宿主通过检查文件前 4 字节魔数 `PK\x03\x04` 自动识别 `.zip` / `.wlxplugin` 插件包，否则按 UTF-8 文本解析为单文件 `.js`；本地导入、URL 导入与 `weilox://install-plugin?url=...` 均支持两种格式。

### 1.2 模块化插件包目录结构规范

一个标准的模块化插件包目录结构如下（打包为 `.zip` 或 `.wlxplugin`）：

```text
example-music-pkg/
├── plugin.json           # 必填：声明式清单（位于压缩包根目录，或单个顶层包装文件夹内）
├── icon.png              # 可选：自定义光栅图标（PNG/WebP/JPEG，<= 128 KiB，推荐 128x128）
├── locales/              # 可选：外置多语言字典，自动合并进沙箱 i18n 并翻译 plugin.json 文案
│   ├── zh-CN.json
│   └── en.json
└── src/                  # 推荐：模块化 CommonJS 源码目录（由 plugin.json 的 "main" 指定入口）
    ├── index.js          # 入口文件：汇总导出运行时钩子（可省略已在 plugin.json 声明的静态元数据）
    ├── data.json         # 可选：静态 JSON 配置/数据（直接 require('./data.json') 读取）
    ├── http.js           # HTTP 客户端、鉴权响应断言与 Cookie 解析工具
    ├── auth.js           # qrAuth.{createQr, pollQr}、getAuthStatus、logout
    ├── catalog.js        # search、getSearchSuggestions、榜单、推荐歌单、详情分页
    ├── library.js        # 账号资料库、官方日推与收藏/歌单写入
    ├── playback.js       # getMediaSource、getAvailableQualities
    └── lyrics.js         # getLyric（结构化逐字 JSON / YRC / LRC）
```

**单顶层包装目录自动解包**：
- 无论你是直接把目录内容打在 ZIP 根目录（`plugin.json`、`src/index.js`），还是直接压缩外层文件夹（`my-plugin/plugin.json`、`my-plugin/src/index.js`），宿主都会自动剥离唯一顶层目录，并自动忽略 macOS/Windows 元数据垃圾文件（`__MACOSX/`、`.DS_Store`、`Thumbs.db`）。
- 若压缩包顶层同时存在多个平级文件夹且根部没有 `plugin.json`，解包会报错拒绝。

### 1.3 `plugin.json` 完整清单规范（`schemaVersion = 1`）

`plugin.json` 必须为合法 UTF-8 JSON（允许 UTF-8 BOM，但禁止尾逗号或注释）。在 VS Code / IntelliJ 中添加 `"$schema": "../plugin.manifest.schema.json"` 即可获得完整字段补全与实时校验。

#### 顶层字段完整定义

| 字段 | 类型 | 必填 | 默认值 | 校验规则与说明 |
| :--- | :--- | :---: | :--- | :--- |
| `$schema` | `string` | 否 | 无 | 仅供 IDE 校验的 JSON Schema 路径（运行时自动忽略） |
| `schemaVersion` | `integer` | 否 | `1` | 清单协议版本号，**当前必须为 `1`**（其他值将被拒绝） |
| `id` | `string` | 否 | 由 `name` 推导 | 显式插件标识，须匹配正则 `^[a-zA-Z0-9][a-zA-Z0-9._-]{1,63}$` 且禁止包含 `..`（宿主自动转小写）。**强烈建议省略此字段**以沿用与单文件 `platform` 完全一致的确定性推导规则，从而实现单文件 `.js` → 模块化 `.zip` **零损失原地升级**（见 1.6 节） |
| `name` | `string` | **是** | 无 | 非空白插件显示名称；省略 `id` 时由此推导 `pluginId` |
| `version` | `string` | 否 | 无 | 插件版本号（推荐 SemVer，如 `"1.0.0"`），用于展示与更新对比 |
| `author` | `string` | 否 | 无 | 作者或维护者名称 |
| `description` | `string` | 否 | 无 | 插件简介，或 `locales/<lang>.json` 中的翻译键（导入预检时自动翻译） |
| `kind` | `string` | 否 | `"primary"` | 插件类型：`"primary"`（兼容 `"musicfree"`）或 `"lx_enhancer"`（兼容 `"lx"` / `"enhancer"`） |
| `main` | `string` | 否 | `"index.js"` | 相对 POSIX 入口模块路径，须指向包内 `.js` 或 `.cjs` 文件（如 `"src/index.js"`），禁止以 `/` 开头或含 `..` |
| `icon` | `string` | 否 | 无 | 相对 POSIX 光栅图标路径（如 `"icon.png"`），仅支持 **PNG / WebP / JPEG** 真实魔数字节且 **`<= 128 KiB`**（禁止 SVG/XML），在导入弹窗、切源菜单、音乐源管理与插件详情中以 G2 圆角徽章渲染 |
| `minHostVersion` | `string` | 否 | 无 | 最低兼容 WeiloX 宿主版本（SemVer，如 `"2.0.35"`；兼容别名 `minAppVersion`）。宿主版本不足时拒绝安装并提示升级（错误码 `UNSUPPORTED`） |
| `srcUrl` | `string` | 否 | 无 | 远端 `.zip` / `.wlxplugin` 直链，须以 `https://` 或 `http://` 开头；用于 24 小时节流检查更新与一键更新 |
| `cacheControl` | `string` | 否 | `"no-store"` | 短时效流 URL 内存复用策略：`"cache"` / `"allow"` / `"no-cache"` / `"no-store"`（与 `audioByteCachePolicy` 完全解耦，设为 `"no-store"` **不会**阻止完整音频字节进入磁盘缓存） |
| `audioByteCachePolicy` | `string` | 否 | `"allow"` | 完整非试听曲目的 Media3 `SimpleCache` 磁盘字节缓存策略：`"allow"`（允许跨源 0 网络直击复用）或 `"no-store"`（兼容 `"no_store"`，强制绕过磁盘缓存） |
| `supportedSearchType` | `string[]` | 否 | `["music"]`（若导出 `search`） | 支持的搜索标签数组，合法枚举：`"music"`、`"album"`、`"artist"`、`"sheet"` |
| `primaryKey` | `string[]` | 否 | 无 | 可选 MusicFree 兼容主键字段列表（如 `["id"]`） |
| `networkPolicy` | `Object` | 否 | 公网兼容（仍拦私网） | `{ allowedHosts: string[], allowPrivateNetwork?: boolean }`（详见 2.2 节） |
| `requestPolicy` | `Object` | 否 | 并发 3 / 间隔 0 / 遵 429 | `{ maxConcurrentRequests?: 1..8, minRequestIntervalMs?: 0..5000, respectRetryAfter?: boolean, allowPreload?: boolean\|null, allowDownload?: boolean\|null }`（详见第 6 节） |
| `requestHeaders` | `Array` | 否 | `[]` | `[{ hosts: string[], kinds: ("image"\|"audio")[], headers: Record<string, string> }]`（详见 2.3 节） |
| `userVariables` | `Array` | 否 | `[]` | `[{ key, name?, hint?, secret?, type?, options?, helpUrl? }]`（`name`/`hint`/`options[].label` 自动走 `locales/*.json` 翻译，详见 4.1 节） |
| `webAuth` | `Object` | 否 | 无 | `{ loginUrl, userAgent?, cookieDomains?, requiredCookies?, captureCookies?, targetCookieVariable?, hint? }`（`hint` 自动翻译，详见 4.2 节） |
| `qrAuth` | `Object` | 否 | 无 | `{ pollIntervalMs?: integer (>= 500, 默认 2000), hint? }`（`hint` 自动翻译；运行时 `createQr()` / `pollQr(key)` 仍由 `main` JS 的 `module.exports.qrAuth` 导出，详见 4.3 节） |

#### `plugin.json` 与入口 JS（`main`）的合并优先级规则

1. **静态声明归 `plugin.json`（高优先级）**：`name`、`version`、`author`、`description`、`minHostVersion`、`srcUrl`、`cacheControl`、`audioByteCachePolicy`、`supportedSearchType`、`networkPolicy`、`requestPolicy`、`requestHeaders`、`userVariables`、`webAuth`、`qrAuth`（静态元数据）在 `plugin.json` 中存在时，**以 `plugin.json` 为准**。
2. **运行时函数归 `main` JS**：全部 34 项业务方法以及 `qrAuth.createQr` / `qrAuth.pollQr` 由 `main` 指向的 CommonJS 模块导出。在模块化插件包中，`main` JS **可以完全省略** `platform`、`version`、`networkPolicy`、`userVariables` 等已在 `plugin.json` 中声明的静态字段，保持代码零重复。
3. **回退兼容**：若某项可选静态字段在 `plugin.json` 中未填（`null`/省略），而 `main` JS 的 `module.exports` 中有提供，宿主会自动回退采用 JS 导出的值。

### 1.4 外部多语言文件 `locales/<lang>.json`

- 在包内 `locales/` 目录下放置以 BCP-47 语言标签命名的扁平 JSON 字典（键与值均为字符串），常见文件名：
  - `locales/zh-CN.json`（简体中文）
  - `locales/zh-TW.json`（繁体中文，自动匹配 `zh-TW` / `zh-HK` / `zh-MO` / `zh-Hant`）
  - `locales/en.json`（英文）
- **自动合并与语言回退**：
  - 宿主在加载插件包时自动读取 `locales/*.json` 并合并进沙箱 `i18n` 目录（若 `main` JS 同时导出 `i18n`，`locales/*.json` 同语言同键优先）。
  - 匹配顺序：先按规范化设备语言精确匹配（如 `zh-CN`），未命中再按主语言前缀回退（如 `en-US` → `en`）。
  - 导入预检阶段自动翻译 `plugin.json` 中的 `description`、`userVariables[].name`、`userVariables[].hint`、`userVariables[].options[].label`、`webAuth.hint` 与 `qrAuth.hint`。
  - 运行期在任意 JS 模块中调用 `env.t("key.name", { param: value })` 即可读取同一套字典并完成 `{param}` 模板插值。

### 1.5 多文件相对 `require('./...')` 解析规则（零构建）

WeiloX 沙箱为模块化插件包内的每个模块注入专属作用域的 `require`、`module`、`exports`、`__filename`（包内 POSIX 路径，如 `"src/catalog.js"`）与 `__dirname`（所在目录，如 `"src"`），**无需 Webpack / Rollup / esbuild 即可直接模块化拆分源码**：

1. **内置模块优先**：非相对路径（不以 `./` 或 `../` 开头，自动剥离 `node:` 前缀）优先解析内置垫片：`axios`、`crypto-js`（及 19 个子路径）、`cheerio`、`qs`、`querystring`、`he`、`dayjs`、`big-integer`、`buffer`、`url`。**不支持加载 `node_modules` 第三方 npm 包**（若依赖其他纯 JS npm 库，请用 1.7 节的 `esbuild` 打包进 `src/`）。
2. **相对路径规范化与探测顺序**：以 `./` 或 `../` 开头的路径相对于当前模块的 `__dirname` 按 POSIX 规则归一化（禁止越出包根目录），按以下顺序探测包内文件：
   1. 精确路径（例如 `./data.json`、`./auth.js`）
   2. `<path>.js`
   3. `<path>.cjs`
   4. `<path>.json`
   5. `<path>/index.js`
   6. `<path>/index.cjs`
   7. `<path>/index.json`
3. **JSON 模块**：命中 `.json` 文件时直接通过 `JSON.parse()` 返回解析后的对象并缓存。
4. **模块缓存与安全循环引用**：每个模块在同一沙箱调用内只执行一次；在执行模块体之前宿主即预注册 `module` 对象，因此两个模块相互 `require` 时不会死循环（与 Node.js CommonJS 行为一致）。未找到时抛出清晰错误：`Cannot find module '...' required from '...'`。
5. **字节码加速**：宿主按模块内容 SHA-256 缓存 QuickJS 预编译字节码（LRU），同时保持每次调用在全新隔离 VM 中执行、零跨次全局状态泄漏。

### 1.6 安全打包硬限制与单文件 → 模块化包无损原地升级

#### `.zip` / `.wlxplugin` 严格安全红线（违反任一条导入即拒）

| 安全检查项 | 硬性限制 / 规则 |
| :--- | :--- |
| **压缩包原始体积** | 本地导入读取上限 `4.5 MiB`；解压流式计量（**不信任 ZIP 头声明大小**）防止压缩炸弹 |
| **解压后总大小** | **`<= 4 MiB`**（`4,194,304` 字节） |
| **单个文本/代码/JSON 文件** | **`<= 1 MiB`**（`1,048,576` 字节），必须为合法 UTF-8 文本 |
| **图标文件大小与格式** | **`<= 128 KiB`**（`131,072` 字节）；严格校验真实文件头魔数——仅允许 **PNG**（`89 50 4E 47 0D 0A 1A 0A`）、**WebP**（`RIFF....WEBP`）、**JPEG**（`FF D8 FF`）；**严禁 SVG / XML** |
| **文件总数上限** | **`<= 64` 个有效文件**（不含目录项与被忽略的 `__MACOSX`/`.DS_Store`/`Thumbs.db`） |
| **路径安全与符号链接** | 拦截 Zip Slip（`..`、前导 `/`、反斜杠 `\`、控制字符）与 UNIX 符号链接（symlink） |
| **禁止的可执行/危险后缀与魔数** | 严禁包含 `.so`、`.dex`、`.jar`、`.apk`、`.exe`、`.sh`、`.wasm`、`.svg`、`.xml`、`.html`；且对所有代码/JSON/文本文件扫描拒绝 ELF（`7F 45 4C 46`）、DEX（`64 65 78 0A`）、嵌套 ZIP（`PK\x03\x04`）等二进制魔数 |
| **Backup v5 嵌入上限** | 仅当用户主动开启默认关闭的「包含本地导入插件」选项且插件无 `srcUrl` 时，原始 ZIP `<= 2 MiB` 的本地包才可无凭据嵌入备份（**绝对不导出 Cookie / Token / `userVariables` / `env.storage`**） |

#### 单文件 `.js` 平滑原地升级至 `.zip`（100% 保留用户登录态）

WeiloX 按确定性公式推导插件唯一标识 `pluginId`（用于隔离加密 Cookie、`userVariables`、`env.storage` 与活跃音源 `ServerId = plugin:<pluginId>`）：
- **当 `plugin.json` 省略 `id` 时**：
  - 取 `normalized = name.trim().toLowerCase()`；
  - 将非 ASCII 字母数字连续字符替换为 `_`，去掉首尾 `_`，截取前 24 字符得到 `asciiSlug`；
  - 若 `asciiSlug.length >= 3`，`pluginId = "<prefix>_<asciiSlug>"`；否则 `pluginId = "<prefix>_<sha256(normalized)前12位十六进制>"`（`primary` 前缀为 `mf`，`lx_enhancer` 前缀为 `lx`）。
  - 该算法与单文件 `.js` 的 `module.exports.platform` **完全一致**！
- **平滑迁移做法**：将单文件插件重构为模块化 `.zip` 包时，只需**省略 `plugin.json` 中的 `id` 字段，并保持 `plugin.json` 的 `name` 与原单文件 `platform` 字符串完全一致**（例如同为 `"Example Music"`）。用户导入新 `.zip` 包时，宿主会识别为原地更新，**100% 无损保留既有加密 Cookie、`userVariables`、`env.storage`、`authState` 与已挂载的 LX 增强器，用户无需重新登录！**

### 1.7 打包命令与可选 TypeScript + `esbuild` 工作流

- **纯命令行打包（无需 WeiloX 源码仓库，通用 Linux / macOS / Windows）**：
  ```bash
  # 在插件目录内执行，排除系统隐藏文件，使 plugin.json 位于 ZIP 根目录
  cd my-plugin-pkg
  zip -r -X ../my-plugin.zip plugin.json icon.png locales src \
    -x "*.DS_Store" "*__MACOSX*" "*Thumbs.db"
  # 检查压缩包内容
  unzip -l ../my-plugin.zip
  ```
- **使用 WeiloX Gradle CLI 一键校验并打包**（拥有仓库时）：
  ```bash
  # 1. 直接针对未打包源码目录运行真实 JVM QuickJS 沙箱全量校验
  ./gradlew :core:plugin-runtime:verifyPluginScript \
    -PpluginFile=docs/plugin-sdk/demo-plugin-pkg --no-daemon

  # 2. 校验并打包为干净的 .zip（自动过滤隐藏垃圾并验证安全红线）
  ./gradlew :core:plugin-runtime:packPluginZip \
    -PpluginDir=docs/plugin-sdk/demo-plugin-pkg \
    -PoutputZip=/tmp/demo-plugin.zip --no-daemon
  ```
- **可选：TypeScript + `esbuild` 构建工作流**（若偏好 TS 编写或需内联纯 JS npm 工具库）：
  ```bash
  # 将 TypeScript 入口编译为 CommonJS 输出至 dist/src/index.js（保持沙箱内置模块为 external）
  npx esbuild src/index.ts --bundle --platform=neutral --format=cjs --target=es2020 \
    --external:axios --external:crypto-js --external:cheerio --external:qs \
    --external:querystring --external:he --external:dayjs --external:big-integer \
    --external:buffer --external:url \
    --outfile=dist/src/index.js
  # 再将 plugin.json（main: "src/index.js"）、icon.png、locales/ 复制到 dist/ 并打包 dist/ 为 .zip
  ```
  > 提示：如果不依赖外部 npm 包，直接用纯 JavaScript 多文件 `require('./...')` 是最轻量的零构建方案；需要 IDE 类型补全时只需在 JS 文件顶部加 `/** @type {import('./weilox-plugin').WeiloXPlugin} */` 即可。

---

## 2. 安全沙箱边界、网络策略与存储隔离

所有用户导入的插件（无论是 `.zip` 包还是单文件 `.js`）均运行在 Android 系统级隔离进程（`isolatedProcess="true"`、独立进程 `:source_sandbox`、`exported="false"`）中的 QuickJS 沙箱内，内核剥离直接网络与文件系统权限，所有出站 HTTP、加密、DOM 解析均经受控宿主代理转发。

### 2.1 运行时配额与看门狗硬限制

**每次插件方法调用都在全新创建的纯净 QuickJS VM 实例中执行**（模块级全局变量不会跨次调用保留）：

| 约束维度 | 硬性限额 | 超限行为与错误码 |
| :--- | :--- | :--- |
| **JS 引擎标准** | QuickJS（ES2020+：支持 `async/await`、`Promise`、`BigInt`、`Uint8Array`、`Map`/`Set`、可选链 `?.`、空值合并 `??`） | 语法不兼容导致加载失败 |
| **字节码缓存** | 进程内按内容 SHA-256 缓存 bootstrap 与脚本/模块预编译字节码（LRU），但每次调用仍新建隔离 VM | 零跨次全局状态泄漏；需持久化请使用 `env.storage` |
| **单次同步 JS 执行看门狗** | **`3,000 ms`（3 秒）**（不含等待宿主 HTTP I/O 或 `setTimeout` 的挂起时间） | 取消在途请求、强制终止沙箱进程并抛出 `WATCHDOG_SINGLE_CALL_TIMEOUT` |
| **单次调用总墙钟超时** | **`20,000 ms`（20 秒）**（含多跳串行/并行 HTTP） | 终止沙箱进程并抛出 `WATCHDOG_TOTAL_TIMEOUT`（下次调用自动重连新进程） |
| **JS 堆内存上限** | **`32 MiB`** | 抛出 `JS_OUT_OF_MEMORY` |
| **JS 调用栈上限** | **`1 MiB`**（独立 2 MiB OS 栈工作线程） | 抛出 `RangeError` / `JS_STACK_OVERFLOW` |
| **IPC 帧体上限** | **`12 MiB`** | 拒绝超长请求/响应载荷 |
| **单次 HTTP 请求超时** | 钳位至 **`500 ms – 15,000 ms`**（默认 `10,000 ms`） | 超时抛出网络错误 |
| **单次 HTTP 响应体上限** | **`8 MiB`** | 拒绝读取超限响应 |
| **单文件 `.js` 导入体积** | **`2 MiB`**（`.zip` 解压后总计 **`4 MiB`**） | 导入预检前直接拒绝 |
| **切源即时取消** | 切换至其他音乐源时，宿主立即取消旧插件全部在途 JS 任务与 HTTP 请求 | 无需插件额外处理 |

### 2.2 强制网络白名单（`networkPolicy`）、逐跳重定向与 SSRF 防护

强烈建议每个插件都在 `plugin.json`（或单文件 `module.exports`）中显式声明最小权限 `networkPolicy`：

```json
{
  "networkPolicy": {
    "allowedHosts": [
      "api.example.com",
      "*.cdn.example.com",
      "img.example.com"
    ],
    "allowPrivateNetwork": false
  }
}
```

- **主机匹配规则**：
  - 精确主机：`"api.example.com"` 仅匹配 `api.example.com`（大小写不敏感）。
  - 子域通配：`"*.cdn.example.com"` 匹配 `a.cdn.example.com`、`x.y.cdn.example.com`，**不匹配** `cdn.example.com` 本身，也**不匹配** `evil-cdn.example.com`。
  - 仅放行 `http://` 与 `https://` 协议。
- **首跳 + 逐跳重定向校验**：宿主代理在首跳以及每一跳 `301/302/303/307/308` 重定向落点都会重新执行白名单与 DNS 解析后私网校验。
- **SSRF 防护**：默认 `allowPrivateNetwork: false`，拦截回环、私网、链路本地、RFC 6598 CGNAT 及保留网段（`127.0.0.0/8`、`::1`、`10.0.0.0/8`、`172.16.0.0/12`、`192.168.0.0/16`、`169.254.0.0/16`、`fc00::/7`、`fe80::/10` 等）及 DNS 重绑定结果（兼容公网域名经代理 TUN Fake-IP `198.18.0.0/15` 解析，但直接请求字面量 IP 仍拦截）。仅自建局域网服务才应显式设为 `true`（导入时高亮警示）。
- **跨主机敏感头剥离**：跨主机、跨端口或 HTTPS→HTTP 降级重定向时，宿主自动剥离 `Cookie`、`Authorization` 与 `Proxy-Authorization`。
- **更新增权差异确认**：通过 URL 更新插件时，若新版新增了网络域名、放宽通配或将 `allowPrivateNetwork` 从 `false` 改为 `true`，宿主会暂停静默更新并在弹窗中标亮新增权限等待用户手动确认。

### 2.3 声明式媒体请求头（`requestHeaders`）与 `{size}` 封面模板

当图片 CDN 或音频流 CDN 需要防盗链 `Referer`、动态令牌或设备头时，可在 `plugin.json`（或单文件 `module.exports`）中声明 `requestHeaders`：

```json
{
  "requestHeaders": [
    {
      "hosts": ["img.example.com"],
      "kinds": ["image"],
      "headers": {
        "Referer": "https://api.example.com/",
        "X-Region": "{var:region}"
      }
    },
    {
      "hosts": ["cdn.example.com", "*.cdn.example.com"],
      "kinds": ["audio"],
      "headers": {
        "Referer": "https://api.example.com/",
        "Authorization": "Bearer {var:apiToken}",
        "X-Device-Id": "{storage:deviceId}"
      }
    }
  ]
}
```

- **合法性约束（加载期校验）**：
  - `hosts` 禁止裸 `"*"`，且必须落在插件 `networkPolicy`（或声明域名）范围内；
  - `kinds` 只能取 `"image"`（封面抓取）与/或 `"audio"`（音频流播放与离线下载）；
  - 禁止设置底层传输控制头：`Host`、`Content-Length`、`Transfer-Encoding`、`Connection`、`Upgrade`、`TE`、`Trailer`、`Proxy-Connection`，且头名与头值禁止包含 `\r`、`\n`、`\0`。
- **惰性凭据占位符**：支持 `{var:<key>}`（读取加密 `userVariables`）与 `{storage:<key>}`（读取加密 `env.storage`）。**占位符解析为空时宿主自动省略该请求头**，绝不把凭据拼入 URL；对于音频流，`getMediaSource` 返回的显式 `headers` 同名键优先级高于声明式规则。
- **`{size}` 封面按需缩放**：在曲目/专辑/艺人/歌单的封面 URL 中嵌入 `{size}` 或 `%7Bsize%7D`（如 `https://img.example.com/cover.jpg?w={size}&h={size}`），宿主会按渲染档位替换为像素值（钳位 `64..4096`，缺省 `640`），大幅降低列表流量与解码内存。*注意：登录账号头像 `account.avatarUrl` 由认证界面直接加载，建议写固定尺寸（如 `240`）而非 `{size}`。*

### 2.4 Cookie 隔离、加密存储、SWR 快照与隐私红线

- **每插件独立加密 CookieJar**：
  - 服务端返回的 `Set-Cookie` 默认自动落盘至 Android Keystore AES-256-GCM 加密文件，同时在响应 `headers['set-cookie']`（`axios`/`lx.request`）或 `response.headers.getSetCookie()`（`fetch`）中以字符串数组返回。
  - **常规请求合并**：脚本显式传入非空 `Cookie` 请求头时，宿主默认将其与持久化 `CookieJar` 合并（显式同名字段优先）；若同时传入 `headers["X-WeiloX-Replace-Cookie"] = "true"`（发出前自动剥离）或设置 `withCredentials: false` / `credentials: "omit"`，则仅发送显式 `Cookie` 而不合并旧 Cookie。
  - **匿名请求隔离（扫码登录必用）**：传入 `withCredentials: false`（`axios`/`lx.request`）、`credentials: "omit"`（`fetch`）或显式空串 `headers: { Cookie: "" }` 时，宿主**不附带任何历史 Cookie**，且默认不将响应 `Set-Cookie` 写入 `CookieJar`（可用 `saveResponseCookies: true` / `credentials: "include"` 显式开启）。
  - **去重与父域收敛**：出站时宿主按 Cookie 名称去重（`hostOnly` > 更长域名 > 更长路径 > 最新写入），导入时自动折叠被父域覆盖的冗余子域记录。
- **加密 KV 存储 `env.storage`**：
  - 按插件独立经 AES-256-GCM 加密落盘，随每次调用零额外 IPC 往返原子提交。
  - 硬限额：**最多 `128` 个键、键名 `<= 256` 字符、单键值 UTF-8 JSON `<= 64 KiB`、全库总计 `<= 256 KiB`**（超限抛 `RangeError` / `STORAGE_QUOTA_EXCEEDED`）。
- **轻量 SWR 磁盘快照**：宿主在应用缓存目录按 `(pluginId, sha256(loggedIn + accountId))` 隔离缓存主页货架、官方日推（遵循设备本地 04:00 跨日边界）、资料库首页与最近播放的专辑/歌单，切回插件源首帧即现并后台静默更新，**严禁存入 Room 曲库表，切换账号/登出/卸载即清空**。
- **绝对零泄漏**：Cookie、`userVariables`、登录态与 `env.storage` 存放在系统排除云备份的私密目录，**绝不进入 Backup v5**，卸载插件时彻底清除。

---

## 3. 一级独立音源插件契约（34 项钩子与全实体 JSON 规范）

WeiloX 支持 CommonJS 导出（`module.exports = { ... }` 或 `module.exports.default = { ... }`）。导入检查时宿主会自动扫描最多 **34 项**导出方法与认证配置并派生界面能力。

### 3.1 单文件 `.js` 顶层元数据字段（模块化包请改写到 `plugin.json`）

| 字段 | 类型 | 必填 | 说明 |
| :--- | :--- | :---: | :--- |
| `platform` | `string` | 单文件必填 | 插件显示名（模块化 `.zip` 包由 `plugin.json` `name` 提供，入口 JS 可省略） |
| `author` | `string` | 否 | 作者名称 |
| `version` | `string` | 否 | 版本号（兼容别名 `appVersion`） |
| `description` | `string` | 否 | 简介或 i18n 键（兼容别名 `hint`） |
| `srcUrl` | `string` | 否 | 远端脚本 HTTPS/HTTP 直链（参与 24 小时节流检查更新） |
| `minHostVersion` | `string` | 否 | 最低宿主 SemVer 版本（兼容别名 `minAppVersion`） |
| `cacheControl` | `string` | 否 | 短时效流 URL 复用策略（`"no-store"` 不阻止完整音频字节磁盘缓存） |
| `audioByteCachePolicy` | `string` | 否 | 完整非试听音频字节磁盘缓存策略：`"allow"`（默认）或 `"no-store"` |
| `networkPolicy` | `Object` | 否 | 见 2.2 节 |
| `requestHeaders` | `Array` | 否 | 见 2.3 节 |
| `requestPolicy` | `Object` | 否 | 见第 6 节 |
| `supportedSearchType` | `string[]` | 否 | `["music", "album", "artist", "sheet"]`（兼容别名 `"song"`/`"track"`、`"singer"`、`"playlist"`） |
| `i18n` | `Object` | 否 | 内联多语言表 `{ "zh-CN": { ... }, "en": { ... } }`（模块化包推荐拆至 `locales/*.json`） |
| `userVariables` / `webAuth` / `qrAuth` | `Array` / `Object` | 否 | 三态认证声明（见第 4 节） |

### 3.2 四大核心实体 JSON 规范与无损 `sourcePayloadJson` 透传

**核心原则 — 无损透传（`sourcePayloadJson`）**：
- 宿主在映射以下 4 种实体时，会将插件返回的**完整原始 JSON 对象**自动序列化保存（单对象上限 **65,536 字符 / 64 KiB**；超限时自动裁剪长度 `> 16` 的嵌套数组，完整保留全部标量与小型嵌套对象）。
- 当宿主后续调用 `getMediaSource`、`getLyric`、`getAlbumInfo`、`getMusicSheetInfo`、`getTopListDetail`、`getArtistWorks` 或歌单写入钩子时，会**原样还原所有私有字段**传回插件！
- 因此，请直接将下游取流/取歌词/分页所需的私有字段（如 `mediaKey`、`hash`、`albumMid`、`lxSource`、`signToken`）附在返回对象上，**严禁依赖内存全局变量暂存**。

**通用 URL 规则**：封面/头像 URL 若以 `//` 开头，宿主自动补全 `https:`；支持 `{size}` / `%7Bsize%7D` 像素占位符。

#### 1) 曲目对象 `MusicItem`

| 字段 | 类型 | 必填 | 兼容别名 | 单位、默认值与解析规则 |
| :--- | :--- | :---: | :--- | :--- |
| `id` | `string` | **是** | 无 | 非空唯一字符串 ID（缺失或空白则丢弃该条） |
| `title` | `string` | **是** | `name` | 非空曲目标题 |
| `artist` | `string` | 推荐 | `singer` | 展示艺人名；缺失时按 `artists[].name` 用 `" / "` 拼接，再缺失回退所属专辑艺人或 `"Unknown Artist"` |
| `artistId` | `string` | 推荐 | 无 | 主艺人 ID；缺失时取 `artists[0].id` |
| `artists` | `Array<{ id, name }>` | 推荐 | 项内兼容 `artistId`、`title`/`artist` | 多艺人数组，按 `id` 去重，驱动详情页与播放页「前往艺人」多艺人选择器 |
| `album` | `string` | 推荐 | 无 | 专辑标题；在 `getAlbumInfo` 中缺失时自动继承所属专辑 |
| `albumId` | `string` | 推荐 | 无 | 专辑 ID |
| `artwork` | `string` | 推荐 | `coverImg`, `picUrl` | HTTP(S) 封面链接（推荐含 `{size}` 模板） |
| `duration` | `number` | 推荐 | 无 | **强烈推荐传秒（如 `214`）**。解析规则：`<= 0` 视为 `0`；**数值 `> 36000` 按毫秒解析，否则按秒乘以 `1000` 转为毫秒** |
| `trackNumber` | `integer` | 可选 | 无 | 曲目序号（仅在第 1 页详情缺失时由宿主自动按 `1..N` 补齐；多页场景请返回真实序号或留空） |
| `year` | `integer` | 可选 | 无 | 发行年份（4 位整数，如 `2026`） |
| `qualities` | `string[] \| Record<string, any>` | 可选 | `qualitys` | 可用音质键（如 `["hires","lossless","high","standard"]`），供宿主零网络展示音质能力 |
| `recommendReason` | `string` | 可选 | `reason` | 单曲推荐理由（用于官方每日推荐页逐曲展示） |
| `lxSource` | `string` | 可选 | `source` | 供挂载的 LX 增强器匹配目标平台源键 |
| `[extra]` | 任意 JSON | 可选 | — | 任意私有字段均经 `sourcePayloadJson` 原样回传 |

#### 2) 专辑对象 `AlbumItem`

| 字段 | 类型 | 必填 | 兼容别名 | 解析规则 |
| :--- | :--- | :---: | :--- | :--- |
| `id` | `string` | **是** | 无 | 非空唯一专辑 ID |
| `title` | `string` | **是** | `name` | 非空专辑标题 |
| `artist` | `string` | 推荐 | `singer` | 展示艺人名（缺失时由 `artists` 拼接） |
| `artistId` | `string` | 推荐 | 无 | 主艺人 ID |
| `artists` | `Array<{ id, name }>` | 推荐 | 同上 | 多艺人数组 |
| `artwork` | `string` | 推荐 | `coverImg`, `picUrl` | HTTP(S) 封面链接（支持 `{size}`） |
| `date` | `string` | 可选 | 无 | 发行日期字符串（如 `"2026-03-15"`），宿主取前 4 位作年份 |
| `year` | `integer` | 可选 | 无 | 4 位年份整数（`date` 未解析出年份时使用） |
| `worksNum` | `integer` | 可选 | `songCount`, `trackCount` | 专辑总曲目数（`>= 0`） |
| `description` | `string` | 可选 | 无 | 专辑简介 |

#### 3) 艺人对象 `ArtistItem`

| 字段 | 类型 | 必填 | 兼容别名 | 解析规则 |
| :--- | :--- | :---: | :--- | :--- |
| `id` | `string` | **是** | 无 | 非空唯一艺人 ID |
| `name` | `string` | **是** | `title` | 非空艺人名称 |
| `avatar` | `string` | 推荐 | `artwork`, `picUrl` | HTTP(S) 头像链接（支持 `{size}`） |
| `albumNum` | `integer` | 推荐 | `albumCount`, `worksNum` | **专辑数量**，读取优先级严格为 `albumNum` → `albumCount` → `worksNum`（请勿把单曲数误填进 `albumNum`） |

#### 4) 歌单 / 榜单对象 `SheetItem`（`MusicSheetItem`）

| 字段 | 类型 | 必填 | 兼容别名 | 解析规则 |
| :--- | :--- | :---: | :--- | :--- |
| `id` | `string` | **是** | 无 | 非空唯一歌单/榜单 ID |
| `title` | `string` | **是** | `name` | 非空歌单标题 |
| `coverImg` | `string` | 推荐 | `artwork`, `picUrl` | HTTP(S) 封面链接（支持 `{size}`） |
| `description` | `string` | 可选 | `copywriter` | 歌单简介 / 推荐文案 |
| `artist` | `string` | 可选 | `createUserName` | 创建者名称 |
| `worksNum` | `integer` | 可选 | `songCount`, `trackCount` | 歌单真实总曲目数（用于大歌单展示与翻页提示） |
| `isPrivate` | `boolean` | 可选 | 无 | 是否私密歌单（默认 `false` 即公开） |
| `isLiked` / `subscribed` / `group` | `boolean` / `string` | 可选 | `isSubscribed`, `isCreated` | 仅当 `getUserPlaylists` 返回扁平数组时用于分组归类（见 3.6 节） |

### 3.3 音频流解析 `getMediaSource(musicItem, quality, options)`

- **入参**：
  1. `musicItem: MusicItem` — 含全部 `sourcePayloadJson` 私有字段的曲目对象。
  2. `quality: "low" | "standard" | "high" | "super"` — 兼容传统 MusicFree 的 4 档键。
  3. `options: { qualityTier, maxTier }` — **WeiloX 扩展第 3 参数**，精准传递 5 档标准音质上限：`"low"` / `"standard"` / `"high"` / `"lossless"` / `"hires"`。
     - **标准推荐写法**：`const tier = (options && (options.qualityTier || options.maxTier)) || quality || "high";`
     - **上限语义（Ceiling）**：将 `tier` 视为**最高请求上限**；若该曲目无 `hires` 资源则自动顺次向下回落（`hires → lossless → high → standard → low`）。用户在播放页「信号路径」液态菜单或设置页切换音质上限时，宿主会自动清缓存并原位无缝重准备起播。

| WeiloX 逻辑档位 | UI 展示文案 | 第 2 参 `quality` | 第 3 参 `options.qualityTier` / `maxTier` | 对应 LX `type` |
| :--- | :--- | :--- | :--- | :--- |
| `HI_RES` | `高解析度无损 · Hi-Res`（默认） | `"super"` | `"hires"` | `"flac24bit"` |
| `LOSSLESS` | `无损 · FLAC` | `"super"` | `"lossless"` | `"flac"` |
| `HIGH` | `极高 · 320k` | `"high"` | `"high"` | `"320k"` |
| `STANDARD` | `标准 · 128k` | `"standard"` | `"standard"` | `"128k"` |
| `LOW` | `流畅 · 省流` | `"low"` | `"low"` | `"128k"` |

- **返回值 `MediaSourceResult`（返回 `null`/`undefined` 表示无可用流）**：

| 字段 | 类型 | 必填 | 兼容别名 | 说明与默认值 |
| :--- | :--- | :---: | :--- | :--- |
| `url` | `string` | **是** | 无 | 音频流直链（仅支持 `http://`、`https://` 或 `//`） |
| `headers` | `Record<string, string>` | 否 | 无 | 透传至 Media3 与离线下载器；同名键优先级高于声明式 `requestHeaders` |
| `isPreview` | `boolean` | 否 | 无 | 默认 `false`。若上游仅下发试听片段（如 30s VIP 试听），**务必设为 `true`**，宿主将强制绕过 `SimpleCache` 防止试听污染正式曲目缓存 |
| `audioByteCachePolicy` | `"allow" \| "no-store"` | 否 | `"no_store"` | 覆盖插件顶层默认策略（默认 `"allow"`）。完整非试听曲目在 `"allow"` 下写入 `SimpleCache`，跨音源切回 0 网络直击复用 |
| `cacheControl` | `"allow" \| "no-store"` | 否 | `urlCachePolicy` | 覆盖短时效流 URL 内存复用策略（与音频字节缓存解耦） |
| `expiresInSec` | `integer` | 否 | `expires` | 流链接有效秒数；缺省默认 `600` 秒（宿主内存缓存钳位上限 15 分钟并预留 10 秒提前过期窗） |
| `quality` | `string` | 否 | 无 | 实际下发音质键（`low`/`standard`/`high`/`super`/`lossless`/`hires`/`128k`/`320k`/`flac`/`flac24bit`），用于信号路径展示 |
| `mimeType` | `string` | 否 | `contentType` | 如 `"audio/flac"`、`"audio/mpeg"`、`"audio/mp4"` |
| `bitrateBps` | `integer` | 否 | `bitrate`, `br`, `bitrateKbps`(自动×1000) | 码率（单位 bps，正整数，如 `2822400`） |
| `sampleRateHz` | `integer` | 否 | `sampleRate`, `sr` | 采样率（单位 Hz，正整数，如 `96000`） |
| `bitDepth` | `integer` | 否 | `bitsPerSample` | 位深（正整数，如 `24`、`16`） |

> **HTTP `403` / `410` 自动续播**：播放、拖动进度或离线下载时若 CDN 返回 HTTP `403` 或 `410`，宿主会自动清空该曲短时效 URL 缓存并自动重调一次 `getMediaSource` 无缝续播。

### 3.4 歌词契约 `getLyric(musicItem)`

- **返回对象 `LyricResult`**（返回 `null` 或全部字段为空时自动回退其他歌词源）：

| 字段 | 类型 | 优先级 | 兼容别名 | 格式与单位说明 |
| :--- | :--- | :---: | :--- | :--- |
| `lines` | `StructuredLyricLine[]` | **1（最高）** | 无 | **毫秒级**结构化逐字 JSON 数组，零文本往返直连 120Hz 渲染器并自动注入间奏点 |
| `rawYrc` | `string` | **2** | `yrc` | 逐字 YRC 文本，格式：`[lineStartMs,lineDurationMs](wordStartMs,wordDurationMs,0)词`（自动忽略 `{...}` JSON 元信息行，保留末尾空格） |
| `rawLrc` | `string` | **3** | `lrc` | 标准 LRC（支持 `[offset:ms]`、多时间戳、同时间戳双语）、Enhanced LRC（`[mm:ss.xx]<mm:ss.xx>word`，支持 `v1:`/`v2:`/`bg:` 声部前缀）、TTML、SRT 或纯文本 |
| `translation` | `string` | 辅助合并 | `tlyric` | 标准 LRC 格式双语译文；按最邻近时间戳合并至主歌词行，**最大匹配容差 `±600 ms`**（建议过滤制作人员行与空行） |

**结构化逐字 JSON `lines` 精确格式（全部时间单位均为毫秒 `ms`）**：
```json
{
  "lines": [
    {
      "startMs": 1000,
      "endMs": 4200,
      "text": "Glass light",
      "translation": "琉璃微光",
      "words": [
        { "startMs": 1000, "endMs": 1600, "text": "Glass " },
        { "startMs": 1600, "endMs": 4200, "text": "light" }
      ]
    }
  ]
}
```
- `StructuredLyricLine` 兼容别名：`startMs`（`start` / `time`，必填）、`endMs`（`end` / `startMs + duration`，省略则取末词 `endMs`）、`text`（省略则自动拼接 `words[].text`）、`translation`（`tlyric`）。
- `StructuredLyricWord` 兼容别名：`text`（`word`，必填）、`startMs`（`start`，省略回退行 `startMs`）、`endMs`（`end` / `wordStart + duration`，省略回退 `wordStart`）。英文单词请把词间空格留在 `text` 末尾（如 `"Glass "`），以确保 120Hz 均衡换行与字距精准。

### 3.5 搜索、联想、主页货架、排行榜、详情分页与导入钩子

**统一分页约定**：所有 `page` 参数均为 **1-based（从 `1` 开始）**；返回值中 `isEnd` 缺省视为 `true`，且返回空数组时宿主自动强制收口为 `isEnd = true`。**切勿在末页之后继续重复返回上一页数据**。

| 方法签名 | 返回 JSON 格式 | 说明与边界规则 |
| :--- | :--- | :--- |
| `search(query, page, type)` | `{ isEnd: boolean, data: Array<Item> }` | `type` 为 `"music"` \| `"album"` \| `"artist"` \| `"sheet"`；按 `supportedSearchType` 呈现切换标签，触底自动翻页并按 `id` 去重 |
| `getSearchSuggestions(query)` | `string[]` 或 `{ data \| suggestions \| items: Array<string \| { keyword \| text \| title \| name }> }` | 搜索输入期防抖联想建议；宿主最多取 20 条去重 |
| `getRecommendSheetTags()` | `{ pinned?: Tag[], data?: Array<{ title: string, data: Tag[] }> }` | `Tag = { id: string, title: string }` |
| `getRecommendSheetsByTag(tag, page)` | `{ isEnd?: boolean, data: SheetItem[] }` | 默认首页调用传入 `tag = { id: "", title: "默认" }`；若返回空且实现了 `getRecommendSheetTags`，宿主自动取 `pinned[0]` 重试 |
| `getTopLists()` | `Array<{ title: string, data: SheetItem[] }>` | 排行榜分组列表，映射到主页货架 |
| `getTopListDetail(topListItem, page)` | `{ isEnd?: boolean, total?, topListItem?: Partial<SheetItem>, musicList \| data: MusicItem[] }` | 榜单详情与多页分页；失败时自动回退至 `getMusicSheetInfo` |
| `getAlbumInfo(albumItem, page)` | `{ isEnd?: boolean, total?, albumItem?: Partial<AlbumItem>, musicList \| data: MusicItem[] }` | 专辑详情与多页曲目分页；`albumItem` 合并保留初始 `sourcePayloadJson`。滚动接近底部自动预取下一页，点击播放/随机自动按上限（最多 10 页 / 1,000 首）展开完整入队 |
| `getMusicSheetInfo(sheetItem, page)` | `{ isEnd?: boolean, total?, sheetItem?: Partial<SheetItem>, musicList \| data: MusicItem[] }` | 歌单详情与多页曲目分页（同上：提前约 18 首自动预取、Mochi「加载更多」兜底、播放/随机按最多 10 页 / 1,000 首完整入队；`total`/`worksNum`/`songCount` 用于更新真实总曲目数） |
| `getArtistWorks(artistItem, page, type)` | `{ isEnd?: boolean, data: MusicItem[] \| AlbumItem[] }` | `type` 为 `"music"` 或 `"album"`。打开艺人页时先请求第 1 页 `"music"` 与 `"album"`，滚动接近底部自动续翻 `page = 2, 3...` 直至 `isEnd: true` |
| `importMusicSheet(urlLike)` | `MusicItem[]` 或 `{ id?, title?, coverImg?, sheetItem?, musicList \| data: MusicItem[] }` | 分享链接/ID 导入歌单 |
| `importMusicItem(urlLike)` | `MusicItem` | 分享链接/ID 导入单曲 |
| `getAvailableQualities(musicItem)` | `string[]` \| `{ qualities \| data: string[] }` \| `Record<string, any>` | 返回该曲支持的音质键列表；未导出时宿主自动零网络读取 `musicItem.qualities` / `musicItem.qualitys` |

### 3.6 账号资料库、官方每日推荐与双向写入钩子（可选）

所有账号资料库与官方日推数据均驻留在会话内存与按 `(pluginId, accountScopeKey)` 隔离的轻量 SWR 磁盘快照中，**绝不写入 Room 曲库表**；登录/登出/更新凭据时自动刷新。

#### 1) 账号资料库与官方日推读取钩子

| 方法签名 | 参数 | 返回 JSON 格式与兼容别名 |
| :--- | :--- | :--- |
| `getUserPlaylists(page)` | `page: number`（1 起） | **推荐分组格式**：`{ isEnd?: boolean, likedPlaylist?: SheetItem, created?: SheetItem[], subscribed?: SheetItem[] }`（兼容 `liked` 别名）<br/>**也兼容扁平格式**：`SheetItem[]` 或 `{ isEnd?, data: SheetItem[] }`，单项可用 `isLiked: true` / `group: "liked" \| "liked_songs"` 标为喜欢歌单，`subscribed \| isSubscribed: true` / `isCreated: false` / `group: "subscribed"` 标为收藏歌单，其余归为自建歌单 |
| `getUserLikedSongs(page)` | `page: number`（1 起） | `{ isEnd?: boolean, data \| musicList \| items: MusicItem[] }` 或 `MusicItem[]`（映射后自动标记 `isStarred = true`） |
| `getUserLikedSongIds()` | 无 | `string[]` 或 `{ ids \| data: string[] }`（用于全应用歌曲行与播放页即时红心叠加） |
| `getUserSavedAlbums(page)` | `page: number`（1 起） | `{ isEnd?: boolean, data \| musicList \| items: AlbumItem[] }` 或 `AlbumItem[]` |
| `getUserFollowedArtists(page)` | `page: number`（1 起） | `{ isEnd?: boolean, data \| musicList \| items: ArtistItem[] }` 或 `ArtistItem[]` |
| `getUserRecentSongs(limit)` | `limit: number`（宿主钳位 `1..500`） | `MusicItem[]` 或 `{ data \| list \| songs: MusicItem[] }` |
| `getDailyRecommendSongs()` | 无 | `MusicItem[]` 或 `{ title?, subtitle?, dateLabel?, reasonBySongId?: Record<string, string>, data \| songs \| musicList: MusicItem[] }`（单曲亦可自带 `recommendReason` / `reason`） |
| `getDailyRecommendPlaylists()` | 无 | `SheetItem[]` 或 `{ data \| playlists: SheetItem[] }` |
| `getPersonalFm()` | 无 | `MusicItem[]` 或 `{ data \| songs: MusicItem[] }` |

#### 2) 双向收藏与歌单编辑写入钩子

WeiloX 严格按导出方法自动门控菜单与交互，乐观更新失败自动回滚并弹窗提示：

| 方法签名 | 参数 | 返回格式与失败判定 |
| :--- | :--- | :--- |
| `setSongLiked(musicItem, liked)` | `(MusicItem, boolean)` | `boolean` 或 `{ ok?: boolean, liked?: boolean, message?: string }`；`ok === false` 判定失败回滚 |
| `checkCollectionSaved(type, item)` | `("sheet" \| "album" \| "artist", { id })` | `boolean` 或 `{ saved \| isSub \| followed \| subscribed: boolean }` |
| `setCollectionSaved(type, item, saved)` | `("sheet" \| "album" \| "artist", { id }, boolean)` | `boolean` 或 `{ ok?: boolean, saved?: boolean, message?: string }` |
| `createPlaylist(options)` | `{ title: string, description?: string, isPrivate: boolean }` | `SheetItem` 或 `{ ok?: boolean, playlist \| sheetItem?: SheetItem, message?: string }` |
| `deletePlaylist(sheetItem)` | `SheetItem`（含 `sourcePayloadJson`） | `boolean` 或 `{ ok?: boolean, message?: string }`（`false` 或 `ok === false` 视为失败） |
| `addSongsToPlaylist(sheetItem, musicItems)` | `(SheetItem, MusicItem[])` | `boolean` 或 `{ ok?: boolean, message?: string }` |
| `removeSongsFromPlaylist(sheetItem, musicItems)` | `(SheetItem, MusicItem[])` | `boolean` 或 `{ ok?: boolean, message?: string }` |
| `renamePlaylist(sheetItem, newTitle)` | `(SheetItem, string)` | `boolean`、`SheetItem` 或 `{ ok?: boolean, playlist \| sheetItem?: SheetItem, message?: string }` |
| `reorderPlaylistTracks(sheetItem, fromIndex, toIndex)` | `(SheetItem, number, number)`（0-based 索引） | `boolean` 或 `{ ok?: boolean, message?: string }` |

#### 3) 宿主原生 UI 映射要点

- **主页（Listen Now）**：
  - Slot 0 专属官方每日推荐卡片（已登录且支持 `getDailyRecommendSongs` 时展示，点击复用原生每日推荐页）；
  - Hero `1..6` 优先放 `getDailyRecommendPlaylists`，不足再补 `getRecommendSheetsByTag` 与 `getTopLists`；
  - 「最近播放」横向轮播仅展示专辑与歌单卡片，**严格仅在实际开始播放（点击曲目 / 播放 / 随机播放 / 快捷播放）时记录并置顶**（仅点开浏览详情或仅插播/随后播放不写入），稀疏时自动由 `getUserRecentSongs` 归并专辑与活跃歌单补位。
- **资料库（Library）**：自动按账号数量展示「播放列表（喜欢 / 自建 / 收藏 3 段）/ 专辑 / 艺人 / 单曲 / 收藏 / 已下载」；未登录且支持认证时显示紧凑 Mochi 登录提示卡。

### 3.7 标准结构化错误码（`PluginErrorCode`）

遇到未登录、过期、缺少参数、限流或不可用时，**务必抛出带 `code` 属性的 `Error`**，宿主会自动识别并展示精准修复按钮：

```js
function createPluginError(code, message) {
  const err = new Error(message || code);
  err.code = code;
  return err;
}
```

| 标准 `code`（大小写不敏感，`-` 自动转为 `_`） | 语义与宿主 UI 联动动作 |
| :--- | :--- |
| `"AUTH_REQUIRED"` | 需要登录但无会话 → 错误卡显示「前往登录」直拉登录底板 |
| `"AUTH_EXPIRED"` | Cookie / Token 已过期 → 错误卡显示「前往登录」引导重登 |
| `"SETUP_REQUIRED"` | 缺少必填配置参数（兼容别名 `ERR_SETUP` / `SETUP` / `CONFIG_REQUIRED` / `SETTINGS_REQUIRED`）→ 错误卡显示「配置插件参数」直拉参数标签 |
| `"RATE_LIMITED"` | 上游限流 / 风控（HTTP 429 或业务频控） |
| `"UNAVAILABLE"` | 版权下架、地区限制或会员权限不足 |
| `"UNSUPPORTED"` | 插件、账号或宿主版本不支持当前操作 |
| `"NETWORK"` | 网络不可达或被 `networkPolicy` / SSRF 拦截 |
| `"TIMEOUT"` | 请求或沙箱超时 |
| `"INVALID_RESPONSE"` | 上游返回异常格式或解包失败 |
| `"SCRIPT_ERROR"` | 插件脚本内部逻辑异常 |

---

## 4. 三态认证契约（原生 Mochi 登录 UI）

声明了 `qrAuth`、`webAuth`、`userVariables` 任意一种（或导出 `getAuthStatus`）时，WeiloX 在「插件管理 → 账号与登录」自动渲染纯原生 Mochi 登录底板，按声明展示对应标签：**扫码登录 · 网页登录 · 参数 / 凭据**。

### 4.1 形态一：`userVariables`（类型化参数与凭据表单）

```json
{
  "userVariables": [
    {
      "key": "apiToken",
      "name": "var.apiToken.name",
      "hint": "var.apiToken.hint",
      "type": "password",
      "secret": true,
      "helpUrl": "https://docs.example.com/tokens"
    },
    {
      "key": "region",
      "name": "var.region.name",
      "type": "select",
      "options": [
        { "value": "global", "label": "var.region.global" },
        { "value": "east", "label": "var.region.east" }
      ]
    },
    {
      "key": "skipPreview",
      "name": "var.skipPreview.name",
      "type": "boolean"
    },
    {
      "key": "displayTag",
      "name": "var.displayTag.name",
      "type": "text"
    }
  ]
}
```

- **控件渲染规则**：
  - `"password"`（或 `secret: true`）：密文输入（屏蔽日志与截图明文）；
  - `"boolean"`（别名 `bool`/`switch`/`toggle`）：原生 Mochi 开关，持久化为 `"true"` / `"false"`；
  - `"select"`（别名 `enum`/`choice`/`options`）：原生 Mochi 选项菜单（`options` 可填 `{ value, label }` 或纯字符串；为空时回退为文本输入）；
  - `"text"`（默认）：普通文本输入；
  - `helpUrl`（别名 `link`）：仅放行 `https://` 链接，在字段旁展示帮助外链。
- **脚本读取**：`env.getUserVariables()` 同步返回 `Record<string, string>` 浅拷贝（注意：布尔型请用 `vars.skipPreview === "true"` 判断！）。
- **自动同步 CookieJar**：若同时声明了 `webAuth.cookieDomains`，保存 `userVariables` 时宿主会自动将 `webAuth.targetCookieVariable`（或键名 `cookie`/`Cookie`）及命中 `captureCookies`/`requiredCookies` 的字段写入加密 `CookieJar` 并调用 `getAuthStatus()`。

### 4.2 形态二：`webAuth`（隔离 WebView Cookie 提取）

| 字段 | 类型 | 必填 | 说明 |
| :--- | :--- | :---: | :--- |
| `loginUrl` | `string` | **是** | 隔离 WebView 初始打开的 `http(s)://` 登录页 URL |
| `userAgent` | `string` | 否 | 覆盖默认 WebView User-Agent |
| `cookieDomains` | `string[]` | 否 | 额外扫描提取 Cookie 的域名列表。**强烈建议仅填单一公共父根域**（如 `["example.com"]`），避免子域重复 Cookie |
| `requiredCookies` | `string[]` | 否 | 全部非空时自动判定登录完成并触发提取（留空则检查 `captureCookies` 任一非空，再留空则任一 Cookie 非空） |
| `captureCookies` | `string[]` | 否 | 允许提取的 Cookie 白名单（始终自动包含 `requiredCookies`）；留空表示全量提取 |
| `targetCookieVariable` | `string` | 否 | 同时将提取到的 `k1=v1; k2=v2` 合并串同步写入该 `userVariables` 键 |
| `hint` | `string` | 否 | 顶部操作提示或 i18n 键 |

> 每次开关网页登录面板时，宿主都会彻底清空系统 WebView `CookieManager` 与 `WebStorage` 并阻断非 `http(s)://` 外部拉起，确保多插件零交叉污染。

### 4.3 形态三：`qrAuth`（原生本地二维码与五态轮询）

- **配置位置**：模块化 `.zip` 包在 `plugin.json` 声明 `{ "qrAuth": { "pollIntervalMs": 2000, "hint": "auth.qr.hint" } }`，并在入口 JS 导出 `qrAuth: { createQr, pollQr }`；单文件 `.js` 将配置与函数写在同一 `qrAuth` 对象中。
- **`pollIntervalMs`**：契约下限 `500 ms`（UI 实际生效下限 `1000 ms`，默认 `2000 ms`）。
- **端侧绘制与容错**：`qrUrl` 由纯本地 ISO/IEC 18004 编码器绘制（**最大 520 字节 UTF-8**，规范 4 模块静区），自带「保存二维码」至相册功能；App 切后台自动暂停轮询，回前台立即补查，瞬态断网最多连续容错 5 次。

#### `createQr()` 返回 `QrSession`
```json
{
  "key": "qr_session_key_123",
  "qrUrl": "https://auth.example.com/qr?key=qr_session_key_123",
  "expiresInSec": 180
}
```
- `key`、`qrUrl` 均必填且非空；提供 `expiresInSec` 时 UI 自动显示倒计时进度环。

#### `pollQr(key)` 返回 `QrPollResult`（五态流转）

| `status` 枚举 | 说明与宿主动作 |
| :--- | :--- |
| `"WAITING"` | 等待扫码，继续按 `pollIntervalMs` 轮询 |
| `"SCANNED"` | 已扫码待确认；可选附带 `account: { nickname, avatarUrl }`（或顶层 `nickname`/`avatarUrl`）实时展示扫码者信息，继续轮询 |
| `"EXPIRED"` | 二维码过期，停止轮询并展示「刷新二维码」按钮 |
| `"AUTHORIZED"` | 授权成功！宿主**先清空旧插件 Cookie 再导入新凭据**（支持 `cookies: Record<string, string>`、`cookieHeader: "k1=v1; k2=v2"`、`cookieDomains: ["example.com"]`、`userVariables: Record<string, string>`、`account: { id?, nickname?, avatarUrl?, vipLabel? }`），失效流缓存并自动刷新主页/资料库。<br/>**严格防假阳性校验**：仅当返回了 `account`、`getAuthStatus()` 返回 `loggedIn: true`，或写入的 Cookie 满足 `webAuth.requiredCookies` 时才认定成功，否则转为 `ERROR` |
| `"ERROR"` | 停止轮询并展示 `message` 与「刷新二维码」按钮 |

> [!CAUTION]
> **扫码匿名防风控铁律（必做）**
> 1. `createQr()` 与 `pollQr(key)` 的所有 HTTP 请求**必须设置 `withCredentials: false`、`saveResponseCookies: false` 与 `headers: { Cookie: "" }`**（`fetch` 则设 `credentials: "omit"`），杜绝历史失效 Cookie 触发风控或污染新会话。
> 2. 解析 `resp.headers["set-cookie"]` 数组时，若上游先后下发多条同名 Cookie（先清空再写新值），应忽略空值及 `Max-Age=0` 的清理项，取**最后一条非空有效值**。
> 3. `cookieDomains` 始终仅声明单一父根域（如 `["example.com"]`），不要同时罗列多个子域。

### 4.4 状态校验 `getAuthStatus()` 与退出 `logout()`

- **`getAuthStatus()`**：返回 `{ loggedIn: boolean, account?: { id?, nickname?, avatarUrl?, vipLabel? }, message? }`（兼容 `account.name`、`account.avatar`）。未实现或抛错时，宿主依据本地 `CookieJar` 与 `userVariables` 自动推断。
- **`logout()`**：可选异步清理钩子；无论是否导出或执行是否报错，宿主都会强制彻底清空该插件的加密 CookieJar、`userVariables`、账号快照与流缓存。

---

## 5. 高音质流解析增强器规范（LX Music v2.0+ `globalThis.lx`）

WeiloX 支持将 LX Music v2.0+ 脚本（单文件 `.js` 或 `plugin.json` 中 `"kind": "lx_enhancer"` 的 `.zip` 包）作为**高音质流解析增强器**挂载到任意主音源上。

### 5.1 识别规则与头部元数据

- **单文件识别**：未导出非空 `module.exports.platform`，且初始化阶段调用了 `lx.send(lx.EVENT_NAMES.inited, ...)` 或注册了 `lx.on(lx.EVENT_NAMES.request, ...)`。宿主从脚本前 `4096` 字符的 JSDoc 注释解析元数据：
  ```js
  /**
   * @name Example High-Res Resolver
   * @description 示例高音质流解析增强器
   * @version 1.0.0
   * @author Community Author
   * @homepage https://resolver.example.com/enhancer.js
   * @minHostVersion 2.0.35
   */
  ```
- **模块化 `.zip` 增强器**：在 `plugin.json` 中设置 `"kind": "lx_enhancer"`，即可享受自定义 `icon.png`、`networkPolicy`、`requestHeaders`、多文件 `require('./...')` 与 `locales/*.json`。

### 5.2 支持的 `globalThis.lx` API 一览

| API | 精确契约 |
| :--- | :--- |
| `lx.EVENT_NAMES` | `{ request: 'request', inited: 'inited', updateAlert: 'updateAlert' }` |
| `lx.version` / `lx.env` | `'2.0.0'` / `'mobile'` |
| `lx.currentScriptInfo` | `{ name, description, version, author, homepage, rawScript }` |
| `lx.on('request', handler)` | 注册异步处理函数：`async ({ source, action, info }) => result` |
| `lx.send('inited', payload)` | 上报能力与策略：`{ openDevTools?, minHostVersion?, audioByteCachePolicy?: 'allow'\|'no-store', networkPolicy?, requestHeaders?, sources: { [sourceKey]: { name, type: 'music', actions: ['musicUrl', 'lyric'?], qualitys: ['128k', '320k', 'flac', 'flac24bit'] } } }` |
| `lx.request(url, options, callback)` | 走宿主代理发起 HTTP 请求；`options` 支持 `method`、`headers`、`form`（表单编码对象）、`body`（string/object/TypedArray）、`timeout`、`follow_max: 0`、`withCredentials`、`saveResponseCookies`；回调 `(err, resp, body)` 中 `resp = { statusCode, statusMessage, headers, body, raw }`（`headers['set-cookie']` 为数组）；返回取消函数 `cancel()` |
| `lx.utils.buffer` | `from(input, enc?)`、`bufToString(buf, enc?)` |
| `lx.utils.crypto` | `aesEncrypt(buf, mode, key, iv?)`（默认 `aes-128-cbc`/PKCS7）、`rsaEncrypt(buf, pemKey)`（支持 X.509 与 PKCS#1 PEM 公钥，无填充大数模幂）、`randomBytes(size)`、`md5(strOrBuf)`（返回小写 hex） |
| `lx.utils.zlib` | `inflate(buf)` / `deflate(buf)`（均返回 `Promise<Buffer>`；`inflate` 自动识别 zlib / raw deflate / gzip，解压上限 **8 MiB**） |

### 5.3 挂载机制、入参载荷与无感回退

1. **源键匹配**：优先取主音源曲目 `sourcePayloadJson` 中的 `lxSource` 或 `source`（小写匹配 `sources` 键）；未命中时回退至增强器首个非 `"local"` 源键。
2. **音质自动回落**：若请求的 `type`（`128k`/`320k`/`flac`/`flac24bit`）不在目标源键的 `qualitys` 中，宿主沿 `flac24bit → flac → 320k → 128k` 自动降档。
3. **`action: "musicUrl"` 载荷与返回**：
   - `info.type`：请求的 LX 音质键；
   - `info.musicInfo`：`{ id, songmid, hash, strMediaMid, name, singer, albumName, albumId, interval /* "mm:ss" */, source, meta: { songId, albumName, picUrl?, rawPayload? } }`；
   - 返回纯 URL 字符串，或 `{ url, headers?, type?, quality?, expiresInSec?, isPreview?, cacheControl?, audioByteCachePolicy?, mimeType?, bitrateBps?, sampleRateHz?, bitDepth? }`。
4. **`action: "lyric"`（可选回退）**：主音源未导出 `getLyric` 或返回空时调用，返回 `{ lines?, lyric | rawLrc, tlyric | translation, lxlyric | rawYrc }`。
5. **无感降级**：增强器抛错、返回空、被停用或卸载时，自动回退至主音源自身的 `getMediaSource`，不中断播放。

---

## 6. 并发控制与防风控最佳实践（`requestPolicy`、单飞去重与 429 退避）

### 6.1 宿主默认内置的三重防护（零配置自动生效）

1. **按插件独立并发信号量（默认 `3` 并发）**：同一插件的并发出站 HTTP 请求超过上限自动排队，避免主页多货架或详情瞬间打爆上游。
2. **宿主级单飞去重（Single-Flight）**：对同一 `(pluginId, songId, qualityTier)` 的并发取流与同一 `(pluginId, songId)` 的并发取歌词自动合并复用在途任务，切歌连点或预加载重叠只发一次请求。
3. **HTTP `429` `Retry-After` 自动冷却**：默认启用 `respectRetryAfter: true`，自动解析 `Retry-After`（秒数或 HTTP-date，安全钳位上限 **`10,000 ms`**），让该插件后续请求先等待冷却窗口结束再发出。

### 6.2 可选 `requestPolicy` 声明与宿主钳位范围

```json
{
  "requestPolicy": {
    "maxConcurrentRequests": 3,
    "minRequestIntervalMs": 120,
    "respectRetryAfter": true,
    "allowPreload": false,
    "allowDownload": true
  }
}
```

| 字段 | 类型 | 默认值 | 宿主钳位 / 行为 |
| :--- | :--- | :--- | :--- |
| `maxConcurrentRequests` | `integer` | `3` | 钳位至 **`1..8`** |
| `minRequestIntervalMs` | `integer` | `0` | 钳位至 **`0..5000` ms**（同插件相邻出站请求的最小间隔） |
| `respectRetryAfter` | `boolean` | `true` | 为 `true` 时遵循 HTTP `429` `Retry-After` 冷却（上限 `10,000 ms`） |
| `allowPreload` | `boolean \| null` | `null`（默认允许） | 设为 `false` 时关闭下一曲前 15 秒流预热 |
| `allowDownload` | `boolean \| null` | `null`（默认允许） | 设为 `false` 时禁止该音源离线下载 |

### 6.3 防风控编写原则

- **列表阶段禁止风暴展开**：绝不在 `search`、`getMusicSheetInfo` 或 `getAlbumInfo` 内用 `Promise.all` 逐首调用 `getMediaSource`；流与歌词一律留到播放时由宿主惰性触发。
- **敏感接口保守节流**：对突发流量敏感的上游建议设置 `maxConcurrentRequests: 2`、`minRequestIntervalMs: 150`~`300`、`allowPreload: false`。
- **准确返回 `expiresInSec`**：贴合真实签名有效期，避免拖动进度或重播时频繁重解析。

---

## 7. 沙箱内置依赖垫片（Shims）与全局对象完整规范

`require()` 会自动剥离 `node:` 前缀，先查内置模块，再在模块化 `.zip` 包内按相对路径 `./` / `../` 解析本地模块。

### 7.1 内置 CommonJS 模块完整 API（`require(...)`）

#### 1) `axios`
- **入口方法**：`axios(urlOrConfig, config?)`、`axios.request(cfg)`、`axios.get/delete/head/options(url, cfg?)`、`axios.post/put/patch(url, data?, cfg?)`、`axios.create(defaults?)`、`axios.defaults.headers`、`axios.isAxiosError(err)`。
- **支持的配置字段 (`config`)**：
  - `url`、`baseURL`、`method`（默认 `'GET'`）、`headers`（键大小写不敏感去重）
  - `params`（普通对象经 `qs.stringify` 编码，或 `URLSearchParams`）
  - `data`：`string`、`URLSearchParams`（自动设 `application/x-www-form-urlencoded`）、`Uint8Array` / `ArrayBuffer` / `ArrayBufferView`（二进制 Base64 传输）、普通对象（当 `Content-Type` 含 `application/x-www-form-urlencoded` 时用 `qs.stringify`，否则 `JSON.stringify` 并自动设 `application/json`）
  - `responseType`：`'json'`（默认，解析失败自动回退为原始字符串）、`'text'`、`'arraybuffer'`
  - `timeout`（默认 `10000` ms，宿主钳位 `500..15000`）
  - `maxRedirects`（设为 `0` 时不跟随重定向；默认跟随并逐跳校验 `networkPolicy`）
  - `validateStatus`（函数 `(status) => boolean`，默认 `s >= 200 && s < 300`）
  - `signal`（`AbortSignal`，触发后立即取消宿主在途 HTTP 请求并抛出 `code: 'ERR_CANCELED'`）
  - `withCredentials`（设为 `false` 时禁用 CookieJar 注入且默认 `saveResponseCookies = false`）
  - `saveResponseCookies`（显式布尔控制是否将响应 `Set-Cookie` 写入 CookieJar）
  - 特殊头 `headers["X-WeiloX-Replace-Cookie"] = "true"`：仅发送显式 `Cookie` 头不合并旧 Cookie（发出前由宿主自动剥离该头）
- **响应对象字段 (`response`)**：
  - `data`（解析后的 JSON / 字符串 / `ArrayBuffer`）、`status`、`statusText`、`headers`（小写键，其中 **`headers['set-cookie']` 为 `string[]` 数组**）、`config`、`request: { responseURL, res: { responseUrl } }`。
  - 状态码未通过 `validateStatus` 时抛出带 `err.isAxiosError = true` 与 `err.response` 的 `Error`。

#### 2) `crypto-js` 及 19 个精确子路径（底层为宿主 Java JCA 原生实现）
- **主入口 `require('crypto-js')` 支持**：
  - **摘要**：`MD5`、`SHA1`、`SHA256`、`SHA384`、`SHA512`（均返回 `WordArray`，调用 `.toString()` 默认小写 hex，或 `.toString(CryptoJS.enc.Base64)`）
  - **HMAC**：`HmacMD5`、`HmacSHA1`、`HmacSHA256`、`HmacSHA384`、`HmacSHA512`
  - **KDF**：`PBKDF2(password, salt, { keySize /* 32-bit 字数，默认 4 */, iterations /* 上限 500,000 */, hasher /* CryptoJS.algo.SHA1|SHA256|SHA512 */ })`
  - **AES 加解密**：`AES.encrypt(message, key, cfg)` / `AES.decrypt(cipherInput, key, cfg)`
    - 模式 `CryptoJS.mode`：**`CBC`**（默认）、**`ECB`**、**`CTR`**、**`CFB`**、**`OFB`**、**`GCM`**
    - 填充 `CryptoJS.pad`：**`Pkcs7`**（默认）、**`NoPadding`**、**`ZeroPadding`**、**`Iso10126`**、**`Iso97971`**
    - 密钥规则：传入 `WordArray` 时直接作为原始 AES 密钥并配合 `cfg.iv`（`WordArray`）；传入**字符串**时按 OpenSSL EVP KDF（MD5 + 8 字节随机盐）派生 32 字节密钥与 16 字节 IV，输出自动带 `Salted__` 头
  - **编码器 `CryptoJS.enc`**：`Utf8`、`Hex`、`Base64`、`Base64url`、`Latin1`（均含 `parse(str)` / `stringify(wordArray)`）
  - **格式化器 `CryptoJS.format`**：`OpenSSL`、`Hex`
  - **底层类 `CryptoJS.lib`**：`WordArray`（`create`、`random(nBytes)`、`concat`、`clamp`、`clone`、`toString(enc?)`）、`CipherParams`
  - **算法常量 `CryptoJS.algo`**：`MD5`、`SHA1`、`SHA256`、`SHA512`
- **支持的 19 个精确子路径**：
  `crypto-js/md5`, `crypto-js/sha1`, `crypto-js/sha256`, `crypto-js/sha512`, `crypto-js/hmac-md5`, `crypto-js/hmac-sha1`, `crypto-js/hmac-sha256`, `crypto-js/hmac-sha512`, `crypto-js/aes`, `crypto-js/enc-utf8`, `crypto-js/enc-hex`, `crypto-js/enc-base64`, `crypto-js/enc-latin1`, `crypto-js/mode-cbc`, `crypto-js/mode-ecb`, `crypto-js/mode-ctr`, `crypto-js/pad-pkcs7`, `crypto-js/pad-nopadding`, `crypto-js/pad-zeropadding`。

#### 3) `cheerio`（底层为宿主 Jsoup 原生 DOM 解析）
- `const $ = cheerio.load(html)`（单次沙箱调用最多同时保留 **32 份**文档）。
- 顶层方法：`$(selector, context?)`、`$.html(target?)`、`$.text(target?)`、`$.root()`。
- 选集方法：`find`、`children`、`parent`、`closest`、`next`、`prev`、`filter`、`not`、`eq`、`first`、`last`、`slice`、`text`、`html`、`attr(name?)`、`data(name)`、`val`、`hasClass`、`is`、`each((i, el) => ...)`、`map((i, el) => ...).get()/.toArray()`、`toArray()`、`get(idx?)`、`length` 及 `sel[i]` 索引访问。

#### 4) 其他内置工具模块

| 模块名 | 支持方法 |
| :--- | :--- |
| `qs` / `querystring` | `stringify(obj, { encode, delimiter, arrayFormat: 'indices'\|'brackets'\|'repeat'\|'comma', skipNulls, addQueryPrefix, allowDots })`、`parse(str, { delimiter, ignoreQueryPrefix })` |
| `he` | `decode` / `unescape`（常见命名实体 + 十进制/十六进制数字引用）、`encode` / `escape` |
| `dayjs` | `dayjs(input?)`、`dayjs.unix(sec)`、`dayjs.extend`（空桩）；实例方法：`isValid`、`valueOf`、`unix`、`toDate`、`toISOString`、`year`/`month`/`date`/`day`/`hour`/`minute`/`second`/`millisecond`、`add`/`subtract`/`startOf`/`diff`、`isBefore`/`isAfter`/`isSame`、`format`（支持 `YYYY/YY/MMMM/MMM/MM/M/DD/D/dddd/ddd/dd/d/HH/H/hh/h/mm/m/ss/s/SSS/A/a/Z/ZZ` 与 `[转义字面量]`） |
| `big-integer` | 基于 QuickJS 原生 ES2020 `BigInt`：`bigInt(value, base?)`、`zero`/`one`/`minusOne`、`isInstance`；实例：`add`/`plus`、`subtract`/`minus`、`multiply`/`times`、`divide`/`over`、`mod`/`remainder`、`pow`、`modPow`、`abs`、`negate`、`shiftLeft`/`shiftRight`、`and`/`or`/`xor`/`not`、`compare`/`compareTo`/`equals`/`eq`/`notEquals`/`neq`/`greater`/`gt`/`greaterOrEquals`/`geq`/`lesser`/`lt`/`lesserOrEquals`/`leq`、`isZero`/`isNegative`/`isPositive`/`isEven`/`isOdd`、`toJSNumber`/`valueOf`/`toString(radix?)` |
| `buffer` | `{ Buffer }`（同全局 `Buffer`） |
| `url` | `{ URL, URLSearchParams }`（同全局 `URL` / `URLSearchParams`） |

### 7.2 全局对象（Globals）完整 API

| 全局对象 | 精确签名与约束 |
| :--- | :--- |
| `fetch(input, init?)` | 轻量 Web Fetch API，复用宿主代理、流控与 `networkPolicy`。<br/>`init` 支持：`method`、`headers`（`Headers` / 数组 / 对象）、`body`（`string` / `URLSearchParams` / `ArrayBuffer` / `TypedArray`）、`credentials`（`'omit'` 禁发禁存 Cookie \| `'include'` 允许发送并保存 \| `'same-origin'`）、`redirect`（`'follow'` \| `'manual'`）、`signal`（`AbortSignal`）、`timeout`（钳位 `500..15000` ms）。 |
| `Headers` | `append`、`set`、`get`、**`getSetCookie()`**（返回 `string[]`）、`has`、`delete`、`forEach`、`entries`、`keys`、`values`、`[Symbol.iterator]` |
| `Response` | 只读属性 `status`、`statusText`、`ok`、`url`、`redirected`、`type`、`headers`、`bodyUsed`；方法 `text()`、`json()`、`arrayBuffer()`、`bytes()`、`clone()` |
| `AbortController` / `AbortSignal` | `new AbortController()`、`controller.abort(reason?)`、`signal.aborted`/`reason`/`onabort`/`addEventListener`/`removeEventListener`/`throwIfAborted()`、`AbortSignal.abort(reason?)`、`AbortSignal.timeout(ms)` |
| `env` | `env.os`（`'android'`）、`env.language`（规范化语言标签如 `'zh-CN'`/`'zh-TW'`/`'en'`）、`env.getUserVariables()`（返回 `Record<string, string>` 浅拷贝）、`env.t(text, params?)`（查 `locales/*.json`/`i18n` 并插值 `{param}`）、**`env.storage`**：<br/>• `get(key)`：返回深拷贝 JSON 值，缺失返回 `null`<br/>• `set(key, jsonValue)`：仅接受 JSON 可序列化值，传 `undefined` 等价于 `remove(key)`<br/>• `remove(key)`：删除指定键<br/>• `keys()`：返回全部键名数组<br/>• 硬限额：最多 `128` 键、键名 `<= 256` 字符、单键值 `<= 64 KiB`、总计 `<= 256 KiB` |
| `Buffer` | 继承自 `Uint8Array`；静态：`isBuffer`、`from`（支持 `utf8`/`hex`/`base64`/`base64url`/`latin1`/`binary`/`ascii`/`ArrayBuffer`/`TypedArray`/`Array`）、`alloc`、`allocUnsafe`、`concat`、`byteLength`；实例：`toString(enc?, start?, end?)`、`slice`、`write`、`copy`、`equals`、`readUInt16BE/LE`、`readUInt32BE/LE`、`readInt32BE/LE`、`writeUInt32BE/LE` |
| `URL` / `URLSearchParams` | `URL(input, base?)` 含 `protocol`/`username`/`password`/`hostname`/`port`/`host`/`origin`/`pathname`/`search`/`searchParams`/`hash`/`href`/`toString`/`toJSON`；`URLSearchParams` 含 `append`/`delete`/`get`/`getAll`/`has`/`set`/`forEach`/`entries`/`keys`/`values`/`toString` |
| `TextEncoder` / `TextDecoder` | `TextEncoder`（UTF-8 `encode(str)`）；`TextDecoder(label?)`（支持 `utf-8`、`latin1`、`iso-8859-1`、`windows-1252`） |
| `atob` / `btoa` | 标准 Latin-1 Base64 编解码 |
| `setTimeout` / `clearTimeout` | 宿主异步延迟；单次延迟钳位 **`0 – 5,000 ms`**，单次调用最多 **`64`** 个并发定时器 |
| `process` | `process.env`（`{}`）、`process.version`（`'v18.0.0'`）、`process.platform`（`'android'`）、`process.nextTick(fn, ...args)` |
| `console` | `log` / `info` / `warn` / `error` / `debug`（最多保留最近 64 条、单条截断 512 字符） |
| `__filename` / `__dirname` | 模块化 `.zip` 包内当前模块的相对 POSIX 路径与所在目录（如 `"src/catalog.js"` 与 `"src"`） |
| `lx` | LX Music v2.0+ 增强器全局命名空间（见第 5 节） |

### 7.3 明确禁用 / 不可用的 Node 与浏览器 API

以下 API 在沙箱中**不存在**，调用或 `require()` 将直接抛错：
- **Node 系统与文件系统**：`fs`、`path`、`os`、`child_process`、`cluster`、`vm`、`worker_threads`、`stream`、`events`、`zlib`（zlib 请在 LX 增强器使用 `lx.utils.zlib`）
- **Node 底层网络与原生加密**：`net`、`tls`、`http`、`https`、`dns`、`dgram`、Node 原生 `crypto`（请改用 `require('crypto-js')` 或 `lx.utils.crypto`）
- **浏览器 API**：`XMLHttpRequest`、`WebSocket`、`ReadableStream`、`window`、`document`、`localStorage`、`sessionStorage`、`navigator`、`crypto.subtle`
- **常驻轮询定时器**：`setInterval` / `clearInterval`

---

## 8. 完整可直接复制的可运行模板（全净室 `*.example.com`）

以下三套模板均严格使用虚构域名 `https://*.example.com` 且通过 `node --check` 语法校验，可直接作为脚手架修改对接目标服务。

### 8.1 完整模块化 `.zip` 插件包工程模板（推荐，全部文件内联）

> 目录结构：`plugin.json`、`icon.png`（可选 128×128 PNG `<= 128 KiB`）、`locales/zh-CN.json`、`locales/en.json`、`src/index.js`、`src/http.js`、`src/auth.js`、`src/catalog.js`、`src/library.js`、`src/playback.js`、`src/lyrics.js`。

#### 文件 1：`plugin.json`
```json
{
  "$schema": "../plugin.manifest.schema.json",
  "schemaVersion": 1,
  "name": "Example Music",
  "version": "1.0.0",
  "author": "Community Developer",
  "description": "plugin.desc",
  "kind": "primary",
  "main": "src/index.js",
  "icon": "icon.png",
  "minHostVersion": "2.0.35",
  "srcUrl": "https://api.example.com/plugins/example-music.zip",
  "cacheControl": "no-store",
  "audioByteCachePolicy": "allow",
  "supportedSearchType": ["music", "album", "artist", "sheet"],
  "primaryKey": ["id"],
  "networkPolicy": {
    "allowedHosts": [
      "example.com",
      "api.example.com",
      "cdn.example.com",
      "img.example.com",
      "auth.example.com",
      "docs.example.com"
    ],
    "allowPrivateNetwork": false
  },
  "requestPolicy": {
    "maxConcurrentRequests": 3,
    "minRequestIntervalMs": 120,
    "respectRetryAfter": true,
    "allowPreload": true,
    "allowDownload": true
  },
  "requestHeaders": [
    {
      "hosts": ["img.example.com"],
      "kinds": ["image"],
      "headers": {
        "Referer": "https://api.example.com/",
        "X-Region": "{var:region}"
      }
    },
    {
      "hosts": ["cdn.example.com"],
      "kinds": ["audio"],
      "headers": {
        "Referer": "https://api.example.com/",
        "Authorization": "Bearer {var:apiToken}"
      }
    }
  ],
  "userVariables": [
    {
      "key": "apiToken",
      "name": "var.token.name",
      "hint": "var.token.hint",
      "type": "password",
      "secret": true,
      "helpUrl": "https://docs.example.com/tokens"
    },
    {
      "key": "region",
      "name": "var.region.name",
      "type": "select",
      "options": [
        { "value": "global", "label": "var.region.global" },
        { "value": "east", "label": "var.region.east" }
      ]
    },
    {
      "key": "skipPreview",
      "name": "var.skipPreview.name",
      "type": "boolean"
    },
    {
      "key": "cookie",
      "name": "var.cookie.name",
      "hint": "var.cookie.hint",
      "type": "password",
      "secret": true
    }
  ],
  "webAuth": {
    "loginUrl": "https://auth.example.com/login",
    "cookieDomains": ["example.com"],
    "requiredCookies": ["example_sid"],
    "captureCookies": ["example_sid", "example_uid"],
    "targetCookieVariable": "cookie",
    "hint": "auth.web.hint"
  },
  "qrAuth": {
    "pollIntervalMs": 2000,
    "hint": "auth.qr.hint"
  }
}
```

#### 文件 2：`locales/zh-CN.json`
```json
{
  "plugin.desc": "符合 WeiloX v2.0.35 规范的模块化示例音源插件包",
  "var.token.name": "API 令牌",
  "var.token.hint": "选填，在示例服务设置页生成访问令牌",
  "var.region.name": "线路区域",
  "var.region.global": "全球默认",
  "var.region.east": "东亚节点",
  "var.skipPreview.name": "跳过试听片段",
  "var.cookie.name": "手动 Cookie",
  "var.cookie.hint": "网页登录或扫码登录后自动同步，亦可手动粘贴",
  "auth.web.hint": "请在下方完成示例账号登录，完成后将自动提取登录态。",
  "auth.qr.hint": "请使用示例客户端扫描二维码（可保存至相册后扫码）",
  "err.authExpired": "登录已过期，请重新登录",
  "err.authRequired": "请先登录示例账号",
  "err.rateLimited": "请求过于频繁，请稍后重试"
}
```

#### 文件 3：`locales/en.json`
```json
{
  "plugin.desc": "Modular Example Music plugin package for WeiloX v2.0.35",
  "var.token.name": "API Token",
  "var.token.hint": "Optional access token generated from Example Music settings",
  "var.region.name": "Region",
  "var.region.global": "Global",
  "var.region.east": "East Node",
  "var.skipPreview.name": "Skip preview clips",
  "var.cookie.name": "Manual Cookie",
  "var.cookie.hint": "Automatically synced after WebView/QR sign-in, or paste manually",
  "auth.web.hint": "Sign in to Example Music below; session cookies are captured automatically.",
  "auth.qr.hint": "Scan with the Example Music app (you can save the QR image to Photos).",
  "err.authExpired": "Session expired, please sign in again",
  "err.authRequired": "Please sign in to Example Music first",
  "err.rateLimited": "Rate limited, please retry shortly"
}
```

#### 文件 4：`src/http.js`
```js
"use strict";

const axios = require("axios");

const API_BASE = "https://api.example.com/v1";

function createPluginError(code, message) {
  const err = new Error(message || code);
  err.code = code;
  return err;
}

function createClient(anonymous) {
  const vars = anonymous ? {} : env.getUserVariables();
  const headers = {
    "User-Agent": "ExampleMusicPlugin/1.0",
    Referer: "https://api.example.com/"
  };
  if (anonymous) {
    headers.Cookie = "";
  } else if (vars.apiToken) {
    headers.Authorization = "Bearer " + vars.apiToken;
  }
  return axios.create({
    baseURL: API_BASE,
    timeout: 8000,
    headers: headers,
    withCredentials: !anonymous,
    saveResponseCookies: !anonymous
  });
}

function assertAuthedResponse(resp) {
  if (resp.status === 401 || (resp.data && resp.data.code === 401)) {
    throw createPluginError("AUTH_EXPIRED", env.t("err.authExpired"));
  }
  if (resp.status === 403 || (resp.data && resp.data.code === 403)) {
    throw createPluginError("AUTH_REQUIRED", env.t("err.authRequired"));
  }
  if (resp.status === 429) {
    throw createPluginError("RATE_LIMITED", env.t("err.rateLimited"));
  }
  return resp.data || {};
}

function parseSetCookieMap(setCookieHeaders) {
  const list = Array.isArray(setCookieHeaders) ? setCookieHeaders : [];
  const out = {};
  for (let i = 0; i < list.length; i++) {
    const raw = String(list[i] || "");
    const parts = raw.split(";").map(function (s) { return s.trim(); });
    if (!parts[0]) continue;
    const eq = parts[0].indexOf("=");
    if (eq <= 0) continue;
    const k = parts[0].slice(0, eq).trim();
    const v = parts[0].slice(eq + 1).trim();
    const isCleared = !v || parts.some(function (p) { return /^max-age\s*=\s*0$/i.test(p); });
    if (!isCleared) out[k] = v;
  }
  return out;
}

function mapTrack(raw) {
  const artists = Array.isArray(raw.artists)
    ? raw.artists.map(function (a) { return { id: String(a.id), name: a.name || "" }; })
    : (raw.artistId ? [{ id: String(raw.artistId), name: raw.artistName || "Unknown Artist" }] : []);
  return {
    id: String(raw.id),
    title: raw.title || "Untitled",
    artist: raw.artistName || artists.map(function (a) { return a.name; }).join(" / ") || "Unknown Artist",
    artistId: raw.artistId ? String(raw.artistId) : (artists[0] ? artists[0].id : undefined),
    artists: artists,
    album: raw.albumTitle || "",
    albumId: raw.albumId ? String(raw.albumId) : undefined,
    artwork: raw.coverUrl || "",
    duration: Number(raw.durationSec || 0),
    trackNumber: raw.trackNumber ? Number(raw.trackNumber) : undefined,
    year: raw.year ? Number(raw.year) : undefined,
    qualities: Array.isArray(raw.qualities) ? raw.qualities : undefined,
    recommendReason: raw.recommendReason || undefined,
    mediaKey: raw.mediaKey || String(raw.id),
    lxSource: "example"
  };
}

function mapAlbum(raw) {
  return {
    id: String(raw.id),
    title: raw.title || "Untitled Album",
    artist: raw.artistName || "",
    artistId: raw.artistId ? String(raw.artistId) : undefined,
    artwork: raw.coverUrl || "",
    date: raw.releaseDate || "",
    worksNum: Number(raw.trackCount || 0)
  };
}

function mapArtist(raw) {
  return {
    id: String(raw.id),
    name: raw.name || "Unknown Artist",
    avatar: raw.avatarUrl || "",
    albumNum: Number(raw.albumCount || 0)
  };
}

function mapSheet(raw) {
  return {
    id: String(raw.id),
    title: raw.title || "Untitled Playlist",
    coverImg: raw.coverUrl || "",
    description: raw.description || raw.copywriter || "",
    artist: raw.creatorName || "",
    worksNum: Number(raw.trackCount || 0),
    isPrivate: Boolean(raw.isPrivate)
  };
}

module.exports = {
  createPluginError: createPluginError,
  createClient: createClient,
  assertAuthedResponse: assertAuthedResponse,
  parseSetCookieMap: parseSetCookieMap,
  mapTrack: mapTrack,
  mapAlbum: mapAlbum,
  mapArtist: mapArtist,
  mapSheet: mapSheet
};
```

#### 文件 5：`src/auth.js`
```js
"use strict";

const http = require("./http");

async function createQr() {
  const client = http.createClient(true);
  const { data } = await client.post("/auth/qr/create");
  return {
    key: String(data.key),
    qrUrl: String(data.qrUrl),
    expiresInSec: Number(data.expiresInSec || 180)
  };
}

async function pollQr(key) {
  const client = http.createClient(true);
  const resp = await client.get("/auth/qr/poll", { params: { key: key } });
  const data = resp.data || {};
  if (data.state === "authorized") {
    const parsedCookies = http.parseSetCookieMap(resp.headers["set-cookie"]);
    if (data.sessionId) parsedCookies.example_sid = String(data.sessionId);
    return {
      status: "AUTHORIZED",
      message: "Signed in",
      account: {
        id: String(data.user.id),
        nickname: data.user.nickname,
        avatarUrl: data.user.avatarUrl,
        vipLabel: data.user.tier || undefined
      },
      cookies: parsedCookies,
      cookieDomains: ["example.com"],
      userVariables: data.apiToken ? { apiToken: String(data.apiToken) } : undefined
    };
  }
  if (data.state === "scanned") {
    return {
      status: "SCANNED",
      message: "Confirm in app",
      account: data.user ? { nickname: data.user.nickname, avatarUrl: data.user.avatarUrl } : undefined
    };
  }
  if (data.state === "expired") return { status: "EXPIRED", message: "QR code expired" };
  if (data.state === "waiting") return { status: "WAITING" };
  return { status: "ERROR", message: data.message || "QR login failed" };
}

async function getAuthStatus() {
  const client = http.createClient(false);
  const { data } = await client.get("/auth/profile", {
    validateStatus: function (s) { return s < 500; }
  });
  if (!data || !data.authenticated) {
    return { loggedIn: false, message: "Not signed in" };
  }
  return {
    loggedIn: true,
    account: {
      id: String(data.user.id),
      nickname: data.user.nickname,
      avatarUrl: data.user.avatarUrl,
      vipLabel: data.user.tier || undefined
    }
  };
}

async function logout() {
  const client = http.createClient(false);
  await client.post("/auth/logout").catch(function () {});
}

module.exports = {
  createQr: createQr,
  pollQr: pollQr,
  getAuthStatus: getAuthStatus,
  logout: logout
};
```

#### 文件 6：`src/catalog.js`
```js
"use strict";

const http = require("./http");

async function search(query, page, type) {
  const safePage = Math.max(1, Number(page) || 1);
  const client = http.createClient(false);
  const { data } = await client.get("/search", { params: { q: query, page: safePage, type: type } });
  const list = Array.isArray(data.items) ? data.items : [];
  const mapped = list.map(function (item) {
    if (type === "album") return http.mapAlbum(item);
    if (type === "artist") return http.mapArtist(item);
    if (type === "sheet") return http.mapSheet(item);
    return http.mapTrack(item);
  });
  return { isEnd: !data.hasMore || mapped.length === 0, data: mapped };
}

async function getSearchSuggestions(query) {
  const client = http.createClient(false);
  const { data } = await client.get("/search/suggest", { params: { q: query } });
  return Array.isArray(data.suggestions) ? data.suggestions : [];
}

async function getRecommendSheetTags() {
  return {
    pinned: [
      { id: "featured", title: "Featured" },
      { id: "acoustic", title: "Acoustic" }
    ],
    data: [{ title: "Genre", data: [{ id: "pop", title: "Pop" }, { id: "jazz", title: "Jazz" }] }]
  };
}

async function getRecommendSheetsByTag(tag, page) {
  const safePage = Math.max(1, Number(page) || 1);
  const client = http.createClient(false);
  const { data } = await client.get("/playlists/recommend", {
    params: { tag: (tag && tag.id) || "featured", page: safePage }
  });
  const mapped = (data.items || []).map(http.mapSheet);
  return { isEnd: !data.hasMore || mapped.length === 0, data: mapped };
}

async function getTopLists() {
  const client = http.createClient(false);
  const { data } = await client.get("/charts");
  return (data.groups || []).map(function (g) {
    return {
      title: g.title,
      data: (g.charts || []).map(http.mapSheet)
    };
  });
}

async function getMusicSheetInfo(sheetItem, page) {
  const safePage = Math.max(1, Number(page) || 1);
  const client = http.createClient(false);
  const { data } = await client.get("/playlists/" + encodeURIComponent(sheetItem.id), {
    params: { page: safePage }
  });
  const tracks = (data.tracks || []).map(http.mapTrack);
  return {
    isEnd: !data.hasMore || tracks.length === 0,
    sheetItem: {
      id: String(sheetItem.id),
      title: data.title || sheetItem.title,
      coverImg: data.coverUrl || sheetItem.coverImg,
      description: data.description || sheetItem.description,
      worksNum: Number(data.totalTracks) || sheetItem.worksNum || tracks.length
    },
    musicList: tracks
  };
}

async function getTopListDetail(topListItem, page) {
  return getMusicSheetInfo(topListItem, page);
}

async function getAlbumInfo(albumItem, page) {
  const safePage = Math.max(1, Number(page) || 1);
  const client = http.createClient(false);
  const { data } = await client.get("/albums/" + encodeURIComponent(albumItem.id), {
    params: { page: safePage }
  });
  const tracks = (data.tracks || []).map(http.mapTrack);
  return {
    isEnd: !data.hasMore || tracks.length === 0,
    albumItem: {
      id: String(albumItem.id),
      title: data.title || albumItem.title,
      artist: data.artistName || albumItem.artist,
      artwork: data.coverUrl || albumItem.artwork,
      date: data.releaseDate || albumItem.date,
      worksNum: Number(data.totalTracks) || albumItem.worksNum || tracks.length
    },
    musicList: tracks
  };
}

async function getArtistWorks(artistItem, page, type) {
  const safePage = Math.max(1, Number(page) || 1);
  const client = http.createClient(false);
  const { data } = await client.get("/artists/" + encodeURIComponent(artistItem.id) + "/works", {
    params: { page: safePage, type: type }
  });
  const list = (data.items || []).map(function (item) {
    return type === "album" ? http.mapAlbum(item) : http.mapTrack(item);
  });
  return { isEnd: !data.hasMore || list.length === 0, data: list };
}

module.exports = {
  search: search,
  getSearchSuggestions: getSearchSuggestions,
  getRecommendSheetTags: getRecommendSheetTags,
  getRecommendSheetsByTag: getRecommendSheetsByTag,
  getTopLists: getTopLists,
  getTopListDetail: getTopListDetail,
  getAlbumInfo: getAlbumInfo,
  getMusicSheetInfo: getMusicSheetInfo,
  getArtistWorks: getArtistWorks
};
```

#### 文件 7：`src/library.js`
```js
"use strict";

const http = require("./http");

async function authedGet(path, params) {
  const client = http.createClient(false);
  const resp = await client.get(path, {
    params: params,
    validateStatus: function (s) { return s < 500; }
  });
  return http.assertAuthedResponse(resp);
}

async function authedMutate(method, path, body) {
  const client = http.createClient(false);
  const resp = await client.request({
    method: method,
    url: path,
    data: body,
    validateStatus: function (s) { return s < 500; }
  });
  return http.assertAuthedResponse(resp);
}

async function getUserPlaylists(page) {
  const data = await authedGet("/me/playlists", { page: Math.max(1, Number(page) || 1) });
  return {
    isEnd: !data.hasMore,
    likedPlaylist: data.likedPlaylist ? http.mapSheet(data.likedPlaylist) : undefined,
    created: (data.created || []).map(http.mapSheet),
    subscribed: (data.subscribed || []).map(http.mapSheet)
  };
}

async function getUserLikedSongIds() {
  const data = await authedGet("/me/likes/ids");
  return { ids: (data.ids || []).map(String) };
}

async function getUserLikedSongs(page) {
  const data = await authedGet("/me/likes/songs", { page: Math.max(1, Number(page) || 1) });
  const items = (data.items || []).map(http.mapTrack);
  return { isEnd: !data.hasMore || items.length === 0, data: items };
}

async function getUserSavedAlbums(page) {
  const data = await authedGet("/me/albums", { page: Math.max(1, Number(page) || 1) });
  const items = (data.items || []).map(http.mapAlbum);
  return { isEnd: !data.hasMore || items.length === 0, data: items };
}

async function getUserFollowedArtists(page) {
  const data = await authedGet("/me/artists", { page: Math.max(1, Number(page) || 1) });
  const items = (data.items || []).map(http.mapArtist);
  return { isEnd: !data.hasMore || items.length === 0, data: items };
}

async function getUserRecentSongs(limit) {
  const data = await authedGet("/me/recent", { limit: limit || 50 });
  return { data: (data.items || []).map(http.mapTrack) };
}

async function getDailyRecommendSongs() {
  const data = await authedGet("/me/daily/songs");
  return {
    title: data.title || "每日推荐",
    subtitle: data.subtitle || "",
    dateLabel: data.dateLabel || undefined,
    data: (data.items || []).map(http.mapTrack)
  };
}

async function getDailyRecommendPlaylists() {
  const data = await authedGet("/me/daily/playlists");
  return { data: (data.items || []).map(http.mapSheet) };
}

async function getPersonalFm() {
  const data = await authedGet("/me/fm");
  return { data: (data.items || []).map(http.mapTrack) };
}

async function setSongLiked(musicItem, liked) {
  await authedMutate("POST", "/me/likes/songs", { id: String(musicItem.id), liked: Boolean(liked) });
  return { ok: true, liked: Boolean(liked) };
}

async function checkCollectionSaved(type, item) {
  const data = await authedGet("/me/saved/check", { type: type, id: String(item.id) });
  return { saved: Boolean(data.saved) };
}

async function setCollectionSaved(type, item, saved) {
  await authedMutate("POST", "/me/saved", { type: type, id: String(item.id), saved: Boolean(saved) });
  return { ok: true, saved: Boolean(saved) };
}

async function createPlaylist(options) {
  const data = await authedMutate("POST", "/me/playlists", {
    title: options.title,
    description: options.description || "",
    isPrivate: Boolean(options.isPrivate)
  });
  return http.mapSheet(data.playlist || data);
}

async function deletePlaylist(sheetItem) {
  await authedMutate("DELETE", "/me/playlists/" + encodeURIComponent(sheetItem.id));
  return { ok: true };
}

async function addSongsToPlaylist(sheetItem, musicItems) {
  await authedMutate("POST", "/me/playlists/" + encodeURIComponent(sheetItem.id) + "/tracks", {
    ids: (musicItems || []).map(function (m) { return String(m.id); })
  });
  return { ok: true };
}

async function removeSongsFromPlaylist(sheetItem, musicItems) {
  await authedMutate("DELETE", "/me/playlists/" + encodeURIComponent(sheetItem.id) + "/tracks", {
    ids: (musicItems || []).map(function (m) { return String(m.id); })
  });
  return { ok: true };
}

async function renamePlaylist(sheetItem, newTitle) {
  const data = await authedMutate("PATCH", "/me/playlists/" + encodeURIComponent(sheetItem.id), {
    title: newTitle
  });
  return { ok: true, playlist: http.mapSheet(data.playlist || Object.assign({}, sheetItem, { title: newTitle })) };
}

async function reorderPlaylistTracks(sheetItem, fromIndex, toIndex) {
  await authedMutate("POST", "/me/playlists/" + encodeURIComponent(sheetItem.id) + "/reorder", {
    fromIndex: fromIndex,
    toIndex: toIndex
  });
  return { ok: true };
}

module.exports = {
  getUserPlaylists: getUserPlaylists,
  getUserLikedSongIds: getUserLikedSongIds,
  getUserLikedSongs: getUserLikedSongs,
  getUserSavedAlbums: getUserSavedAlbums,
  getUserFollowedArtists: getUserFollowedArtists,
  getUserRecentSongs: getUserRecentSongs,
  getDailyRecommendSongs: getDailyRecommendSongs,
  getDailyRecommendPlaylists: getDailyRecommendPlaylists,
  getPersonalFm: getPersonalFm,
  setSongLiked: setSongLiked,
  checkCollectionSaved: checkCollectionSaved,
  setCollectionSaved: setCollectionSaved,
  createPlaylist: createPlaylist,
  deletePlaylist: deletePlaylist,
  addSongsToPlaylist: addSongsToPlaylist,
  removeSongsFromPlaylist: removeSongsFromPlaylist,
  renamePlaylist: renamePlaylist,
  reorderPlaylistTracks: reorderPlaylistTracks
};
```

#### 文件 8：`src/playback.js`
```js
"use strict";

const CryptoJS = require("crypto-js");
const http = require("./http");

async function getMediaSource(musicItem, quality, options) {
  const client = http.createClient(false);
  const requestedTier = (options && (options.qualityTier || options.maxTier)) || quality || "high";
  const ts = String(Math.floor(Date.now() / 1000));
  const key = musicItem.mediaKey || String(musicItem.id);
  const sig = CryptoJS.SHA256(key + ":" + requestedTier + ":" + ts).toString(CryptoJS.enc.Hex);
  const { data } = await client.get("/stream/" + encodeURIComponent(key), {
    params: { maxTier: requestedTier, ts: ts, sig: sig }
  });
  if (!data || !data.url) return null;
  const vars = env.getUserVariables();
  if (data.isPreview && vars.skipPreview === "true") {
    throw http.createPluginError("UNAVAILABLE", "Preview skipped by plugin settings");
  }
  return {
    url: data.url,
    headers: { Referer: "https://api.example.com/" },
    quality: data.actualQuality || requestedTier,
    isPreview: Boolean(data.isPreview),
    audioByteCachePolicy: data.isPreview ? "no-store" : "allow",
    expiresInSec: Number(data.ttlSec || 300),
    mimeType: data.mimeType || undefined,
    bitrateBps: Number(data.bitrateBps || 0) || undefined,
    sampleRateHz: Number(data.sampleRateHz || 0) || undefined,
    bitDepth: Number(data.bitDepth || 0) || undefined
  };
}

async function getAvailableQualities(musicItem) {
  if (musicItem && Array.isArray(musicItem.qualities) && musicItem.qualities.length > 0) {
    return musicItem.qualities;
  }
  return ["hires", "lossless", "high", "standard"];
}

module.exports = {
  getMediaSource: getMediaSource,
  getAvailableQualities: getAvailableQualities
};
```

#### 文件 9：`src/lyrics.js`
```js
"use strict";

const http = require("./http");

async function getLyric(musicItem) {
  const client = http.createClient(false);
  const { data } = await client.get("/lyrics/" + encodeURIComponent(musicItem.id));
  if (!data) return null;
  return {
    lines: Array.isArray(data.lines) ? data.lines : undefined,
    rawYrc: data.yrc || undefined,
    rawLrc: data.lrc || undefined,
    translation: data.translationLrc || undefined
  };
}

module.exports = {
  getLyric: getLyric
};
```

#### 文件 10：`src/index.js`
```js
"use strict";

const auth = require("./auth");
const catalog = require("./catalog");
const library = require("./library");
const playback = require("./playback");
const lyrics = require("./lyrics");

module.exports = {
  qrAuth: {
    createQr: auth.createQr,
    pollQr: auth.pollQr
  },
  getAuthStatus: auth.getAuthStatus,
  logout: auth.logout,

  search: catalog.search,
  getSearchSuggestions: catalog.getSearchSuggestions,
  getRecommendSheetTags: catalog.getRecommendSheetTags,
  getRecommendSheetsByTag: catalog.getRecommendSheetsByTag,
  getTopLists: catalog.getTopLists,
  getTopListDetail: catalog.getTopListDetail,
  getAlbumInfo: catalog.getAlbumInfo,
  getMusicSheetInfo: catalog.getMusicSheetInfo,
  getArtistWorks: catalog.getArtistWorks,

  getMediaSource: playback.getMediaSource,
  getAvailableQualities: playback.getAvailableQualities,
  getLyric: lyrics.getLyric,

  getUserPlaylists: library.getUserPlaylists,
  getUserLikedSongIds: library.getUserLikedSongIds,
  getUserLikedSongs: library.getUserLikedSongs,
  getUserSavedAlbums: library.getUserSavedAlbums,
  getUserFollowedArtists: library.getUserFollowedArtists,
  getUserRecentSongs: library.getUserRecentSongs,
  getDailyRecommendSongs: library.getDailyRecommendSongs,
  getDailyRecommendPlaylists: library.getDailyRecommendPlaylists,
  getPersonalFm: library.getPersonalFm,
  setSongLiked: library.setSongLiked,
  checkCollectionSaved: library.checkCollectionSaved,
  setCollectionSaved: library.setCollectionSaved,
  createPlaylist: library.createPlaylist,
  deletePlaylist: library.deletePlaylist,
  addSongsToPlaylist: library.addSongsToPlaylist,
  removeSongsFromPlaylist: library.removeSongsFromPlaylist,
  renamePlaylist: library.renamePlaylist,
  reorderPlaylistTracks: library.reorderPlaylistTracks
};
```

### 8.2 完整单文件 `.js` 一级音源模板（兼容 MusicFree + WeiloX）

适用于轻量场景或需要单文件直链分发时：

```js
"use strict";

const axios = require("axios");
const CryptoJS = require("crypto-js");

const API_BASE = "https://api.example.com/v1";

function createPluginError(code, message) {
  const err = new Error(message || code);
  err.code = code;
  return err;
}

function createClient(anonymous) {
  const vars = anonymous ? {} : env.getUserVariables();
  const headers = {
    "User-Agent": "ExampleMusicSingle/1.0",
    Referer: "https://api.example.com/"
  };
  if (anonymous) headers.Cookie = "";
  else if (vars.apiToken) headers.Authorization = "Bearer " + vars.apiToken;
  return axios.create({
    baseURL: API_BASE,
    timeout: 8000,
    headers: headers,
    withCredentials: !anonymous,
    saveResponseCookies: !anonymous
  });
}

function mapTrack(raw) {
  return {
    id: String(raw.id),
    title: raw.title || "Untitled",
    artist: raw.artistName || "Unknown Artist",
    artistId: raw.artistId ? String(raw.artistId) : undefined,
    album: raw.albumTitle || "",
    albumId: raw.albumId ? String(raw.albumId) : undefined,
    artwork: raw.coverUrl || "",
    duration: Number(raw.durationSec || 0),
    mediaKey: raw.mediaKey || String(raw.id),
    lxSource: "example"
  };
}

module.exports = {
  platform: "Example Music Lite",
  author: "Community Developer",
  version: "1.0.0",
  description: "Single-file clean-room Example Music plugin",
  srcUrl: "https://api.example.com/plugins/example-music-lite.js",
  minHostVersion: "2.0.35",
  cacheControl: "no-store",
  audioByteCachePolicy: "allow",
  supportedSearchType: ["music", "album", "artist", "sheet"],
  networkPolicy: {
    allowedHosts: ["api.example.com", "cdn.example.com", "img.example.com"],
    allowPrivateNetwork: false
  },
  requestHeaders: [
    { hosts: ["img.example.com"], kinds: ["image"], headers: { Referer: "https://api.example.com/" } },
    { hosts: ["cdn.example.com"], kinds: ["audio"], headers: { Referer: "https://api.example.com/" } }
  ],
  requestPolicy: { maxConcurrentRequests: 3, minRequestIntervalMs: 120, respectRetryAfter: true },
  userVariables: [
    { key: "apiToken", name: "API Token", type: "password", secret: true }
  ],

  async search(query, page, type) {
    const client = createClient(false);
    const { data } = await client.get("/search", { params: { q: query, page: Math.max(1, page || 1), type: type } });
    const list = (data.items || []).map(function (item) {
      if (type === "album") {
        return { id: String(item.id), title: item.title, artist: item.artistName || "", artwork: item.coverUrl || "" };
      }
      if (type === "artist") {
        return { id: String(item.id), name: item.name, avatar: item.avatarUrl || "", albumNum: Number(item.albumCount || 0) };
      }
      if (type === "sheet") {
        return { id: String(item.id), title: item.title, coverImg: item.coverUrl || "", worksNum: Number(item.trackCount || 0) };
      }
      return mapTrack(item);
    });
    return { isEnd: !data.hasMore || list.length === 0, data: list };
  },

  async getAlbumInfo(albumItem, page) {
    const client = createClient(false);
    const { data } = await client.get("/albums/" + encodeURIComponent(albumItem.id), { params: { page: page || 1 } });
    const tracks = (data.tracks || []).map(mapTrack);
    return { isEnd: !data.hasMore || tracks.length === 0, albumItem: albumItem, musicList: tracks };
  },

  async getMusicSheetInfo(sheetItem, page) {
    const client = createClient(false);
    const { data } = await client.get("/playlists/" + encodeURIComponent(sheetItem.id), { params: { page: page || 1 } });
    const tracks = (data.tracks || []).map(mapTrack);
    return { isEnd: !data.hasMore || tracks.length === 0, sheetItem: sheetItem, musicList: tracks };
  },

  async getArtistWorks(artistItem, page, type) {
    const client = createClient(false);
    const { data } = await client.get("/artists/" + encodeURIComponent(artistItem.id) + "/works", { params: { page: page || 1, type: type } });
    const list = (data.items || []).map(function (it) {
      return type === "album"
        ? { id: String(it.id), title: it.title, artist: artistItem.name, artwork: it.coverUrl || "" }
        : mapTrack(it);
    });
    return { isEnd: !data.hasMore || list.length === 0, data: list };
  },

  async getMediaSource(musicItem, quality, options) {
    const vars = env.getUserVariables();
    if (!vars.apiToken) throw createPluginError("SETUP_REQUIRED", "Please configure API Token");
    const tier = (options && (options.qualityTier || options.maxTier)) || quality || "high";
    const ts = String(Math.floor(Date.now() / 1000));
    const sig = CryptoJS.SHA256(musicItem.mediaKey + ":" + tier + ":" + ts).toString(CryptoJS.enc.Hex);
    const client = createClient(false);
    const { data } = await client.get("/stream/" + encodeURIComponent(musicItem.mediaKey), { params: { maxTier: tier, ts: ts, sig: sig } });
    if (!data || !data.url) return null;
    return {
      url: data.url,
      quality: data.actualQuality || tier,
      isPreview: Boolean(data.isPreview),
      audioByteCachePolicy: data.isPreview ? "no-store" : "allow",
      expiresInSec: Number(data.ttlSec || 300)
    };
  },

  async getLyric(musicItem) {
    const client = createClient(false);
    const { data } = await client.get("/lyrics/" + encodeURIComponent(musicItem.id));
    return data ? { lines: data.lines, rawYrc: data.yrc, rawLrc: data.lrc, translation: data.tlyric } : null;
  }
};
```

### 8.3 完整 LX Music v2.0+ 增强器模板

```js
/**
 * @name Example Stream Enhancer
 * @description 适用于示例音源的 LX Music v2.0+ 高音质流解析增强器
 * @version 1.0.0
 * @author Community Developer
 * @homepage https://resolver.example.com/enhancer.js
 * @minHostVersion 2.0.35
 */
"use strict";

const { EVENT_NAMES, on, send, request } = globalThis.lx;

function httpGetJson(url, headers) {
  return new Promise(function (resolve, reject) {
    request(url, { method: "GET", headers: headers, timeout: 8000 }, function (err, resp, body) {
      if (err) return reject(err);
      if (resp.statusCode < 200 || resp.statusCode >= 300) {
        return reject(new Error("HTTP " + resp.statusCode));
      }
      resolve(body);
    });
  });
}

on(EVENT_NAMES.request, async function ({ source, action, info }) {
  if (action !== "musicUrl") {
    throw new Error("Unsupported action: " + action);
  }
  const track = info && info.musicInfo;
  const targetId = (track && (track.songmid || track.id)) || "";
  const data = await httpGetJson(
    "https://resolver.example.com/resolve?source=" +
      encodeURIComponent(source) +
      "&id=" +
      encodeURIComponent(targetId) +
      "&quality=" +
      encodeURIComponent(info.type || "320k"),
    { "User-Agent": "ExampleEnhancer/1.0" }
  );
  if (!data || !data.url) {
    throw new Error("No stream URL available");
  }
  return {
    url: data.url,
    headers: data.headers || {},
    type: data.quality || info.type,
    isPreview: Boolean(data.isPreview),
    audioByteCachePolicy: data.isPreview ? "no-store" : "allow",
    expiresInSec: Number(data.ttlSec || 300)
  };
});

send(EVENT_NAMES.inited, {
  openDevTools: false,
  minHostVersion: "2.0.35",
  networkPolicy: {
    allowedHosts: ["resolver.example.com"],
    allowPrivateNetwork: false
  },
  sources: {
    example: {
      name: "Example Music",
      type: "music",
      actions: ["musicUrl"],
      qualitys: ["128k", "320k", "flac", "flac24bit"]
    }
  }
});
```

---

## 9. 导入、更新、本地校验工具链与常见故障排查

### 9.1 导入方式与更新机制

1. **导入入口**：在 WeiloX「音乐源管理」（顶部切源胶囊 → 管理音乐源）或首次启动引导页选择：
   - **导入本地插件（`.zip` / `.wlxplugin` / `.js`）**：通过系统文件选择器导入本地模块化插件包或单文件脚本。
   - **从 URL 导入（`.zip` / `.js`）**：输入 `http(s)://` 直链下载并自动按魔数识别包或脚本。
   - **确认式 Deep Link**：支持 `weilox://install-plugin?url=<https-url>`（仅接受 `https://`），固定弹出完整导入预览确认框（展示自定义图标、格式与文件数、版本、`minHostVersion`、`networkPolicy` 与免责声明），**绝不静默安装**。
2. **更新与原地保留凭据**：带 `srcUrl` 的插件每 24 小时节流执行条件探测（`ETag` / `Last-Modified`）；若新版新增网络域名或放宽 `allowPrivateNetwork`，宿主弹窗高亮提示增权差异并等待确认。所有原地更新（包括单文件 `.js` 升级至同名 `.zip` 包）均 **100% 保留加密 Cookie、`userVariables`、`env.storage` 与增强器绑定**。

### 9.2 语法预检与本地 QuickJS 沙箱校验 CLI

- **纯 Node 语法预检**（任何环境可用）：
  ```bash
  # 校验模块化目录全部 JS 与 JSON
  for f in my-plugin-pkg/src/*.js; do node --check "$f"; done
  node -e 'JSON.parse(require("fs").readFileSync("my-plugin-pkg/plugin.json","utf8"))'
  ```
- **WeiloX JVM QuickJS 沙箱一键校验（支持 `.js`、`.zip`/`.wlxplugin` 与未打包目录）**：
  ```bash
  ./gradlew :core:plugin-runtime:verifyPluginScript \
    -PpluginFile=docs/plugin-sdk/demo-plugin-pkg \
    -PhostVersion=2.0.35 \
    -Plang=zh-CN --no-daemon
  ```
- **一键校验并打包为干净的 `.zip`**：
  ```bash
  ./gradlew :core:plugin-runtime:packPluginZip \
    -PpluginDir=docs/plugin-sdk/demo-plugin-pkg \
    -PoutputZip=/tmp/demo-plugin.zip --no-daemon
  ```

### 9.3 常见故障排查清单

| 现象 / 错误码 | 常见原因 | 排查与修复方案 |
| :--- | :--- | :--- |
| `Invalid plugin.json` / `Zip` 被拒绝 | 缺少 `name`、`schemaVersion !== 1`、存在禁止后缀（`.svg`/`.sh`/`.wasm` 等）、图标 `> 128 KiB`、解压总计 `> 4 MiB`、文件数 `> 64` 或含 `..` 路径 | 核对 1.3 与 1.6 节硬限制；用 `unzip -l` 检查不包含 `__MACOSX` 之外的多余大文件或二进制文件；将 SVG 转为 PNG/WebP |
| `Cannot find module '...' required from '...'` | 相对路径拼错、漏写 `./`、企图 `require('lodash')` 等未打包 npm 模块 | 包内模块必须以 `./` 或 `../` 开头；非内置第三方纯 JS 库请先用 `esbuild` 打包进 `src/` |
| 导入新 `.zip` 后老用户登录态丢失 | 在 `plugin.json` 中新写了与原单文件推导 ID 不同的 `id`，或修改了 `name` | 省略 `plugin.json` 的 `id`，并让 `name` 与原单文件 `platform` 保持一字不差 |
| `WATCHDOG_SINGLE_CALL_TIMEOUT` | 单次同步 JS 计算超过 **3 秒** | 用 Jsoup 桥接的 `cheerio` 替代巨型正则，用 JCA 桥接的 `crypto-js` 替代纯 JS 重型加解密 |
| `WATCHDOG_TOTAL_TIMEOUT` | 整次调用（含多跳 HTTP）超过 **20 秒** | 对独立请求使用 `Promise.all` 并行，合理设置 `timeout` 或 `AbortSignal.timeout(ms)` |
| `JS_OUT_OF_MEMORY` / `JS_STACK_OVERFLOW` | 单次响应体或字符串接近 32 MiB 堆上限，或递归过深超过 1 MiB 栈 | 启用分页避免拉取巨型 JSON；用迭代替代深递归；单次 HTTP 响应需 `<= 8 MiB` |
| `UNSETTLED_PROMISE` | `new Promise` 分支遗漏 `resolve`/`reject` | 确保异常与超时路径均完整结算 |
| 请求被 `networkPolicy` / SSRF 拦截 | 目标主机（含 `301/302/307/308` 跳转落点）未列入 `allowedHosts`，或解析至私网地址 | 补全所有主域名与子域通配 `*.cdn.example.com`；仅局域网自建服务才声明 `allowPrivateNetwork: true` |
| `STORAGE_QUOTA_EXCEEDED` | `env.storage` 超出 128 键 / 单键 64 KiB / 总计 256 KiB | 仅存轻量状态（设备 ID、令牌、游标），不要存大列表 |
| 全局变量下一次调用变 `undefined` | 每次调用均在全新隔离 VM 执行 | 持久化状态改用 `env.storage`；曲目附加数据直接挂在实体对象上通过 `sourcePayloadJson` 透传 |
| 曲目时长显示异常（0 或放大 1000 倍） | 混淆秒与毫秒 | `duration` 统一传**秒**（`> 36000` 才按毫秒解析） |
| 信号路径切 `Hi-Res` 仍拿无损 | `getMediaSource` 只读第 2 参 `quality`（`"super"`） | 优先读取第 3 参 `(options && (options.qualityTier || options.maxTier)) || quality` |
| `qrAuth` 触发风控或授权报无效凭据 | 扫码请求携带旧 Cookie，`cookieDomains` 重复列子域，或未跳过空清理 `Set-Cookie` | 扫码请求必传 `withCredentials: false`、`saveResponseCookies: false`、`headers: { Cookie: "" }`；`cookieDomains` 只写单一父域 |
| 逐字歌词正常但译文未显示 | 译文 LRC 时间戳与主行偏差超过 `±600 ms` | 将译文对齐至 `±600 ms` 内，或直接在 `lines[].translation` 内联返回 |
| 歌手专辑或大歌单只显示第 1 页 | 提前返回 `isEnd: true`，或 `ArtistItem` 填错 `albumNum` | 准确按 1-based `page` 分页并返回 `isEnd: false`（末页或空页返回 `true`），且避免跨页重复 `id` |

---

## 10. AI / 开发者交付前自检清单（Pre-Flight Checklist）

在将编写好的插件（`.zip` 或 `.js`）交付给用户导入 WeiloX 之前，请逐项核验：

- [ ] **清单与打包结构（`.zip` 包）**：
  - `plugin.json` 为严格合法 JSON（无注释/尾逗号），含 `schemaVersion: 1`、非空 `name`、存在的 `main`（如 `"src/index.js"`）及推荐的 `minHostVersion: "2.0.35"`；
  - 若升级自存量单文件 `.js`，已**省略 `id`** 且 `name` 与原 `platform` 完全一致；
  - 若配置了 `icon`，确认为合法 PNG/WebP/JPEG 魔数且 `<= 128 KiB`（非 SVG）；
  - 压缩包解压后总大小 `<= 4 MiB`、单文件 `<= 1 MiB`、文件数 `<= 64`、无 `__MACOSX`/`.DS_Store`、无 `.so`/`.dex`/`.sh`/`.wasm`/`.svg`/`.html` 等禁止后缀。
- [ ] **沙箱与依赖合规**：
  - 所有 `.js` 文件通过 `node --check` 零语法错误；
  - 未使用任何第 7.3 节禁用 API（`fs`、`path`、`http`、`crypto`、`window`、`localStorage`、`setInterval` 等）；
  - 仅依赖内置垫片或相对 `require('./...')`（无未打包的第三方 `node_modules` 导入）；
  - 未依赖模块级全局变量跨调用保存状态（改用 `env.storage` 或实体 `sourcePayloadJson`）。
- [ ] **安全策略与 Cookie 卫生**：
  - `networkPolicy.allowedHosts` 完整覆盖所有 API、封面、音频 CDN 及重定向落点域名；公网服务保持 `allowPrivateNetwork: false`；
  - `requestHeaders` 无裸 `*`、无 `Host`/`Content-Length` 等禁用头；敏感头占位符走 `{var:*}` / `{storage:*}`；
  - `qrAuth.createQr` / `pollQr` 全部使用 `withCredentials: false` + `saveResponseCookies: false` + `headers: { Cookie: "" }`；`cookieDomains` 仅填单一父根域。
- [ ] **单位、分页与核心契约**：
  - `MusicItem.duration` 单位为**秒**；`LyricResult.lines` 中 `startMs`/`endMs` 单位为**毫秒**；
  - 所有分页接口（`search`、`getAlbumInfo`、`getMusicSheetInfo`、`getTopListDetail`、`getArtistWorks`、`getUser*`）均按 **1-based `page`** 工作，末页或空页返回 `isEnd: true`，绝不重复返回上一页；
  - `getMediaSource(musicItem, quality, options)` 优先读取 `(options && (options.qualityTier || options.maxTier)) || quality` 区分 `hires` 与 `lossless`；试听流务必标记 `isPreview: true`；
  - 未登录 / 过期 / 缺参数 / 限流分别抛出带 `err.code`（`"AUTH_REQUIRED"` / `"AUTH_EXPIRED"` / `"SETUP_REQUIRED"` / `"RATE_LIMITED"`）的 `Error`。
- [ ] **净室与真机/CLI 验证**：
  - 如有 WeiloX 仓库，已通过 `./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=<路径>` 无错误；
  - 确认未硬编码任何个人账号 Cookie、密码或私密 Token。
