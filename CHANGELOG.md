# DroidVirt 更新日志（Changelog）

本文汇总各版本的**更新/修复内容**与**老版本存在的问题及修复对照**。点击各版本标题可跳转对应 GitHub Release 页面下载安装包。

> 归档说明：所有历史 APK 均已归档到 GitHub Releases（索引见 [archive/README.md](archive/README.md)）。日常使用请始终下载标记为 **Latest** 的版本。

| 版本 | versionCode | 状态 | 核心定位 |
|---|---|---|---|
| [v1.2.2](https://github.com/2926932909-hue/DroidVirt/releases/tag/v1.2.2) | 10 | ✅ 当前推荐（Latest） | 中英双语界面 + 手动语言切换 |
| [v1.2.1](https://github.com/2926932909-hue/DroidVirt/releases/tag/v1.2.1) | 9 | 历史稳定版 | 补丁拉取多镜像并行竞速修复 |
| [v1.2.0](https://github.com/2926932909-hue/DroidVirt/releases/tag/v1.2.0) | 8 | 历史稳定版 | GSI 官方 `vdc` 方案 + 在线热补丁 |
| [v1.1.4](https://github.com/2926932909-hue/DroidVirt/releases/tag/v1.1.4) | 6 | ⚠️ 已废弃方案 | 激进 GPT 包装 GSI（1.2.0 撤销） |
| [v1.1.3](https://github.com/2926932909-hue/DroidVirt/releases/tag/v1.1.3) | 5 | 历史版本 | 修体检越界与弹窗强写 |
| [v1.1.2](https://github.com/2926932909-hue/DroidVirt/releases/tag/v1.1.2) | 4 | 历史版本 | 修 1.1.1 内核截断 bug |
| [v1.1.1](https://github.com/2926932909-hue/DroidVirt/releases/tag/v1.1.1) | 3 | ❌ 缺陷版留档 | 误切内核导致 `could not load kernel` |
| [v1.1.0](https://github.com/2926932909-hue/DroidVirt/releases/tag/v1.1.0) | 2 | 历史版本 | 老 ROM 兼容开关 |
| [v1.0.0](https://github.com/2926932909-hue/DroidVirt/releases/tag/v1.0.0) | 1 | 首个版本 | 基础 QEMU 虚拟机与 VNC |

---

## v1.2.2（versionCode 10）— 当前最新

**新增 / 改进**
- 新增**中英双语界面**：核心用户界面（首页、GSI 导入、分区管理、一键 Root、设置、帮助说明、控制台、补丁管理、镜像兼容性体检报告、引擎与导入提示等 7 个主要文件共 518 处文案）全部支持中文 / English 切换。
- 默认模式「跟随系统语言」：中文系统显示中文，其他语言系统默认显示英文；非中文手机用户下载即可直接看懂并使用。
- 首页标题右侧新增「EN / 中」切换按钮：可选 跟随系统语言 / 简体中文 / English，选择立即重建界面生效，偏好自动保存。
- 桌面应用名随系统语言显示（中文系统「DroidVirt 安卓模拟器」，英文系统「DroidVirt Emulator」）。
- 底层逻辑判断、文件路径与命令参数保持原值不参与翻译，避免切换语言导致逻辑失效；新增多语言逻辑单元测试（共 19 项全部通过），签名不变可直接覆盖安装。

**本版本仍存在的限制**
- 少部分极少出现的底层镜像打包异常（如 LZ4 / boot 头部内部技术错误字符串）仍保留英文/中文原串，不影响主流程双语阅读。
- 仓库 `main` 分支的 `README` 等文档同步更新；完整本版源码改动文件同时打包在 Release 附件 `DroidVirt-v1.2.2-source-changes.zip` 中。

## v1.2.1（versionCode 9）

**修复的问题**
- 修复 v1.2.0 在线拉取补丁随机报“需要令牌/连接错误”：`raw.githubusercontent.com` 手机直连被重置或代理返回 401/403/407 所致；改为官方 raw、gh-proxy、多个 jsDelivr 节点**多镜像并行竞速**，无需令牌。
- 删除仓库 `manifest.json` 里写死的 `baseUrl`（同时 App 端下载补丁包也做多源竞速），修复填加速清单地址但补丁仍从 raw 下载的问题。
- 补丁下载先验 DEX 魔数与 SHA-256 再判胜出，拒绝被污染或篡改的镜像响应。
- 401/403/407/429 明确提示“公开仓库无需令牌”；拉取失败弹窗新增「换源重试」与「本地导入补丁」直达按钮。
- 修复补丁列表点第 1 项误触发批量安装的问题。单测 17 项全过，签名不变可直接覆盖 v1.2.0。

## v1.2.0（versionCode 8）

**新增 / 修复的问题**
- GSI 独立导入改为官方 UEFI 底座 + 第三盘 `vdc` 挂载裸 `system.img`，原样保留底座 `vda.qcow2`，不重排 GPT、不强格 `vdb`（支持安卓 10–17 GSI，遵循底座版本 ≤ GSI 版本规则）。
- 撤销 v1.1.4 在导入/开机时的自动 GPT 包装逻辑；`vdb` 仅对全零空白盘格式化 ext4。
- 新增 `PatchManager` 在线热补丁引擎与首页「补丁管理」：4 个钩子免重装打补丁，支持本地 `.b64` 导入与 SHA-256 校验。
- 修复 UEFI 模式误弹“缺通用 boot/init_boot”警告的问题。

**v1.2.0 后续暴露的问题**
- 国内手机直连 `raw.githubusercontent.com` 拉取补丁不稳定，随机报连接错误或 HTTP 403/407 被误解为要令牌 → **已在 v1.2.1 修复（多镜像竞速）**。
- 补丁列表点第 1 项误触发批量安装 → **已在 v1.2.1 修复**。

## v1.1.4（versionCode 6）— ⚠️ 不建议继续使用

**当时的改动**：尝试把裸 GSI 包成 GPT `system` 分区、格式化 `vdb` 并提供 `boot_arm64only.img` 下载。
**老版本存在的问题**：
1. 一刀切重排 GPT、强格 `vdb`、导入与开机时自动包装改盘 → **已在 v1.2.0 撤销**。
2. 误以为只补一个 `boot.img` 就能引导 GSI（实际 v4 boot ramdisk 无 fstab/模块） → **已在 v1.2.0 放弃该思路并改用 UEFI GRUB 菜单引导**。
3. UEFI 模式误弹缺 boot 体检警告、无热补丁 → **均已在 v1.2.0 解决**。

## v1.1.3（versionCode 5）

**修复的问题**：修复 `ImageDoctor` 对 `"init.rc"` 字符串越界崩溃；去掉匹配启动参数弹窗强写 `rawInitrd = true`。
**老版本存在的问题**：
1. 裸 GSI 直写 `vda.raw` 无 GPT `system` 分区、`vdb` 全零未格式化导致 GSI 无法挂载 → **在 v1.2.0 通过 `vdc` 方案解决**。
2. “缺 boot”体检误导只补 boot、无热补丁 → **均已在 v1.2.0 解决**。

## v1.1.2（versionCode 4）

**修复的问题**：修复 v1.1.1 内核内部误搜特征字节切坏内核问题（改保守魔数解压）；新增启动失败自动回退原内核与诊断；32 位 ARM 强制 `cortex-a15` + GIC v2；新增 `system.new.dat` 还原与 ext4 打包、一键取消干扰项。
**老版本存在的问题**：
1. `ImageDoctor` 越界与 `rawInitrd` 弹窗强写 → **已在 v1.1.3 修复**。
2. GSI 导入盘格式不对、无热补丁 → **已在 v1.2.0 解决**。

## v1.1.1（versionCode 3）— ❌ 缺陷版本，勿日常使用

**尝试的改动**：引入 `KernelPreparer` 内核预处理。
**老版本存在的问题**：
1. **严重 bug**：在未压缩内核内部误搜压缩/ELF 魔数把内核截断，报 `could not load kernel` → **已在 v1.1.2 修复**。
2. 损坏后无自动回退重试 → **已在 v1.1.2 加入**。

## v1.1.0（versionCode 2）

**新增内容**：原样 ramdisk 直启、保留原 cmdline / 指定 `androidboot.hardware`、CPU 型号覆盖、`FstabFixer` 路径改写、boot v0 偏移兼容。
**老版本存在的问题**：
1. 实体机 Linux 3.x 老内核在 QEMU `virt` 不传 ATAG 导致串口零输出（硬件边界，非纯代码可解） → 后续版本在体检中明确说明。
2. 缺内核压缩预检与失败回退（1.1.1 加预检但引入截断 bug） → **在 v1.1.2 完善**。
3. 体检越界、GSI 专用流程与热补丁缺失 → **分别在 v1.1.3 / v1.2.0 补齐**。

## v1.0.0（versionCode 1）— 首个版本

**初始能力**：免宿主 Root QEMU 虚拟机、独立内核与 ramdisk 合并启动、GPT 分区挂载、虚拟机内 Magisk、内置 VNC。
**老版本存在的问题**：
1. 缺少老 ROM 兼容调节开关 → **已在 v1.1.0 补齐**。
2. 无失败回退诊断与在线热补丁、无 GSI 专用导入 → **分别在 v1.1.2 与 v1.2.0 补齐**。

> 注：`versionCode 7` 对应开发期内部演进版本，未单独出包，其改动直接合并进 `versionCode 8`（v1.2.0）。
