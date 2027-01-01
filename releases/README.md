# DroidVirt 安装包发布（Releases）

本目录记录每次正式安装包的提交与校验信息。安装包二进制通过 GitHub Actions 自动发布到 Release，避免源码仓库被二进制安装包撑大。

## v1.2.0（当前最新，versionCode 8）

- **Release 发布页**：https://github.com/2926932909-hue/DroidVirt/releases/tag/v1.2.0
- **APK 直链下载**：https://github.com/2926932909-hue/DroidVirt/releases/download/v1.2.0/DroidVirt-v1.2.0-release.apk
- **文件大小**：32 MB
- **SHA-256**：`dc1c6cea9a58904c4bfcb8316de800bd58dd6f3511a80107a3c77870febb11bc`

### 本版本核心变化
1. GSI 独立导入走官方 UEFI 底座 + `vdc` 第三盘方案，保留完整 `vda.qcow2` 底座，不再对 GSI 做 GPT 重排或强格 `vdb`。
2. 新增 `PatchManager` 在线热补丁引擎与「补丁管理」页面：App 内直接安装补丁、免重装即时生效。
3. 支持本地 SAF 导入 `.b64` 补丁文件；补丁下载后强制 SHA-256 校验并设为只读。
4. 修复 `ImageDoctor` 对短字符串越界问题；UEFI 模式下不再弹“缺通用 boot”误报警告。
