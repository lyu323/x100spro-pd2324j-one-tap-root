# X100S Pro / PD2324J 一键临时 Root

**目标机**：vivo X100S Pro · `PD2324J`
**固件**：`PD2324J_A_17.3.6.11.W10.V000L1`
**内核**：`6.1.172-android14-11-maybe-dirty`
**链路**：CVE-2026-99491（Wacom HID UAF + tracefs）→ 临时 uid=0 → `X100sPost` 打开 vivo `hooks_defend` 门禁 → 按本次 boot 的 KASLR slide 修补并加载 KernelSU LKM → `ksud late-load` → `su`

> 基于 [`YOUIMARK/cve-2026-99491-vivo-x100s-temproot`](https://github.com/YOUIMARK/cve-2026-99491-vivo-x100s-temproot) 的 `android-app/` 完整源码适配。
> 仅用于你本人拥有或明确获准的设备。

## 为什么选这条链

| 链路 | 内核线 | 本机 6.1.172 |
|---|---|---|
| CVE-2026-43284 DirtyFrag 页缓存（历史里的 DirtyFragX） | 修到 **6.1.171** | ❌ 已修复，不可用 |
| CVE-2026-43499 GhostLock | 修到 6.1.175 | 窗口内，但无本机 profile，需现场从 OTA/boot.img 生成 |
| **CVE-2026-99491 / 98260（vivo X100s 系列已验证链）** | 目标就是 6.1.172 | ✅ 上游有**逐字相同内核串**的已验证资产 |

上游 99491 仓库的 `Toolkit.RELEASE` 就是 `6.1.172-android14-11-maybe-dirty`，
`VERMAGIC_SUFFIX` 是 ` SMP preempt mod_unload modversions vivo aarch64`（**带 vivo 私有尾串**）——
正好绕开历史 iQOO Neo8 上「官方 GKI LKM 缺 vivo 尾串 → `Exec format error` → TIMEOUT」那个死结。

## ⚠ v1.1.0：实测反馈「leak 未拿到 KASLR slide」—— 已确认不是重启能修的

真机日志（`model=V2324HA / device=PD2324 / incremental=261119162915`）：

```
[!] tracefs: timer call site not found (timers=512)
[FAIL] leak 未拿到 KASLR slide（可重启后再试）
```

`wacom-x100s-17.3.5.8` 是静态编译二进制，`src/target.h` 写死
`TIMER_SITE_LOW21 0x1a1758` / `TIMER_SITE_STATIC 0xffffffc0081a1758`（= `do_timer_create+0xa8`）
/ `TIMER_ALLOC 0x108`；`src/trace.c:359` 要求 kmem 记录的调用点低 21 位等于它。
本机 17.3.6.11 是另一份内核镜像（同 `uname -r`，符号/布局全不同）→ 512 个 timer 全不命中。
**重启、重试、换管理器都改不了编译期常量。**

v1.1.0 的改动：
- `preflight` 从「内核串一致就 ready」改成 **fail-closed 标定闸门**，
  `reason=` 直接写出资产对应构建与本机实读值、明确指出需现场标定；
  新增 `calibration=required` / `asset_*` 诊断行
- `fail_leak` 与首页警告不再提示「可重启后再试」，改为精确原因
- `MainActivity.serviceArgs().version` 10 → 11（UserService 代码变了，否则 Shizuku 复用旧 daemon）
- 一键在标定完成前被拦截，**避免把旧固件的写原语地址用到另一份内核上导致 panic**

**修复工具包（现场标定流程 + GitHub 上收拢的移植/符号解析工具）**：
https://github.com/lyu323/x100spro-pd2324j-kernel-calibration

## 一键怎么用

1. 手机装一个 **KSU 系管理器**（KernelSU / KernelSU-Next / SukiSU-Nova / FinaSU / BakaSU，或自定义包名），以及 **Shizuku** 并启动（无线调试，或已有 root 时用 root 启动）。
2. 安装本仓库出的 `X100SPro_PD2324J_一键临时Root.apk`，打开后授予 Shizuku 权限。
3. 「ROOT 管理器」卡点 **切换** → 选你装好的管理器（App 从它的 `libksud.so` 提取 `ksud` 与 6.1 `kernelsu.ko`）。
4. **普通重启一次**（每个 clean boot 只跑一次完整链），等系统稳定（uptime ≥ 150 秒）。
5. 回 App 点 **一键临时 Root** → 7 步自动走完：环境检查 → 资产 → 管理器 → probe/leak 取 slide → 99491 + KernelSU → 验证 Root → 清痕迹并拉起管理器。
6. 成功后 `su -c id` = `uid=0(root)` / `u:r:ksu:s0`；**普通重启即全部还原**。

不需要电脑、不需要 ADB、不需要解锁 BL、不写任何分区。

## 本版相对上游改了什么

**13 个 `assets/99491/` 预编译资产一个字节都没动**（`tools/verify_assets.py` 在 CI 里逐条核对 SHA-256）。改的只有：

| 文件 | 改动 |
|---|---|
| `Toolkit.java` | 上游把 `model=V2359A` / `device=PD2309` / `incremental=261204204332` 写死，本机会 100% fail-closed。改成 **内核串是唯一硬门槛**，机型/incremental 只展示 + `warning=` 如实标注「本固件未经上游验证」；三个常量留空即不硬校验，填实机值可恢复严格模式 |
| `app/build.gradle` | 包名 → `com.x100s.temproot.pd2324j`（与上游 APK 可共存，不冲突） |
| `AndroidManifest.xml` | Shizuku provider authority 同步 |
| `strings.xml` / `values-en` | 机型、固件、内核、风险提示文案 |
| `MainActivity.java` | 关于页设备/固件行 |
| `version.properties` | `1.0.0-pd2324j` / versionCode 1100 |
| CI / keystore | 新增 `build-apk.yml`、固定自签名密钥、`verify_assets.py` |

内核串、vermagic 尾串、KSU 管理器扫描、AIDL、Shizuku UserService、7 步状态机、全部 native 资产与偏移表 **保持上游原样**。

## 出包

推 `main` 或手动 `workflow_dispatch` 触发 Actions：
JDK 21 + Android SDK 36 + Gradle 9.8.2 / AGP 9.5.1 → `assembleRelease` →
固定密钥签名 → 产物 `X100SPro-PD2324J-OneTapRoot` artifact（含 APK 与 SHA256SUMS）。
打 `v*` 标签会额外发 Release。

```bash
./gradlew assembleRelease   # 本地需 JDK 17+、Android SDK 36
```

## 必须说清的边界

- 上游 99491 的真机验证对象是 **vivo X100s `V2359A` / `PD2359_A_17.3.5.8.W10.V000L1`**。
  本机的 **17.3.6.11 不在上游验证清单内**：只是 `uname -r` 逐字相同，
  `wacom-x100s-17.3.5.8`、`symbols-17.3.5.8.txt`、`X100sPost` 的 `DeviceProfile` 常量
  都来自那个构建。**内核串一致 ≠ 符号/偏移/hooks_defend 实现一致**，真机成功率不保证。
- CVE-2026-99491 是内核 UAF + 第三方 LKM：可能 kernel panic、自动重启或本次 boot 数据异常。
  检查不过就普通重启，**不要在同一 boot 重复跑**，也不要进 fastboot 刷分区。
- 不写 `boot` / `init_boot` / `vbmeta` / `super` / `vendor_boot`；root 只在内存里，重启消失；
  `/data/adb` 用户态目录与 `/data/local/tmp` 临时文件可能保留。
- 每个 clean boot 只跑一次；已加载 `kernelsu` 或 SELinux 非 Enforcing 时 App 会拒绝继续。
- Shizuku 的「允许」是系统授权弹窗，不是另外的提权工具。
- 管理器 APK 与 `libksud.so` 由你自己手机上的已装版本提供，本项目不下载、不内置、不重分发管理器。

## 若一键失败

看 App「日志」页 / `adb logcat -d | grep -iE '99491|x100s|ksud|slide|finit_module'`，常见结论：

- `verdict=blocked` + 「内核不是 6.1.172…」→ 固件升级过了，本包不适用
- `probe` / `leak` 拿不到 `slide=0x…` → 本机偏移与 17.3.5.8 不同，需重新出 profile，普通重启
- `finit_module EPERM` → `hooks_defend` 门禁没打开，上游 `X100sPost.prepare` 针对 17.3.5.8
- 已 `uid=0` 再点 → preflight 有意拒绝，重启后再来

详细原理见上游 [`docs/HOW_IT_WORKS.md`](https://github.com/YOUIMARK/cve-2026-99491-vivo-x100s-temproot/blob/main/docs/HOW_IT_WORKS.md)，
本仓库的 `docs/适配说明.md` 记录了这次逐项核查过程。
