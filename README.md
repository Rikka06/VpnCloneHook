# VpnCloneHook

[中文](#中文) | [English](#english)

---

## 中文

独立的纯 LSPosed 模块（libxposed API 102，无 KernelSU / Magisk 模块壳），运行于 `system_server`（作用域 `system`），用于修复 Android 17 / HyperOS 4 上主用户代理应用与 `CLONE` 分身用户的网络互通问题。

本模块与 [Rikka06/MiAppXSpace-99](https://github.com/Rikka06/MiAppXSpace-99) 完全解耦，可单独安装与卸载。

### 重要测试范围声明

- 本项目**仅在作者本人的单一设备与系统版本上完成实测**，其他机型、ROM 版本及代理应用组合均**未测试**，不保证通用性。
- 实测设备与环境：

| 项目 | 版本 / 信息 |
| :--- | :--- |
| 机型 / 代号 | Xiaomi 15 (`24129PN74C` / `dada`) |
| 系统版本 | `OS4.0.0.6.XOCCNXM`（Android 17，SDK 37） |
| Root 环境 | KernelSU `4.2.1-r2` (`41068`) |
| 元模块 | NoMount `v2.4.0` (`875`) |
| Hook 框架 | LSPosed `v2.2.1` (`7912`, libxposed API 102) + Zygisk Next `1.5.2` (`864`) |

- 与 [MiAppXSpace-99](https://github.com/Rikka06/MiAppXSpace-99) 配合使用时，作者实测多开应用至 **15 个应用**无任何异常。

### 解决的问题

1. **Android 17 跨用户 loopback `HttpProxy` 拦截导致分身无网络**
   - 本机 `service-connectivity.jar` 中 `BpfNetMaps$Dependencies.isLoopbackChecksEnabled()` 默认开启 `sLoopbackChecksEnabledBpfBoolean: true`，会拦截分身用户（`user 999`、`998`、`997` 等）访问主用户（`user 0`）监听的 `127.0.0.1` 代理端口，导致读取系统 `LinkProperties.HttpProxy` 的应用连接超时（实测主用户正常，分身用户访问代理端口超时，直连 `tun0` 正常）。
   - 修复方式：Hook `Vpn.makeLinkProperties()`（全类唯一 `setHttpProxy` 调用点）。仅当同时满足以下条件时调用 `lp.setHttpProxy(null)`，不关闭或绕过 Android 17 的 loopback 隔离机制：
     - `mUserId == 0`
     - `HttpProxy` 主机为字面 loopback（`localhost` / `127.*` / `::1` / `[::1]`）
     - `LinkProperties.getRoutes()` 包含全局默认路由（`isDefaultRoute()`）
     - `UserManager.getAliveUsers()` 中存在 `isCloneProfile()` 分身用户
   - 处理后，主用户与分身均直接经由 `tun0` 透明路由转发（由代理应用自身核心处理分流规则）。
2. **分身用户增删与分应用名单动态刷新**
   - 原版 `Vpn.onUserAdded(int)` 与 `Vpn.onUserRemoved(int)` 仅检查 `isRestricted()`，漏判 `isCloneProfile()`；`VpnManagerService.onPackageAdded` / `onPackageRemoved` 也不为主用户 VPN 刷新分身侧的 `allowed` / `disallowed` 应用名单。
   - 修复方式：直接读取内存中的 `UserManager.getAliveUsers()` 与 `isCloneProfile()`（不读取外部属性文件，不依赖 `MiAppXSpace` 的私有 RPC），在分身增删或分身内应用变更时异步投递至 `VpnManagerService.mHandler` 刷新主用户 VPN 的 `NetworkCapabilities.uids` 及 `setVpnForcedLocked`。
3. **避免覆盖子分身自身独立启用的 VPN**
   - 通过无锁 `ConcurrentHashMap.newKeySet()` 跟踪正在运行 VPN 的分身 `userId`，在 `Vpn.createUserAndRestrictedProfilesRanges` 中剔除对应子分身 UID 段；在 `updateState`（`DISCONNECTED` / `FAILED`）、`onUserStopped`、`cleanupVpnStateLocked`、`agentDisconnect` 与 `onUserRemoved` 等退出路径均移除对应记录并触发主用户范围刷新。
   - 所有刷新均经 `VpnManagerService.mHandler` 执行，严格保持 `mVpns -> Vpn.this` 锁顺序，避免 `system_server` 死锁。

### 安装与使用

| 项目 | 标识 |
| :--- | :--- |
| 包名 | `io.github.isxlan0.vpnclonehook` |
| 入口类 | `io.github.isxlan0.vpnclonehook.VpnCloneHook` |
| 作用域 | 系统框架（`system`） |
| libxposed API | `102`（`minApiVersion=102`, `targetApiVersion=102`） |
| 最低 SDK | Android 17（`minSdkVersion=37`, `targetSdkVersion=37`） |

1. 从本仓库 [Releases](https://github.com/Rikka06/VpnCloneHook/releases) 下载 `VpnCloneHook.apk`（SHA-256 见 Release 说明）。
2. 安装 APK 到主用户（`user 0`）。若系统拦截 `adb install`，可使用 root 执行 `pm install -r --user 0 <apk路径>`。
3. 在 LSPosed 中启用 **VPN Clone Hook**，确认已勾选作用域「系统框架（`system`）」。
4. 重启手机后打开主用户代理应用即可生效。

生效验证（可选）：
- LSPosed 日志中应出现 `VPN clone hooks ready (API 102)`；代理应用连接后（且存在分身与全局默认路由）出现 `Cleared owner VPN loopback HttpProxy <host>:<port>`。
- `dumpsys connectivity` 中对应 `tun0` 的 `LinkProperties` 不再包含 `HttpProxy: [127.0.0.1] ...`，且 `Uids` 覆盖现有分身用户。

### 已知限制与未验证项

- **仅对存在全局默认路由的代理应用清除 loopback `HttpProxy`**：若主用户下存在只依赖系统 `HttpProxy`（或 `xl=` 域名排除）而不走 TUN 路由的应用，在分身存在时可能受到影响。
- **以下路径已在代码与 `services.jar` 签名层面核对，但尚未实机逐项验证**：
  - 主用户 VPN 已连接期间新建/删除空分身用户的动态刷新；
  - 主用户 VPN 已连接期间动态克隆被排除/允许列表命中的分身应用；
  - 子分身自行开启、断开或崩溃退出独立 VPN 时的 UID 段剔除与恢复。
- 不同 ROM 或 Android 版本中隐藏字段/方法签名若发生变化，安装 Hook 会直接抛错并在 LSPosed 日志中显现。
- 实测中发现部分新建分身用户（如 `997`/`998`）未安装 `com.google.android.gms` 与 `gsf`，本模块不负责补齐系统服务。

### 卸载与残留

本模块不写入任何本地文件、不修改系统分区或数据库，全部逻辑仅在 `system_server` 内存运行。在 LSPosed 中关闭并卸载 APK，重启手机即完全失效；除 LSPosed 自身日志（随轮转消失）外无额外数据残留。

### 从源码构建

- Python 3.10+、JDK 17+
- Android SDK：Build Tools `37.0.0`、`platforms/android-37.0/android.jar`
- `libxposed-api-102.0.0.jar`

`build.py` 默认从上级目录 `../build/dependencies/libxposed-api-102.0.0.jar` 读取编译依赖（对应放在 `MiAppXSpace-99/vpn_module` 目录结构下），并在存在 `../.local/signing.p12` 时复用签名证书，否则自动生成 `.local/signing.p12`。单独克隆本仓库构建时，请先将该 JAR 放到 `../build/dependencies/`，或按需调整 `build.py` 中的 `DEPS` 路径。

```powershell
python build.py
```

输出产物：`dist/VpnCloneHook.apk`（已在 `.gitignore` 中忽略）。

### 来源与致谢

- 配套项目：[Rikka06/MiAppXSpace-99](https://github.com/Rikka06/MiAppXSpace-99)（上游：[isxlan0/MiAppRepeatedlyPass](https://github.com/isxlan0/MiAppRepeatedlyPass)）
- [libxposed/api](https://github.com/libxposed/api)、[LSPosed/LSPosed](https://github.com/LSPosed/LSPosed)、[AOSP](https://android.googlesource.com/platform/frameworks/base/)

### 许可证

本项目采用 **PolyForm Noncommercial License 1.0.0**（Copyright (c) 2026 RikkaX），完整文本见 [LICENSE](LICENSE)。允许非商业目的的学习、研究、使用、修改及再分发，**禁止商业用途**；衍生分发时请保留 `LICENSE` 及 `Required Notice` 版权声明。该协议属于源码可用非商用协议，而非 OSI 标准开源协议。

### 免责声明

1. 本项目仅用于 Android 多用户与网络机制的学习、研究与实验，与小米、Google、Android 官方及任何第三方不存在关联、授权或背书关系。
2. 严禁将本项目及相关代码、文档、衍生作品或安装包用于任何非法活动、黑灰产、欺诈、作弊、绕过风控/安全控制/授权限制或任何商业用途。
3. 本项目按“现状”提供，不作任何明示或默示保证；使用可能引发网络异常、`system_server` 启动异常或兼容性问题。请在操作前自行备份数据并自担全部风险。
4. 开发者与维护者不承诺提供技术支持、兼容性适配或故障恢复服务；任何非官方修改版或收费版均与本仓库无关。

---

## English

A standalone pure LSPosed module (libxposed API 102, no KernelSU / Magisk module shell) running inside `system_server` (scope: `system`) to fix networking between an owner proxy app and `CLONE` profile users on Android 17 / HyperOS 4.

It is completely decoupled from [Rikka06/MiAppXSpace-99](https://github.com/Rikka06/MiAppXSpace-99) and can be installed or removed independently.

### Testing Scope Notice

- **Tested only on the author's single device and ROM build.** Other devices, ROM builds, and proxy apps are **untested**.
- Test environment:

| Item | Version / Detail |
| :--- | :--- |
| Device / Codename | Xiaomi 15 (`24129PN74C` / `dada`) |
| ROM / OS | `OS4.0.0.6.XOCCNXM` (Android 17, SDK 37) |
| Root | KernelSU `4.2.1-r2` (`41068`) |
| Metamodule | NoMount `v2.4.0` (`875`) |
| Hook Framework | LSPosed `v2.2.1` (`7912`, libxposed API 102) + Zygisk Next `1.5.2` (`864`) |

- Used alongside [MiAppXSpace-99](https://github.com/Rikka06/MiAppXSpace-99), the author verified up to **15 cloned apps** without issues.

### Problems Solved

1. **Android 17 cross-user loopback `HttpProxy` blocking**
   - `BpfNetMaps$Dependencies.isLoopbackChecksEnabled()` in `service-connectivity.jar` enables `sLoopbackChecksEnabledBpfBoolean: true`, preventing clone profiles (`user 999`, `998`, `997`, ...) from reaching a `127.0.0.1` HTTP proxy owned by `user 0`. Apps honoring `LinkProperties.HttpProxy` time out in clones while direct `tun0` traffic works normally.
   - Fix: Hooks `Vpn.makeLinkProperties()` (the sole `setHttpProxy` call site in `Vpn`) and calls `lp.setHttpProxy(null)` only when `mUserId == 0`, the proxy host is a literal loopback address (`localhost` / `127.*` / `::1` / `[::1]`), `LinkProperties.getRoutes()` contains a default route (`isDefaultRoute()`), and at least one alive `isCloneProfile()` user exists. Android 17 loopback isolation itself is not disabled or bypassed.
2. **Dynamic clone user and per-app list refresh**
   - Stock `Vpn.onUserAdded(int)` / `onUserRemoved(int)` check only `isRestricted()`, missing `isCloneProfile()`, and `VpnManagerService.onPackageAdded` / `onPackageRemoved` do not refresh the owner VPN's `allowed` / `disallowed` UIDs for clone profiles.
   - Fix: Reads `UserManager.getAliveUsers()` and `isCloneProfile()` directly in memory (no property files or private RPCs) and posts refreshes onto `VpnManagerService.mHandler` to update `NetworkCapabilities.uids` and `setVpnForcedLocked`.
3. **Preserving independent clone VPNs**
   - Tracks clone users running their own VPN in a lock-free `ConcurrentHashMap.newKeySet()`, excludes their UID ranges in `Vpn.createUserAndRestrictedProfilesRanges`, and removes entries across `updateState` (`DISCONNECTED` / `FAILED`), `onUserStopped`, `cleanupVpnStateLocked`, `agentDisconnect`, and `onUserRemoved`.
   - All refreshes run via `VpnManagerService.mHandler` preserving strict `mVpns -> Vpn.this` lock order to avoid `system_server` deadlocks.

### Installation

| Item | Value |
| :--- | :--- |
| Package | `io.github.isxlan0.vpnclonehook` |
| Entry | `io.github.isxlan0.vpnclonehook.VpnCloneHook` |
| Scope | `system` (`system_server`) |
| libxposed API | `102` |
| SDK | `minSdkVersion=37`, `targetSdkVersion=37` |

1. Download `VpnCloneHook.apk` from [Releases](https://github.com/Rikka06/VpnCloneHook/releases).
2. Install to `user 0` (use root `pm install -r --user 0 <apk>` if user-mode install is blocked).
3. Enable **VPN Clone Hook** in LSPosed with scope `system`.
4. Reboot and start the owner proxy app.

Verification: LSPosed logs should show `VPN clone hooks ready (API 102)` and `Cleared owner VPN loopback HttpProxy <host>:<port>`; `dumpsys connectivity` for `tun0` should no longer list `HttpProxy: [127.0.0.1] ...` while `Uids` covers active clones.

### Known Limitations & Unverified Paths

- Clearing loopback `HttpProxy` applies when a default TUN route exists; owner apps that rely exclusively on `HttpProxy` (or its `xl=` exclude list) rather than TUN routing may be affected while clones exist.
- Verified in code and against `services.jar` signatures, but not yet individually tested on hardware: adding/removing empty clone users while owner VPN is up, dynamically cloning an excluded/allowed app while owner VPN is up, and clone-owned independent VPN exclusion/restoration.
- Signature changes in hidden `Vpn` / `VpnManagerService` / `UserInfo` / `NetworkCapabilities$Builder` members on other ROMs will throw during hook installation and log in LSPosed.
- Some newly created clone users (e.g. `997`/`998`) lack `com.google.android.gms` / `gsf`; this module does not provision GMS.

### Uninstallation & Leftovers

This module writes no files, modifies no system partitions, and touches no databases. Disable and uninstall the APK in LSPosed and reboot; only LSPosed's own rotating logs remain.

### Build from Source

Requires Python 3.10+, JDK 17+, Android SDK Build Tools `37.0.0`, `platforms/android-37.0/android.jar`, and `libxposed-api-102.0.0.jar`.

By default `build.py` resolves `../build/dependencies/libxposed-api-102.0.0.jar` and reuses `../.local/signing.p12` if present (otherwise generating `.local/signing.p12`). For standalone clones, place the JAR at `../build/dependencies/` or adjust `DEPS` in `build.py`.

```powershell
python build.py
```

### Credits

- Companion fork: [Rikka06/MiAppXSpace-99](https://github.com/Rikka06/MiAppXSpace-99) (upstream: [isxlan0/MiAppRepeatedlyPass](https://github.com/isxlan0/MiAppRepeatedlyPass))
- [libxposed/api](https://github.com/libxposed/api), [LSPosed/LSPosed](https://github.com/LSPosed/LSPosed), [AOSP](https://android.googlesource.com/platform/frameworks/base/)

### License

Licensed under the **PolyForm Noncommercial License 1.0.0** ([LICENSE](LICENSE), Copyright (c) 2026 RikkaX): modification and redistribution are permitted for noncommercial purposes only; commercial use is prohibited. PolyForm Noncommercial 1.0.0 is source-available, not an OSI-approved open source license.

### Disclaimer

1. For learning, research, and experimentation only. Not affiliated with or endorsed by Xiaomi, Google, Android, or any third party.
2. Illegal, abusive, fraudulent, anti-security, unauthorized, or commercial uses are strictly prohibited.
3. Provided "AS IS" without warranty of any kind. Back up your data and assume all risks including network failure, `system_server` issues, or incompatibility.
4. No guarantee of support, maintenance, or recovery. Unofficial repackages or paid copies are unrelated to this repository.
