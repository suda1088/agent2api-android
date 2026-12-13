# Android refactor build/validation report — 2026-12-13

## Project delivered

Source directory: `/data/work/agent2api-android-refactor-20261213`

This is an isolated source tree extracted from the user-provided gzip tar archive. It does not replace `/data/freebie-radar`, the running website or its service configuration.

## Verified

Using Temurin JDK 17.0.21.1+2, Gradle 8.9 and Android SDK platform 35 / build-tools 34 and 35 from official sources, with a 640 MiB Gradle heap and one worker:

- `:app:processDebugResources`: PASS.
- `:app:compileDebugJavaWithJavac`: PASS.
- `:app:lintDebug`: PASS, **0 errors / 126 warnings**. Most warnings predate this pass or reflect project choices: allowed cleartext/user CA for local HTTP gateway, WebView JavaScript for upstream panel, wake lock with lifecycle-controlled release, user CA trust, old dependency versions and battery-optimization exemption request. Token remains in ordinary app-private SharedPreferences and needs encrypted storage/backup policy before public release.
- `sh tests/runtime/run.sh`: PASS, **49 pure Java lifecycle/retry/state/privacy assertions**.
- Python XML parse and custom ID check: PASS; both layouts share 43 unique IDs, `panel` remains LinearLayout and `webContainer` FrameLayout. The liquid-glass layout has two glass views; fallback has none.
- Gradle wrapper JAR restored from verified official Gradle distribution. `distributionSha256Sum` is pinned. Wrapper JAR SHA256: `498495120a03b9a6ab5d155f5de3c8f0d986a449153702fb80fc80e134484f17`.
- `local.properties` points to this machine's SDK and is listed in `.gitignore`; **exclude it from any source archive**.

### Latest source touches after full compilation

After the last successful Java/resource/lint build, only this Java file changed to delete an obsolete glass-usage comment. This is comment-only, not a code change. Runtime policy tests were last run before that comment-only cleanup. Re-run the full validation command below when packaging.

```sh
. /data/work/agent2api-android-validation/env.sh
./gradlew --no-daemon --max-workers=1 -Dorg.gradle.jvmargs='-Xmx640m -Dfile.encoding=UTF-8' -Dorg.gradle.parallel=false :app:processDebugResources :app:compileDebugJavaWithJavac :app:lintDebug
sh tests/runtime/run.sh
```

## Not verified / no claim

- **No usable APK was built.** Input archive does not contain `libagent2api-server.so`, `libcloudflared.so`, or `assets/ui/` upstream web panel; Android app itself may compile, but the packaged app would fail at runtime without these inputs.
- Upstream Agent2API v3.6.9 was not fetched; Rust/NDK toolchain was not installed; native build, packaging pipeline and APK signing not run. A compile-only shell APK would not be a working delivery.
- No emulator, physical-device, visual screenshot, interaction, OEM power policy, boot receiver, actual foreground-service state transition or tunnel integration test.
- No basis to assert the user's reported native crash (SIGSEGV 139 etc.) has been fixed. Java-layer lifecycle races/false readiness/retry behavior were addressed; native root cause needs the gateway binary and the user's device logs.

## Known release blockers / security debt

1. Saved Cloudflare named-tunnel token is stored in plain app-private SharedPreferences; Android backup is enabled. Use Android Keystore-backed encryption and deliberate migration/backup rules before production distribution.
2. `TunnelService` passes the token to cloudflared in a process argument. App-owned log output redacts it, but process argument exposure remains a platform risk.
3. Existing network security configuration permits cleartext HTTP and user-installed certificates for local/lan upstream compatibility. Public distribution needs an explicit threat-model decision.
4. Lint's 126 warnings include existing build/runtime concerns; review `app/build/reports/lint-results-debug.txt` rather than treating lint as fully clean.
5. UI Shader appearance/performance/accessibility and process recovery still need physical-device testing.


## 2026-12-13 19:15 Asia/Shanghai handoff update (supersedes earlier missing-input notes)

Upstream v3.6.9 source/UI is now present at commit 185fb71 (short hash); NDK 26.3.11579264 and Rust are installed locally, and cloudflared was downloaded. Native compilation got beyond bindgen after supplying NDK libclang/resource-dir, but the service crate rustc was repeatedly SIGKILLed, including single-job and opt-level=0 attempts. No complete usable APK exists. Suspected memory pressure is not a confirmed device crash diagnosis.

Re-ran `processDebugResources`, `compileDebugJavaWithJavac`, `lintDebug`: BUILD SUCCESSFUL; 49 policy assertions PASS. XML lint report confirms 0 errors / 126 warnings.

GitHub Debug workflow replaced auto-update/public-release pipeline for this test delivery: pinned v3.6.9, contents:read, native/apk jobs, no signing secrets, no public Release. Added missing low-memory profile patch, corrected ignore rules for patches, made NDK Clang resource-dir discovery explicit. YAML structure / bash syntax / all five clean-HEAD patch application checks PASS. GitHub-hosted build has NOT been run. See docs/github-debug-build.md for precise scope and limitations.
