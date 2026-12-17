# Android local gateway console — complete visual system

## Intent

为运行在手机上的 AI 网关打造安静、清晰的原生控制台。 The interface is not a miniature desktop dashboard and should not be a stack of generic rounded cards. It prioritizes service health, a single next action, and copyable endpoints. The upstream management UI remains an isolated WebView/browser destination.

## Design tokens

- Canvas: warm mist `#F0F5F3`; the aurora is a low-contrast texture at 20% alpha, never the foreground.
- Primary: deep teal `#176C65`; ink `#172E30`; secondary `#4C6266`; divider `#CCDAD6`; status error `#AA3944`.
- Typography: Inter. Meta labels 12sp with restrained tracking, body 14sp, section headings 17–18sp, gateway state 30sp.
- Elevation: one gateway hero, otherwise flat canvas and separators. No glass on brand row, address rows, or settings. Reduced-effects layout retains the same hierarchy.
- Shape: 14dp controls, 20dp utility surfaces, 30dp hero and top-only rounded modal sheets. Avoid excessive pills and card-in-card nesting.
- Rhythm: 4/8/12/16/24/32dp spacing; 22dp page gutter; touch targets at least 48dp.

## Home hierarchy

1. Compact brand row: app icon + “本地 AI 网关” + version + overflow.
2. Hero: 状态标签“网关状态”, concise state and detail, one start/stop/retry primary action, then panel entry. No unrelated controls in the hero.
3. Connection addresses: two flat rows labelled 本机 / API · /v1. Tap copies. LAN appears only when configured; unavailable addresses cannot be copied.
4. Persistent two-destination Home/Settings navigation.

## Settings hierarchy

A dedicated screen with title/subtitle and uppercase group labels: 网络、后台运行、运行诊断、应用. Settings use dividers and compact rows, not separate translucent cards. Explain consequences below the relevant switch; diagnostics actions are visually distinct from preferences.

## Dialogs and sheets

All native modal surfaces are app-owned bottom sheets with a grab handle, clear title, short readable body and explicit actions. Destructive operations use danger color; the secondary action has lower visual weight. Long logs use a taller dedicated sheet with selectable monospace text and a persistent copy action. Dialogs account for gesture navigation, IME, screen width, large text and focus restoration.

## Login/error behavior

The account UI may open an OAuth browser page through `window.open()`. Android WebView provides a user-gesture popup bridge and passes HTTP(S) authorization pages to the system browser. WebView load failures display gateway state plus the service diagnostic. This source-level behavior still requires physical-device validation of WorkBuddy's exact callback/polling flow.

## Fallback and acceptance

The main and fallback XML layouts share identical unique IDs; only the gateway hero renderer differs. Contract tests assert one glass hero, flat brand/settings, icon navigation, custom sheets and popup handling. Build success does not establish visual quality. Before calling the redesign accepted, inspect phone screenshots at 320/360/390dp, 200% font scale, landscape, keyboard/IME, gesture navigation, light/dark system bars and TalkBack; exercise WorkBuddy browser login end-to-end.
