# DroidVirt 历史版本归档

本页归档 DroidVirt 历次正式构建的安装包、版本号、SHA-256 与已知问题。

- **完整更新日志与老版本问题对照**：[CHANGELOG.md](../CHANGELOG.md)（每个版本的 GitHub Release 说明页也已同步详细更新日志）。
- **当前推荐版本**：**[v1.2.1](https://github.com/2926932909-hue/DroidVirt/releases/tag/v1.2.1)**（GitHub 标记为 Latest）。
- **历史版本入口**：见下方表格直接跳转对应 Release 下载页，或到 [Releases 总列表](https://github.com/2926932909-hue/DroidVirt/releases) 浏览。

## 版本一览

| 版本 | versionCode | 状态与说明 | 下载 |
|---|---|---|---|
| **v1.2.1** | 9 | ✅ **当前推荐**：补丁拉取多镜像并行竞速、无需令牌，修复列表误批量安装 | [下载 APK](https://github.com/2926932909-hue/DroidVirt/releases/download/v1.2.1/DroidVirt-v1.2.1-release.apk) |
| v1.2.0 | 8 | GSI `vdc` 第三盘导入与初版在线热补丁；拉补丁直连 raw 易报网络错误 | [下载 APK](https://github.com/2926932909-hue/DroidVirt/releases/download/v1.2.0/DroidVirt-v1.2.0-release.apk) |
| v1.1.4 | 6 | ⚠️ **不建议用**：含一刀切 GSI GPT 包装与自动改盘逻辑，已在 1.2.0 撤销 | [下载 APK](https://github.com/2926932909-hue/DroidVirt/releases/download/v1.1.4/DroidVirt-v1.1.4-release.apk) |
| v1.1.3 | 5 | 修复体检越界与 `rawInitrd` 被弹窗强写；仍是早期 GSI 处理逻辑 | [下载 APK](https://github.com/2926932909-hue/DroidVirt/releases/download/v1.1.3/DroidVirt-v1.1.3-release.apk) |
| v1.1.2 | 4 | 修复 1.1.1 内核截断 bug，加入 `system.new.dat` 还原与 ext4 打包 | [下载 APK](https://github.com/2926932909-hue/DroidVirt/releases/download/v1.1.2/DroidVirt-v1.1.2-release.apk) |
| v1.1.1 | 3 | ❌ **已知缺陷**：内核准备器误切内核导致 `could not load kernel`，仅留档 | [下载 APK](https://github.com/2926932909-hue/DroidVirt/releases/download/v1.1.1/DroidVirt-v1.1.1-release.apk) |
| v1.1.0 | 2 | 早期兼容实验版：原样 ramdisk、保留原 cmdline、CPU 覆盖 | [下载 APK](https://github.com/2926932909-hue/DroidVirt/releases/download/v1.1.0/DroidVirt-v1.1.0-release.apk) |
| v1.0.0 | 1 | 首个构建：基础 QEMU 虚拟机、分区挂载与内置 VNC | [下载 APK](https://github.com/2926932909-hue/DroidVirt/releases/download/v1.0.0/DroidVirt-v1.0.0-release.apk) |

> 注：`versionCode 7` 对应内部演进版本（v1.1.5 开发期），未单独打包发布，其改动合并进了 `versionCode 8`（v1.2.0）。

## SHA-256 完整校验清单

下载后可用下面这组哈希做完整性核对（Android 可用 MT 管理器查看哈希）：

```text
25b2eba03a67c48399432f2e9ae44c0344057398f636a6cba1249ac344bffa9e  DroidVirt-v1.0.0-release.apk
ca658bb7d4adab5ee4f28599cde904cc2e5bb8df200ec6218801bff68893ee20  DroidVirt-v1.1.0-release.apk
d032f0c035915e4c52ac132870e11a13ec094e9388057fc7be5504819c36203c  DroidVirt-v1.1.1-release.apk
1a730f96f60534237c9b3dbddac943b598603b133f88b311664435262faa00e9  DroidVirt-v1.1.2-release.apk
0a51434254cbbb7d422fa1af9be3606b731151269375121980dcda401a1c1be1  DroidVirt-v1.1.3-release.apk
20f7393a664978f20954dd9a3ff16417c2b357daec5f69f2ae70a91706ca8b13  DroidVirt-v1.1.4-release.apk
dc1c6cea9a58904c4bfcb8316de800bd58dd6f3511a80107a3c77870febb11bc  DroidVirt-v1.2.0-release.apk
1fcf321e408d4efcec29bd8f4499897fb51fa16708f567f88c4a941b294b0ca8  DroidVirt-v1.2.1-release.apk
```

## 降级安装提示

Android 默认不允许「降级覆盖安装」（新版本上面直接装旧版本会报 `INSTALL_FAILED_VERSION_DOWNGRADE`）。如需安装历史版本测试，请先备份虚拟机数据，卸载新版后再装历史 APK；各版本签名密钥相同，同级或升级可直接覆盖。
