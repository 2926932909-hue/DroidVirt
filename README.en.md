# DroidVirt Emulator — No-root VM · Android GSI · Hot Patches

**[中文说明 (Chinese README)](README.md)** · [Releases](https://github.com/2926932909-hue/DroidVirt/releases) · [Version Archive](archive/README.md) · [Changelog](CHANGELOG.md)

![Release](https://img.shields.io/github/v/release/2926932909-hue/DroidVirt?style=flat-square&color=2ea44f)
![Downloads](https://img.shields.io/github/downloads/2926932909-hue/DroidVirt/total?style=flat-square&label=Downloads)
![Android](https://img.shields.io/badge/Android-7.0%2B%20(arm64)-3DDC84?style=flat-square&logo=android&logoColor=white)
![License](https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square)

> Run another Android system inside your Android phone — **no root needed on the host phone**, and optional root *inside* the VM.
> Now ships with a **bilingual UI (Chinese / English)** that follows your system language automatically.

## ⬇️ Download (Latest Release)

- **Latest APK (v1.2.2, bilingual UI)**:
  **[Download DroidVirt-v1.2.2-release.apk](https://github.com/2926932909-hue/DroidVirt/releases/download/v1.2.2/DroidVirt-v1.2.2-release.apk)**
- Release notes & changelog: <https://github.com/2926932909-hue/DroidVirt/releases/tag/v1.2.2>
- SHA-256: `4bbd86a73656cc901b963ac83976fd8741001bf7aeaa216973c5993c234797fd`
- Requirements: **ARM64 (arm64-v8a)** phone, Android 7.0+; works without host root (tested around HyperOS / MIUI-style devices). Always prefer the release marked **Latest**.

## Bilingual UI (v1.2.2+)

- **Auto language**: Simplified Chinese is shown on Chinese system locales; **English is shown by default on all other system locales**.
- **Manual switch**: Tap **"EN / 中"** at the top-right of the home screen to choose *Follow system / 简体中文 / English*. The change applies immediately and is remembered.
- The localized UI covers the main VM list, creation/import dialogs, GSI import wizard, partition manager, one-tap Root, settings, user guide, VM console, patch manager, compatibility check report, and engine/import status messages.

## What it does

- **Full QEMU VM without host root**: runs bundled ARM64 QEMU with multi-threaded TCG software emulation when `/dev/kvm` is unavailable, isolated from the host OS.
- **Direct kernel boot + partition mounting**: mount `boot` / `init_boot` (stock or Magisk-patched), `vendor_boot`, `vbmeta`, `dtbo` and multiple disks (`vda`/`vdb`/`vdc`).
- **GSI import (Android 10–17)**: attaches raw `system.img` unchanged as a 3rd VirtIO disk (`vdc`) on a full QEMU UEFI base (`vda.qcow2`), booted via GRUB (`Boot GSI from /dev/block/vdc`). Version rule: **base Android version ≤ GSI Android version**.
- **Online hot patches without reinstalling the APK**: pull DEX patches from `patches/manifest.json` with parallel multi-mirror racing and SHA-256 verification (**no token needed** for the public repo), or import `.b64` patches locally offline.
- **One-tap Magisk root inside the VM**: bundles Magisk v31.1 ARM64 tools, or import a boot.img patched with the official Magisk app. Root never affects the host phone.

## Quick start

1. **Base image**: In the app tap *Import GSI* (or *Import Package*) and import a LineageOS `virt` arm64 base package:
   `https://github.com/jqssun/android-lineage-qemu/releases/latest/download/lineage_virtio_arm64only-ota.zip`
2. **GSI**: Pick a matching `system.img` (arm64, GSI Android version ≥ base Android version). Boot via *UEFI* mode and select `Advanced options` → `Boot GSI from /dev/block/vdc` in GRUB. For black screen or SELinux denials, use `Factory Reset` in Recovery or switch `Settings → SELinux → Permissive` in GRUB.
3. **Hot patches**: Open *Patch Manager* on the home screen → *Check / Update Patches*, or *Import Patch Locally* with a `.b64` file. Pulling patches from the public repository **requires no token**; v1.2.1+ races GitHub raw, gh-proxy and jsDelivr mirrors in parallel.

## Compatibility boundaries (please read first)

- **Great fit**: GSI images (Android 10–17), images built specifically for QEMU `virt` (e.g. LineageOS virt builds), testing Magisk / boot / fstab without touching the host phone.
- **Hard limit**: Stock ROMs built for one specific physical phone (proprietary Adreno/Mali GPU drivers, SoC-specific Linux 3.x kernels and physical fstab paths) cannot emulate their physical GPU on QEMU `virt` and often fail or show a black screen. Prefer **GSI + QEMU virt base** for those cases. Use the built-in *Image compatibility check* before booting an unfamiliar ROM.
- First TCG software-emulated boot may take several minutes — this is expected without `/dev/kvm`.

## Building from source

- JDK 17, Android SDK 34, Gradle 8.9 (AGP 8.5.2). Native `.so` and UEFI `.fd` files are prebuilt in the repository.
- Set `sdk.dir` in `local.properties` and run `gradle testDebugUnitTest assembleRelease` (19 JVM unit tests).
- Signing keys are not published; configure your own `signingConfigs.release` keystore to build a signed release APK.
- The v1.2.2 bilingual source changes are also attached on the v1.2.2 Release page as `DroidVirt-v1.2.2-source-changes.zip`.

## Feedback & License

- If you find this useful, a **⭐ Star** helps other GSI / flashing enthusiasts discover the project.
- For boot issues, open an [Issue](https://github.com/2926932909-hue/DroidVirt/issues) with image name/Android version, boot mode (`UEFI` / `KERNEL`), and the tails of `serial.log` and `qemu.log`.
- Third-party licenses: QEMU (GPL-2.0-or-later), edk2 (BSD-2-Clause), Magisk (GPL-3.0-or-later, © topjohnwu & contributors). Project code is licensed under GPL-3.0-or-later.
