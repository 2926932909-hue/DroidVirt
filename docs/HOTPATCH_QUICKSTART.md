# DroidVirt 热补丁快速指南（OAuth 直推验证）

本文件通过 GitHub OAuth 连接器直接提交到主仓库 `DroidVirt`，未使用任何个人访问令牌（PAT）。

## 在手机 App 内打补丁（无需重装 APK）
1. 安装并打开 **DroidVirt v1.2.0 及以上版本**。
2. 首页第 2 排点击 **「补丁管理」→「检查/更新补丁」**。
3. App 默认从 `main/patches/manifest.json` 拉取补丁列表：
   - 选中列表中的补丁点击安装，或点批量安装；
   - 补丁安装后**立即生效，无需重装 App**；
   - 也可以点击 **「本地导入补丁」** 直接选择 `.b64` 补丁文件离线安装。

## 内置补丁钩子
- `cmdline`：修改内核启动参数（如 `androidboot.selinux`、`androidboot.hardware`）。
- `qemuInput`：修改 QEMU 输入结构体字段（显示设备、CPU 型号、内核路径、额外参数等）。
- `qemuArgs`：直接增删改最终传给 QEMU 的命令行参数列表。
- `fstab`：修改虚拟机 ramdisk 内的 `fstab` 文本。

## 以后如何发布新补丁
直接让我编写补丁源码并编译为 `.dex` → 转为 `.b64`，再通过 OAuth 连接器更新 `patches/manifest.json` 和 `patches/patch_<id>.dex.b64` 即可完成发布，App 点「检查/更新补丁」就能装到新补丁。
