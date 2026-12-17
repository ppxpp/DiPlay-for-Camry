# DiPlay 八代半凯美瑞 A 导航适配版

让八代半凯美瑞 A 导航车机使用 CarPlay 的适配版本。保留原车方向盘切歌、声音切换、昼夜模式和爱趣听使用习惯。

> 本仓库不是上游 DiPlay 官方仓库。上游面向比亚迪等车机的功能说明、下载入口和问题反馈不适用于这里。

<p align="center">
  <img src="docs/images/camry-a-navigation-screen.jpg" alt="八代半凯美瑞 A 导航车机运行 CarPlay" width="100%">
</p>
<p align="center"><sub>八代半凯美瑞 A 导航车机运行 CarPlay</sub></p>

## 相关链接

- [官网](https://diplay.mgulu.com)
- [安装教程](https://my.feishu.cn/wiki/DrNzwzq6miBWFUk6t1gcYSVwn3g)
- [版本历史](https://my.feishu.cn/wiki/X7EIwlNS8iGKwqkOJ76c73dTn2g)
- [下载页面](https://diplay.mgulu.com/history/)
- [问题反馈](https://github.com/ppxpp/DiPlay-for-Camry/issues)

## 适用车型

- **八代半凯美瑞 A 导航车机**。
- 判断方法：车机内有“车载微信”APP，就是 A 导航；没有车载微信的车机不是 A 导航，本适配版不保证适用。
- 车机系统为 Android 6.0 及以上。
- iPhone 无需越狱，但需要支持并开启 CarPlay。
- 其他车型、其他车机固件未验证，可能无法使用。

## 主要功能

- 有线 CarPlay：通过 USB 数据线连接 iPhone。
- 无线 CarPlay：使用原车蓝牙和车机热点连接（实验性）。
- 方向盘上一曲/下一曲：通过配套的 WeCarFlow 桥接交给 CarPlay。
- 爱趣听协同：CarPlay 使用期间协调爱趣听播放，减少两个应用抢声音。
- 昼夜同步：CarPlay 跟随原车白天/黑夜状态切换。
- 开机自启：车机启动后自动打开 DiPlay（需要开启设置并满足车机条件）。
- 仪表/HUD 导航提示：实验性功能，部分车机可能需要额外配置。
- 车速辅助定位：可选功能，默认关闭，需要车机固件和位置权限支持。

## 安装前准备

1. 车机需要允许安装 APK。
2. 从[官网](https://diplay.mgulu.com)或[下载页面](https://diplay.mgulu.com/history/)获取安装包；源码仓库中不包含签名 APK。
3. 首次安装建议先阅读[安装教程](https://my.feishu.cn/wiki/DrNzwzq6miBWFUk6t1gcYSVwn3g)。
4. 建议停车后操作，首次连接时不要同时打开其他 CarPlay 类应用。
5. 如需方向盘切歌，安装配套的隔离保护包，见 [wecarflow/release](wecarflow/release/)。
6. 如需开机自启，可使用[开机启动助手](boot-launcher/README.md)，安装前请先阅读其中的注意事项。

## 安装与首次打开

1. 把 DiPlay 安装到车机，不要安装到 iPhone。
2. 打开 DiPlay，阅读并同意免责声明。
3. 按提示授予蓝牙、Wi-Fi/定位、麦克风和通知等权限。
4. 在连接设置中选择有线或无线连接方式。

> 覆盖安装请使用同一来源的安装包；不同签名的安装包无法直接覆盖。

## 连接 CarPlay

### 有线连接

1. 使用支持数据传输的 USB 线，连接车机的 USB 数据口。
2. 在 DiPlay 中选择 USB 连接。
3. 按 iPhone 提示允许 CarPlay。如果出现本地 VPN 授权，请允许；它只用于 USB 连接，不是上网 VPN。

### 无线连接

- **车机热点（实验性）**：先在原车蓝牙中配对 iPhone，再在 DiPlay 中选择这台 iPhone。应用会通过车机权限创建 5GHz 热点。
- **车载热点**：在车机打开热点，并把准确的名称和密码保存到 DiPlay。保持 iPhone 蓝牙和 Wi-Fi 开启。
- **Wi-Fi P2P**：只有设置页出现该选项时才使用。
- **现有 Wi-Fi/同一局域网**：让车机和 iPhone 连接同一个路由器，并关闭路由器的客户端隔离。

> 无线连接受车机热点和蓝牙固件影响较大。首次使用时建议在停车状态完成配对和验证。

## 凯美瑞专属功能

### 方向盘切歌

- 需要安装兼容的隔离保护包。
- CarPlay 连接后才会转发按键；断开后不会向旧连接发送命令。
- 安装、验收和限制见 [先锋方向盘切歌说明](docs/PIONEER_STEERING_WHEEL.md)。

### 爱趣听协同

- DiPlay 启动时只拉起需要的桥接服务，不启动爱趣听的播放器。
- CarPlay 使用期间会协调爱趣听播放，减少声音冲突。
- 播放保护提示可以关闭或选择“本次不再提示”，但不会解除播放保护。

### 开机自启

- 在 DiPlay 设置中开启开机自启。
- 如需替换车机微信入口来拉起 DiPlay，可使用[开机启动助手](boot-launcher/README.md)。该安装包会占用车机微信入口，且实车开机效果尚未验证，安装前请确认不需要车机微信。

### 仪表/HUD 与车速

- 仪表/HUD 导航提示为实验性功能，说明和当前验证情况见 [先锋 HUD 说明](docs/PIONEER_NAVIGATION_HUD.md)。
- 车速辅助定位默认关闭，仅在开启先锋适配并提供位置权限时可选，详见 [先锋车速说明](docs/PIONEER_VEHICLE_SPEED.md)。

## 更新

- 打开应用后在设置或关于页面检查更新。
- 版本历史：[版本历史](https://my.feishu.cn/wiki/X7EIwlNS8iGKwqkOJ76c73dTn2g)
- 下载新版本：[下载页面](https://diplay.mgulu.com/history/)
- 下载完成后由 Android 安装器安装，不会静默安装。
- 覆盖升级请使用同一来源、同一签名的安装包。

## 遇到问题

| 现象 | 先检查 |
| --- | --- |
| 有线连接不上 | 是否使用数据线；是否插在 USB 数据口；iPhone 是否允许 CarPlay |
| 无线连接不上 | 车机热点名称/密码是否正确；iPhone 蓝牙和 Wi-Fi 是否开启；是否已在原车蓝牙中配对 |
| 没有声音 | 车机当前音源是否正确；CarPlay 音量；是否同时在播放爱趣听 |
| 方向盘按键无效 | 隔离保护包是否安装；CarPlay 是否已连接；详见方控说明 |
| 开机不自启 | 设置是否开启；车机是否允许自启；开机助手是否已安装并配置 |
| 其他问题 | 使用应用内“一键反馈”，记下反馈编号，并按下方步骤提交 Issue |

## 反馈与 BUG 提交

遇到问题时，请使用应用内的“一键反馈”，再把反馈编号和照片提交到 GitHub Issue。

### 第一步：一键反馈

1. 打开 DiPlay 的“发送反馈”入口（问题页面里的“反馈此问题”也可以）。
2. 选择问题类型，填写问题描述（必填）。
3. 点击“一键反馈”。联网时会立即上传；没有网络时会先保存在本机，联网后可在“反馈记录”中重试。
4. 发送成功后，记下页面显示的“反馈编号”。

一键反馈会自动附带脱敏后的诊断信息，不需要手动导出报告。日志中的蓝牙地址、IP 等会自动脱敏，不会收集账号、手机号或联系方式。

### 第二步：拍照并提交 Issue

1. 拍下故障现象：车机屏幕、相关设置页或报错画面。
2. 打开 [新建 Issue](https://github.com/ppxpp/DiPlay-for-Camry/issues/new)。
3. 标题建议使用：`[BUG] 简要描述问题`。
4. 正文请附上：
   - 一键反馈返回的**反馈编号**
   - 故障照片
   - 车型与车机固件版本
   - iPhone 型号与系统版本
   - 连接方式（USB / 车机热点 / Wi-Fi P2P / 现有 Wi-Fi）
   - 复现步骤、发生时间、预期结果和实际结果
5. 提交后，维护者会用反馈编号查询对应的诊断信息。

> “已发送”只表示服务端已收到反馈，不代表问题已经被处理；请在 Issue 中继续跟踪。

## 注意事项

- 仅面向凯美瑞先锋车机；其他车型、其他车机固件和 Android 版本未逐一验证。
- 上游面向比亚迪、DiLink、Geely 等车机的专属功能不适用于本适配版。
- 仪表/HUD、方向盘切歌、开机自启等功能仍可能受车机固件影响，请以实车结果为准。
- 本项目不是 Apple 认证产品，使用风险由使用者自行承担。使用前请阅读 [免责声明](DISCLAIMER.md)。

## 进阶说明

| 文档 | 内容 |
| --- | --- |
| [先锋方向盘切歌](docs/PIONEER_STEERING_WHEEL.md) | 安装、验收与限制 |
| [先锋 HUD/仪表](docs/PIONEER_NAVIGATION_HUD.md) | 功能说明与验证情况 |
| [先锋车速](docs/PIONEER_VEHICLE_SPEED.md) | 车速辅助定位说明 |
| [开机启动助手](boot-launcher/README.md) | 安装包信息与注意事项 |
| [免责声明](DISCLAIMER.md) | Apple、MFi 与使用风险 |

## 许可

本项目基于 [DiPlay](https://github.com/shihabal3amri/DiPlay)，遵循 GPL-3.0（见 [LICENSE](LICENSE)）。CarPlay、iPhone 等是 Apple Inc. 的商标；本项目与 Apple 无关联，也未获 Apple 授权或认可。
