# SceneO

基于开源项目 [helloklf/vtools](https://github.com/helloklf/vtools)（Scene 5.0.0 Alpha）延续维护与现代化重构的 Android 系统工具箱。

面向 **Android 10 – Android 17（API 29–37）** 完成了工具链升级、全站 UI 矢量化重构、核心功能重写、性能优化与安全加固，适配手机与平板大屏设备。

> ⚠️ **使用前请注意**
> - **系统要求**：Android 10 及以上，需 Root 权限（兼容 Magisk / KernelSU）。
> - **风险提示**：本工具包含调度、温控、SWAP、应用冻结等高权限系统功能，请确认已做好数据备份并了解救砖方式。
> - **升级说明**：若设备上已安装旧版 Scene 5.0.0 Alpha，因签名与版本号变更，请先卸载旧版后再安装。

---

## 应用界面展示

### 手机端
| 概览 | 功能 | 调节 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/phone-overview.jpg" width="240" /> | <img src="docs/screenshots/phone-features.jpg" width="240" /> | <img src="docs/screenshots/phone-tuning.jpg" width="240" /> |

### 平板端
| 概览 | 功能 | 调节 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/tablet-overview.png" width="280" /> | <img src="docs/screenshots/tablet-features.png" width="280" /> | <img src="docs/screenshots/tablet-tuning.png" width="280" /> |

---

## 核心特性与改进

- **Rust 常驻守护进程（`scene_daemon`）**：一次 `su` 拉起后常驻的 root 服务，supervisor + worker 两层结构，通过 abstract socket 通信，支持 Android 15/16 的 16 KB 页大小对齐。调度、充电、曲线采样与进程保活统一由它接管，取代原先每次操作 fork root shell 加独立采样进程的做法；调度只跟随 `/data/powercfg.json` 中外部模块声明的入口，没有模块时降级为只读。
- **帧率录制与图表重构**：新增 SurfaceFlinger 图层帧率采集器（`LayerFpsCollector`）、空闲/加载帧识别、全新帧率详情图表与**多条帧率记录对比**。
- **MIUI / HyperOS 温控编辑重写**：全新卡片式编辑界面，强化备份与「完整恢复」校验，避免误删配置。
- **常驻通知与悬浮调度弹窗**：
  - 常驻通知支持带符号实时功耗显示（`0.1W` 精度）、矢量图标与自动深色模式；仅在通知栏或锁屏展开时按 1 秒刷新，日常零后台定时发布开销。
  - 悬浮调度弹窗支持刷新率滑块拖动实时预览与高/低刷新率双锁，串行化模式切换并支持失败回滚。
- **全站 UI 现代化与大屏适配**：130+ 图标全量矢量化、真正跟随系统深色模式、5 款监视器悬浮窗重绘、平板与手机自适应布局、Android 13+ 单色主题图标。
- **安全与稳定性加固**：封堵对外导出组件脚本注入漏洞、修复多处 Shell 命令注入、解决启动 ANR 与高版本 Android 广播/悬浮窗/数据库兼容问题。

完整变更记录请查看 [CHANGELOG.md](CHANGELOG.md)。

---

## 编译说明

- **环境要求**：JDK 17、Android SDK（`compileSdk 36`）、NDK `28.2.13676358`、CMake `3.22.1`
- **Debug 构建与测试**：
  ```bash
  ./gradlew :app:testDebugUnitTest :app:assembleDebug
  ```
- **Release 签名构建**：在项目根目录创建 `keystore.properties`（已被 `.gitignore` 忽略）：
  ```properties
  storeFile=/path/to/your-release.jks
  storePassword=your_store_password
  keyAlias=your_key_alias
  keyPassword=your_key_password
  ```
  或通过环境变量 `SCENEO_STORE_FILE`、`SCENEO_STORE_PASSWORD`、`SCENEO_KEY_ALIAS`、`SCENEO_KEY_PASSWORD` 传入，然后执行：
  ```bash
  ./gradlew :app:assembleRelease
  ```
- **守护进程（`daemon/`）**：Rust 工程，产物 `app/src/main/jniLibs/arm64-v8a/libscene_daemon.so` 已随仓库提供，正常编译 APK 不需要 Rust 工具链。如需改动，安装 Rust 与 `aarch64-linux-android` target 后执行 `daemon/build_android.ps1`（内含 clippy、release 构建、build_id 与 16 KB 对齐校验）。

---

## 致谢与开源协议

- 原项目：[helloklf/vtools](https://github.com/helloklf/vtools)
- 本项目遵循 [GNU General Public License v3.0](LICENSE) 开源协议。
