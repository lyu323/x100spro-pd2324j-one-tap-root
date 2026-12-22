# Android App 架构

## 组件

- `MainActivity`：单 Activity、程序化 UI（首页 / 终端 / 日志 / 关于四个 Tab）。
  底部标签固定四等分；关于页语言按钮左侧提供 GitHub 仓库入口；负责 Shizuku 权限与
  UserService 绑定、7 步进度状态机、日志与终端。
- `IRootService.aidl` + `RootUserService`：运行在 Shizuku 拉起的 shell 进程里的 Binder 用户服务
  （uid 2000, `u:r:shell:s0`），所有命令都在这里执行。
- `Toolkit`：静态工具集合：
  - `install()`：把 APK `assets/99491/*`（9 个文件）解压到
    `/data/local/tmp/tr99491-hal-v2/` 与 `/data/local/tmp/cve99491-x100s-17.3.5.8/wacom-runcon`，
    逐个校验 sha256。
  - `inspectManager(pkg)`：只让 `ManagerScanner` 扫描 APK 并确认其中有 `ksud`（与 98260 App
    一致），缓存按 APK 路径/大小/mtime 失效的扫描结果，不提前解压 KO。
  - `stageManager(pkg)`：复用扫描缓存，用 `extractEmbeddedKo()`（raw-deflate 扫描）取 6.1
    `kernelsu.ko` 并缓存，写 `$HAL_DIR/ksud`、`$HAL_DIR/kernelsu-3.3.2-android14-6.1.ko`、
    `su_manager_pkg` / `ksud_path` 指针；若缺 6.1 KO 在此步中止，不进入漏洞链。
  - MainActivity 在选择管理器成功及 UserService 重连时通过 `runShell` 写
    `/data/local/tmp/su_manager_pkg`；`applyInfo` 在指针缺失时回退显示已保存的 `manager_pkg`，
    解决设备状态长期显示 `not selected` 的问题。
  - `preflight()` / `deviceInfo()` / `probe()` / `leak()`。
  - `makeKo(slide)`：Java 版 ELF 修补（与 `scripts/make_ko.py` 等价）：
    绑定 244 个未定义符号（st_value=addr+slide, st_shndx=SHN_ABS），
    改写 `.modinfo` vermagic → `$HAL_DIR/kernelsu-332-final.ko`。
  - `runChain()`：跑 `wacom-runcon run --cpu 0 --spray 4096`（约 55 秒）。
  - `lateLoad()`：经由所选管理器的 `ksud debug su` 进入 root 上下文，执行一次真正的
    `late-load --allow-shell --package-name ""`；等待 `init_features` 完成后，仅在内存中把
    `shell_su_adb_only` 设为 0，最后校验 feature 状态并输出
    `handoff_result=ok`。此处不拉起管理器，留给清理后的 `launchManager()`（先 `force-stop`
    再由 monkey 启动，确保管理器拿到新 LKM 的 ksu fd）。
  - `debugSu()`：用 `printf ... | $HAL_DIR/ksud debug su` 执行 root 命令。
  - `rootExec()`：给脚本加 `__X100S_ROOT_RC__` 标记优先走 `debugSu()`；若未执行则回退
    `su -c`，用于幂等的握手、验证和清理，兼容 `debug su` 不可用或输出被吞的管理器。
  - `verifyRoot()` / `runRoot()` / `runShell()` / `cleanRootTraces()` / `launchManager()`。

## 一键流程（7 步）

| 步 | 名称 | 调用 | 关键成功条件 |
|---|---|---|---|
| 0 | 环境检查 | `preflight()` | `verdict=ready` |
| 1 | 准备资产 | `install()` | `ok assets=9` |
| 2 | 准备 Root 管理器 | `inspectManager(pkg)` → `stageManager(pkg)` | 校验 `ksud`（快）；准备阶段再提取并缓存 6.1 KO |
| 3 | 探测 + KASLR Slide | `probe()` + `leak()` | `READY` 且 `slide=0x...` |
| 4 | 99491 + KernelSU | `makeKo(slide)` → `runChain()` → `lateLoad()` | stage + App 均等待 `init_features`，输出 `handoff_result=ok`；握手未确认时不立即失败，交由第 5 步判定 |
| 5 | 验证 Root | `verifyRoot()` → `verifyPassed()` | `kernelsu` 模块行 + `uid=0(root)` + `u:r:ksu:s0` + `Enforcing`（兼容与上下文同一行） |
| 6 | 清理痕迹 | `cleanRootTraces()` → `launchManager(pkg)` | 第 4 步成功后总会尝试清理和拉起管理器；`result=ok` 仅用于第 6 步状态与提示 |

## 与 PC 脚本（scripts/root.ps1）的对应关系

| PC 步骤 | App 中对应 |
|---|---|
| `prepare_phone.ps1`（push 资产） | `install()`（从 APK assets 解压 + sha256 校验） |
| `wacom-runcon probe` / `leak` | `probe()` / `leak()` |
| `make_ko.py` | `Toolkit.makeKo(slide)`（Java 等价实现） |
| `wacom-runcon run --cpu 0 --spray 4096` | `runChain()` |
| staged `ksud debug su` + `late-load --package-name me.weishu.kernelsu`（并重启管理器） | `lateLoad()`（在 `ksud debug su` 上下文传空包名；清理后再 `launchManager()`） |
| `verify_root.ps1` | `verifyRoot()` + `verifyPassed()`（模块 + uid=0 + Enforcing） |
| `clean_root_traces.ps1` | `cleanRootTraces()`（固定 13 个 App 痕迹路径） |

## 安全边界

- 不写任何分区；仅内存态（cred / tracefs / 门禁表 / LKM）+ `/data/local/tmp` 临时文件。
- `lateLoad()` 仅在内存中关闭 `shell_su_adb_only`，不修改 `/data/adb/ksu/.feature_config`；
  普通重启后恢复管理器原设置。验证/终端/清理均走 `ksud debug su`，不依赖 Shizuku 进程的
  `su -c` 祖先关系。
- 每个 clean boot 只允许一次 `run`；preflight 检测到 kernelsu 已加载会拒绝。
- Shizuku `UserServiceArgs.version` 在 v0.2.0 为 10；修改 `RootUserService/Toolkit` 后必须递增，
  否则覆盖安装 APK 会继续复用旧 daemon 进程。
- `cleanRootTraces()` 只删 `Paths.ROOT_TRACE_PATHS` 里列出的固定路径。
