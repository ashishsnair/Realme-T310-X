# Security Policy

## Supported Versions

| Version | Supported |
|---|---|
| `1.2.x` | Yes |
| `< 1.2.0` | No |

## Security Architecture

Realme T310 X is designed to be offline and minimal:

- **No network permissions:** `AndroidManifest.xml` requests no `INTERNET`, location, or external storage permissions (only Bluetooth, foreground/notification, and normal offline `MODIFY_AUDIO_SETTINGS` for the optional Pro EQ).
- **Local storage only:** Preferences, listening stats, and battery history stay on-device in private `SharedPreferences` (`MODE_PRIVATE`, `android:allowBackup="false"`).
- **Hardened offline WebView:** Only bundled assets under `appassets.androidplatform.net` are served, with a strict Content Security Policy, disabled file/content/DOM storage access, path traversal checks, `textContent` rendering for untrusted Bluetooth strings, and an exact external URL allowlist (`https://github.com/ashishsnair`).
- **Bounded Bluetooth parsing:** Incoming RFCOMM/SPP frames enforce maximum frame and buffer limits (`64 KB` / `128 KB`) to prevent oversized-frame memory exhaustion.
- **Immutable intents & protected receivers:** All `PendingIntent`s use `FLAG_IMMUTABLE`; `StatusService` is non-exported; `NoiseTile` requires `BIND_QUICK_SETTINGS_TILE`; `BluetoothReceiver` validates an explicit system-broadcast action allowlist.

## Reporting a Vulnerability

If you discover a security issue in Realme T310 X, please report it privately via **GitHub Security Advisories** at:

https://github.com/ashishsnair/Realme-T310-X/security/advisories/new

Please include:
- App version and Android version
- Device / firmware version (if Bluetooth-related)
- Steps to reproduce or a minimal proof of concept

You can expect an acknowledgment within a few days and a fix once verified.
