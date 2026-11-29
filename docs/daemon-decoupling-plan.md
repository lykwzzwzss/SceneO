# SceneO Daemon 独立化实施计划

## 交付范围

一次 PR、一次发布。Root 获权后自动安装并启动独立 daemon，由 daemon 优先负责充电控制、脚本性能调度和曲线采样。原有 App 实现保留为逐项回退。此次迁移保留 Scene 自定义性能模式的 `CpuConfigStorage` 路径、非 Root / ADB 曲线采样，以及 `KernelProrp` 的读取回退。

- 旧「加强保活」已开启：自动迁移，并继承开机自启。
- 旧「加强保活」未开启：Root 获权后自动部署，开机自启初始关闭。只有用户打开独立开关后才安装启动脚本。
- 「保活模式」继续控制现有电池白名单和 App 保活。关闭它时，daemon 可以继续提供引擎功能，但应同步关闭由该选项授权的 App 拉活及 OOM 调整。
- 用户主动停用 daemon 后持久保存停用状态。后续打开 App、重新获取 Root 或重启都遵循此状态，直到用户手动重新启用。清理引擎目录时仍保留 App 中的停用偏好。
- 非 Root / ADB 路径保留现有行为，跳过安装和系统文件迁移。

## 1. 统一路径、协议与打包

修改 [daemon/src/config.rs](../daemon/src/config.rs)、[daemon/src/main.rs](../daemon/src/main.rs)、[daemon/src/ipc.rs](../daemon/src/ipc.rs) 和 [KeepAliveManager.kt](../app/src/main/java/com/omarea/utils/KeepAliveManager.kt)。在上述位置集中维护路径和协议字段，业务调用方通过管理器读状态。

```text
/data/adb/scene_daemon.lock           # 新旧 supervisor 共用，保持原路径
/data/adb/scene_daemon/               # root:root 0700
├── bin/scene_daemon                  # arm64 可执行文件
├── bin/powercfg.sh                   # Root 安装并校验的脚本副本
├── config/scene_daemon.conf
├── config/scene_app_modes.tsv
├── config/lifecycle.conf             # 停用、开机自启、迁移阶段
├── run/daemon.pid
├── run/daemon.log
└── state/                            # 断充恢复记录和充电/耗电 active、drain 文件
/data/adb/service.d/scene_daemon.sh   # 仅在开启自启时安装，root:root 0755
```

- supervisor 和 worker 继续共同持有原有 `flock`。升级、停用和卸载均保留锁文件，避免旧实例仍持有原 inode 时又创建一把新锁。新控制命令通过 IPC 请求退出，再用锁确认进程已停止，避免按旧 PID 发信号。
- 将协议升到 `proto=4`。`STATUS` 回传 `build_id`、PID、`charge_ready`、`curve_ready`、`sched_ready` 和迁移待启用状态。`--version` 输出同一个构建 ID。构建 ID 由 Rust 源码、`Cargo.lock` 和目标构建配置生成。同协议的构建 ID 不一致也走升级流程，App 每个 APK 版本只读取一次内置二进制版本。
- 保留抽象 Socket 名称及双向身份检查。App UID 只发送业务命令和事件，生命周期命令继续走 Root。直连被 SELinux 拦截时走现有 Root CLI。界面分别显示进程状态和引擎能力，单纯读不到 Socket 时显示“状态未知”。
- 在 `daemon/` 下提供一条可重复执行的 Windows 构建与打包命令。交叉编译 `aarch64-linux-android` release 后更新 `app/src/main/jniLibs/arm64-v8a/libscene_daemon.so`，并检查 APK 内二进制的协议、构建 ID 和 16 KB ELF 对齐。

## 2. 安装、升级与失败回退

在 [KeepAliveManager.kt](../app/src/main/java/com/omarea/utils/KeepAliveManager.kt) 统一协调安装、启停、配置重载和清理。Root 获权和开机入口调用同一个串行协调入口。

1. **停止现有实例**。将生命周期置为待提交，拆除旧模块的 daemon 启动块，阻止两处入口重新拉起。使用 APK 内的控制命令停止现有实例。只在共用锁释放且新旧断充记录确认恢复后继续。
2. **安装并验证新版**。使用同目录临时文件原子替换二进制和配置，以待启用状态启动。等三项能力探测完成，再验证协议及构建 ID。旧曲线留在原路径，由统计页逐批导入，SQLite 提交成功后再删除对应批次。
3. **提交接管**。有自启偏好时先准备启动脚本。就绪能力对应的 App 写入停止后，再提交能力列表。空列表代表零授权。后续 worker 重启时读取同一份授权列表。热重载先停止并归还不再适用的能力，新能力在 App 写入结束后再授予。
4. **失败由 App 接手**。撤回待提交阶段的接管，确认新版停止且充电恢复后，交回 App 现有路径。未确认停止或仍需恢复充电时保持写入保护。保留断充恢复记录和未提交曲线，下次重试安装打包版本。

新开机脚本等待系统开机完成，检查已提交状态和停用标记后启动 daemon。自启标记由实际绑定 IPC 成功的 worker 写入。没有可用启动入口时继续支持 App 启动 daemon。

## 3. 切换业务入口和设置页

| 涉及文件 | 实施内容 |
| --- | --- |
| `BatteryReceiver.kt`、`ActivityChargeController.kt`、`daemon/src/charge.rs` | 按运行时能力切换充电控制。App 在让出前停止原有强制快充定时器，等待仍在执行的命令结束。手动恢复和 daemon 退出共用同一份恢复状态。保留 `POWER_CHANGED` 推送。 |
| `AppSwitchHandler.kt`、`ModeSwitcher.kt`、`daemon/src/scheduler.rs` | Daemon 只接管其支持的脚本配置。Scene 自定义模式继续由 `CpuConfigStorage` 执行，导出时关闭对应的 daemon 调度。保留 `SET_TOP_APP` 和心跳。在提示缺失时 daemon 自适应轮询。 |
| `ChargeCurve.kt`、`PowerUtilizationCurve.kt`、`daemon/src/sampler.rs`、`KeepAliveManager.kt` | `curve_ready` 且授权后停掉对应的 App 采样写入。待确认批次保留到 SQLite 提交，按批次或行键去重。低频采样和息屏恢复沿用现有实现。 |
| `AppSwitchHandler.kt`、`daemon/src/ipc.rs`、`daemon/src/watchdog.rs` | 在现有屏幕事件上增加 `SCREEN_CHANGED` 提示。daemon 将其用于唤醒后重新确认系统状态。屏幕和电源提示缺失时维持低频检测。 |
| `ActivityOtherSettings.kt`、`activity_other_settings.xml`、`SpfConfig.java` | 将二级「加强保活」替换为独立 daemon 控件。提供运行与能力状态、开机自启、重启与停用。停止成功后可另行清理引擎目录。卸载顺序为停止、确认恢复充电、移除自启入口、清理引擎自有数据。 |
| `DaemonKernelClient.kt`、`KernelProrp.kt` | 保持 `KGET/KGETM` 和现有读取回退。直连失败时继续通过原有路径提供数据。 |

**曲线保留。** 充电 active 文件上限 512 KiB，耗电 active 文件上限 1 MiB。超过上限时按完整记录裁剪最旧的数据，保留约四分之三的近期记录。待确认批次独立保留到 SQLite 提交。保留时长取决于采样频率。

**所有权判定。** 正常运行时每项功能只有一个写入方。daemon 明确报告不支持、已释放控制权，或已通过共用锁确认退出后，才启用对应 App 写入回退。单次 IPC 超时只触发状态重查。配置有变化时由同一状态机完成交接，避免旧定时器与 daemon 同时写入。

## 4. 验收与交付

按以下顺序执行。发现回归时修复后从对应场景重跑。

Windows 工作区的基础构建命令如下。实施时将 arm64 构建和产物复制封装为同一入口，并在构建步骤中传入构建 ID。

```powershell
$env:RUSTUP_HOME = 'C:/Env/rustup'
$env:CARGO_HOME = 'C:/Env/cargo'
$env:JAVA_HOME = 'C:/Env/jdk17'
$env:Path = 'C:/Env/cargo/bin;' + $env:Path
Push-Location daemon
try {
    cargo +stable clippy --locked --target aarch64-linux-android --all-targets -- -D warnings
    if ($LASTEXITCODE -ne 0) { throw 'Rust lint failed' }
    cargo +stable build --locked --target aarch64-linux-android --release
    if ($LASTEXITCODE -ne 0) { throw 'arm64 build failed' }
    Copy-Item -LiteralPath target/aarch64-linux-android/release/scene_daemon `
        -Destination ../app/src/main/jniLibs/arm64-v8a/libscene_daemon.so -Force
} finally {
    Pop-Location
}
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest --offline --console=plain
if ($LASTEXITCODE -ne 0) { throw 'Android build or tests failed' }
```

- **构建**：Rust Clippy、arm64 release、Gradle `:app:assembleDebug :app:testDebugUnitTest`。检查 APK 库路径、`--version`、`STATUS`、构建 ID 一致及全部 `PT_LOAD` 的 16 KB 对齐。
- **旧版迁移**：分别从旧加强保活开启、关闭和无旧文件环境开始。验证用户偏好、单实例、开机入口、旧 `service.sh` 的其他内容及曲线时间戳。模拟迁移中断后重试。
- **升级与回退**：测试同协议不同构建、旧实例无法停止、新版启动失败、SELinux 拦截直连和重复启动。确认失败时保留断充记录和曲线，只有确认停止及恢复后 App 才接手。
- **充电与曲线**：在支持机型执行断充、恢复、重启、停用。覆盖不支持的节点；覆盖两页同时导入、事务失败后重试及导入间隔计量。检查硬件值和历史数据。
- **调度与功耗**：亮屏切换前台、稳定前台、关闭无障碍、息屏再亮屏、热重载当前 App 规则及 Scene 自定义模式。对比稳定前台 1 分钟的 `dumpsys` 调用次数和息屏电池节点读取次数。
- **开机与降级**：分别记录 Magisk、KernelSU、APatch 的开机启动、手动停用后重启、无可用自启入口，以及 ADB / 非 Root 的结果。交付 APK 和测试记录，明确未验证的设备或 Root 组合。
