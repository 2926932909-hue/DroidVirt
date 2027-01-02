# DroidVirt 安卓模拟器 · 免 Root 虚拟机 / GSI / 热补丁

**[English README](README.en.md)** · [Release 发布页](https://github.com/2926932909-hue/DroidVirt/releases) · [历史版本归档](archive/README.md) · [热补丁指南](docs/HOTPATCH_QUICKSTART.md)

![Release](https://img.shields.io/github/v/release/2926932909-hue/DroidVirt?style=flat-square&color=2ea44f)
![Downloads](https://img.shields.io/github/downloads/2926932909-hue/DroidVirt/total?style=flat-square&label=Downloads)
![Android](https://img.shields.io/badge/Android-7.0%2B%20(arm64)-3DDC84?style=flat-square&logo=android&logoColor=white)
![License](https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square)
![Stars](https://img.shields.io/github/stars/2926932909-hue/DroidVirt?style=flat-square)

> **把另一套安卓系统装进你的安卓手机：宿主手机无需 Root，虚拟机内部想 Root 就 Root。**
> 支持独立内核直启、分区镜像挂载、安卓 10–17 GSI 导入运行，以及**免重装在线热补丁**。  
> **中英双语界面**：默认跟随手机系统语言（中文系统显示中文，其他语言系统显示英文），也可在 App 首页右上角点「EN / 中」手动切换。  
> **Bilingual UI**: Follows system language by default (Chinese on Chinese locales, English elsewhere), or switch anytime via the "EN / 中" button on the main screen.

## ⬇️ 一键下载安装（推荐直接装最新 Release）

- **最新版 APK 直链下载（v1.2.2）**：
  **[点击下载 DroidVirt-v1.2.2-release.apk](https://github.com/2926932909-hue/DroidVirt/releases/download/v1.2.2/DroidVirt-v1.2.2-release.apk)**
- Release 发布页（含更新日志）：https://github.com/2926932909-hue/DroidVirt/releases/tag/v1.2.2
- **历史版本归档**（v1.0.0 起全部历史安装包与已知缺陷说明）：[archive/README.md](archive/README.md)
- 文件大小约 **32 MB**，仅支持 **ARM64（arm64-v8a）** 手机；安卓 7.0 及以上即可安装，**澎湃 OS / MIUI / ColorOS / OriginOS 等免 Root 环境均可尝试**。
- 完整性校验（SHA-256）：`4bbd86a73656cc901b963ac83976fd8741001bf7aeaa216973c5993c234797fd`

---

## 它能做什么？

- **免宿主 Root 运行完整 QEMU 虚拟机**：App 以普通安卓权限启动内置 ARM64 QEMU 11 进程（无 `/dev/kvm` 时自动用多线程 TCG 软件模拟），与宿主系统完全隔离。
- **独立内核直启 + 分区挂载**：支持挂载 `boot` / `init_boot`（原版或 Magisk 修补版）、`vendor_boot`、`vbmeta`、`dtbo` 与 `vda`/`vdb`/`vdc` 多磁盘，可自由开关 Root。
- **GSI 镜像独立导入（安卓 10–17）**：首页「导入 GSI 镜像」把裸 `system.img` 原样挂为第三块 VirtIO 盘（`vdc`），保留完整官方 UEFI 底座 `vda.qcow2` 不改写 GPT、不强格数据盘，通过底座引导菜单 `Boot GSI from /dev/block/vdc` 启动。
- **免重装在线热补丁（PatchManager）**：新增/调整兼容逻辑时不用再装新 APK。App 内「补丁管理」直接从本仓库 `patches/manifest.json` 拉取补丁，下载校验后立即生效；也支持本地导入 `.b64` 补丁文件离线安装。
- **虚拟机内一键 Root（Magisk）**：内置 Magisk v31.1 ARM64 工具链与 `boot_patch.sh` 自动修补，也可直接导入你在 Magisk App 里修好的 boot，一键切换原版/Root 启动。
- **多开与内置画面**：每台虚拟机独立 CPU（1–8 核）、内存、磁盘与端口；App 内置纯 Java VNC 客户端，直接全屏看画面、触控、软键盘输入，无需另装 VNC。

## 快速上手

### 1. 跑官方底座（最稳路径）
1. 安装上方 APK 并打开。
2. 点击首页 **「导入 GSI 镜像」** 按引导下载或导入官方 QEMU 底座（LineageOS virt，`vda.qcow2` 完整盘），或直接用 **「导入系统包」** 导入 zip 整包。
3. 保持 `UEFI` 启动模式（UEFI 模式下不会再弹“缺通用 boot”体检误报），点击 **开机并进入画面**。首次纯软件模拟开机需几分钟，请耐心等待。

### 2. 导入安卓 10–17 GSI
1. 准备与你的 CPU 架构一致的 GSI `system.img`（注意规则：**底座安卓版本 ≤ GSI 安卓版本**。例如底座是安卓 15，可跑安卓 15/16/17 GSI；安卓 10–13 GSI 请换用不高于该版本的底座）。
2. 点首页 **「导入 GSI 镜像」** 选择 `system.img`，它会原样挂载到 `vdc`，底座盘保持不动。
3. 开机进入 GRUB 菜单后选 `Advanced options` → `Boot GSI from /dev/block/vdc` 引导；换 GSI 或遇到 SELinux 问题时可在菜单里做 Factory Reset 或切 `SELinux → Permissive`。

### 3. 在 App 内打补丁（不重装 APK）
1. 首页点 **「补丁管理」→「检查/更新补丁」**。
2. 选中需要的补丁安装，提示应用成功后按钩子类型立即或在下次启动生效，无需重新安装 App。
3. 也支持点 **「本地导入补丁」** 直接加载作者发给你的 `.b64` 补丁文件。详见 [docs/HOTPATCH_QUICKSTART.md](docs/HOTPATCH_QUICKSTART.md)。

## 适用人群与兼容边界（请先看一眼，少走弯路）

- **非常适合**：玩 GSI（安卓 10–17 通用系统镜像）、玩为 QEMU `virt` 编译的系统（如 LineageOS QEMU 构建）、想免 Root 在虚拟机里体验 Magisk / 调试 boot 与 fstab 的玩家与开发者。
- **明确硬边界**：针对某台具体物理手机编译的原厂老系统整包（如 MT65xx/Exynos 平台 Flyme 4、MSM8960 时代 MIUI V4 的 Linux 3.x 内核），内核按真机内存映射和专有外设/GPU 写死，**大概率无法直接点亮在 QEMU `virt` 通用虚拟主板上**——这不是勾几个设置项就能跨过的物理差异。这类包建议用 GSI 替代。

## 推荐底座下载

- 完整 arm64 包（含 `vda.qcow2` GPT 分区、`boot`、`vendor_boot` 等）：
  `https://github.com/jqssun/android-lineage-qemu/releases/latest/download/lineage_virtio_arm64only-ota.zip`
- 发布页：`https://github.com/jqssun/android-lineage-qemu/releases`

## 自己编译源码

- 环境：JDK 17、Android SDK 34、Gradle 8.9（AGP 8.5.2）。原生库 `.so` 与 UEFI `.fd` 已预编译在仓库中，无需 NDK。
- 在 `local.properties` 写入 `sdk.dir=/path/to/android-sdk`。
- 运行 `./gradlew testDebugUnitTest assembleRelease`（当前含 19 项 JVM 单元测试）。
- 发布签名：签名密钥 `keystore/droidvirt.jks` **不随仓库公开**。自行编译 release 时请将 `app/build.gradle` 的 `signingConfigs.release` 指向你自己的 keystore，或先删掉 `signingConfig` 行改用 debug 签名。

## 项目结构速览

- `core/PatchManager.java`：在线热补丁引擎（`javac` + `d8` 编译成 dex → base64 `.b64` 存储，支持 `cmdline` / `qemuInput` / `qemuArgs` / `fstab` 四个钩子）。
- `vm/VmStore.java` / `vm/VmEngine.java`：虚拟机生命周期、GSI 第三盘导入、内核准备与 QEMU 参数组装。
- `core/RamdiskMerger.java` / `core/Lz4Legacy.java` / `core/Cpio.java`：纯 Java 多段 LZ4 legacy ramdisk 解压合并与 bootconfig 尾部构建。
- `patches/`：在线补丁仓库目录与 `manifest.json`（`tools/build_patch.sh` 可一键编译并生成校验值）。

## 欢迎 Star 与反馈

- 如果这个项目对你有用，欢迎点右上角 **⭐ Star** 支持一下，让更多刷机/GSI 玩家看到它！
- 遇到启动问题请提 [Issue](https://github.com/2926932909-hue/DroidVirt/issues)，并附上：镜像名称与安卓版本、启动模式（UEFI / KERNEL）、`serial.log` 与 `qemu.log` 末尾内容，方便定位。

## 第三方许可

- QEMU（GPL-2.0-or-later）、edk2（BSD-2-Clause）、Termux 构建组件、Magisk（GPL-3.0-or-later，© topjohnwu 及贡献者）。
- 本项目代码以 GPL-3.0-or-later 提供。
