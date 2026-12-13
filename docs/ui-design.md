# Android console UI refactor

## Direction

A calm **aurora / clear glass local console**, not six equally loud frosted cards. Mint-tinted controls, dark teal text, a quiet lilac/green backdrop, restrained specular edges. No emoji icons, full-screen WebView glass capture or sensor-driven highlights.

Hierarchy:

1. Compact identity glass surface.
2. Gateway hero: label → large real status → separate status detail → primary **打开管理面板** → secondary start/stop → browser action.
3. Always-discoverable connection addresses with differentiated local / tunnel states. Addresses are tactile 48dp-minimum surfaces; unavailable/history placeholders must not be copyable.
4. **连接与运行设置** progressively reveals four ordinary translucent sections: network, tunnel, background behavior, diagnostics.
5. Version footer.

Only `glassHeader` and `glassStatus` instantiate `LiquidGlassView`; other sections use lightweight rounded drawable surfaces. Existing library attributes only: adaptiveTint, backdropSourceId, bevelWidth, cornerRadius, dispersionStrength, glassMaterial, glassTint, glassTintStrength, refractionHeight, sensorHighlight. Both strong surfaces explicitly sample the backdrop with sensorHighlight=false. Java may disable dynamic sampling using the existing supported API. No visual performance or real-device rendering claims have been made.

## Required MainActivity integration

- Replace both old tunnel switches with `RadioGroup tunnelModeGroup` and `tunnelOff / tunnelQuick / tunnelToken`. RadioGroup handles mutual exclusion; Java must implement mode changes as one coherent transition, not two independent toggles.
- `tokenSection` visibility follows token mode. `etToken` remains an EditText. Token is masked, single-line, no autofill and no View hierarchy saved-state copy. The explicit **btnSaveTunnel** must validate/persist and connect or show “saved; start gateway first”. Do not connect on focus loss. Existing stored preferences should still load without firing listeners.
- `btnSettings` toggles `settingsContent` (initially GONE). Update its text/contentDescription for expanded/collapsed state and optionally persist expansion across rotation.
- `tvStatusDetail` receives startup / retry / failure reasons instead of overflowing a headline. `tvTunnelState` carries waiting / connecting / connected / retry / stopped states; do not put obsolete quick URLs back into urlTunnel as if live.
- `tvBatteryState` receives actual OS optimization status on resume.
- `btnClosePanel` returns from the WebView. Show/hide `webToolbar` along with `webContainer`; it is a sibling above the WebView container, so adding a MATCH_PARENT WebView cannot cover it. Container has a 64dp top padding reserved for that toolbar; do not inset a second time in Java. Its title alone is single-line ellipsized; essential status/configuration text is not.
- Keep `panel` as LinearLayout and `webContainer` as FrameLayout. Both are in exactly the original conceptual layers (console vs full-screen panel).
- `glassLan / glassTunnel / glassKeepalive / glassDiag` IDs remain, but their **type is now LinearLayout**, not LiquidGlassView. `enableGlass()` MUST use View + `instanceof LiquidGlassView` before casting (and preferably only initialize header/status). Do not retain generic `LiquidGlassView glass = findViewById(id)` across these IDs.

## Fallback

`activity_main_fallback.xml` has the same IDs and structure but replaces the two custom glass views with FrameLayout and drops library-specific attributes. It intentionally uses a high-opacity white surface and border for legibility rather than pretending drawable translucency is true refraction.

MainActivity may select it if an explicit reduced-effects preference is enabled, or catch custom-layout inflation failure and retry fallback. No resource alone can catch GPU/driver failures after inflation: persistent reduced-effects selection and real device testing remain integration work. The fallback avoids instantiating the glass library entirely, but still relies on the project's Material dependencies.

## Layout and accessibility

- Entire console, including header and hero, scrolls together. The previous fixed hero could consume the whole viewport when font size increased.
- Main actions and configuration controls use **minHeight 48–56dp + wrap_content**, not fixed 48dp heights. No two text buttons fight over half the screen width.
- Tunnel modes stack vertically rather than narrow segmented columns; labels can wrap under larger fonts.
- Status and tunnel text use polite accessibility live regions; state is never only a colored dot.
- Token has an explicit labelFor. Decorative backdrop/dot excluded from accessibility. The WebView has an explicit visible return action.
- Themes specify light system icons with consistent surface colors. **Both layouts omit fitsSystemWindows**: MainActivity exclusively owns WindowCompat/WindowInsets handling on its content view, including Android 15 edge-to-edge and IME. Do not add resource-level system inset padding. The webContainer 64dp top padding is only its own toolbar reservation, not a status-bar/IME inset.
- Follow-up compacting reduced header padding to 18dp horizontal / 14dp vertical, title to 24sp, version gap to 5dp, hero padding to 18dp and main-action top gap to 12dp. This reduces first-screen overhead without fixed-height content; actual 390×844 button visibility and enlarged-font layout still need device verification.
- Keep all text content at least 12sp, key body 14sp, labels concise and non-ellipsized. Main status 28sp with unrestricted lines; detailed errors belong in the detail text.

## Validation performed

- Parsed all resource XML files using Python ElementTree.
- Checked all required new IDs, duplicate ID absence in main layout, original panel/container types and two real glass views / zero in fallback.
- Existing non-tunnel-switch view IDs are retained.
- No SDK build, emulator screenshots, hardware shader test, TalkBack navigation or font-scale visual verification was available in this resource-only task. AAPT/Android compile and real 320dp/360dp/landscape/200% font testing are still required by the integrating agent.

## Files

- `res/layout/activity_main.xml`, `activity_main_fallback.xml`
- `res/values/colors.xml`, `themes.xml`
- New drawables: bg_console, bg_glass_fallback, bg_section, bg_address, bg_badge, ic_arrow_forward, ic_back, ic_tune
- Updated drawable: bg_input

No Java, build configuration or Manifest changes were made by this resource task.
## Integration follow-up

- MainActivity now exposes a small “外观与退出选项” menu with persistent reduced-effects fallback and a separately confirmed stop+exit action. It no longer kills services just because Activity is recreated.
- First-run service auto-start preserves the original behavior but writes its one-time marker only after foreground start is accepted. Explicit user Stop is separately persisted and blocks silent relaunch; system/app startup failure remains retryable.
- Tunnel display maps the service's five public states instead of guessing solely from `isRunning()`.
- Unsaved tunnel mode/token is treated as a draft, restored on dialog cancellation/rotation without committing it. Token text is intentionally not stored in the Activity saved-state Bundle; an unsaved credential must be re-entered after recreation.
- Diagnostics read only a bounded log tail off the UI thread and redact common bearer/API/cloudflared tokens/cookies. This is best-effort: review before sharing.
- **Credential-storage limitation:** a saved named-tunnel token remains in the project's existing private SharedPreferences and is not encrypted with Android Keystore. The input is masked and logs are redacted, but Android app-data backup/access may still expose it. Configure/assess backup policy and encrypted credential migration before a public release.
- Lint review fixed the unexported dynamic receiver flag for API 26+ and moved the API-27 light navigation-bar flag into `values-v27`. Remaining warnings include the existing cleartext/user-CA network policy required by the local HTTP gateway, JavaScript in the trusted local panel, unencrypted token preferences, dependency update notices, and existing WakeLock/backup policy; inspect `BUILD-REPORT.md` before release.
