<div align="center">

<img src="docs/logo.png" width="128" height="128" alt="Realme T310 X logo" />

# Realme T310 X

Control your **realme Buds T310** on Android, without the realme Link app.

**[Download](https://github.com/ashishsnair/Realme-T310-X/releases/latest)** · [What's new](https://github.com/ashishsnair/Realme-T310-X/releases) · [Report a problem](https://github.com/ashishsnair/Realme-T310-X/issues)

<a href="https://github.com/ashishsnair/Realme-T310-X/releases">
  <img src="https://img.shields.io/github/downloads/ashishsnair/Realme-T310-X/total?style=flat-square&label=downloads" alt="Total downloads" />
</a>

</div>

- **Zero internet permissions** · Zero analytics · Zero cloud sync · Zero external runtime dependencies
- Tested live against real **realme Buds T310** hardware (**Firmware `1.1.0.45`**)
- Pure Android SDK Java (`minSdk 28` / Android 9+, `targetSdk 34` / Android 14) → **~1 MB self-contained APK**

> Not affiliated with or endorsed by realme. "realme" is a trademark of its owner.

---

<p align="center">
  <img src="docs/banner.jpg" width="100%" alt="Realme T310 X — Light (1MB), Widget Support, No sign in required, Safe" />
</p>

## Screenshots

<p align="center">
  <img src="docs/screenshots/homepage-white.jpg" width="30%" alt="Homepage — Agile White" />
  <img src="docs/screenshots/homepage-black.jpg" width="30%" alt="Homepage — Vibrant Black" />
  <img src="docs/screenshots/homepage-controls.jpg" width="30%" alt="Homepage — Controls Grid" />
</p>
<p align="center">
  <sub>Homepage</sub>
</p>

<br />

<p align="center">
  <img src="docs/screenshots/widget-dark.jpg" width="30%" alt="Widget — Dark Mode" />
  &nbsp;&nbsp;
  <img src="docs/screenshots/widget-light.jpg" width="30%" alt="Widget — Light Mode" />
</p>
<p align="center">
  <sub>Widgets</sub>
</p>

---

## Features

- **Live Battery & Connection Status**
  - Individual Left, Right, and Charging Case battery bars with charging states
  - Authoritative `2.5 s` live polling while open + `15 s` background polling when a widget is placed
  - Instant `0x0204` unsolicited push sync + `ACL` / `A2DP` wake handling (immediately reflects single-bud connect/disconnect and gesture ANC changes)
  - Clear connection state & guidance when `realme Link` occupies the control channel

- **Noise Control**
  - **Noise Cancel:** `Min` (`0x04`), `Moderate` (`0x10`), and `Max` (`0x08`) strength selector + **Wind Noise Reduction** (`0x1A`)
  - **Transparent:** **Enhance Voice** (`0x09`) + **Wind Noise Reduction** (`0x1A`)
  - **Normal** (`0x01`)
  - Remembers your preferred ANC strength when toggling back to Noise Cancel

- **Automatic Colorway Detection & Accent Theming**
  - Reads `0x010B` automatically and **persists the last detected colorway** across disconnects and restarts until another pair connects
  - Confirmed mappings from real hardware:
    - `1` (`0x01`) → **Agile White**
    - `10` (`0x0A`) → **Monet Purple (Lavender)** *(automatically switches active buttons to soft lavender `#C8C3F7` and toggles to purplish pink `#D977E0`)*
    - Any other reported code → **Vibrant Black**
  - Manual override available under **Settings → Colorway**

- **Equalizer — 10-Band Pro EQ + Earbuds 6-Band (`0x010F` / `0x0406` / `0x0122` / `0x0418`)**
  - **Phone-Side Pro EQ (`DynamicsProcessing`):** 10 bands (`31 Hz`–`16 kHz`, `±12 dB`, `0.5 dB` steps), preamp + auto-preamp, anti-clip limiter, Global / per-app session modes, auto-enables only when T310 is connected, and auto-flattens earbuds EQ to avoid double boosting
  - **8 curated Pro presets with descriptions:** *T310 Fix*, *Poweramp Techno*, *Clean Sub-Bass*, *Vocal Clarity*, *Rock / Live*, *Harman-Inspired*, *Late-Night Smooth*, and *Flat*
  - **Earbuds 6-band firmware EQ:** Built-in presets (*Nature Balance*, *Bass Boost*, *Clear Vocals*, *Clear Bass*) with descriptions, **6 one-tap T310 community presets**, and up to **3 custom profiles** (`50, 250, 1k, 4k, 8k, 16k Hz`, `±6 dB`) stored directly on the earbuds

- **Touch Gesture Customization (`0x0108` / `0x0401`)**
  - **Disable All Gestures** master toggle with automatic backup & one-tap restore (leaves hardwired hold-both-buds factory reset active)
  - Cleanly grouped into **Left** and **Right** sections with exact T310-supported actions:
    - **Double Tap:** Play/Pause, Next Track, Voice Assistant, None
    - **Triple Tap:** Previous Track, Next Track, Game Mode, Voice Assistant, None
    - **Touch & Hold:** Switch Noise Control, Voice Assistant, Game Mode, None
  - **Switch Noise Control Modes** cycle mask (`0x010C [02 01]` / `0x0404 [02 01 mask]`): choose any 2 or 3 of Noise Cancellation, Off, and Transparency

- **Spatial & Audio**
  - **Spatial Audio** (`0x1B`)
  - **Game Mode** (`0x06`)
  - **Volume Enhancer** (`0x0110` / `0x0407`)

- **Dual Device (`0x0112` / `0x040B`)**
  - **Dual-Device Connection** toggle (`0x11`)
  - Paired devices list with connect / disconnect actions

- **Find Earbuds**
  - Two stereo Bluetooth A2DP modes: **Standard Chime** (pulsing locator tone with 2 s fade-in) and **High Pitch (Max)** (boosted, compressed `20 KB` looping locator tone with `+3 dB` `LoudnessEnhancer`)
  - **Ring Both**, **Ring Left**, **Ring Right**, and **Stop Ringing** with temporary max media volume and automatic restore on stop/disconnect/30 s timeout
  - Temporarily disables Spatial Audio while isolating L/R so DSP doesn't bleed across ears
  - Refuses to play if Bluetooth audio isn't connected (won't blast phone speakers)

- **Usage Stats (Local-Only & Strictly Capped)**
  - Daily listening time (last 7-day chart), session count, last connected/disconnected timestamps, battery history, and estimated drain rate
  - Hard-capped in `SharedPreferences` (`180` days, `120` sessions, `240` battery samples → **~30–40 KB max forever**)

- **Home-Screen Widgets, Quick Settings Tile & Adaptive Icon**
  - Three Light/Dark-adaptive widgets — all using **`Realme T310`** as the OS-managed widget label:
    - **`2×2`:** Color-matched earbuds with live L/R battery bars
    - **`4×2`:** Case & L/R batteries, color-matched earbuds, and interactive **Noise Cancel / Normal Mode / Transparency** pills
    - **`2×1`:** Minimal pill capsule with circular L/R battery progress rings, live monospace `%`, and custom TWS silhouette icon
  - **Quick Settings tile** cycling ANC → Transparency → Normal
  - **Adaptive + Material You / Monet monochrome icon** (with transparent separator cutouts + full `mdpi`–`xxxhdpi` legacy/round mipmaps)
  - Optional collapsed **Diagnostics** panel under **Settings** (Capability Matrix, Raw Command Tester, TX/RX Hex Trace)

---

## Verified Protocol Details (FW `1.1.0.45`)

Speaks the OPPOv1 / realme `"TL"` protocol over standard Bluetooth **RFCOMM / SPP** (`00001101-0000-1000-8000-00805F9B34FB`, with fallback to `0000079A-D102-11E1-9B23-00025B00A5A5`):

```text
frame:   AA <varint len> 00 00 <packet>                 (len = packet length + 2)
packet:  <cmd u16 LE> <seq u8> <payloadLen u16 LE> <payload>
```

Verified on real **realme Buds T310 (FW `1.1.0.45`)** — abilities bitmap `0x8100`: `BF 1F 5A 20 45 04 40 00`

| Command | Response | Purpose |
|---|---|---|
| `0x0100` | `0x8100` | Hello / Abilities bitmap |
| `0x0105` | `0x8105` | Firmware version (`1.1.0.45`) |
| `0x0106` | `0x8106` | Battery (`<count> (<type> <level \| charging<<7>)…`, 1=L, 2=R, 3=Case) |
| `0x0108` / `0x0401` | `0x8108` / `0x8401` | Read / Set touch gestures |
| `0x0109` | `0x8109` | In-ear worn status |
| `0x010B` | `0x810B` | Device colorway (`00 01 01 01` = White, `00 0A` = Lavender) |
| `0x010C` / `0x0404` | `0x810C` / `0x8404` | Read / Set noise control & ANC cycle mask |
| `0x010D` / `0x0403` | `0x810D` / `0x8403` | Read / Set feature switches (`0x06`, `0x09`, `0x11`, `0x1A`, `0x1B`, etc.) |
| `0x010F` / `0x0406` | `0x810F` / `0x8406` | Read / Select EQ preset |
| `0x0110` / `0x0407` | `0x8110` / `0x8407` | Volume enhancer |
| `0x0112` / `0x040B` | `0x8112` / `0x840B` | Dual-device paired list & actions |
| `0x0122` / `0x0418` | `0x8122` / `0x8418` | List / Add / Modify / Delete custom EQ profiles |
| `0x0204` | — | Unsolicited push updates (battery, noise mode, devices) |

---

## Build & Install

### Option A: Fast offline build (`build-apk.sh`)
Requires OpenJDK 17 and Android SDK 34 (`platforms/android-34` + `build-tools/34.0.0`):

```bash
./build-apk.sh
adb install -r Realme-T310-X.apk
```

A persistent `debug.keystore` is created locally (git-ignored) so future upgrades keep your data intact.

### Option B: Android Studio / Gradle
Open this repository root in Android Studio (`compileSdk 34`, `minSdk 28`, `targetSdk 34`, Java 8 source compatibility).

### Protocol Unit Tests
```bash
javac -d /tmp/t310-test \
  app/src/main/java/dev/t310companion/Battery.java \
  app/src/main/java/dev/t310companion/Protocol.java \
  app/src/test/java/dev/t310companion/ProtocolTest.java
java -cp /tmp/t310-test dev.t310companion.ProtocolTest
```

### Installing on Any Android 9+ Phone
1. Download or build `Realme-T310-X.apk` and sideload it (allow *Install unknown apps*).
2. Pair your **realme Buds T310** in Android Bluetooth settings.
3. Close **realme Link** if it is running (only one control connection is allowed at a time).
4. Open **Realme T310 X** and grant **Nearby devices / Bluetooth** permission (plus **Notifications** if using the background widget updater or low-battery alerts).
5. On **MIUI / HyperOS**, set **Battery saver → No restrictions** for uninterrupted live widget updates.

---

## Project Structure

```text
app/src/main/
├── java/dev/t310companion/
│   ├── Protocol.java          # OPPOv1 / realme TL varint framing & decoders
│   ├── Link.java              # Single-socket RFCOMM/SPP worker & trace log
│   ├── T310App.java           # Shared state, live polling, colorway persistence
│   ├── MainActivity.java      # Offline WebView bridge & native intents
│   ├── BudsWidgetSmall.java   # 2×2 color-synced light/dark home-screen widget
│   ├── NoiseTile.java         # Quick Settings tile (ANC -> Transparency -> Normal)
│   ├── StatusService.java     # Quiet connectedDevice service for live widget sync
│   ├── BluetoothReceiver.java # ACL & A2DP connect/disconnect monitor
│   ├── FinderTone.java        # Stereo A2DP locator chime with volume restore
│   ├── ProEqEngine.java       # 10-band DynamicsProcessing DSP, preamp & limiter
│   ├── ListeningLog.java      # Capped local-only usage & battery history logger
│   ├── Battery.java           # Nullable battery model
│   ├── Modes.java             # Noise-control labels
│   └── LastCrash.java         # Local crash capture helper
├── assets/web/                # Pure-black AMOLED UI + T310 colorway PNG assets
└── res/                       # Adaptive/Monet icons, mipmaps, widget & theme XMLs
```

---

## Credits & License

- Android architecture inspired by [samiifound/Earshot](https://github.com/samiifound/Earshot) (MIT)
- T310 RFCOMM/SPP protocol reference from [madesh-ops/realme-buds-control](https://github.com/madesh-ops/realme-buds-control) (MIT)
- Developed by [Ashish](https://github.com/ashishsnair) · Licensed under [MIT](LICENSE)
