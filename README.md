# TeleDrive

**TeleDrive — Your files, your drive.**

Created by **KaleuOtt**.

---

## Overview

**TeleDrive** is an Android application that uses your own **Telegram** account as remote cloud storage infrastructure, delivering a familiar personal drive experience on mobile.

The project was **conceptually inspired** by desktop tools that mount remote storage services as virtual drives, allowing users to browse, organize, and access files as if they were on a local disk.

> **Independence notice:** TeleDrive is an independent project created by **KaleuOtt**. It is **not affiliated with, endorsed by, or officially connected to** Telegram or any of the applications that served as conceptual inspiration.

---

## Features

* **Virtual files and folders:** directory browsing with breadcrumbs, name and cached-content search, type and extension filters, multi-field sorting, bulk selection, favorites, folder shortcuts, 30-day virtual trash (without automatically deleting remote Telegram messages), hidden items, and duplicate detection.
* **Parallel transfers:** up to 7 concurrent deduplicated uploads (configurable), independent concurrent downloads, pause/resume, prioritization, optional speed cap, persistent history, and foreground service notifications.
* **Smart backup:** scheduled backups via `WorkManager`, multiple SAF source folders, **SHA-256** integrity verification and deduplication, exclusion filters (extensions and size limits), version history, and an optional per-folder **"Delete local files after backup"** toggle (disabled by default, requires confirmation, and only deletes after Telegram upload confirmation + SHA-256 verification).
* **Complete sharing:** share original single files, multiple selected files (`ACTION_SEND_MULTIPLE`), or entire folders (including subfolders) either **as a collection** or **as a streaming ZIP archive** (`SharePackager`), plus copy private Telegram links (`https://t.me/c/...`).
* **Universal File Viewer:** automatic format detection via extension, MIME type, and magic bytes with built-in viewers for images, video/audio (Media3 ExoPlayer), PDFs (`PdfRenderer` + text search via `pdfbox-android`), documents (`docx`, `odt`, `epub`, `rtf`, `md`), spreadsheets (`xlsx`, `ods`, `csv`, `tsv`), presentations (`pptx`, `odp`), code/text with syntax highlighting, archives (`zip`, `apk`, `7z`, `tar`, `gz`, `bz2`, `xz`, `rar` v4), and 3D models (`obj`, `stl`, `ply`, `glb`).
* **Smart thumbnails:** real previews for photos, videos, PDF page 1, and Android `.apk` package icons, with automatic fallback to extension-specific icons when a preview cannot be generated.
* **Offline & privacy:** cached index and thumbnails for offline browsing, optional PIN and biometric app lock, and direct device-to-Telegram communication via TDLib with no third-party backend servers.

---

## Tech Stack

* **Language & UI:** Kotlin, Jetpack Compose, Material 3
* **Telegram Client:** TDLib (`io.github.tdlib-android:core:0.1.1`)
* **Media:** AndroidX Media3 ExoPlayer (`1.4.1`)
* **Background Work:** AndroidX WorkManager (`2.9.1`)
* **Documents & Archives:** `pdfbox-android` (`2.0.27.0`), Apache `commons-compress` (`1.26.2`), `xz` (`1.9`), `junrar` (`7.5.5`)
* **Testing:** JUnit 4, `kotlinx-coroutines-test`, `org.json`

---

## Requirements

* **Android Studio** (recommended) or CLI with **JDK 17 or 21**
* **Android SDK 34** (`compileSdk = 34`, `minSdk = 29`, `targetSdk = 34`)
* Telegram API credentials (`api_id` and `api_hash`) from https://my.telegram.org

---

## Setup & Configuration

1. Clone the repository:
   ```bash
   git clone https://github.com/KaleuOtt/TeleDrive.git
   cd TeleDrive
   ```
2. Copy the configuration template:
   ```bash
   cp local.properties.example local.properties
   ```
3. Fill in `local.properties`:
   * `sdk.dir` (usually populated automatically by Android Studio);
   * `tg.api_id` and `tg.api_hash` from your Telegram developer account;
   * *(Optional, for signed Release builds)* `keystore.file`, `keystore.password`, `keystore.alias`, and `keystore.aliasPassword`.

> **Security:** never commit `local.properties` or any `.jks` / `.keystore` files. They are excluded by `.gitignore`.

---

## Build & Test

Run unit tests and build Release APKs + AAB:

```bash
./gradlew :app:clean :app:testReleaseUnitTest :app:assembleRelease :app:bundleRelease
```

On Windows PowerShell:

```powershell
.\gradlew.bat :app:clean :app:testReleaseUnitTest :app:assembleRelease :app:bundleRelease
```

Generated artifacts:
* `app/build/outputs/apk/release/app-universal-release.apk` (`arm64-v8a` + `armeabi-v7a`)
* `app/build/outputs/apk/release/app-arm64-v8a-release.apk` (64-bit Android)
* `app/build/outputs/apk/release/app-armeabi-v7a-release.apk` (32-bit Android)
* `app/build/outputs/bundle/release/app-release.aab` (Android App Bundle)

---

## Known Limitations

* **Private Telegram links only:** links generated from private channels (`https://t.me/c/...`) require access to the channel inside Telegram. Public web links are not supported without external hosting/backend infrastructure.
* **RAR5 / encrypted archives:** `junrar` supports unencrypted RAR v4 archives; RAR5 or password-protected archives require an external app.
* **Legacy binary Office formats (`.doc`, `.xls`, `.ppt`):** handled via hex inspector / external app fallback.
* **No OCR on scanned PDFs:** PDF text search requires an embedded text layer.
* **Physical device verification:** automated JVM unit tests pass, but full runtime verification on physical Android devices (TDLib login, SAF permissions, WorkManager cold starts, R8 viewer behavior) should be performed for each release.

---

## Privacy & Security

* TeleDrive connects directly from your Android device to Telegram's official servers using TDLib.
* Your files, sessions, and backups are never sent to any external developer-controlled server.
* The app does **not** automatically delete remote files from Telegram when items are moved to virtual trash.
* Local auto-delete after backup is **off by default**, configured per folder, and checks SHA-256 integrity before deleting any local file.

---

## Vibe Coding

TeleDrive was built by **KaleuOtt** using AI-assisted software development (*vibe coding*) — combining human direction, product requirements, architecture decisions, testing, and review with AI coding assistance to iterate rapidly and thoroughly.

---

## Credits & Licensing

* Created by **KaleuOtt**.
* Third-party libraries and license notices are documented in [DEPENDENCIES.md](DEPENDENCIES.md) and [NOTICE](NOTICE).
* **Project License:** pending final selection by the author (all rights reserved until a `LICENSE` file is added).
