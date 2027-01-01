# DroidVirt — Rootless Android QEMU Emulator with GSI & Hot-Patch Support

[中文说明 README](README.md) · [GitHub Releases](https://github.com/2926932909-hue/DroidVirt/releases)

![Release](https://img.shields.io/github/v/release/2926932909-hue/DroidVirt?style=flat-square&color=2ea44f)
![Downloads](https://img.shields.io/github/downloads/2926932909-hue/DroidVirt/total?style=flat-square&label=Downloads)
![Android](https://img.shields.io/badge/Android-7.0%2B%20(arm64)-3DDC84?style=flat-square&logo=android&logoColor=white)

> **Run another Android system inside your unrooted Android phone.**
> DroidVirt is a rootless QEMU virtual machine app (Android 7.0+, arm64-v8a) that boots independent kernels, attaches GPT/virtio disks, imports **GSI system images (Android 10–17)**, roots the guest with Magisk, and applies **online hot-patches without reinstalling the APK**.

## Download

- **[Download DroidVirt v1.2.0 APK](https://github.com/2926932909-hue/DroidVirt/releases/download/v1.2.0/DroidVirt-v1.2.0-release.apk)** (~32 MB, `arm64-v8a`)
- SHA-256: `dc1c6cea9a58904c4bfcb8316de800bd58dd6f3511a80107a3c77870febb11bc`

## Highlights

- **Host stays unrooted**: Runs bundled QEMU 11 binaries from `nativeLibraryDir` under normal Android app permissions (multi-thread TCG when `/dev/kvm` is unavailable). Root, if enabled, exists only inside the virtual machine.
- **Independent kernel boot & disk mounting**: Mount `boot`, `init_boot`, `vendor_boot`, `vbmeta`, `dtbo`, plus virtio disks `vda` (base qcow2), `vdb` (userdata), and `vdc+` (extra images). Pure-Java LZ4-legacy ramdisk merge + bootconfig builder for Android 14+ ramdisk layouts.
- **GSI import via official base + third disk (`vdc`)**: GSI `system.img` is attached unmodified as `/dev/block/vdc` alongside a complete UEFI base `vda.qcow2`. Boot via GRUB `Advanced options → Boot GSI from /dev/block/vdc`. Follows the standard rule **base Android version ≤ GSI Android version**. Switching GSIs? Do a Factory Reset or toggle SELinux Permissive from the GRUB menu.
- **Online hot-patching (no APK reinstall)**: `PatchManager` downloads Base64-encoded DEX patches from `patches/manifest.json` (SHA-256 verified, marked read-only for Android 14/15 compatibility) and loads them with `DexClassLoader` into four live hooks: `cmdline`, `qemuInput`, `qemuArgs`, and `fstab`. Local `.b64` patch import via SAF is also supported.
- **Magisk inside the VM**: Bundled Magisk v31.1 ARM64 binaries and `boot_patch.sh` can patch stock boot images on-device, or you can import an already-patched boot and toggle Root on/off per VM.
- **Multi-instance & built-in VNC**: Per-VM CPU/memory/disk sizing and ports, with a built-in pure-Java VNC viewer (touch and soft keyboard support).

## Quick Start (GSI)

1. Install the APK from Releases.
2. Use **导入 GSI 镜像** (Import GSI) to download/import a LineageOS QEMU base (`vda.qcow2`) or import your GSI `system.img` onto `vdc`.
3. Keep **UEFI** boot mode and power on. From GRUB choose `Advanced options` → `Boot GSI from /dev/block/vdc`.
4. Recommended base build: [jqssun/android-lineage-qemu](https://github.com/jqssun/android-lineage-qemu/releases).

## Compatibility Notes

- Designed for **GSI images (Android 10–17)** and **QEMU `virt` builds** (such as LineageOS for QEMU).
- Physical-device OEM kernels (legacy Linux 3.x kernels tied to Exynos/MTK/MSM board memory maps and proprietary GPUs) generally **cannot** boot on QEMU's generic `virt` machine, regardless of command-line tweaks. Use a GSI instead for legacy ROM ports.
- First boot under TCG software emulation can take several minutes.

## Building from Source

- JDK 17, Android SDK 34, Gradle 8.9 (AGP 8.5.2). Prebuilt native libraries and edk2 firmware are included in `app/src/main`.
- Create `local.properties` with `sdk.dir=...` and point `signingConfigs.release` in `app/build.gradle` to your own keystore (or remove that line to build debug).
- Run `./gradlew testDebugUnitTest assembleRelease`.

## License

GPL-3.0-or-later for project code; bundled components retain their respective licenses (QEMU GPL-2.0+, edk2 BSD-2-Clause, Magisk GPL-3.0).
