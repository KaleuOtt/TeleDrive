# Contributing to TeleDrive

Thank you for your interest in contributing to **TeleDrive**, created by **KaleuOtt**!

## Guidelines

1. **Security & privacy first:** never commit `local.properties`, `tg.api_id`, `tg.api_hash`, tokens, TDLib sessions, `.jks`/`.keystore` files, personal logs, or databases.
2. **Preserve user data:** changes to backup, catalog indexing, or local storage must preserve user files and never delete remote Telegram messages automatically.
3. **Keep dependencies lean:** avoid adding unnecessary libraries; always document licenses and APK size impact.
4. **Compatibility:** keep `minSdk = 29` and avoid breaking existing installations (`applicationId` must remain compatible).

## Pull Request Workflow

1. Fork the repository and create a branch:
   ```bash
   git checkout -b fix/short-description
   ```
2. Set up `local.properties` following [README.md](README.md).
3. Make focused changes following `kotlin.code.style=official`.
4. Run unit tests and a Release build:
   ```bash
   ./gradlew :app:testReleaseUnitTest :app:assembleRelease
   ```
5. Open a Pull Request clearly describing the change, motivation, and verification steps.

## Reporting Bugs

Please include:
- TeleDrive version (e.g., `1.7.0`)
- Android version and device model
- Steps to reproduce
- Relevant error message (**strip** phone numbers, private file names, and personal data before posting logs).
