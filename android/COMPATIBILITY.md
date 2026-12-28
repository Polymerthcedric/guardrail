# Android compatibility and distribution

## Compatibility contract

The app declares `minSdk = 26`, so Android 8.0 is its installation floor. It has
no Realme-specific dependencies and uses scoped `<queries>` instead of
`QUERY_ALL_PACKAGES` (launchable apps, `CATEGORY_HOME` launchers, Settings, Dialer, Camera, Alarms, and Calendar).
Permissions are progressive: the minimalist launcher, folders, rename/hide,
mindful delay, and Home/Drawer blocking work without Accessibility or VPN.

## Foreground service & API 35/36 status

`DnsVpnService` now declares `foregroundServiceType="specialUse"` with
`android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE="vpn"` (replacing `dataSync`,
which hits Android 15's 6-hour/24h cap at `targetSdk >= 35`).

Before bumping `targetSdk` to 35/36 for Google Play:
- Test edge-to-edge layout insets across `HomeActivity`, `MainActivity`, and `BlockOverlay` on Android 15/16.
- Complete Google Play Console declarations for `specialUse` FGS (`vpn`) and `AccessibilityService` (prominent disclosure already shown before opening Accessibility Settings; never claim `isAccessibilityTool=true`).

## Known device notes

Tested on **realme Note 50 (RMX3834)**, Android 15 (`RMX3834export_15_H.08`).
- `startActivity()` from background services is aborted by realme UI T, so `BlockOverlay` uses `TYPE_ACCESSIBILITY_OVERLAY` with display-cutout/system-bar insets.
- `adb install --no-streaming -r` is more reliable than streaming install on this device.
- `monkey` may hang on realme UI; prefer `am start` when automating launches.

## Release recommendation

Distributed via signed APKs / GitHub Releases once production signing is
configured; CI produces `app-debug.apk` for testing.
