# DiPlay 凯美瑞 A 导航适配版

面向丰田凯美瑞先锋车机的 DiPlay 适配分支。目标是在保留原车连接、声音、方控、昼夜和爱趣听（WeCarFlow）使用习惯的前提下，跟随上游 DiPlay 的通用修复。

> 本仓库是上游 [DiPlay](https://github.com/shihabal3amri/DiPlay) 的适配分支，不是上游官方仓库。上游 README 中的 BYD/DiLink 支持范围、`com.shihab.diplay` 包名、下载站和 issue 入口均不适用于本仓库。

## 版本信息

| 项目 | 值 |
| --- | --- |
| 应用显示名 | DiPlay |
| 应用内标题 | DiPlay凯美瑞A导航适配版 |
| 包名 | `com.gtmc.app.fengyunyx.b819` |
| 版本 | `0.6.4`（versionCode 6004） |
| 上游基线 | DiPlay `v0.2.22` |
| 最低系统 | Android 6.0（API 23） |
| ABI | arm64-v8a、armeabi-v7a |
| 许可 | GPL-3.0 |

首页右侧显示“基于DiPlay 0.2.22版本构建”，用于标识当前上游基线。

## 目录

- [项目定位](#项目定位)
- [支持范围](#支持范围)
- [功能](#功能)
- [安装与首次连接](#安装与首次连接)
- [凯美瑞专属设置](#凯美瑞专属设置)
- [更新与版本](#更新与版本)
- [诊断与反馈](#诊断与反馈)
- [从源码构建](#从源码构建)
- [已知限制与验证状态](#已知限制与验证状态)
- [文档索引](#文档索引)
- [许可与致谢](#许可与致谢)

## 项目定位

- 目标硬件：丰田凯美瑞先锋车机。具体能力取决于车机固件；参考固件型号见 [先锋车速文档](docs/PIONEER_VEHICLE_SPEED.md)。
- 适配内容：先锋有线连接、车机 5GHz 热点/蓝牙、方控与爱趣听协同、昼夜模式、可选 HUD/仪表导航、可选车速上报、开机自启。
- 上游通用能力继续保留：有线/无线 CarPlay、触控、音频、显示设置、诊断和更新等。
- 上游代码中的 BYD/DiLink、Geely/Lynk 等功能不在本适配版的支持范围内，也未在凯美瑞上验证。

## 支持范围

| 项目 | 说明 |
| --- | --- |
| 车机 | 凯美瑞先锋车机；其他车型/固件未验证 |
| Android | 6.0+（API 23）；不同固件的无线能力不同 |
| iPhone | 标准未越狱 iPhone，需启用 CarPlay |
| 有线 | USB 数据口 + 支持数据传输的线缆 |
| 无线 | 车机 5GHz 热点（实验性）、车载热点、Wi-Fi P2P（视系统版本）、现有 Wi-Fi/同一局域网 |
| 未支持 | 上游 BYD/DiLink/Geely 专属功能；未在对应固件验证的高级功能 |

> “支持”指代码路径已实现；是否可用仍取决于车机固件、iPhone 系统版本和实车验证结果。

## 功能

### 核心功能

- 有线/无线 CarPlay，本地认证，不需要账户或认证服务器。
- 触控、音频、分辨率/帧率/界面大小等显示设置。
- 连接失败原因提示、诊断报告、应用内反馈。
- 应用内更新检查（stable/beta 通道）。

### 凯美瑞适配

| 功能 | 说明 | 前提/状态 |
| --- | --- | --- |
| 先锋有线连接 | 针对先锋固件处理 USB/lwIP/VPN 链路、超时和重试 | 先锋固件 |
| 车机 5GHz 热点 | 使用原车蓝牙与车机权限自动创建热点 | 实验性；需支持的先锋固件 |
| 方控切歌 | 通过 WeCarFlow 桥接把原车上一曲/下一曲交给 CarPlay | 需安装兼容的隔离保护包 |
| 爱趣听保护 | 启动时只拉起桥接服务，CarPlay 使用期间协调爱趣听播放 | 需配套包 |
| 昼夜同步 | CarPlay 跟随原车白天/黑夜状态 | 先锋适配启用 |
| 开机自启 | 开机后按 Camry gate 拉起 DiPlay | 需开启设置；开机助手可选 |
| HUD/仪表导航 | CarPlay 导航转向/距离经 Meter 服务写入 HUD/仪表 | 实验性；验证有限 |
| 车速上报 | 将原车 CEAM 车速作为定位辅助提供给 iPhone | 默认关闭；需位置权限和固件 API |

## 安装与首次连接

### 准备

1. 主应用 APK 不随源码仓库提供。请使用项目发布渠道提供的安装包，或按[构建文档](docs/BUILD.md)自行构建。
2. 将 APK 安装到车机，不要安装到 iPhone。
3. 车机需允许安装 APK；不同固件的安装入口不同。
4. 可选配套包：
   - 爱趣听隔离保护：[wecarflow/release](wecarflow/release/)
   - 开机启动助手：[boot-launcher/README.md](boot-launcher/README.md)

> 覆盖升级必须使用相同包名和签名；不同签名无法覆盖安装。

### 首次启动

- 阅读并同意免责声明。
- 按提示授予蓝牙/附近设备、Wi-Fi/定位（旧系统）、麦克风、通知等权限。
- 在连接设置中选择连接方式。

### 有线连接

1. 使用支持数据传输的 USB 线和车机 USB 数据口。
2. 在 DiPlay 中选择 USB 连接。
3. 按 iPhone 提示允许 USB 配件/CarPlay；如出现本地 VPN 授权，请允许。该 VPN 只承载 USB 网络链路，不是互联网 VPN。

### 无线连接

- **车机 5GHz 热点（实验性）**：先在原车蓝牙中配对 iPhone，再在 DiPlay 选择该 iPhone。DiPlay 通过车机权限创建 5GHz 热点。
- **车载热点**：在车机打开热点，保存准确的名称和密码，保持 iPhone 蓝牙和 Wi-Fi 开启。
- **Wi-Fi P2P**：仅在设置页出现该选项的系统版本使用。
- **现有 Wi-Fi/同一局域网**：车机和 iPhone 连接同一路由器；关闭路由器客户端隔离。

> 无线连接依赖车机热点/蓝牙固件；首次使用建议在停车状态完成配对和验证。

## 凯美瑞专属设置

### 方控与爱趣听

- 方控链路：方向盘 → 爱趣听 PAL 监听 → 隔离保护服务 → DiPlay → iPhone 媒体命令。
- 需要安装兼容的隔离保护包；仅在 CarPlay 连接后转发，断开后不向旧会话发送命令。
- 播放保护提示可以关闭或“本次不再提示”，但不会解除播放保护。
- 详细链路、验收步骤和限制见 [先锋方向盘切歌输入](docs/PIONEER_STEERING_WHEEL.md)。

### 开机自启

- 在 DiPlay 设置中开启开机自启，并满足 Camry/Pioneer 固件的前置条件。
- 如需替换车机微信入口来拉起 DiPlay，可使用[开机启动助手](boot-launcher/README.md)。该 APK 包名为 `com.tencent.mm`，会占用车机微信入口；实车开机行为尚未验证，安装前请确认不需要车机微信。

### HUD/仪表与车速

- HUD/仪表导航为实验性功能，代码路径和部分实车证据见 [先锋 HUD 文档](docs/PIONEER_NAVIGATION_HUD.md)。
- 车速上报默认关闭，仅在启用先锋适配并提供位置权限时可选；缺失厂商 API 时该能力会停用，详见 [先锋车速文档](docs/PIONEER_VEHICLE_SPEED.md)。

### 昼夜模式

- 启用先锋适配后，CarPlay 跟随原车昼夜状态切换。

## 更新与版本

- 本仓库版本为 `0.6.x`，上游 DiPlay 版本为 `0.2.x`；两者不是同一版本号体系。
- 首页右侧显示“基于DiPlay 0.2.22版本构建”。
- 应用内通过项目更新服务检查 stable/beta 通道；下载后由 Android 安装器安装，不静默安装。
- 覆盖升级必须使用相同包名和签名；不同签名无法覆盖安装。
- 上游 0.2.22 的变更见 [发布说明](docs/RELEASE-NOTES-0.2.22.md)。

## 诊断与反馈

- **设置 → 诊断 → 保存诊断报告**：导出本地诊断文本；报告包含客户端 ID、连接状态、设备/版本、最近日志等。
- 应用内反馈：联网时上传诊断信息，无网络时先保存在本机。反馈包含客户端 ID、设备与版本、最近日志、HUD 设置、崩溃记录等；不收集账号、手机号或联系方式，日志中的蓝牙地址/IP 会脱敏。
- 反馈记录可查看、重试或删除；最多保留 5 条待上传记录。
- 具体隐私与法律风险见 [DISCLAIMER.md](DISCLAIMER.md)。

## 从源码构建

- JDK 25；Android SDK Platform 37；Build-Tools 36.0.0；NDK 28.2.13676358。
- 配置 `local.properties` 的 `sdk.dir`。
- 默认构建会打包 `.private/runtime-assets/offline-mfi/` 下的认证素材；缺失会停止构建。可用 `-PdiplaySourceOnly=true` 构建不含认证素材的源码验证包。
- 签名默认读取 `.signing/signing.properties` 或 `ANDROID_KEYSTORE_*` 环境变量。
- 构建命令：

  ```sh
  ./gradlew :mobile:assembleDebug
  ```

  输出：`mobile/build/outputs/apk/debug/mobile-debug.apk`。
- 详细步骤见 [BUILD.md](docs/BUILD.md)。注意该文档部分包名/模块说明继承自上游，实际 `applicationId` 以本仓库 `mobile/build.gradle.kts` 为准。

## 已知限制与验证状态

- 仅面向凯美瑞先锋车机；其他车型、其他先锋固件和 Android 版本未逐一验证。
- Android 6.0–8.1 的实车 CarPlay 支持取决于固件；无线连接对热点/蓝牙固件敏感。
- 方控：注册成功或命令入队不等于物理按键已通过实车验收。
- HUD/仪表：部分回调、闪烁影响和长时间稳定性仍待实车验证；当前不实现环岛出口编号。
- 开机启动助手：仅核对过 APK 包信息、目标包名和文件完整性，实车开机行为未验证。
- 车速上报：固件缺少 CEAM API 时自动停用；运行期失败会停止车速源，不回退为 GPS 或 0。
- 上游 BYD/DiLink/Geely 专属功能不在支持范围。
- 本项目不是 Apple 认证产品；配件身份为实验性、可能被提取，未来 iOS 兼容性不确定。使用风险见 [DISCLAIMER.md](DISCLAIMER.md)。

## 文档索引

| 文档 | 内容 | 归属 |
| --- | --- | --- |
| [先锋方向盘切歌](docs/PIONEER_STEERING_WHEEL.md) | 方控链路、验收 | 本适配 |
| [先锋 HUD/仪表](docs/PIONEER_NAVIGATION_HUD.md) | HUD 接入、实车证据 | 本适配 |
| [先锋车速](docs/PIONEER_VEHICLE_SPEED.md) | CEAM 车速、限制 | 本适配 |
| [开机启动助手](boot-launcher/README.md) | 包信息、校验 | 本适配 |
| [构建](docs/BUILD.md) | 工具链、命令 | 上游为主 |
| [0.2.22 发布说明](docs/RELEASE-NOTES-0.2.22.md) | 上游变更 | 上游 |
| [验证记录](docs/VALIDATION.md) | 上游验证 | 上游 |
| [免责声明](DISCLAIMER.md) | Apple/MFi、法律风险 | 项目 |
| [第三方许可](docs/THIRD_PARTY_NOTICES.md) | 许可证 | 项目 |
| [更新服务](update-service/README.md) | 更新/反馈服务 | 维护者 |

> `docs/` 下部分文档继承自上游，涉及 BYD/DiLink/Geely 的段落不适用于本适配版；以本 README 和 `PIONEER_*` 文档为准。

## 许可与致谢

- 本项目基于 [DiPlay](https://github.com/shihabal3amri/DiPlay)，遵循 GPL-3.0（见 [LICENSE](LICENSE)）。
- 上游基于 [xcertplay](https://github.com/shilapi/xcertplay)（GPL-3.0）；界面设计源自 DiAuto（AGPL-3.0）。
- CarPlay、iPhone 等是 Apple Inc. 的商标；本项目与 Apple 无关联、未获授权或认可。
- 修改或分发时请保留上游与第三方许可声明。
