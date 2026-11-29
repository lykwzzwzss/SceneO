# SceneO Root 后台引擎最终形态实施计划

## 交付目标

一次交付完成。Root 模式下，Rust daemon 统一执行充电控制、性能调度和曲线采样。App 负责编辑配置、展示状态和发送命令。非 Root / ADB 模式保留基础监控和基于 `BatteryManager` 的基础采样。

本计划定义最终形态。涉及旧安装目录和模块入口的迁移，可参考 [daemon 独立化计划](daemon-decoupling-plan.md)。Root 下的 App 自动策略回退，以本计划的约定为准。

## 最终分工

| 功能 | Rust daemon | App |
| --- | --- | --- |
| 充电控制 | 执行电量保护、夜间慢充、限流、手动暂停与恢复，保存并处理硬件恢复记录。 | 编辑配置、发送手动命令，展示实际执行结果和恢复状态。 |
| 充电和耗电曲线 | 采样、记录时间戳、落盘和轮转，保留待确认批次。 | Root 下打开统计页时批量导入，SQLite 提交后确认消费。非 Root / ADB 下保留基础采样。 |
| 性能调度 | 执行脚本档位和 Scene 自定义档位，统一处理自动调度、手动切档和息屏切换。 | 编辑全局与单应用规则，发送手动切档命令和无障碍前台提示，展示已生效档位。 |
| 内核读数 | 提供原 C sampler 仍负责的 `/proc/stat`、电压和温度读取，以及现有通用节点读取。 | 监控页和通知按需读取。处理读数不可用时的显示。 |
| App 保活 | App 退出时继续运行。仅在用户开启保活时主动拉起 App。无前台提示时自行检测前台应用。 | 设置保活偏好，展示引擎状态，提供重启入口。 |

## 实施顺序

各项按下面的顺序实现并验证，最终一起交付。

1. **收口充电写入口。** 检查充电设置页、开机服务、电池广播、快充定时器和手动暂停与恢复。将 Root 写入统一通过 daemon 命令执行，删除 App 端重复的 Root 自动策略和脚本调用。手动命令区分已接收、已执行和执行失败。入口参考 [BatteryReceiver.kt](../app/src/main/java/com/omarea/data/customer/BatteryReceiver.kt)、[ActivityChargeController.kt](../app/src/main/java/com/omarea/vtools/activities/ActivityChargeController.kt)、[BootService.kt](../app/src/main/java/com/omarea/vtools/services/BootService.kt) 和 [charge.rs](../daemon/src/charge.rs)。
2. **收口脚本调度和手动切档。** 将前台切换、息屏省电、亮屏恢复以及所有手动切档入口接入 daemon。应用配置热重载后，重新评估当前前台规则。手动档位保留到下次有效前台包切换，之后应用新前台包对应的规则。快速切换时，过期请求不能覆盖最新档位。入口参考 [AppSwitchHandler.kt](../app/src/main/java/com/omarea/scene_mode/AppSwitchHandler.kt)、[ModeSwitcher.kt](../app/src/main/java/com/omarea/scene_mode/ModeSwitcher.kt) 和 [scheduler.rs](../daemon/src/scheduler.rs)。
3. **停掉 Root 下的 App 曲线定时器。** 在 Root 路径保留曲线查询和导入。待确认批次在 App 提交事务之前保持可重试，重复提交按批次或稳定行键去重。轮转遵循明确的保留窗口。核对电流节点、时间戳、充电会话边界及历史数据兼容性。入口参考 [ChargeCurve.kt](../app/src/main/java/com/omarea/data/customer/ChargeCurve.kt)、[PowerUtilizationCurve.kt](../app/src/main/java/com/omarea/data/customer/PowerUtilizationCurve.kt) 和 [sampler.rs](../daemon/src/sampler.rs)。
4. **迁移内核读数并移除 C sampler。** 逐个替换旧客户端的调用点，核对 CPU 统计计数及快照间隔、电压和温度单位、缺值显示。然后删除旧进程的启动逻辑、CMake 构建目标、APK 产物与 `UnixDaemonClient`。入口参考 [scene_sampler.c](../app/src/main/cpp/scene_sampler.c)、[UnixDaemonClient.kt](../app/src/main/java/com/omarea/library/shell/UnixDaemonClient.kt) 和 [KernelProrp.kt](../common/src/main/java/com/omarea/common/shell/KernelProrp.kt)。
5. **迁完 Scene 自定义档位。** 以 `CpuConfigStorage` 为兼容基准，盘点已保存配置的字段、执行顺序和失败处理。Rust 读取已有配置，并让手动与自动切档走同一执行入口。用相同设备、相同配置比对迁移前后的关键节点值。验证通过后删除 App 端对应的 Root 执行路径。入口参考 [CpuConfigStorage.kt](../app/src/main/java/com/omarea/store/CpuConfigStorage.kt)、[ModeSwitcher.kt](../app/src/main/java/com/omarea/scene_mode/ModeSwitcher.kt) 和 [scheduler.rs](../daemon/src/scheduler.rs)。
6. **分离 daemon 运行和 App 保活。** daemon 独立运行，App 默认可退出。确认无障碍反馈、定时任务和前台提示不会隐式开启 App 保活。引擎不可用时展示状态和重启入口。入口参考 [KeepAliveManager.kt](../app/src/main/java/com/omarea/utils/KeepAliveManager.kt) 和 [watchdog.rs](../daemon/src/watchdog.rs)。

## 故障和恢复规则

- Root 下的硬件命令由 daemon 执行。Socket 直连受限时，App 可通过 Root CLI 向同一 daemon 转发。daemon 异常期间，自动功能可暂时不可用，App 显示实际状态。
- Supervisor 重启 worker 后，充电控制器先检查并处理上次留下的硬件恢复记录，再应用当前策略。恢复失败时保留记录并报告需要恢复，App 等待状态确认。
- 停用或升级须先确认旧实例退出并恢复充电，再继续后续步骤。新版启动失败时保留恢复记录和未确认曲线，用户可以重启或重试安装打包版本。
- 前台提示含义限定为当前前台应用。手动命令的结果需要绑定具体请求，界面使用 daemon 回报的实际生效档位。

## 最终验收

| 场景 | 验收标准 |
| --- | --- |
| 关闭保活后杀 App | App 保持退出。充电保护、曲线和脚本调度继续运行。重新打开 App 后能查看退出期间的数据。 |
| 开启保活后杀 App | daemon 按保活策略拉起 App。关闭保活后重复相同操作，确认不会主动拉起。 |
| 已断充时杀 worker 或重启设备 | Supervisor 能恢复 worker。充电硬件状态与恢复记录一致。确认恢复之前不会重新应用充电策略。 |
| 已断充时升级或停用 | 恢复成功后才继续。模拟恢复失败，确认保留恢复记录、显示失败原因，App 不直接写充电节点。 |
| 自动与手动调度 | 覆盖快速切换前台、关闭无障碍、息屏亮屏、热重载和手动档位失效。界面报告与实际生效值一致。 |
| Scene 自定义档位 | 使用同一份现有配置对比迁移前后的关键节点值，验证失败结果能够返回 App。 |
| 曲线落盘与导入 | 验证长期采样、轮转、数据库失败后重试、重复提交去重，以及采样节点缺失时的状态展示。 |
| 旧 sampler 清理 | 打开监控页和通知，核对 CPU、电压和温度读数。确认旧进程未启动，最终 APK 未包含旧 sampler 产物。 |
| 非 Root / ADB 和打包 | 基础监控、基础曲线可用。通过 Rust Clippy 和 Android 构建及单测，核对 APK 内 daemon 构建 ID 与 16 KB ELF 对齐。 |

**合入门槛**为断充恢复通过实机验证、Scene 自定义档位与旧实现等价，以及杀 App 后 daemon 仍能独立运行。交付前同时确认 App 的重复 Root 写入路径和旧 C sampler 已清理。
