# SceneO 更新日志 (Changelog)

## 5.0.3 (20261202) - 2026-12-21

### 安全
- 限制扩展脚本 `TryOpenActivity` 仅接受 `am start` / `am start-activity`，校验参数与特殊字符并做单引号转义，防止命令注入。
- 统一 `BackupRestoreUtils`、`ScriptEnvironmen`、`MagiskExtend` 的 shell 参数转义。
- `DaemonKernelClient` 增加路径校验，仅允许读写 `/sys/` 与 `/proc/` 下的合法路径。

### 修复
- **守护进程**：修复充电控制写入失败时丢失原状态与记录、节点未校验回读、慢命令被 2 秒超时截断、未定义模式反复重试、`manual_seq` 溢出、`waitpid` 信号中断、退出时未等待采样线程、关闭保活后无法恢复原始 `oom_score_adj`、`accept` 失败空转与 fd 继承、以及能力配置写入缺少 `fsync` 和临时文件清理的问题。
- **启动 / 崩溃 / 保活**：`CrashHandler` 熔断计数改为同步写入并扩大捕获范围至 `Throwable`；分离崩溃堆栈与异步 logcat 日志，避免互相覆盖；首次启动 `busybox` 复制与检查移至后台线程；修复非 Root 设备无法弹出“修改系统设置”授权页、Root 检查超时竞态、保活“待还原”标记过早清除、以及首页采样异常后停更的问题。
- **文件写入与 Shell**：新增原子写入（先写同目录临时文件并 `fsync`，再替换目标；不支持原子移动时退化为普通替换），用于配置与脚本保存；修复 `KeepShell` / `KeepShellAsync` 锁释放、EOF 误判与启动竞态；`DaemonKernelClient` 读超时调整为 8 秒；修复 `FragmentCpuModes` 无法获取守护进程状态时无限轮询，以及 `ActivityMiuiThermal` 备份写入中断可能留存残缺文件的问题。
- **内置脚本**：修复 `thermal_conf2/config.sh` 清理目录时通配符被引号包裹、`ab_updater.sh` 路径未加引号与条件判断写反、`377_key/support.sh` 非法变量名、`low_ram/get.sh` 正则多余 `=`、`fast_charge.sh` 空参与相对路径问题；为 `props.sh`、`miui_update_set.sh`、`threads_set.sh` 增加源文件可读检查、唯一临时文件、退出码及非空校验，避免异常时覆盖原系统文件。

### 性能
- 帧率历史数据库升级至 v4，为 `fps_history(session)` 添加索引，清理操作改为单事务。
- 资源解压缓存改用 `ConcurrentHashMap`；参数输入超长粘贴按剩余额度截断。

## 5.0.2 (20261201) - 2026-12-01

针对高版本 Android / 定制 ROM 启动卡死、锁竞争与后台保活兼容性进行稳定性修复。

### 修复与兼容性
- **启动去阻塞与锁隔离**：将 `ActivityMain` 中的 `MagiskExtend` 检测移至后台协程执行；为 `KeepAliveManager` 独立 `daemonShell`，避免与 `KeepShellPublic` 全局锁竞争导致启动白屏卡死。
- **前台保活服务合规加固**：为 `KeepAliveService` 补充 `FOREGROUND_SERVICE_SPECIAL_USE`、`POST_NOTIFICATIONS` 与 `foregroundServiceType="specialUse"` 声明，完善 `start()` 前置条件检查及 `stopSelf()` 前的前台通知生命周期兜底。
- **崩溃日志与防循环熔断**：`CrashHandler` 优先将崩溃日志写入应用私有目录（Android 11+ 无需存储权限即可落盘），修复空消息异常不写日志的问题，并增加启动快速连续崩溃熔断，避免无限重启闪退。
- **守护进程降级保活**：`scene_daemon` 连续 3 次拉活 App 失败后自动退避进入 30 分钟纯 daemon 降级模式，避免在强管控 ROM 上反复对抗导致异常。

## 5.0.1 (20261129) - 2026-11-29

root 侧的执行模型整体换血：原先每次操作 fork 一个 root shell，现在由常驻的 Rust 守护进程统一接管。跨度较大，升级后如有异常请清空应用数据重试。

### 架构
- **Rust 常驻守护进程（`scene_daemon`）**：取代 `scene_sampler` 与散落各处的 root shell 调用，旧 C 采样进程的源码与 CMake 构建目标已移除。supervisor + worker 两层结构，abstract socket 通信（proto 4）；部署走 staged 生命周期，需显式 COMMIT 才接管调度，半成品构建不会抢跑。
- **调度只跟随外部模块**：内置调度脚本全部移除，改为读取 `/data/powercfg.json` 中模块声明的入口；没有模块时降级为只读，不再执行猜测的脚本。

### 功能
- **充电**：暂停 / 限充 / 恢复状态由 daemon 持有，App 重启不丢。
- **曲线采样**：daemon 采样、App 批量取回，两端清空均为幂等。
- **无障碍**：daemon 自行探测与恢复服务，App 只下发意愿。
- **保活**：`oom_adj`、白名单、设置还原会留记录，Root 恢复后补做，不再静默跳过。
- **常驻通知**：由 `KeepAliveService` 统一渲染，电量读数单源来自 daemon，灭屏停止刷新。

### 质量
- 补齐 JUnit 依赖，`app` / `common` / `krscript` 的单元测试可以真正运行（12 个套件、70 个用例）。

### 版本号说明
- 5.0.0 的 `versionCode` 误写为 `20271128`（应为 `20261128`），安装包已重新打包修正；本版为 `20261129`。装过那个错误版本号的需先卸载再安装。

## 5.0.0 (20271128) - 2026-11-28

基于开源 **Scene 5.0.0 Alpha** 延续维护与现代化重构的首个正式版本，面向 **Android 10 – Android 17（API 29–37）**。

### 品牌与版本定位
- 应用名称由 `Scene5 Alpha` 更名为 **`SceneO`**（Origin / 开源延续维护版），版本号升级至 `5.0.0 (20271128)`。

### 平台与构建升级
- **系统支持范围**：`minSdkVersion` 调整至 `29`（Android 10+），保留 `targetSdkVersion` 为 `29`，`compileSdkVersion` 升级至 `36`（支持 Android 10–17）。
- **16 KB 页大小对齐**：启用 NDK `28.2.13676358` 与 `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`，启用 `useLegacyPackaging = true` 确保 `libscene_sampler.so` 正常解压。
- **构建工具链**：Gradle `8.9`、AGP `8.7.3`、Kotlin `1.9.25`（Java 17），移除已废弃的 `kotlin-android-extensions`，全部 Kotlin 页面迁移至 `findViewById`。
- **依赖库升级与清理**：升级 `appcompat 1.7.0`、`material 1.12.0`、`constraintlayout 2.1.4`、`kotlinx-coroutines-android 1.7.3`，移除 `legacy-support-v4` 及 2016 年旧版滑动 jar。

### 核心功能重写与增强
- **原生 C 采样守护进程（`scene_sampler`）**：引入轻量级原生采样守护进程替代高频 Shell 轮询，加固 `SO_PEERCRED` 进程鉴权、收发超时与 `/sys/` `/proc/` 路径白名单。
- **帧率录制与图表全面重构**：
  - 新增基于 SurfaceFlinger 图层的帧率采集器（`LayerFpsCollector`）与空闲/加载帧识别分类。
  - 重构帧率详情图表页，新增多条帧率记录对比功能；未录制时跳过无用的 CPU/GPU 负载采样。
- **MIUI / HyperOS 温控编辑重写**：全新卡片式编辑界面，增强备份与「完整恢复」校验（检查命令退出状态并防止误删正在恢复的配置）。
- **常驻通知与悬浮调度弹窗重构**：
  - 常驻通知改为带符号的实时功耗显示（`0.1W` 精度）、矢量图标与自动深色模式；通过无障碍感知通知栏/锁屏展开状态，实现**按需 1 秒刷新**（日常使用零后台定时发布开销）。
  - 悬浮调度弹窗全面改版，支持拖动刷新率滑块实时预览并同时锁定最高/最低刷新率；串行化模式切换并支持失败回滚，修复重复执行调度问题。
- **耗电统计、概览与模块兼容**：
  - 新增息屏待机耗电统计、概览页实时进程列表与手机/平板自适应布局，禁止概览页 CPU 核心网格嵌套滚动。
  - 兼容 Magisk / KernelSU，内置防格机/防卡米保护模块（`scene_anti_bootloop`），优化应用备份与还原流程。

### UI / UX 重构
- **全站统一配色与现代卡片**：浅色背景 `#F5F6F8`，深色模式 `#0D0D0F` / `#1A1A1E`，真正实现**跟随系统深色模式**；全站卡片圆角升级、原生 `<ripple>` 水波纹与自定义 `AppToast`。
- **130+ 图标全量矢量化**：重绘全部旧版 PNG 图标为统一风格的 `VectorDrawable`，新增 Android 13+ 单色主题桌面图标。
- **重点界面与悬浮窗翻新**：重构 5 款监视器悬浮窗、应用冻结/偏见弹窗、进程管理过渡动画以及杂项设置的三段式主题选择器（跟随系统 / 浅色 / 深色）。

### 安全加固与稳定性修复
- **安全修复**：封堵 `ActionPage` 对外导出导致的外部应用任意 Root 脚本注入漏洞（桌面快捷方式正常保留）；修复全仓多处 Shell 命令注入与 `chmod 777` 过宽权限；禁止向不可信 WebView 注入 `KrScriptCore`。
- **稳定性与性能**：
  - 修复启动页主线程同步等待 `su` 导致的启动 ANR，移除页面退出时的主线程 `System.gc()` 与同步 `dumpsys meminfo`。
  - 修复高版本 Android 动态广播注册、悬浮窗上下文崩溃、`KeepShell` 死锁超时未生效、`FilePathResolver` 无限递归、SQLite 游标泄漏及图表绘制卡顿等问题。
  - 扩展单元测试覆盖至 68 项。

### 功能精简
- 移除已过时的 Xposed 模块及全部 Hook 代码。
- 移除失效的在线附加功能/旧版自动更新。
- 移除高风险或已失效的杂项开关（SELinux 宽容模式、壁纸背景主题、黑色通知背景）。
