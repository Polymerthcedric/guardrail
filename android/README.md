# Guardrail Android

Guardrail is now a **free, minimalist Olauncher-style home launcher** fused with
local-first focus windows, mindful launch delays, daily usage limits, optional
split-tunnel DNS filtering, and optional Accessibility/Device Owner hardening.

Designed for Android 8.0 (API 26) or newer with zero cloud accounts, ads, or
subscriptions.

## Layered enforcement model

| Tier | Setup | What works |
|---|---|---|
| **0 · Launcher** | Set Guardrail as default Home | Text-only home with daily rotating Cappuccino wallpapers (or OLED black), folders, rename/hide, text size/alignment/bold font, show/hide date, inline usage badges, double-tap Home to lock (with Accessibility or Device Owner), swipe gestures, searchable drawer (Enter/Go opens the top match; a unique search result auto-opens after a short pause), pre-launch mindful delay & schedule/limit blocking from Home/Drawer — **no Accessibility required** |
| **1 · Usage Access** | Optional Usage Access grant | Accurate daily limits, remaining-budget badges & screen time summary on Home |
| **2 · DNS VPN** | Optional VPN consent + Quick Settings tile | Split-tunnel local DNS blocker with editable domain list and **Always-on** vs **Follow focus schedule** mode |
| **3 · Hard Guard** | Optional Accessibility Service | Closes Recents/notifications/Play Store bypasses, mid-session cutoffs, browser Incognito guard, and scoped App Info self-protection |
| **4 · Device Owner** | Optional managed-device ADB provisioning | Uninstall block, `AUTO_TIME=1` enforcement, `DISALLOW_CONFIG_DATE_TIME`. (Strict mode itself works immediately at Tier 0 — Device Owner only stops the user from removing the app or changing system time.) |

## Architecture

Pure-Kotlin, zero-Android-import core logic lives in `app/src/main/java/dev/fidelco/guardrail/core/`:

- `FocusPolicyEngine.kt` — single source of truth for windows (including overnight), rule precedence, presets, domain matching/parsing, emergency non-refill, clock-tamper detection + 5-min manual clear cooldown, App Info detection, and Chrome Incognito matching.
- `DnsFilter.kt` — IPv4/IPv6 UDP/53 parser, TXID match helper, NXDOMAIN/SERVFAIL/forward packet builders.
- `UsageAggregator.kt` — per-`(packageName, className)` activity session pairing with midnight lookback clamping.
- `LauncherCatalog.kt` — Home folders, pinned favorites, drawer search, hidden apps, custom renames, and inline badges.
- `WallpaperPolicy.kt` — deterministic daily rotation over seven bundled "Cappuccino" wallpapers (`assets/wallpapers/`), with optional manual pinning, OLED-black override, and optional lock-screen sync via `WallpaperManager.FLAG_LOCK` (`SET_WALLPAPER` is a normal permission — no prompt or Accessibility needed). No network calls and no background jobs: the image for a day is `epochDay % 7`, so the next Home open after midnight shows the next image on Home and the lock screen. Photos are from [Unsplash](https://unsplash.com/license) (Unsplash License; free for personal and commercial use, no attribution required).
- `FocusModes.kt` — user-created focus modes (name, custom start/end hours, chosen apps), applied through the existing per-app `win_<pkg>` windows so Home gating, the Accessibility hard guard, and schedule-aware DNS all follow the active mode. Built-in presets (Focus, Deep work, Family, Wind-down, Unblock everything) stay available alongside them.

Thin Android layer:

- `HomeActivity.kt` (`CATEGORY_HOME`, `singleTask`, `FakeHomeActivity` fallback for pre-API-29 chooser) — minimalist text launcher + translucent wallpaper-only drawer + system-format clock with a one-shot unlock reveal + gestures (including double-tap Home to lock via Device Owner or `GLOBAL_ACTION_LOCK_SCREEN`) + pre-launch mindful delay/block interception.
- `MainActivity.kt` — Focus & Launcher settings console (status hero, 4-cell capability strip, launcher customization, DNS schedule toggle + blocklist editor, async screen time, timetable editor, presets, read-only preview).
- `GuardrailAccessibilityService.kt` + `BlockOverlay.kt` — optional hard-guard backstop with edge-to-edge overlay insets, lockdown full-package observation (`packageNames = null`), and scoped App Info protection.
- `DnsVpnService.kt` + `DnsTileService.kt` — `specialUse` (`vpn`) foreground service with TXID-matched UDP forwarding, multi-resolver fallback, `SERVFAIL` on timeout, and Quick Settings toggle.
- `GuardrailAdminReceiver.kt` — enforces `AUTO_TIME=1`, `DISALLOW_CONFIG_DATE_TIME`, and uninstall lock when provisioned as Device Owner.

## Build & test

```sh
# Install JDK 21, then:
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug

adb install --no-streaming -r app/build/outputs/apk/debug/app-debug.apk
```

Notes:
- Use `--no-streaming` on realme UI devices where streaming installs can flake.
- `android:allowBackup="false"` prevents restoring stale lockdown state across installs.
- Re-enabling Accessibility after reinstall:
  ```sh
  adb shell settings put secure enabled_accessibility_services \
      dev.fidelco.guardrail/.GuardrailAccessibilityService
  adb shell settings put secure accessibility_enabled 1
  ```
- Verbose packet/decision logging: `adb shell setprop log.tag.Guardrail VERBOSE`.
- Read-only Focus preview never consumes real emergency unlocks.
