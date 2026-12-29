# Guardrail

<p align="left"><img src="docs/assets/guardrail-logo.png" alt="Guardrail" width="96" height="96"></p>

Local-first focus-time controls for Linux desktops and Android phones. The Android
app declares Android 8.0+ (API 26) support and is not tied to Realme, but it has
not been verified across every Android version or device manufacturer. Accessibility,
VPN, and background-service behavior can vary by device.

Blocks the distracting pile (YouTube, video, social, news) between 07:00 and 19:00,
with the honest constraint stated up front: **any device you use daily can be reset or
have its guardrails removed by the person holding it**. On the laptop that is
actually hard. On an Android phone it is a factory reset away — the app below makes
bypassing annoying, not impossible.

## Architecture

```
07:00                              19:00
  ├── hosts + local-DNS sinkhole ON   sinkhole lifted
  └── browser policies                (always on — incognito + DoH off at all hours)
```

### Laptop (linux/)

| Layer | Mechanism | Bypass resistance |
|---|---|---|
| DNS | local `dnsmasq` sinkhole: `address=/domain/0.0.0.0` **and** `address=/domain/::` cover the domain and *every subdomain*, IPv4 and IPv6; `/etc/hosts` also swapped as defence in depth | trivial — user edits `/etc/resolv.conf` back (root) |
| Upstream | `guardrail-upstream` (run by a `NetworkManager` dispatcher) keeps dnsmasq pointed at the real network DNS, so it never forwards back into `systemd-resolved` in a loop | automatic |
| DoH | Chromium/Firefox policies disable browser DNS-over-HTTPS, so encrypted DNS can't dodge the sinkhole | cannot be flipped from the UI |
| Browser | Chromium `IncognitoModeAvailability:1` + no guest; Firefox `DisablePrivateBrowsing:true` + `NetworkPrediction:false` | cannot be flipped from the UI |
| Policy | policies and `/etc/resolv.conf` are root-writable only | fine for self-commitment |

### Android (android/)

Guardrail's Android app is also a **free, minimalist Olauncher-style home launcher**
(text-only Home, folders, rename/hide, text size & alignment, OLED black, inline
usage badges, swipe gestures, searchable drawer). Setting it as default Home gives
you pre-launch blocking and mindful delays **without Accessibility**. Higher tiers
(Usage Access, DNS VPN, Accessibility hard guard, Device Owner) are optional and
layer on top — see [`android/README.md`](android/README.md) for the full tier table.

| Layer | Mechanism | Bypass resistance |
|---|---|---|
| Home / Launcher | Default-Home (`CATEGORY_HOME`) pre-launch gate: focus windows, daily limits, per-app mindful delays, folders and hidden apps; works with **zero special permissions** | switch default Home back to another launcher in Settings |
| Screen | Optional `AccessibilityService` — on window changes, gated apps get a full-screen focus overlay drawn as a `TYPE_ACCESSIBILITY_OVERLAY` window (realme UI aborts background `startActivity`, so the barrier is a window, not an activity); also guards Chrome Incognito and kicks straight Home from Guardrail's own App Info page | user can disable the service in Settings |
| Friction | Overlay has **3 emergency unlocks/day** (2-min bypass), rotating affirmations, **presets** (Focus 7–19 / Deep work 8–18 / Family 18–21 / Wind-down 22–7 overnight / Unblock everything), and **Strict mode** (no emergency unlocks or bypass — **available immediately without Device Owner**) | self-commitment; emergency count resets at local midnight and does not refill when the local date moves backwards |
| Clock | Wall-clock vs. `elapsedRealtime()` drift > 90 s triggers **lockdown**: all non-recovery apps blocked with no bypass (Settings, Phone and Home stay usable so you can fix the clock). **Auto-clears once wall time is back in sync**, or **manual clear after a 5-minute cooldown** | reboot re-anchors uptime without clearing an active lockdown |
| Settings | With Accessibility on, opening Guardrail's App Info / Force-stop page kicks straight home (scoped to Force stop + Uninstall + app label so Accessibility/Battery settings pages aren't false-positives) | only stops casual taps; Device Owner is what blocks uninstall |
| Network | Optional split-tunnel `VpnService` — routes resolver IPs through TUN, returns NXDOMAIN for blocked domains, parallel-forwards allowed queries upstream with TXID/question matching and `SERVFAIL` on timeout. **Always-on** (default) or **Follow focus schedule** mode; Quick Settings tile toggle | user can toggle VPN off (Android always allows revoking VPN consent) |
| Lock | Optional Device *Owner* (not plain admin) blocks uninstall, forces `AUTO_TIME=1`, and sets `DISALLOW_CONFIG_DATE_TIME` | factory reset beats it |
| Base | Digital Wellbeing app timers for the apps the above would miss | same caveat |

The Android app provides app schedules, optional DNS filtering, and recovery
controls. Accessibility access is user-enabled; Device Owner mode is optional,
advanced, and requires provisioning that can involve a factory reset. See
[`android/README.md`](android/README.md) and
[`android/COMPATIBILITY.md`](android/COMPATIBILITY.md) for setup, verified-device
notes, and distribution constraints.

## Quick start (laptop only)

```sh
cd linux
./install.sh          # installs timers, the local DNS sinkhole, and browser policies (needs sudo)
systemctl start focus-block.service     # enter the window now
systemctl start focus-unblock.service   # leave early (self-discipline version)
```

The timers fire the one-shot services at 07:00 and 19:00. Because they are
`oneshot`, exiting early via `systemctl stop` does nothing — always *start* the
matching service to flip state (or run `/usr/local/bin/focus-guardrail on|off`).

Check what it will add to `/etc/hosts`, `/etc/resolv.conf` and the dnsmasq
drop-ins before running — it is idempotent and reversible (`./uninstall.sh`).

## Layout

- `linux/` — laptop fence: `install.sh`, `uninstall.sh`, `focus.sh`,
  `hosts/blocklist.txt`, `dns/`, `browsers/`, `systemd/`
- `android/` — Kotlin minimalist launcher + focus guard (Olauncher-style home,
  a11y hard guard, split-tunnel DNS filter + QS tile, usage limits, device-owner)
