# Changelog

All notable changes to **TeleDrive** (by **KaleuOtt**) are documented in this file.

## [1.7.0] - 2027-01-01
### Added
- Per-folder backup option **"Delete local files after backup"** (disabled by default, requires explicit confirmation, and verifies upload confirmation + SHA-256 match before deleting via SAF).
- Multi-file sharing (`ACTION_SEND_MULTIPLE`) from the bulk selection bar.
- Folder sharing (including subfolders) in two modes: **as a collection** or **as a streaming ZIP archive** (`SharePackager`).
- Public GitHub readiness: `.gitignore`, `local.properties.example`, `README.md`, `CHANGELOG.md`, `CONTRIBUTING.md`, `DEPENDENCIES.md`, `NOTICE`, and `RELEASE_NOTES_v1.7.0.md`.

### Changed
- Completed operational decoupling from legacy channel/index naming: TeleDrive exclusively creates and uses the `"TeleDrive"` channel and `teledrive-indice.json` (`"app": "teledrive"`).
- Updated `versionName` to `1.7.0` and `versionCode` to `12`.
- Clarified private Telegram link sharing label (`https://t.me/c/...`).

## [1.0] - 2026-12-29
### Added
- Official **TeleDrive** branding, UI strings, `Downloads/TeleDrive` paths, and adaptive/legacy Android launcher icons.
- Safe SHA-256-verified local catalog migration into `filesDir/TeleDrive/` preserving conflicts without overwriting newer files.
- APK package icon extraction for `.apk` thumbnails.

### Fixed
- Thumbnail fallback for non-media files (such as `.pdf` and `.apk`) now renders the file extension's own icon instead of a generic image icon.

## [0.20] - 2026-12-29
### Added
- Stabilization, audit, and optimization pass: R8 minification (`isMinifyEnabled = true`), resource shrinking, `org/bouncycastle/pqc/**` exclusion, and ABI splits (`arm64-v8a`, `armeabi-v7a`, `universal`).
- Universal File Viewer (PDF search, Office/ODF/EPUB/RTF/MD, spreadsheets, presentations, syntax-highlighted code/text, archive explorer, OpenGL ES 2.0 3D viewer).
- Stability and performance fixes across `BackupWorker`, `DownloadManager`, `TdClient` (`FLOOD_WAIT` parsing), batched `statCache`, notification throttling, and memory-bounded LRU caches.
