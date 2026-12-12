# Agent2API-Android

把 [aimod-cc/Agent2API](https://github.com/aimod-cc/Agent2API) 的本地 AI 路由网关搬进 Android：**手机本身就是网关**，装一个 APK 即可，不需要 root、不需要 Termux、不需要另一台机器。

- 复用官方完整管理面板（应用内 WebView + 外部浏览器）
- 前台服务保活，息屏不断 SSE 流
- 可选局域网访问（同一 WiFi 的其他设备直接连）
- 可选公网访问（Cloudflare 快速隧道 / 命名隧道）
- 自动跟随上游发版

> 本项目是**非官方 Android 移植**，与上游作者无关。上游源码遵循 AGPL-3.0-only，本工程同协议。

---

## 为什么必须自己编二进制

官方发布的 `agent2api-server-linux-arm64.tar.gz` 里是 glibc 动态链接的 ELF：

```
NEEDED: libgcc_s.so.1, libm.so.6, libc.so.6
最高符号: GLIBC_2.35
解释器:   /lib/ld-linux-aarch64.so.1
```

Android 用的是 bionic（`/system/bin/linker64`），没有 `libm.so.6`、没有 glibc 符号版本，**直接放进手机会报 `not executable`**。所以本工程每次发版都从上游源码按 `aarch64-linux-android` 目标重新编译。

---

## 工作原理

```
┌──────────────────── APK ────────────────────┐
│  MainActivity（状态卡 / 设置 / 内嵌面板）      │
│      │                                       │
│  GatewayService（前台服务 + WakeLock）        │
│      │  exec                                 │
│      ▼                                       │
│  filesDir/bin/agent2api-server  (bionic ELF) │
│      │  监听 127.0.0.1:3065 或 0.0.0.0:3065  │
│      │  托管 filesDir/ui  (上游完整面板)       │
│      ▼                                       │
│  TunnelService（可选）→ cloudflared → 公网    │
└──────────────────────────────────────────────┘
```

- 网关二进制以 `libagent2api-server.so` 形态放 `jniLibs/arm64-v8a/`，安装时由系统解压到 `nativeLibraryDir`（0755，可执行），`ProcessBuilder` 直接拉起。Android 10+ 禁止从 `filesDir` 这类可写目录 exec（W^X，error=13），所以不能再从 assets 解压到 `filesDir/bin/` 里跑。
- 界面整份搬进 `filesDir/ui/`，通过 `AGENT2API_UI_DIR` 交给网关自己托管（headless 形态会注入 `web_shim`，桌面端与网页端行为一致）。
- 数据全部在 `filesDir/agent2api/`（SQLite 库、配置、日志），随 App 数据一起卸载。

---

## 构建

### 本地

```sh
# 0. 依赖：JDK 17、Android SDK（compileSdk 35）、Rust stable、Android NDK r26+
export ANDROID_NDK_HOME=$HOME/android-ndk

# 1. 拉上游源码（按 UPSTREAM_VERSION 的 tag）
./scripts/fetch-upstream.sh

# 2. 交叉编译网关
./scripts/build-native.sh

# 3. 下载 cloudflared（可选，不给就没有公网隧道）
./scripts/download-cloudflared.sh

# 4. 铺资源
./scripts/stage-assets.sh

# 5. 打包
./gradlew assembleDebug        # 调试包，applicationId 带 .debug 后缀，可与正式包共存
./gradlew assembleRelease      # 需要签名
```

签名走环境变量（不进仓库）：

```sh
export A2A_KEYSTORE=/path/to/release.jks
export A2A_KEYSTORE_PASSWORD=***
export A2A_KEY_ALIAS=agent2api
export A2A_KEY_PASSWORD=***
```

### CI（推荐）

`.github/workflows/build.yml` 每天 03:00 UTC 检查上游最新 release：

1. 有新版本 → 拉源码、编 bionic 二进制、打 APK、发 Release（tag 形如 `v3.6.8-android`）、把 `UPSTREAM_VERSION` 提交回仓库；
2. 无新版本 → 跳过；
3. 手动 `workflow_dispatch` 可指定 tag 强制重编。

需要的 Secrets：

| 名称 | 说明 |
|---|---|
| `A2A_KEYSTORE_BASE64` | 签名密钥的 base64（`base64 -w0 release.jks`） |
| `A2A_KEYSTORE_PASSWORD` | 密钥库口令 |
| `A2A_KEY_ALIAS` | 别名 |
| `A2A_KEY_PASSWORD` | 别名口令 |

不配签名也能出包，会退化成 debug 包。

---

## 使用

1. 装 APK，打开即启动网关。
2. 点「应用内打开」或「浏览器打开」进入管理面板，首次注册管理员账号。
3. 在面板里建一把「网关 Key」，之后 `/v1/*` 接口即可调用。

地址：

| 场景 | 地址 |
|---|---|
| 本机（完整网关面板） | `http://127.0.0.1:3065/` |
| 局域网（需开启） | `http://<手机IP>:3065` |
| 公网（需开启隧道） | 界面显示的公网地址 |

> 面板统一用根路径的完整版（桌面版全功能）；移动版 `/m` 是精简版，缺功能且登录后容易不跳转，不再用。

其他设备把 OpenAI 兼容客户端的 `base_url` 填成 `http://<手机IP>:3065/v1` 即可。

### 保活说明

- 前台通知常驻 + `PARTIAL_WAKE_LOCK`，仅网关运行期间持有，停止即释放。
- 「关闭电池优化」建议开，国产 ROM 还需要在系统设置里把本应用加入「自启动 / 后台白名单」。
- 「开机自启」默认关闭，需要才开。
- **用户主动停止后不会有任何后台动作**：没有 JobScheduler 定时拉起，没有轮询。

### 公网访问

- **临时地址**：勾选「临时公网地址」，几秒后得到 `https://xxxx.trycloudflare.com`，进程重启即换。
- **固定地址**：在 Cloudflare Zero Trust → Networks → Tunnels 建一条命名隧道，公网主机名指向 `http://localhost:3065`，把隧道 token 填进 App。
- ⚠️ 公网暴露的是**完整管理面板**。开之前务必先在面板里设好管理员账号与强密码；长期使用建议在 Cloudflare Access 上给隧道加一层身份验证。

---

## 目录结构

```
app/src/main/java/com/suda1088/agent2api/
├── MainActivity.java      状态卡、设置、内嵌 WebView 面板
├── GatewayService.java    前台服务：解压、拉起、保活、日志泵
├── TunnelService.java     cloudflared 隧道管理
├── NativeRuntime.java     进程启动、健康探测、界面解压
├── Config.java            SharedPreferences 配置
├── NetInfo.java           局域网地址探测
└── BootReceiver.java      开机自启（默认关）

scripts/
├── fetch-upstream.sh      拉上游源码（按 tag）
├── build-native.sh        交叉编译 agent2api-server
├── download-cloudflared.sh 下载 cloudflared
├── stage-assets.sh        二进制进 jniLibs、界面进 assets
└── sync-upstream.py       查询/写入上游最新版本
```

---

## 已知限制

- 只发 `arm64-v8a`。32 位 ARM 与 x86_64 需要另行交叉编译（脚本里的 `aarch64-linux-android24-clang` 换成对应三元组即可）。
- 桌面端「Agent 客户端接管」在手机上为空列表（手机上没有 Claude Code / Codex / VS Code 等客户端的配置），模型路由、账号池、网关 Key、请求报表、OpenAI / Anthropic / Images 接口照常工作。
- 面板里的「软件更新」入口已关闭（`AGENT2API_SELF_UPDATE=0`），更新统一走本项目的 Release，避免它去拉官方的 glibc 包导致服务起不来。

### 版本同步与更新提醒

- 自动匹配官方版：CI 每天 03:00 UTC 跑 `scripts/sync-upstream.py` 检查官方最新 release，有新版就自动编译发版（`UPSTREAM_VERSION` 跟着官方走），不用手动同步。
- 应用内每天最多查一次：打开应用时比对官方最新版与当前版本，官方更新且我们仓库已有对应构建时，弹更新提醒，可选「立即更新」（跳到本仓库最新 Release 下载页）、「取消」、「今日不再提醒」、「忽略该版本」。对应构建还没好时不打扰，等 CI 同步完第二天再提醒。
- WASM 插件在手机上不走原生 JIT：一律用 Pulley 解释执行（补丁 `upstream/patches/android-wasm-pulley.patch`，改上游 `plugin_host/wasm/compilation.rs` 的 `configure_compatible_target`），避免沙箱里可执行内存被拒导致整个网关进程崩溃、日志里还看不到；这些插件大多是等网络请求，慢的那点基本感觉不到。网关进程万一还是异常退出，App 会把退出码写进日志（139=段错误，134=主动中止，137=被系统杀掉）。

---

## 界面：液态玻璃

主界面是 iOS 26 风格的液态玻璃：全屏浅色极光背景（`res/drawable-nodpi/bg_aurora.png`，带细颗粒供透镜折射）+ 悬浮玻璃顶栏 + 玻璃状态卡 + 四张玻璃设置卡，用开源库 [QWEA0/Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android)（MIT，`com.github.QWEA0:liquidglass:v2.0.11`，JitPack）实现，View 体系，不用 Compose。

- API 33+ 走 AGSL 透镜管线：真实 SDF 折射、边缘色散、倾斜设备时高光跟着动；API 24+ 自动降级到 C++/NEON 模糊管线，效果一样能看。
- 六块玻璃视图的背景来源都是 `#backdrop`（跨层级采样）；背景是静止图片，所以动态背景是关的（`MainActivity.enableGlass()` 里 `setEnableDynamicBackground(false)`），玻璃只在首次捕获一次，滚动时跟着内容走，不逐帧重采样——之前开着是卡顿的主因。
- 内嵌管理面板（WebView）不走玻璃：全屏覆盖，玻璃采样 WebView 会让它反复重绘。
- 折射只在有高频细节的背景上才看得见：纯色或平滑渐变上基本隐形，所以背景特意做了色块边缘 + 颗粒。

## 协议

AGPL-3.0-only，与上游一致。
