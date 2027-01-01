# TeleDrive v1.7.0

**TeleDrive — Your files, your drive.**
Created by **KaleuOtt**.

## Highlights
- **Full TeleDrive independence:** exclusively creates and uses the `TeleDrive` channel and `teledrive-indice.json` catalog format.
- **Per-folder auto-delete after backup:** optional toggle per source folder (**disabled by default**) with explicit confirmation and mandatory SHA-256 verification before removing local files via SAF.
- **Complete sharing:** share single original files, multiple selected files (`ACTION_SEND_MULTIPLE`), or entire folders (including subfolders) either **as a collection** or **as a streaming ZIP archive**.
- **APK icons & extension fallbacks:** real icon extraction for `.apk` thumbnails and proper extension icons when previews are unavailable.
- **Optimized Release builds:** R8 minification, resource shrinking, and per-ABI splits (`arm64-v8a`, `armeabi-v7a`, and `universal`).

## Included Artifacts
- `app-universal-release.apk` — Universal APK (`arm64-v8a` + `armeabi-v7a`)
- `app-arm64-v8a-release.apk` — 64-bit Android (recommended for modern phones)
- `app-armeabi-v7a-release.apk` — 32-bit Android
- `app-release.aab` — Android App Bundle

## Notes
- Private Telegram links (`https://t.me/c/...`) require channel access inside Telegram.
- This release was verified via automated JVM unit tests and R8/zipalign/apksigner checks; physical device testing is recommended before broad distribution.
