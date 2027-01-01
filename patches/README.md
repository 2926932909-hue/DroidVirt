# DroidVirt 在线补丁目录

App（v1.2.0+）「补丁管理」默认读取：
`https://raw.githubusercontent.com/2926932909-hue/DroidVirt/main/patches/manifest.json`
（也可在 App 补丁管理弹窗里改成任何其他公开仓库或直链的 `manifest.json` 地址。）

## 为什么补丁用 `.b64` 存
GitHub 连接器/REST 写文件走字符串内容接口，直接推二进制 `.dex` 容易损坏字节；Base64 文本经接口传输 100% 无损，App 下载后会自动解码并做 SHA-256 校验。

## `manifest.json` 字段说明
- `baseUrl`：补丁文件的 Base 地址（末尾带 `/`）。
- `patches[]`：
  - `id`：唯一英文标识（字母数字 `_-.`，不能含空格/特殊符号，最长 64 字符）；
  - `name`：显示名称；
  - `version`：版本号（整数，递增即代表可更新）；
  - `file`：相对文件名（如 `patch_xxx.dex.b64`）或填写绝对 `url`；
  - `description`：补丁说明；
  - `sha256`：**解码后 `.dex` 文件**的 SHA-256 十六进制小写字符串（App 会强校验，防篡改/防下载坏包）。

## 补丁 Java 代码约定
每个补丁是一个独立编译的 DEX，包含固定入口类 `com.droidvirt.patch.PatchEntry`：

```java
package com.droidvirt.patch;
import java.util.Map;
public final class PatchEntry {
    public static Object invoke(String hook, Map<String, Object> ctx) { ... }
}
```

支持的 `hook`（App 内已全部接好）：
1. `"cmdline"`：`ctx` 里有 `"cmdline"`（String）与 `"config"`（`VmConfig`）。返回修改后的 String，或返回 `null` 保持原样。
2. `"qemuInput"`：`ctx` 里有 `"input"`（`QemuArgs.Input`）、`"config"`、`"dir"`（File）。可直接改 `input` 的公开字段（如 `displayDevice`、`cpuModel`、`extraArgs`、`kernelPath` 等）。
3. `"qemuArgs"`：`ctx` 里有 `"args"`（可变 `List<String>`，完整 QEMU 命令行参数）和 `"dir"`（虚拟机目录 File）。可增删改任意 QEMU 参数。
4. `"fstab"`：`ctx` 里有 `"text"`（fstab 文本 String）。返回修改后的 String 或 `null`。

## 本地生成补丁（在带 Android SDK 的 Linux 机器上）
使用 `tools/build_patch.sh <补丁目录>`，它会自动完成 `javac` → `d8` → base64 `.b64` → sha256 → 更新 `patches/manifest.json`。
