# GitHub Debug 打包说明（2026-12-13）

## 这是什么

这是用户提供的 Agent2API-Android 源码上的 UI/生命周期修复版源码，不是 APK，也不是全部 bug 已修复的承诺。改造主要在 Android 原生控制台、Java 服务、WebView 容错和诊断逻辑；本 APK 打开上游桌面管理面板（`/`）；官方手机面板不包含在本 APK 中；打包时明确排除 `ui/m.html` 与 `ui/m/`，按用户要求保持独立下载、独立使用。

## 如何打包

1. 解压源码 ZIP，把里面的内容放到 GitHub 仓库根目录（不是直接上传 ZIP）。必须包含 `.github/`、`gradle/wrapper/`、`upstream/patches/`、`scripts/`、`app/` 等隐藏或嵌套目录。建议用 Git push，网页文件上传可能漏掉隐藏目录。
2. 确认 `UPSTREAM_VERSION` 是 `v3.6.9`，本轮修复补丁只对这个版本检查过；不要直接追最新版本。
3. 在 GitHub 仓库 Actions 页面启用 Actions，打开 `Android Debug APK`，点击 `Run workflow`。推送到 main/master 也会触发。
4. 两个 job 依次运行：native 编译 Android ARM64 网关；apk 铺资源、执行纯Java策略断言、编译/运行Lint并验证APK签名和必要文件。隧道与 cloudflared 已从本项目移除，不会下载或打包。
5. 两个 job 绿色后，在运行记录的 Artifacts 下载 `Agent2API-Android-debug`，解压得到 APK 和 SHA256SUMS。`native-arm64` 是中间二进制，不是安装包；`validation-reports` 是检查报告。
6. 测试包 applicationId 为 `com.suda1088.agent2api.debug`，可与正式版共存，数据不共享。不同 CI 运行的临时 debug 签名可能不同，覆盖安装可能提示签名不匹配；不要未经备份卸载旧版。

不需要任何 Cloudflare Token、管理员密码、API Key、GitHub PAT 或正式签名密钥。工作流只有 contents:read，不自动创建公开 Release，也不自动提交版本更新。私有仓库可能受 Actions 配额/计费限制；公开仓库中源码和可访问产物会公开，上传前自行确认可公开范围。

## 已做与未做

- 原生控制台紧凑分组、两处玻璃、折叠配置和草稿；旧系统有回退布局。视觉效果未真机验收。
- 网关生命周期 generation 隔离、有限退避/断路器、健康检查超时、显式停止不自动复活、首次失败可重试。
- WebView 安全导航、renderer 崩溃隔离、诊断日志尾部读取与常见敏感项脱敏。
- 当前源码资源处理、Java编译通过；Lint 0 error/126 warnings；49项纯Java策略断言通过。警告不是全部清理。
- 修正补丁 gitignore、NDK libclang/resource-dir，保存低内存 release 配置补丁；工作流固定上游版本、分离 native/apk、校验原生文件与APK内容。
- 工作流 YAML 结构、shell语法和5个补丁在干净上游文件上 apply 检查通过；尚未在 GitHub 实际运行，不能保证 CI 一次成功。
- 本地原生网关编译反复 SIGKILL（2GB无swap），无完整可运行APK、无真机/模拟器验收。不得据此认定原始原生崩溃根因已修复。
- 隧道Token仍在app私有SharedPreferences、backup开启、命令行参数传token等安全债未消除。Debug测试前不要导入重要真实凭据；日志分享仍须人工检查。
- 保留原项目的Android插件兼容补丁（含Pulley），不保证外部Linux本机插件在bionic环境可执行。
- 本项目不下载、不打包 cloudflared；公网暴露不属于当前 Android 产品功能。

## 失败时给什么

发红色步骤末尾约80行日志（先脱敏），不要只截最后一行 `exit code 1`。安装运行异常时提供手机型号、Android版本、网关/隧道诊断尾段；原生退出码139等仍需真实日志定位。
