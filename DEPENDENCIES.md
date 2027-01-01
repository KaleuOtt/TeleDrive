# Dependencies & Licenses

Direct dependencies declared in `app/build.gradle.kts`, their known licenses, and distribution notes.

| Dependency | Purpose | License | Notes |
| :--- | :--- | :--- | :--- |
| `androidx.compose:*` (BOM `2024.06.00`) | Declarative UI (Jetpack Compose / Material 3) | Apache License 2.0 | Preserve attribution/notices. |
| `androidx.activity:activity-compose:1.9.1` | Activity + Compose integration | Apache License 2.0 | Standard AndroidX. |
| `androidx.lifecycle:*:2.8.4` | ViewModel and lifecycle-aware state | Apache License 2.0 | Standard AndroidX. |
| `androidx.core:core-ktx:1.13.1` | Android Kotlin utilities | Apache License 2.0 | Standard AndroidX. |
| `androidx.media3:media3-exoplayer:1.4.1` / `media3-ui:1.4.1` | Video and audio playback | Apache License 2.0 | Standard AndroidX Media3. |
| `androidx.work:work-runtime-ktx:2.9.1` | Scheduled background backups | Apache License 2.0 | Standard AndroidX WorkManager. |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1` | Asynchronous concurrency | Apache License 2.0 | Standard Kotlin Coroutines. |
| `io.github.tdlib-android:core:0.1.1` | Telegram client (TDLib for Android) | **BSL-1.0** (TDLib upstream) | Boost Software License 1.0 requires preserving copyright notices in source distributions. |
| `com.tom-roush:pdfbox-android:2.0.27.0` | PDF text extraction/search | Apache License 2.0 | Brings BouncyCastle (MIT) transitively; unused PQC tables are excluded from packaging. |
| `org.apache.commons:commons-compress:1.26.2` | `7z`, `tar`, `gz`, `bz2`, `xz` archives | Apache License 2.0 | Preserve attribution/notices. |
| `org.tukaani:xz:1.9` | XZ/LZMA compression support | Public Domain | No redistribution restrictions. |
| `com.github.junrar:junrar:7.5.5` | RAR v4 archive extraction | **UnRAR License** | Allows extraction/reading only; prohibits reimplementing RAR compression algorithms. |
| `junit:junit:4.13.2` *(test)* | JVM unit tests | Eclipse Public License 1.0 | Test scope only (not bundled in APK). |
| `org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1` *(test)* | Coroutine unit tests | Apache License 2.0 | Test scope only. |
| `org.json:json:20240303` *(test)* | JSON parsing in JVM tests | JSON License | Test scope only. |

> **Licensing recommendation:** because `junrar` carries UnRAR License terms (extraction only), choose the final repository license carefully after confirming whether you intend to redistribute the app source under `Apache-2.0` / `MIT` (linking `junrar` as a separate dependency) or another license. See [NOTICE](NOTICE) for third-party attributions.
