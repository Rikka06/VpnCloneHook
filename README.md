# VpnCloneHook

[中文](#中文) | [English](#english)

---

## 中文

独立的纯 LSPosed 模块（libxposed API 102，无 KernelSU / Magisk 模块壳），作用域 `system`，用于修复 Android 17 / HyperOS 4 上主用户代理应用与 `CLONE` 分身用户的网络互通。与 [Rikka06/MiAppXSpace-99](https://github.com/Rikka06/MiAppXSpace-99) 解耦，可单独装卸。

### 实测环境

仅在以下环境实测，配合 MiAppXSpace-99 多开至 **15 个应用**正常；其他机型、ROM 与代理应用未测。

| 项目 | 版本 |
| :--- | :--- |
| 机型 | Xiaomi 15 (`24129PN74C` / `dada`) |
| 系统 | `OS4.0.0.6.XOCCNXM`（Android 17，SDK 37） |
| Root / 元模块 | KernelSU `4.2.1-r2` (`41068`) / NoMount `v2.4.0` (`875`) |
| Hook | LSPosed `v2.2.1` (`7912`, libxposed API 102) / Zygisk Next `1.5.2` (`864`) |

### 修复内容

1. **清除不可达的 loopback `HttpProxy`**：Android 17 默认开启 `sLoopbackChecksEnabledBpfBoolean: true`，分身用户无法连接主用户的 `127.0.0.1` 代理端口，导致读取系统 `LinkProperties.HttpProxy` 的应用超时（直连 `tun0` 正常）。本模块 Hook `Vpn.makeLinkProperties()`（`Vpn` 类唯一 `setHttpProxy` 调用点），在 `mUserId == 0`、`HttpProxy` host 为字面 loopback（`localhost` / `127.*` / `::1` / `[::1]`）、`Routes` 含默认路由且存在存活 `isCloneProfile()` 分身时调用 `lp.setHttpProxy(null)`，不关闭系统 loopback 隔离。
2. **动态刷新分身与分应用名单**：补全原版 `Vpn.onUserAdded` / `onUserRemoved` 漏判 `isCloneProfile()` 的问题，并在 `VpnManagerService.onPackageAdded` / `onPackageRemoved` 后刷新主用户 VPN 的 `allowed` / `disallowed` UID 段与 `setVpnForcedLocked`；直接读取内存 `UserManager.getAliveUsers()`，不依赖外部文件或私有 RPC。
3. **保留子分身独立 VPN**：用 `ConcurrentHashMap.newKeySet()` 记录自开 VPN 的分身 `userId`，在 `createUserAndRestrictedProfilesRanges` 中剔除其 UID 段，并在 `updateState`（`DISCONNECTED`/`FAILED`）、`onUserStopped`、`cleanupVpnStateLocked`、`agentDisconnect`、`onUserRemoved` 中清理。所有刷新经 `VpnManagerService.mHandler` 执行，维持 `mVpns -> Vpn.this` 锁顺序。

### 安装

| 项目 | 值 |
| :--- | :--- |
| 包名 | `io.github.isxlan0.vpnclonehook` |
| 入口 | `io.github.isxlan0.vpnclonehook.VpnCloneHook` |
| 作用域 | `system` |
| API / SDK | libxposed `102` / `minSdk=37`, `targetSdk=37` |

1. 从 [Releases](https://github.com/Rikka06/VpnCloneHook/releases) 下载 `VpnCloneHook.apk` 并装到 `user 0`（受阻时用 root 执行 `pm install -r --user 0 <apk>`）。
2. 在 LSPosed 启用并勾选 `system`。
3. 重启后打开主用户代理应用。

验证：LSPosed 日志含 `VPN clone hooks ready (API 102)` 与 `Cleared owner VPN loopback HttpProxy <host>:<port>`；`dumpsys connectivity` 中 `tun0` 无 `HttpProxy: [127.0.0.1]`。

### 已知限制与未实测项

- 主用户下若存在仅依赖系统 `HttpProxy`（或 `xl=` 域名排除）而不走 TUN 路由的应用，分身存在时会受影响。
- 以下路径仅核对了代码与 `services.jar` 签名，未实机逐项测试：主用户 VPN 已连期间增删空分身用户、动态克隆被排除/允许应用、子分身独立开启/退出 VPN 剔除与恢复。
- 部分新建分身（如 `997`/`998`）缺少 `com.google.android.gms` / `gsf`，本模块不处理。

### 卸载

不写本地文件、不改系统分区或数据库。在 LSPosed 关闭并卸载 APK，重启即失效。

### 构建

Python 3.10+、JDK 17+、Android SDK Build Tools `37.0.0`、`platforms/android-37.0/android.jar`、`libxposed-api-102.0.0.jar`。`build.py` 默认读取 `../build/dependencies/libxposed-api-102.0.0.jar`，若存在 `../.local/signing.p12` 则复用，否则自动生成 `.local/signing.p12`。

```powershell
python build.py
```

### 来源与许可

- 配套：[Rikka06/MiAppXSpace-99](https://github.com/Rikka06/MiAppXSpace-99)（上游：[isxlan0/MiAppRepeatedlyPass](https://github.com/isxlan0/MiAppRepeatedlyPass)）
- 参考：[libxposed/api](https://github.com/libxposed/api)、[LSPosed/LSPosed](https://github.com/LSPosed/LSPosed)、[AOSP](https://android.googlesource.com/platform/frameworks/base/)
- 协议：**PolyForm Noncommercial License 1.0.0**（Copyright (c) 2026 RikkaX，见 [LICENSE](LICENSE)）：允许非商业修改与分发，禁止商用。
- 按现状提供，风险自担；禁止用于违法与商业用途。

---

## English

Standalone pure LSPosed module (libxposed API 102, no KernelSU / Magisk shell), scope `system`, fixing networking between an owner proxy app and `CLONE` profiles on Android 17 / HyperOS 4. Decoupled from [Rikka06/MiAppXSpace-99](https://github.com/Rikka06/MiAppXSpace-99).

### Test Environment

Tested only on the environment below alongside MiAppXSpace-99, up to **15 cloned apps** without issues. Other devices, ROMs, and proxy apps are untested.

| Item | Version |
| :--- | :--- |
| Device | Xiaomi 15 (`24129PN74C` / `dada`) |
| OS | `OS4.0.0.6.XOCCNXM` (Android 17, SDK 37) |
| Root / Metamodule | KernelSU `4.2.1-r2` (`41068`) / NoMount `v2.4.0` (`875`) |
| Hook | LSPosed `v2.2.1` (`7912`, libxposed API 102) / Zygisk Next `1.5.2` (`864`) |

### Fixes

1. **Clear unreachable loopback `HttpProxy`**: Android 17 enables `sLoopbackChecksEnabledBpfBoolean: true`, blocking clones from reaching a `127.0.0.1` proxy owned by `user 0` (direct `tun0` works). Hooks `Vpn.makeLinkProperties()` (sole `setHttpProxy` call site in `Vpn`) and calls `lp.setHttpProxy(null)` when `mUserId == 0`, the host is literal loopback (`localhost` / `127.*` / `::1` / `[::1]`), `Routes` has a default route, and an alive `isCloneProfile()` exists. Loopback isolation stays enabled.
2. **Dynamic clone & per-app refresh**: Covers `isCloneProfile()` missing from stock `Vpn.onUserAdded` / `onUserRemoved`, and refreshes owner VPN `allowed` / `disallowed` UIDs and `setVpnForcedLocked` on `VpnManagerService.onPackageAdded` / `onPackageRemoved` using in-memory `UserManager.getAliveUsers()` (no property files or private RPCs).
3. **Preserve independent clone VPNs**: Tracks clone VPNs via `ConcurrentHashMap.newKeySet()`, excludes them in `createUserAndRestrictedProfilesRanges`, and cleans up on `updateState` (`DISCONNECTED`/`FAILED`), `onUserStopped`, `cleanupVpnStateLocked`, `agentDisconnect`, and `onUserRemoved`. All refreshes run on `VpnManagerService.mHandler` keeping `mVpns -> Vpn.this` lock order.

### Installation

| Item | Value |
| :--- | :--- |
| Package | `io.github.isxlan0.vpnclonehook` |
| Entry | `io.github.isxlan0.vpnclonehook.VpnCloneHook` |
| Scope | `system` |
| API / SDK | libxposed `102` / `minSdk=37`, `targetSdk=37` |

1. Install `VpnCloneHook.apk` from [Releases](https://github.com/Rikka06/VpnCloneHook/releases) to `user 0` (use root `pm install -r --user 0 <apk>` if blocked).
2. Enable in LSPosed with scope `system`.
3. Reboot and start the owner proxy app.

Check: LSPosed logs show `VPN clone hooks ready (API 102)` and `Cleared owner VPN loopback HttpProxy <host>:<port>`; `dumpsys connectivity` shows no `HttpProxy: [127.0.0.1]` on `tun0`.

### Limitations & Untested Paths

- Owner apps relying exclusively on system `HttpProxy` (or its `xl=` exclude list) instead of TUN routing may be affected while clones exist.
- Checked against code and `services.jar` signatures only (not tested individually on hardware): adding/removing empty clone users while owner VPN is up, dynamically cloning an excluded/allowed app, and clone-owned VPN exclusion/restoration.
- Newly created clones (e.g. `997`/`998`) may lack `com.google.android.gms` / `gsf`; this module does not install them.

### Uninstallation

Writes no files and touches no partitions or databases. Disable and uninstall in LSPosed, then reboot.

### Build

Python 3.10+, JDK 17+, Android SDK Build Tools `37.0.0`, `platforms/android-37.0/android.jar`, `libxposed-api-102.0.0.jar`. `build.py` resolves `../build/dependencies/libxposed-api-102.0.0.jar` and reuses `../.local/signing.p12` if present.

```powershell
python build.py
```

### Credits & License

- Companion: [Rikka06/MiAppXSpace-99](https://github.com/Rikka06/MiAppXSpace-99) (upstream: [isxlan0/MiAppRepeatedlyPass](https://github.com/isxlan0/MiAppRepeatedlyPass))
- References: [libxposed/api](https://github.com/libxposed/api), [LSPosed/LSPosed](https://github.com/LSPosed/LSPosed), [AOSP](https://android.googlesource.com/platform/frameworks/base/)
- License: **PolyForm Noncommercial License 1.0.0** (Copyright (c) 2026 RikkaX — see [LICENSE](LICENSE)): noncommercial modification and redistribution permitted; commercial use prohibited.
- Provided as is, at your own risk. Illegal and commercial use prohibited.
