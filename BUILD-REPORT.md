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

GitHub Debug workflow replaced auto-update/public-release pipeline for this test delivery: pinned v3.6.9, contents:read, native/apk jobs, no signing secrets, no public Release. Added missing low-memory profile patch, corrected ignore rules for patches, made NDK Clang resource-dir discovery explicit. YAML structure / bash syntax / all five clean-HEAD patch application checks PASS. ## 2026-12-14 current worktree review

GitHub Debug workflow and packaging config are prepared, but the native gateway Rust build still exits with SIGKILL on this 2 GB workspace and GitHub CI has not been run. No complete APK or device testing exists. Remaining safety debt includes plaintext tunnel-token storage, Android backup enabled, and token passed in a process argument. Current worktree has compile-validated app-custom Material alert dialogs with rounded Material 3 surfaces. The app still opens upstream desktop management UI at `/`, Android Back exits the panel without first navigating WebView history, and the old-branded Update dialog points to a different repository even though the workflow no longer creates Releases. The previously generated source ZIP is stale relative to current worktree; do not treat it as the latest revision.


## Product-focused UI and interaction work — 2026-12-14 02:20 Asia/Shanghai

On the active isolated worktree (not yet regenerated in a user-facing ZIP): all Android native dialogs now use app Material 3 theme and custom 28dp rounded alert surface; setting/permission prompts are themed. Split home and settings as distinct pages with persistent two-item custom bottom navigation, synchronized in the glass and fallback layouts. Destructive stop-and-exit moved from primary navigation to Settings with confirmation. Added separate `/v1` click-to-copy address, real retry-time/attempt summary, LAN/tunnel configured-versus-live placeholders, WebView history-aware Back, user-facing notification permission rationale/once-only behavior, and removed obsolete updater to the unrelated suda1088 release URL. Standalone official mobile panel files are explicitly excluded by staging.

Verified dual-layout XML parse, no duplicate IDs, identical 49-ID sets; `python3 tests/ui/layout_contract.py` PASS; `tests/runtime/run.sh` PASS (49); Android resources/Java compilation/Lint PASS (0 errors, 126 warnings). Still no complete APK, GitHub CI run, emulator or physical device test; native root cause and security debt unchanged. The existing ZIP at /data/releases/Agent2API-Android-refactor-github-20261213.zip predates these changes and is stale.

## 2026-12-14 03:3x investigation and UI correction

User reported repeated gateway disconnects during plugin package download / Workbuddy account login, and rejected the overall UI/glass quality. Investigation found the pinned upstream Android WASM compatibility patch `upstream/patches/android-wasm-pulley.patch`: Android sandbox W^X/membarrier restrictions can make Wasmtime JIT abort the whole gateway process; patch switches the Android runtime to Pulley interpretation and is applied by `scripts/build-native.sh`. This is a plausible direct match, **not confirmed on the user's device**. GitHub CI applies the patch after fetching the pinned upstream; all five local patches were checked as already present in the current source checkout. Full native CI / APK / device plugin test remains outstanding.

Corrected a concrete glass implementation defect: `enableGlass()` expected glassLan/glassTunnel/glassKeepalive/glassDiag to be LiquidGlassView, but the active layout had plain LinearLayouts, so these settings surfaces never rendered the library's glass effect. They now instantiate LiquidGlassView with the shared aurora backdrop and restrained regular-glass values. The fallback layout remains non-glass by design. Expanded `tests/ui/layout_contract.py` to assert the active renderer/backdrop and fallback renderer separation. No visual claim without device screenshot.

## 2026-12-14 04:06 Asia/Shanghai — tunnel feature removed

Per user request, removed temporary/quick and named Cloudflare tunnel functionality from the Android product: deleted TunnelService and TunnelConnectionState, manifest service declaration, tunnel UI/status/address/token input and configuration APIs, GatewayService pause/resume coupling, cloudflared download/build/staging/APK expectations, tunnel log picker and obsolete docs. Local gateway and optional LAN access remain. On app/service startup, legacy tunnel mode/token/wanted/public-URL preference keys are removed so a prior token is not retained in current config. The active UI + fallback layouts now share 39 unique IDs; static UI contract rejects tunnel UI, asserts real glass-renderer use only in active layout, and confirms standalone mobile panel exclusion. Runtime suite now has 40 assertions.

Verified: both XML layouts parse; `python3 tests/ui/layout_contract.py` PASS; `sh tests/runtime/run.sh` PASS (40); Android resources, Java compilation and lint PASS (0 errors; warnings reported by lint remain). CI workflow now builds/stages/verifies only the Android gateway and upstream desktop panel, with explicit assertion that cloudflared is absent. GitHub CI has not been run; no APK or device test was produced. Existing source ZIP remains stale and must not be distributed as current.

## 2026-12-17 10:16 Asia/Shanghai — continuation validation and packaging

- Fixed a real CI blocker in `scripts/stage-assets.sh`: two un-commented documentation lines were interpreted as shell commands, so staging would fail before Gradle packaging.
- Removed stale tunnel-era wording from the active README, UI design notes, GitHub build guide, runtime notes, and address color resource. The current product is local gateway plus optional LAN access; it does not download, package, or run cloudflared.
- Re-ran `bash -n scripts/*.sh`: PASS.
- Re-ran `python3 tests/ui/layout_contract.py`: PASS — both layouts, 39 IDs each, matching contracts; mobile panel remains excluded.
- Re-ran `sh tests/runtime/run.sh` with the pinned JDK 17 environment: PASS — 40 assertions.
- Re-ran `:app:processDebugResources :app:compileDebugJavaWithJavac :app:lintDebug` with Gradle 8.9, one worker, and a 640 MiB heap: BUILD SUCCESSFUL. Lint remains 0 errors / 126 warnings; the SDK XML version notice and Java deprecation notes are non-fatal.
- Superseded source-only package from the first 2026-12-17 continuation pass: `/data/releases/Agent2API-Android-refactor-github-20261217.zip`. The latest package is listed below after the WorkBuddy/UI pass.

The following remain explicitly unfinished: native ARM64 gateway compilation on this workspace (the required Rust/NDK toolchain is not available in the current environment and the previous 2 GB attempt was SIGKILLed), GitHub Actions execution, complete APK generation, emulator/physical-device visual and lifecycle testing, and confirmation of the user's native crash root cause from device logs.

## 2026-12-17 11:14 Asia/Shanghai — WorkBuddy login and native UI iteration

- WorkBuddy browser-login trace identified a concrete Android WebView gap: upstream account login can request `window.open()` for an OAuth authorization page, while the Activity previously had no `WebChromeClient.onCreateWindow()` or multiple-window handling. Added a user-gesture-only popup bridge that sends HTTP(S) auth pages to the system browser. This is a high-priority plausible cause, **not yet verified on a physical device**.
- Management panel load failure now reports actual `GatewayService.state()` and the latest service diagnostic, avoiding the same vague message for both panel fetch failure and native gateway exit.
- Replaced all native `MaterialAlertDialogBuilder` use with an app-owned custom rounded confirmation/message surface. Long logs now use a purpose-built bottom diagnostic sheet with selectable text and copy action. LAN exposure and stop/exit are explicitly dangerous/confirmed actions.
- Reduced visual noise: only compact brand and gateway-status hero remain LiquidGlassView surfaces. Network, background and diagnostics use light grouped rounded surfaces. Home/settings navigation now has icon+label buttons in both layouts.
- Updated `tests/ui/layout_contract.py` to enforce the new surface separation and confirm custom dialog plus WebView popup support.
- Validation on 2026-12-17: all resource XML parse; runtime policy suite PASS (40); layout contract PASS (39 matching IDs in both layouts); shell syntax PASS; Android resources/Java/Lint BUILD SUCCESSFUL. Lint remains 0 errors / 126 warnings.

No WorkBuddy plugin bundle, complete Android gateway binary, device log or handset was available here. The OAuth popup handling remains unverified against the user's exact plugin/provider login method; gateway process crashes, plugin RPC errors, callback reachability and provider-side failures remain possible. APK generation and physical-device visual/login testing are still outstanding.

- Latest source-only package after this pass: `/data/releases/Agent2API-Android-refactor-github-20261217-ui2.zip`; SHA-256 `5b9f35b1f42e4c1c6eab12e787b5a8bee2e045c77c1e1d9e6bd25df731ace6eb` (74 files; excludes local SDK/build/upstream checkout and deleted tunnel files).
- A subsequent tiny button-case typography adjustment was added after the full build; it uses standard Android `setTransformationMethod(null)` and must be included in the next full build before any APK release.

## 2026-12-17 17:40 Asia/Shanghai — full console information architecture redesign

- Replaced both home/settings XML trees rather than incrementally decorating the old card stack. New home hierarchy is compact brand row → single gateway hero → two flat local/API endpoint rows. Settings is a separate title/subtitle page with NETWORK, BACKGROUND, DIAGNOSTICS and APP groups separated by dividers, not a sequence of large cards.
- The main layout uses one LiquidGlassView hero only; the fallback layout uses the same 40-ID/component contract with a static FrameLayout hero. Brand header is flat. Reworked the background to a low-opacity aurora wash and reduced heavy nested rounded surfaces.
- Replaced dialog presentation with consistent custom bottom sheets (grab handle, clearer hierarchy, danger styling for stop/exit); log viewer uses a taller dedicated diagnostic sheet. Removed the unused stock MaterialAlertDialog theme overlay so it cannot accidentally reintroduce the default dialog appearance.
- Preserved all controller bindings and service behavior, updated the UI contract and design spec. Home status labels are shorter and direct; endpoints remain copy-on-tap.
- Revalidated after layout changes: `python3 tests/ui/layout_contract.py` PASS (40 unique IDs per layout; matching set); `sh tests/runtime/run.sh` PASS (40); `bash -n scripts/*.sh` PASS; Android resources, Java compilation and Lint BUILD SUCCESSFUL; all resource XML parse. Lint remains 0 errors / 126 warnings. Gradle emits a non-fatal SDK XML schema version notice and compiler notes about deprecated APIs.
- No emulator/screenshot/physical device is configured here. Visual quality at different widths, text scales, device bars, and dialog insets is not yet verified. WorkBuddy browser auth and plugin callback also remain without physical-device acceptance. Do not claim design is finally accepted based on compile checks.

## 2026-12-17 17:58 Asia/Shanghai — Chinese UI copy pass

- Localized visible dashboard section labels and endpoint explanation into Chinese; the product name Agent2API and literal API address/path remain unchanged by design.
- Updated the design specification to document Chinese-first UI.
- Re-ran layout contracts (40 IDs each), runtime policies (40 assertions), Android resources/Java/Lint and all XML parse: PASS. Still no emulator/handset visual review.

## 2026-12-18 06:47 Asia/Shanghai — plugin-install disconnect investigation

- Confirmed the regular WASM package installation path does not end at file download: `api::plugins::install` calls `operations::install_prepared`; the install transaction stops the old host, commits the package, then `ChangeScope::start_install` starts the new host and awaits `host.ensure()` before the installation completes. `Host::start_wasm` calls `Runtime::load`, which reaches `compilation::engine()` / `Engine::new`. Therefore a native Wasmtime/JIT abort during engine initialization can terminate the gateway during plugin install as well as browser login. The two reports can share one underlying crash, but this is not confirmed without handset exit evidence.
- The checked-out upstream source contains an Android-specific Pulley interpreter selection in `wasm/compilation.rs`, and `upstream/patches/android-wasm-pulley.patch` inserts it when building from a clean pinned tag. This workspace has no `adb`, no ARM64 Android gateway binary and no phone log/tombstone. We cannot establish whether the user's installed APK was built with this patch or that JIT is the actual crash cause.
- Added a fail-closed guard to `scripts/build-native.sh`: after applying patches, Android native builds refuse to proceed unless the pinned WASM compilation source explicitly contains the Android target branch, Pulley target selection and diagnostic marker. Extended `tests/ui/layout_contract.py` to check the guard and patch. This prevents future Android CI artifacts from silently omitting the known JIT-safety change; it does not retroactively repair an installed APK.
- Validation: shell syntax and Android Pulley source/patch guard PASS; layout contract PASS (40 matching IDs); runtime policy tests PASS (40); Android resources/Java/Lint BUILD SUCCESSFUL, 0 lint errors / 126 warnings.
- No APK, GitHub Actions run, physical plugin installation or native crash reproduction was produced. The root cause and user's currently installed APK build provenance remain unknown. Next decisive evidence is an Android gateway diagnostics tail and system tombstone/exit code captured at the exact install failure, plus the APK version/build artifact hash.
