# DP Installer（DP安裝器）

English ｜ [繁體中文](README.md)

Install openpilot or any fork onto a comma device from an Android phone over USB. The phone acts as the USB host and talks ADB — no computer needed.

> This is not an official comma.ai product and is not affiliated with comma.ai. openpilot is comma.ai's open-source project (MIT license).

## Supported devices
- comma 3 (tici)
- comma 3X (tizi)
- comma 4 (mici)

## Download
Get the latest APK from [Releases](../../releases) (named `DP-Installer-vX.apk`); each release ships a `.sha256` to verify the file.
Allow installing from unknown sources on your phone.

## Phone setup
After plugging in the device, pull down the notification shade → "USB preferences" → set "USB controlled by" to "This device" (so the phone is the USB host).

## Two ways to connect
**Method 1 (normal) — a device already set up**
1. Boot the device, then plug in the phone.
2. Settings → Developer → turn on ADB (if already on, turn it off then on).
3. Settings → Device → Reboot, then tap "Connect" once it's up.

**Method 2 (new / reflashed)**
On the system setup "Connect to Wi-Fi" screen, pick Wi-Fi and enter the password — then plug in the phone and install directly, without finishing setup.

The download goes over the device's own Wi-Fi, so connect it to a network first (a phone hotspot works).

## How it works
The app uses the phone to look up the GitHub branch and the required AGNOS version, then the device downloads it with git into a staging area (your current openpilot is untouched). If a different AGNOS is needed, it is flashed to the spare slot only with your consent; tap "Switch" to move to the new version and reboot; roll back anytime under "Backup & restore". The UI is bilingual and follows the phone's system language.

## Risk disclaimer
This app writes to system partitions and can flash AGNOS. Flashing carries risk; in the worst case you may need to reflash from a computer at flash.comma.ai (which wipes all data). **Use at your own risk** and make sure you understand each step. The author and comma.ai are not responsible for any damage.

## Building
A standard Android Gradle project with no third-party dependencies:

```
./gradlew assembleDebug      # debug build
./gradlew assembleRelease    # release build (needs signing env vars)
```

Pushing a commit auto-builds a debug APK (GitHub Actions); pushing a `v*` tag auto-builds the release and publishes it to Releases.

## Credits & license
- © 2026 herizon1054
- Icon: eFiniLan
- License: [MIT](LICENSE)
- Development & testing notes: [docs/DEV-NOTES.md](docs/DEV-NOTES.md)
