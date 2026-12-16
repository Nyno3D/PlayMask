<div align="center">

<img src="app/src/main/ic_launcher-playstore.png" width="120" height="120" alt="PlayMask Logo" />

# 🎭 PlayMask

**A modern Material You Android package installer with Google Play Store (`com.android.vending`) spoofing via Shizuku & Sui.**

[![Android](https://img.shields.io/badge/Platform-Android%2011%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://www.android.com/)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![Shizuku](https://img.shields.io/badge/Powered%20by-Shizuku%20%2F%20Sui-009688?style=for-the-badge)](https://shizuku.rikka.app/)
[![Release](https://img.shields.io/badge/Release-v1.0.0-blue?style=for-the-badge&logo=github)](https://github.com/Nyno3D/PlayMask/releases)

[Features](#-features) • [Requirements](#-requirements) • [How It Works](#-how-it-works) • [Installation](#-installation) • [Credits](#-credits)

</div>

---

## 💡 Why PlayMask?

Many Android apps and games check their installation source (`getInstallSourceInfo`) at launch and block sideloaded packages with screens like *"Get this app from Google Play"*.

**PlayMask** solves this cleanly without modifying APKs or breaking signatures: it creates a privileged `PackageInstaller` session through **Shizuku** or **Sui** and declares `com.android.vending` as the originating installer.

---

## ✨ Features

- 🎭 **Play Store Origin Spoofing** — Registers `com.android.vending` as the installer package for any sideloaded app.
- 📦 **Multi-Format Support (`.apk`, `.xapk`, `.apkm`)** — Extracts split APKs using Central Directory parsing (`ZipFile`) and automatically matches your device's CPU architecture (`arm64-v8a`, etc.).
- 🧩 **Granular Bundle Component Selector** — Pick exactly which language splits, `.obb` data files, and screen density splits to install from `.xapk`/`.apkm` bundles while keeping required base and architecture splits locked.
- 🎮 **Automatic `.obb` Data Installation** — Detects `.obb` expansion files bundled inside `.xapk` game archives and deploys them directly to `/storage/emulated/0/Android/obb/<package>/`.
- 🔍 **Pre-Install Package Preview** — Displays a Material 3 bottom sheet with the app icon, label, package name, dynamic total size, and version diff (`v1.4.0 → v1.4.2`), automatically flagging **Updates**, **Reinstalls**, or **Downgrades**.
- ✅ **Post-Install Source Verification** — Queries `PackageManager.getInstallSourceInfo()` immediately after installation to confirm `com.android.vending` is recorded by Android.
- ⚙️ **Advanced `pm install` Flags** — Persistent toggles for:
    - **Allow Downgrade (`-d`)** — Install an older version over a newer one (with one-tap auto-enable when a downgrade is detected).
    - **Bypass Low Target SDK (`--bypass-low-target-sdk-block`)** — Install legacy APKs blocked on Android 14+.
    - **Grant Runtime Permissions (`-g`)** — Automatically grant requested permissions upon installation.
- ⚡ **"Open With" & Share Integration** — Tap any `.apk`, `.xapk`, or `.apkm` directly from your file manager or browser, with an optional toggle to skip the preview sheet for instant installs.
- 🔄 **Built-in OTA Updater** — Checks GitHub Releases automatically on startup (or manually from the Info dialog) and installs new updates directly via Shizuku/Sui.
- 🕒 **Recent Installation History** — Keeps track of your latest installed packages with quick **Open** and **Uninstall** shortcuts.
- 🎨 **Material You & AMOLED Pure Black** — Dynamic wallpaper theming paired with an optional `#000000` pure black dark mode.
- 🌍 **Multilingual (6 Languages)** — Full support with an in-app language switcher for **English (`en-US`)**, **Italian (`it-IT`)**, **Spanish (`es-ES`)**, **French (`fr-FR`)**, **German (`de-DE`)**, and **Portuguese (`pt-BR`)**.

---

## 📋 Requirements

1. **Android 11 or higher** (Android 13+ recommended for Material You & per-app language).
2. One of the following privilege providers:
    - [**Shizuku**](https://github.com/RikkaApps/Shizuku) running via Wireless Debugging (no root required) or Root.
    - [**Sui**](https://github.com/RikkaApps/Sui) (Zygisk module for KernelSU / Magisk) for automatic boot-time availability.

---

## 🛠️ How It Works

PlayMask binds an isolated **AIDL `UserService`** (`InstallUserService`) through the Shizuku/Sui Binder API to execute native `PackageManager` session commands with `shell` (`UID 2000`) privileges:

```bash
pm install-create -r -i com.android.vending [-d] [--bypass-low-target-sdk-block] [-g]
pm install-write -S <bytes> <session_id> <split_name> -
pm install-commit <session_id>
```

Because `com.android.vending` is passed at session creation time (`-i`), Android's system `PackageManager` records Google Play Store as the official installer source without needing Xposed hooks or APK patching.

---

## 📥 Installation

1. Download the latest `app-release.apk` from the [**Releases**](https://github.com/Nyno3D/PlayMask/releases) page.
2. Install the APK on your device.
3. Open **PlayMask** and grant **Shizuku / Sui** permission when prompted.

---

## 👤 Credits

<div align="center">

Created with ❤️ by **Nyno**

[![GitHub](https://img.shields.io/badge/GitHub-Nyno3D-181717?style=for-the-badge&logo=github&logoColor=white)](https://github.com/Nyno3D)
[![Instagram](https://img.shields.io/badge/Instagram-@nyno__3d-E4405F?style=for-the-badge&logo=instagram&logoColor=white)](https://instagram.com/nyno_3d)

</div>