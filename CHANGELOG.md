# SceneO 更新日志 (Changelog)

## 2026-11-27

### 品牌与版本定位
- 应用名称由 `Scene5 Alpha` 更名为 **`SceneO`**（Origin / 旧版延续维护版）。

### 平台与构建升级
- **系统支持范围**：调整 `minSdkVersion` 至 `29`（Android 10+，不再兼容 Android 9 及以下），保留 `targetSdkVersion` 为 `29`，`compileSdkVersion` 升级至 `36`（支持 Android 10–17）。
- **16 KB 页大小对齐**：启用 NDK `28.2.13676358` 与 `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`，修复 `libnative-lib.so` 在高版本 Android 设备上的 16 KB ELF 对齐警告。
- **构建工具链**：Gradle Wrapper 升级至 `8.9`，AGP 升级至 `8.7.3`，Kotlin 升级至 `1.9.25`（Java 17），移除已废弃的 `kotlin-android-extensions`，全部 41 个 Kotlin 文件迁移至 `findViewById`。
- **依赖库升级与清理**：
  - `androidx.appcompat:appcompat`: `1.2.0` → `1.7.0`
  - `com.google.android.material:material`: `1.2.1` → `1.12.0`
  - `androidx.constraintlayout:constraintlayout`: `2.0.4` → `2.1.4`
  - `kotlinx-coroutines-android`: `1.3.9` → `1.7.3`
  - `kotlin-stdlib-jdk7` → `kotlin-stdlib`
  - 移除 `androidx.legacy:legacy-support-v4:1.0.0` 及 2016 年本地旧 jar（`overscroll-release-v1.1-20160904.jar`、`fastscroll_v1.2_20160903.jar`）。

### 功能精简
- **移除 Xposed 模块**：删除全部 Xposed Hook 代码、配置页面、资源与 Manifest 声明。
- **移除打赏页面**：删除首页「打赏」Tab 及 `FragmentDonate` / `AlipayDonate` 相关页面与资源。

### UI / UX 重构
- **全站统一主题色与现代卡片**：浅色背景优化为 `#F5F6F8`，深色模式优化为 `#0D0D0F` / `#1A1A1E`；全站卡片圆角提升至 `14dp`（弹窗 `18dp`–`20dp`），替换老式按压切图为空心原生 `<ripple>` 水波纹，按钮与勾选框升级为圆角矢量样式。
- **百余个图标全量矢量化**：将顶部栏、Tab 栏、概览页、功能页、调度模式、电源菜单、进程管理、应用操作菜单、SWAP/内存管理、常驻通知及 KrScript 引擎的 130+ 个旧 PNG 图标重绘为统一风格的 `VectorDrawable` 矢量图标。
- **重点界面重构**：
  - 概览页双卡与功能页网格升级为统一主题色 `12%` 透明圆角徽章样式。
  - 顶部功能按钮升级为圆角胶囊水波纹按钮，Tab 栏选中态使用主题色高亮并修复文字截断。
  - 重构「使用监视器」弹窗、「选择操作」电源弹窗、常驻通知及快捷切换弹窗（`FloatPowercfgSelector`）、风险声明弹窗及「错误日志」按钮。
  - 重构 5 个监视器悬浮窗（负载、进程、线程、迷你、帧率录制器），修复顶栏图标不可见问题并优化半透明暗底视觉。

### 性能与稳定性修复
- **修复启动 ANR**：将 `ActivityStartSplash` 中的 Root 权限授予操作移至 `Dispatchers.IO` 后台执行，避免主线程同步等待 `su` 导致无响应。
- **解决滑动卡顿**：将 `OverScrollView` / `OverScrollListView` 从 2016 年旧库切换为系统原生硬件加速滚动容器，并减少概览页定时器的无效文本重排。
- **修复进程管理过渡动画**：移除 `ActivityProcess` 的独立 `taskAffinity` 与 `FLAG_ACTIVITY_NEW_TASK`，使其进入和退出动画与其他页面一致。
- **源码审查与 Bug 修复**：修复 `native-lib.cpp` 内存泄漏与空指针风险、SQLite Cursor 泄漏与非法表查询、`SysUtils` 子进程流死锁、`AccessibilityScenceMode` 线程安全与资源释放、Fragment 异步回调生命周期防护及多处除以零/空指针边界问题。
