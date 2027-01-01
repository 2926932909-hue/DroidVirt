# DroidVirt 安卓模拟器 (Android APK)

一个可以安装到**未 Root 安卓手机**上的 APK 模拟器：在手机 App 内以独立进程启动 QEMU `virt` 虚拟机，运行**独立内核 + 独立 initramfs + 独立 GPT 分区盘 + 独立用户数据盘**的另一套安卓系统。所有 Root 操作仅作用于虚拟机内部，宿主手机无需 Root。

## 核心能力

- **独立内核直启（KERNEL 模式，默认）**：从 `boot` / `init_boot`（原版或修补版）提取 kernel 与 ramdisk，直接从 QEMU `-kernel` / `-initrd` 启动，绕过 EDK2/GRUB 对独立内核的兼容性差异，也不需要重打包 boot 分区。
- **多段 ramdisk 无损合并（纯 Java 实现）**：Android 14+ 把通用 `boot` 与 `vendor_boot` 的 ramdisk 分成两段且多为 **LZ4 legacy** 压缩。直接把压缩流拼在一起会导致内核解压失败。本项目的 `Lz4Legacy` + `Cpio` + `RamdiskMerger` 在 App 内离线将各段 ramdisk 解压为 cpio、按 `vendor -> extra -> generic（原版或 Magisk 修补版覆盖同名文件）` 顺序合并为单个标准 `newc` initramfs（补齐父目录、单一 `TRAILER!!!`、512 字节对齐），并在尾部追加合法的 vendor_boot `bootconfig` + 20 字节 `#BOOTCONFIG\n` trailer。
- **分区支持**：支持导入/挂载 `boot`、`init_boot`、`vendor_boot`（Virt 平台供应商 ramdisk 分区）、`vbmeta`、`dtbo`、`extra_ramdisk`、独立 kernel 文件、`vda` 主盘（qcow2/raw GPT）、`vdb` userdata 裸盘，以及挂载多个附加磁盘到 `vdc+`；内置纯 Java GPT 读写器（`GptDisk`）可把镜像刷入主盘对应 GPT 分区或从主盘提取分区。同时提供实验性的 `UEFI` 启动模式（EDK2 pflash）。
- **一键 Root（虚拟机内部）**：
  1. 导入你在 Magisk App 里已修补好的 `boot` / `init_boot` 镜像，一键在「原版启动」与「修补版 Root 启动」之间切换。
  2. App 内置官方 Magisk v31.1 的静态 ARM64 二进制（以 `libmagiskboot.so`、`libmagiskinit.so` 等命名放入 `jniLibs`，满足 Android 10+ 对可执行文件位置的限制），在手机端私有目录通过官方 `boot_patch.sh` 自动在线修补原版 boot 并开启 Root。开启 Root 时自动向内核附加 `verifiedbootstate=orange`、`vbmeta` 解锁参数，并提供 `VbmetaTool` 清除 AVB flags。
- **独立资源分配与多开**：每台 VM 有独立 `filesDir/vms/<id>/` 工作目录、`config.json`、独立 CPU 核数（1~8）、内存、userdata 大小（稀疏文件按需占用物理空间）、独立 VNC 端口、HMP 控制端口和 ADB hostfwd 端口。支持多 VM 各自独立进程并存或单台前/后台切换运行。
- **内置显示与交互**：App 自带纯 Java 实现的 VNC 客户端（RFB 3.8，Raw 编码 + DesktopSize 动态分辨率），无需第三方 VNC App 即可全屏查看画面、触控操作（单击左键、长按右键、按住拖动、软键盘文本/特殊按键发送），也可通过外部 VNC 连接 `127.0.0.1:5900+display`。
- **免 Root 运行原理**：APK 仅使用普通 Android 用户权限。内置 ARM64 的 QEMU 11（aarch64 与 x86_64 guest 模拟器）及其动态库从 Termux 构建包提取后重新整理为 `lib*.so`（`extractNativeLibs="true"`），直接由 `ProcessBuilder` 调用 `nativeLibraryDir` 下的 ELF 执行。若设备意外提供可写 `/dev/kvm` 会自动尝试 KVM，否则使用内置 TCG（`thread=multi,tb-size=1024`）纯软件模拟，**不要求 Root**。
- **导入方式**：支持系统 SAF 文件选择器（兼容“挂仔”等网络目录/网盘挂载 App 的 DocumentsProvider，选中即读流导入）、http(s) URL 直接下载导入（内置 LineageOS QEMU 镜像地址）、zip 整包自动识别 `vda.qcow2` / `boot` / `vendor_boot` 等。

## 推荐测试镜像（LineageOS virt，专为 QEMU 构建）

- 完整 arm64 包（含 vda.qcow2 GPT 分区、boot、vendor_boot 等）：
  `https://github.com/jqssun/android-lineage-qemu/releases/latest/download/lineage_virtio_arm64only-ota.zip`
- 单独 boot 镜像：
  `https://github.com/jqssun/android-lineage-qemu/releases/latest/download/boot_arm64only.img`
- 发布页：`https://github.com/jqssun/android-lineage-qemu/releases`

首次 TCG 软件模拟开机较慢（几分钟量级），请耐心等待或查看 VNC 画面。

## 构建

- 需要 JDK 17、Android SDK 34、NDK 不需要（全部为 Java 层 + 预编译 ARM64 ELF `.so`）。
- 在 `local.properties` 写入 `sdk.dir=/path/to/android-sdk`。
- `./gradlew testDebugUnitTest assembleDebug`（当前测试环境使用本地 Gradle 8.9 与 AGP 8.5.2）。
- 签名配置默认指向项目内演示用 `keystore/droidvirt.jks`（密码 `droidvirt123`）。正式分发请自行替换为自己的密钥库。

## 诚实限制说明

- 宿主构建机无 ARM64 手机可做真机测试；已完成宿主机 x86_64 QEMU 上用真实 LineageOS QEMU ARM64 镜像验证「独立内核直启 + Java 版等价 ramdisk 合并算法 + bootconfig」可进入 Android 图形栈（SurfaceFlinger、bootanim、zygote、system_server 启动），并编写了覆盖 Cpio / LZ4 legacy / boot / vendor_boot / GPT / vbmeta / 合并覆盖与 bootconfig trailer 的 9 项 JVM 单元测试（全部通过）。此外已把编译后的 Java `RamdiskMerger` 直接跑在真实 LineageOS `boot` + `vendor_boot` 分区上，产出的 234 项 cpio 条目（12,709,659 字节）与 Python 参考实现逐字节对比 0 差异，并确认合并后含通用 ramdisk 的 `/init` 与 `system/etc/fstab.virtio`。release APK 已通过 apksigner v2 签名校验。
- Magisk 在线修补使用官方 `boot_patch.sh`（已对非 root 容器环境做最小安全适配：禁用 busybox 重 exec 与对符号链接目标的递归 chmod、禁用 recovery 清理、保留 Magisk `magiskboot`/`magiskinit` 原生解包重打包）。真机 ARM64 上的执行结果建议在设备上实测；即使在线修补在某设备失败，「导入已修补 boot 并一键开关切换」的 Root 路径完全独立可用。
- 内置 QEMU 与 Magisk 二进制为 ARM64 ELF，APK `abiFilters` 限定 `arm64-v8a`（绝大多数现代安卓手机均为此架构）。

## 第三方许可

- QEMU（GPL-2.0-or-later）、edk2（BSD-2-Clause）、Termux 构建组件、Android boot 工具链概念与 Magisk（GPL-3.0-or-later，© topjohnwu 及贡献者）。
- 本项目代码同样以 GPL-3.0-or-later 提供。Magisk 脚本修改点见 `app/src/main/assets/magisk/` 内文件注释及上文说明。


## 老版本 / 厂商 ROM（如 Flyme 4、MIUI V4）显示兼容说明

原厂实体机 `boot`（尤其 boot header v0/v1、Linux 3.x 内核，如 Flyme 4 对应 Exynos/MTK 平台、MIUI V4 对应高通 MSM8x60/MSM8960 平台）与 QEMU `virt` 通用虚拟主板存在物理级差异：

1. **板级机器支持缺失**：原厂内核按手机物理内存映射编译，QEMU `-machine virt` 不提供其 SoC 中断控制器/UART/UFS/时钟外设，原厂内核往往在内核初始化早期就死机或复位。
2. **显示驱动缺失**：Linux 3.0/3.4 内核没有 `virtio-gpu` DRM 驱动，Android 4.x SurfaceFlinger 依赖传统 fbdev/gralloc/HWC 专有实现，无法直接驱动 `virtio-gpu-pci` 出画面。
3. **init 硬件脚本名不匹配**：若 App 强制给内核参数追加 `androidboot.hardware=virtio`，而老 ROM ramdisk 里只有 `init.qcom.rc` / `init.msm*.rc` / `init.mt*.rc` 等脚本而没有 `init.virtio.rc`，Android init 就不会执行对应硬件初始化流程。

针对可挽救的自定义内核/通用系统场景，v1.1.0 新增：
- **原样 ramdisk 直启**（`rawInitrd`）：直接把 boot 原始 ramdisk 字节交给 `-initrd`，不合并、不重建 cpio；
- **保留原 cmdline / 指定 androidboot.hardware**（`keepHardwareCmdline` / `hardwareValue`），并在 `ImageDoctor` 体检中自动列出 ramdisk 里 `init.<hardware>.rc` 的候选值，支持体检弹窗一键匹配；
- **CPU 型号覆盖**（`cpuModel`，如 `cortex-a15` 32 位 ARM 兼容模式、`cortex-a57`、`max,pauth=off`）；
- 兼容 v0 镜像在偏移 40 存放 `dt_size` 的 union 用法（超出 0–4 自动按 v0 处理），并通过 `offsetof` 核准了 v0–v4 全部字段偏移；
- `FstabFixer` 自动改写 `/dev/block/platform/.../by-name/*` 与 `/data` 块设备路径。

**硬限制诚实结论**：QEMU 不模拟 Exynos 5、MTK MT65xx、Snapdragon 专有 GPU/显示控制器等实体机硬件。对于只适配物理手机的原厂 Flyme 4 / MIUI V4 整包，即使加入上述兼容选项，原厂 kernel 仍大概率无法在 QEMU `virt` 启动；能稳定显示运行的是 **QEMU `virt` 专用构建（如内置推荐的 LineageOS virt 镜像）**，或使用通用兼容内核搭配对应架构的通用用户态（GSI 类镜像）。

## v1.2.0 更新说明（含 GSI 官方 vdc 模式与在线热补丁）
- **GSI 官方 vdc 模式（适配安卓 10–17 GSI）**：首页新增绿色按钮「导入 GSI 镜像」，GSI 的裸 `system.img` 原样挂为第三块 VirtIO 盘（`/dev/block/vdc`），搭配完整 QEMU 底座 `vda.qcow2` 以 UEFI/GRUB 启动，由底座菜单 `Advanced options → Boot GSI from /dev/block/vdc` 引导 GSI（遵循底座安卓版本 ≤ GSI 版本规则）。
- **移除静默改盘逻辑**：普通导入和开机流程不再自动重排 GSI 的 GPT、不再强格 `vdb`；格式 `vdb` 只在全新全零空白盘时执行。
- **在线热补丁（免重装 APK）**：「补丁管理」可从 GitHub 仓库 `patches/manifest.json` 拉取 `.dex` 热补丁（Base64 文本存储 + SHA-256 强校验 + `setReadOnly` 适配安卓 14/15），通过 `DexClassLoader` 立即生效；也支持本地导入 `.dex`/`.b64` 补丁、卸载补丁和修改 `manifest.json` 地址。
- 构建注意：签名密钥 `keystore/droidvirt.jks` 与 `local.properties` 出于安全不入库，本地编译 release 时请自行放置签名文件。
