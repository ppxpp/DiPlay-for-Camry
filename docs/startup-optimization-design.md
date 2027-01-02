# DiPlay 启动优化设计方案

> **目标**：让 CarPlay 连接流程尽可能快地开始，与 UI 页面彻底解耦。
> 连接引擎在后台独立运行，UI 仅作状态呈现层，可随时销毁而不影响连接。

---

## 一、新方案架构

```
Application.onCreate()   （进程创建即执行）
  ├─ 后台线程：DiPlayBootstrap.ensure()     → MFi 离线证书预热
  ├─ 后台线程：PioneerRootSession.start()   → root 通道拉起（拉起 helper + 握手）
  ├─ ConnectionOrchestrator.prepare()       → 读连接偏好
  └─ if (shouldAutoConnect()) ConnectionOrchestrator.start()
             │
             ▼
ConnectionOrchestrator   （后台独立运行，不依赖任何 Activity；持有连接直到断开 / 失败）
  StateFlow: Preparing / PermissionsNeeded / Connecting(step, task) / Running / Failed
     ├─ 只读订阅 → StartupActivity（可选，纯进度呈现，可随时销毁）
     │               PermissionsNeeded → 弹系统权限；Running → 跳 CarPlayHostActivity
     └─ 建连     → CarPlayController（MFI → PHONE → iAP2 → 会话）
                            │
                            ▼
CarPlayHostActivity（Surface 视频渲染）  ← 只是呈现层：可随时销毁 / 返回，不影响后台连接

（BootReceiver / Launcher / 蓝牙 / USB 唤醒 只负责拉起进程，
  连接统一在 Application.onCreate() 内触发）
```

---

## 二、新方案流程：进程启动 → 连接创建

### 2.1 总览

```mermaid
flowchart TD
    TRIG["触发源：BootReceiver / 蓝牙 / USB 唤醒 / Launcher 入口<br/>只负责拉起 DiPlay 进程"] --> APP["DiPlayApplication.onCreate()<br/>· 后台线程：DiPlayBootstrap.ensure()（MFi 预热）<br/>· 后台线程：PioneerRootSession.start()（root 通道拉起：拉起 helper + 握手）<br/>· ConnectionOrchestrator.prepare()<br/>· if (shouldAutoConnect()) ConnectionOrchestrator.start()"]

    APP --> ORCH["ConnectionOrchestrator（后台独立运行，不依赖任何 Activity）<br/>权限检查 → beginConnection()（后台线程）"]
    ORCH --> CTRL["CarPlayController 建立连接<br/>MFI 认证 → 传输通道（无线 / 有线）→ iAP2 握手 → CarPlay 会话"]

    ORCH -.->|StateFlow（只读订阅）| UI["StartupActivity（可选，纯进度呈现）<br/>渲染进度 → 按需弹权限 → Running 跳 CarPlayHost"]
    UI -->|State = Running| HOST["CarPlayHostActivity<br/>挂载 Surface → 视频渲染（可随时销毁，不影响连接）"]
```

### 2.2 入口路由

触发源只负责**拉起 DiPlay 进程**（即触发 `Application.onCreate()`），不碰连接逻辑。连接启动统一在 `Application.onCreate()` 内完成。

```mermaid
flowchart TD
    T["触发源（只负责触发进程创建）<br/>· BootReceiver：BOOT_COMPLETED / LOCKED_BOOT_COMPLETED<br/>· Launcher 入口（无界面路由）<br/>· USB attach / 蓝牙唤醒"]

    T -->|拉起 DiPlay 进程| A["DiPlayApplication.onCreate()<br/>· 后台线程：DiPlayBootstrap.ensure()<br/>· 后台线程：PioneerRootSession.start()<br/>· ConnectionOrchestrator.prepare()<br/>· if (shouldAutoConnect()) ConnectionOrchestrator.start()"]

    A -->|start()| B["ConnectionOrchestrator.start()<br/>1. 权限检查（位置 / 通知 / 无线）<br/>2. 读连接配置（transport / MFi / 显示 / 音频 / 位置）<br/>3. 独立线程开始建立连接 → State.Connecting"]
    B --> C["CarPlayController 建立连接（详见第三节）"]
    C -->|State = Running| D["CarPlayHostActivity 挂载 Surface<br/>（若 StartupActivity 在前台则跳转后 finish）"]

    U["StartupActivity（可选，纯进度呈现）<br/>· 极简进度布局<br/>· 订阅 ConnectionOrchestrator.state（不调用 start()）<br/>· PermissionsNeeded → 弹系统权限框<br/>· Running → startActivity(CarPlayHost)"] -.->|只读订阅 StateFlow| B
```

---

## 三、连接建立详细流程（CarPlayController）

> 图例：`-->` 串行；同一 subgraph 内的分支为**并行**；`-.->` 依赖/等待。
> 无线场景下最耗时的是**热点启动（真正拉起 AP）**，热点跨会话常驻（见 3.0），只有首次或需要重启时才付这个成本。新方案按 camryplay 的先锋车机实测路线：**绕开系统 SoftApManager/Tethering/wpa_supplicant，自己在 `bcm1` 上起 hostapd，并用随包的 `pioneer-dhcp` 发地址**（5GHz 信道 149 一次起完，20MHz 起播后再用 `wl chanspec 149l` 切 40MHz）。热点预热（`PREPARE`）在连接开始的第一时间发起，只写 hostapd 配置、放行 `bcm1`、`ndc` 登记本地网络并清理上次中断残留的扫描抑制（重活放后台），不启动 AP、不切信道；真正 `START` 在 `startWirelessHotspot()` 才发。
> MFI 只走 **LOCAL 离线证书**（加载本地文件 + 本地签名，无硬件、无 USB、无网络），毫秒级、不是关键路径：不需要与热点并行，也不产生任何 USB 权限要求。
> 无线分支与热点并行的还有：`bindVpn()`、蓝牙 bootstrap 的 BT 连接 + `Iap2Session.openWireless`（不等 SSID / 不等 MFi）；SSID 到达后 `authenticate` 与 `attachWireless` + Bonjour 并行，`StartSession` 前才汇合。

```mermaid
flowchart TD
    START(["ConnectionOrchestrator.start()<br/>开始连接"]) --> PREWARM
    START --> CFG
    START --> LOC

    subgraph P1 ["发起连接时立刻并行"]
        PREWARM["① 后台线程：热点早准备 PREPARE（不拉 AP/不切频：写 hostapd.conf + 放行 bcm1 + ndc 登记 + 清理残留扫描抑制，最先发起）<br/>PioneerVehicleHotspot.prewarm()<br/>请求内部先等 root READY；仅无线，有线跳过"]
        CFG["② 构建配置 + 创建 CarPlayController<br/>createRuntimeConfig / createAirPlayConfig<br/>createMediaSink / createMediaEngine<br/>（轻量对象装配，不创建 codec）"]
        LOC["③ 后台线程：locationProvider.start()<br/>（仅 locationReportingEnabled；不阻塞连接主链）"]
    end

    CFG --> CTRL["controller.start() → startPrepared()<br/>有线：USB 权限/插拔广播<br/>（热点 lane 预热已在跑，不重复发起）"]
    CTRL --> MFI["Phase 1: startMfi()<br/>DiscoveringMfi → MfiReady<br/>LOCAL 离线证书（本地文件；无硬件、无 USB、无网络，毫秒级）"]
    MFI --> PHONE["startPhone()<br/>→ 分支：无线 / 有线"]

    subgraph WLB ["Phase 2a: WIRELESS 无线路径（分支A）"]
        WLSTART["startWireless(generation) phase=WIRELESS<br/>onStatus(StartingHotspot)"] --> CLOSEW["会话级清理（不含热点；closeWirelessStack；冷启动无旧会话 → 直接跳过）<br/>取消旧 generation / 解阻塞蓝牙 I/O / 停 watchdog<br/>关 tunnel、Bonjour、脱绑 AirPlay listener<br/>释放串口连接与会话租约 / 复位状态位"]
        CLOSEW --> ROOT["（先锋）ROOT: PioneerRootSession.ready()"]
        CLOSEW --> VPN["并行：bindVpn()<br/>（attach 前就绪）"]
        ROOT --> BTBOOT["并行线程：蓝牙 bootstrap<br/>PioneerVehicleWireless.connect → Iap2Session.openWireless<br/>（不等 SSID、不等 MFi）→ 等 SSID latch"]
        ROOT --> HS["startWirelessHotspot()<br/>热点状态检查：bcm1 在且 operstate=up + hostapd 在跑 → 复用（resume：FW 规则 + 轻校验）<br/>否则启动：若预热标记（当前 boot_id + 热点租约 token 匹配的 laying/laid）有效则直接 START，否则 PREPARE（hostapd.conf + 防火墙 + ndc）→ START（写 boot_id:token 的 session → 等 wlan0 → 建/复用 bcm1 → 起连接 app socket 的 pioneer-dhcp/serve 守护 → hostapd 5GHz 20MHz → ON_AIR → 切 40MHz + 地址/路由；仅存在当前 boot_id 的旧 session 标记时才先 STOP）<br/>（PIONEER_VEHICLE；其余模式保留但非先锋路径）"]
        HS -->|SSID latch| BTBOOT
        HS --> HOTREADY["onStatus(HotspotReady) → onStatus(WaitingForPairedIphone)<br/>地址选择 HotspotAddressPolicy"]
        HOTREADY --> ATTACH["onStatus(AttachingNetwork)<br/>attachWireless()：在热点接口绑定 AirPlay TCP listener"]
        VPN -.->|attach 前需就绪| ATTACH
        ATTACH --> BONJ["CarPlayBonjour.start() mDNS 发布"]
        BONJ --> CTRL2["Iap2WirelessControlClient.run()<br/>→ 发送 StartSession（SSID/密码/IP/端口/deviceIdentifier/publicKey）"]
        BTBOOT --> AUTH["并行：蓝牙认证（需 SSID + MFi）<br/>Iap2WirelessControlClient.authenticate"]
        AUTH --> CTRL2
        BONJ -.->|非 Pioneer 回退| RFCOMM["RFCOMM connect → Iap2Session.openWireless<br/>onStatus(ConnectingBluetooth)"]
        RFCOMM -.-> CTRL2
        CTRL2 --> IPHONE["iPhone 收到 StartSession → 加入热点 → TCP 连入<br/>onTcpAccepted → AirPlay 会话（CONNECT/SETUP）<br/>→ 视频流 type 110 → 首帧"]
        IPHONE --> TUN["iPhone 打开 type-130 iAP2 隧道<br/>startWirelessTunnelControl() → onWirelessTunnelReady"]
        TUN --> HANDOFF["maybeCompleteWirelessHandoff()<br/>关闭蓝牙 bootstrap 传输 → onStatus(WirelessActive)"]
    end

    subgraph WIB ["Phase 2b: WIRED 有线路径（分支B）"]
        WIREDSTART["startIphone() phase=IPHONE<br/>onStatus(DiscoveringIphone)"] --> DISC["checkIphoneAvailability()<br/>找到 iPhone → requestIphonePermission()<br/>未找到 → 轮询 WaitingForIphone / IphoneNotListed"]
        DISC --> REENUM["beginReenumeration(device)<br/>onStatus(SelectingConfiguration / WaitingForReenumeration)"]
        REENUM --> DATA["openDataPaths(device)<br/>onStatus(OpeningDataPaths)<br/>iphoneHost.openIap2UsbSessionAsync()"]
        DATA --> STACK["runStack() phase=CONTROL<br/>Iap2UsbMuxHost → onStatus(Pairing) → onStatus(ConnectingControl)<br/>LockdownPairingClient / LockdownCarKitClient<br/>Iap2Session.open → attachVpn(NCM) → onStatus(RunningControl)<br/>Iap2WiredControlClient.run → 发送 StartSession"]
        STACK --> WIPHONE["iPhone 经 NCM 连入 → onSessionActive<br/>AirPlay 会话 → 视频 / 音频 / 触控"]
    end

    PHONE -->|WIRELESS| WLSTART
    PHONE -->|WIRED| WIREDSTART
    PREWARM -.->|等待/取用预热结果（单槽串行）| HS
    HANDOFF --> RUN["Phase 3: CarPlay 运行<br/>视频 / 音频 / 触控 / 传感器 / 方控"]
    WIPHONE --> RUN
```

### 3.0 无线分支的简化要点（新方案）

- **热点启动改为 hostapd + 自建 DHCP（参考 camryplay）**：不再走系统 Tethering（`IConnectivityManager.startTethering` → SoftApManager → wpa_supplicant AP 模式先按 `frequency 2` 起 2.4G → 再 disable/enable 重起 5G），改为 root helper 在专用虚拟网卡 `bcm1` 上直接起 `/system/bin/hw/hostapd -B`，并用随 APK 打包的 `pioneer-dhcp` 发地址。`bcm1` 通过 `wl -i wlan0 interface_create ap` 创建后**永不删除**（删掉或重复创建会让该芯片卡死约 100 秒）；系统 Wi-Fi（`wlan0`）保持开启不动。
- **启动时序（单次 5GHz 起播 + 早准备）**：
  1. `PREPARE`（连接一开始就发，不启动 AP、不切信道，只做一次）：把 app 写好的 `hostapd.conf` 复制到 `wifi` 用户可读的 `run/hotspot/ap/`，后台执行 `iptables/ip6tables` 放行 `bcm1` + `ndc network interface add local bcm1`（冷开机 2–5 秒的活，提前做），把本次 boot_id + 热点租约 token 写入 `laying/laid` 标记；
  2. `START` 先检查标记：预热已经有效就不重复 `PREPARE`；随后写入 `boot_id + token` 的 `session`，等 `wlan0` 出现（+0.2s，不等 WifiManager 的“已启用”——系统那边固定多睡 1 秒）→ 建/复用 `bcm1` + `wl scansuppress 1` → **先起 `pioneer-dhcp`/serve 守护**：它先绑定 `bcm1` 与 UDP 67，连回 app 的 `LocalSocket` 并写 `dhcp.sock.ready`，确认连接后才由同一个守护拉起 hostapd 并写 `hostapd.launched`（因此不存在“hostapd 已起、负责清理它的守护还没起”的窗口）→ hostapd 按 5GHz/信道 149/**20MHz** 起播（配置不写 `country_code`：该驱动不回信道表更新，写了白等约 5 秒；按 40MHz 直接起会先扫邻居，实测 5 次 0 次成功）→ 等 `operstate=up`（此刻才把 SSID 给手机）→ `wl chanspec 149l` 切 40MHz，同时完成 `192.168.50.1/24` 地址与 `ndc` 路由；
  3. 复用时只做 `validateReadyLight()` + 重刷防火墙规则 + 重建 `WirelessHotspotInfo`，不重起 AP。
- **DHCP / 路由 / 流量**：`pioneer-dhcp` 只发地址、掩码、租期，**不发网关和 DNS**——iPhone 继续用蜂窝上网；地址按 MAC 哈希固定（热点重起后手机拿回原地址）。不再需要 `PioneerLocalOnlyPolicy` 的 FORWARD/DNS 拦截规则，也不再依赖系统 dnsmasq。
- **连接结束/失败不关闭热点**：AP 起来后一直保留（`PioneerHotspotRetention` 默认 `RETENTION_NEVER = -1` 永久保留；`activeHotspot.close()` 只是把句柄交回 retention slot，不是停 AP）；`PioneerHotspotRetentionService` 可删。应用进程死亡时 `LocalSocket` 断开 → `pioneer-dhcp` 退出 → 同一 serve 守护等 DHCP 返回后停 hostapd、撤防火墙/路由并清标记；hostapd 就是由这个守护在前置条件满足后启动的，因此 hostapd 存活期间不存在没有 app socket 宿主的窗口。若死在守护拉起之前，则由 helper 的失败清理或下次启动的幂等恢复兜底。
- **下一次连接只做「热点状态检查」**：`bcm1` 存在且 `operstate=up` + hostapd 在跑 → `resume()` 直接复用（`startMode = "retained"`，跳过热点创建）；否则才启动（启动时写固化凭据 + 固定 5GHz；不再比对 SSID/密码）
- 因此**第二次及以后连接完全跳过热点启动**（当前最大耗时项）；**复用命中时不需要预热**（预热只在需要启动 AP 时才有意义）
- `closeWirelessStack()` 只保留**会话级清理**：AirPlay listener 解绑、Bonjour、iAP2 隧道、watchdog、蓝牙 bootstrap、串口/会话租约、状态位；不碰热点；**冷启动无旧会话时直接跳过**
- **并行起手**：`bindVpn()` 与热点启动并行（attach 前就绪）；蓝牙 bootstrap 的 BT 连接 + `Iap2Session.openWireless` 不等 SSID / 不等 MFi（与热点启动并行）；SSID 到达后 **authenticate 与 attachWireless + Bonjour 并行**，`StartSession` 前才汇合
- **热点校验去重**：不再反复 `validateReadyLight()` / `validateReady()`（当前 5 次）——自己刚启动的 AP 不需要再验，复用前做 1 次轻校验、`StartSession` 前做 1 次确认
- **连接随时终止 / 进程死亡**：
  - 前台命令统一经 `pioneer-command-runner` 托管，取消时回收整个进程组；`START` 中途失败时 root helper 忽略取消信号同步执行一次幂等 `STOP`，避免半启动的 hostapd / `scansuppress` 残留；
  - `PREPARE` 的分离尾任务会捕获自己的 `boot_id + token`，执行前和写回 `laid` 前都校验仍是当前轮次；被旧进程遗留的尾任务即使晚到，也不能清掉新一轮 `laying` 或覆盖 `laid`；
  - `START` 在拉起 hostapd 前先写入带 `boot_id + token` 的 `session`，并启动与 app socket 绑定的 DHCP/serve 守护；守护在绑定 UDP 67、连上 app socket 并写 `dhcp.sock.ready` 后才拉起 hostapd，随后写 `hostapd.launched` 并等待 DHCP。启动 DHCP 前、拉起 hostapd 前和 DHCP 退出后的自动清理前都校验该归属。`serve.pid` 只记录本租约的 supervisor；`STOP` 先停 DHCP/hostapd（让仍然存活的 serve 守护自行完成幂等清理），确认或回收残留守护后再清理标记，因此即使 `STOP` 自己在中途中止，也不会出现“先杀掉守护、hostapd 还在”的状态，旧 `serve` 也不会延迟拆掉新一轮热点；
  - app 存活期间正常取消由 `OwnedPioneerHotspot` 关闭 DHCP socket 并执行幂等 `STOP`；app 进程直接被杀死时 socket 断开，`pioneer-dhcp` 退出，父脚本自动 `down`；若死在 `serve` 拉起之前，root helper 的失败清理、`session`/`laying` 标记与下一次 `PREPARE`/`START` 的幂等恢复共同兜底；
  - 复用 retained AP 期间若连接被取消，不会把原本可用的 AP 误关掉；
  - 常驻 root 服务的 owner 存活检查为 1 秒；owner 消失时先关闭 IPC、取消活动任务，再在退出前等待 hotspot lane 最多 35 秒完成幂等清理（超过 30 秒的 `STOP` 上限才强制中断）；新 root owner 最多等待 40 秒接管 `owner.lock`，避免旧清理未完成就启动第二轮热点；drain 只由一个线程执行，避免 `LocalServerSocket.close()` 唤醒主线程后重复退出或覆盖 `CLOSED` 状态；活动热点请求自身每 50ms 检查取消，不等 owner 轮询。这样 app 被杀后既不会留下长时间被占用的 root owner，也不会在清理完成前直接退出 root 进程。
- **设备随时重启**：`session`、`laying`、`laid`、`hostapd.launched` 都绑定 `boot_id`（其中租约类标记还绑定本次 token），`waitCommand` 只等待当前 `boot_id` 的 session；重启后旧标记不会命中，也不会白等旧 session；下次 `PREPARE` 覆盖配置、规则和地址路由，旧 boot 的 iptables/ndc 状态随内核重启消失。`bcm1` 永不删除，hostapd/DHCP/server 进程随重启自然消失，不存在必须人工清理的上一轮热点。
- **半成品恢复简化**：保留 `session`/`serve.pid`/`wait`/`laying`/`laid` 记号与幂等 `STOP`（终止 serve 与 DHCP、杀 hostapd、撤规则/路由/地址，不删 `bcm1`）；不再需要 `STOP_OWNED` / `RELEASE` / `EarlyApStartup` / `first-select gate` / `PioneerLocalOnlyPolicy` 等重机制
- 触发重启热点的条件：`bcm1` 接口消失（系统重开 Wi-Fi 时会发生）或 `operstate != up`、hostapd 不在、半成品恢复
- **SSID / 密码固化 + 固定 5GHz**：
  - 第一次按现有生成规则（`Camry-` + 4 位随机、16 位随机密码）生成，存入 app 私有 prefs（`pioneer-hotspot-credentials`）**固化**；之后永远用这一份，不再重新生成、不再读系统 AP 配置做比对/迁移
  - `PioneerHotspotConfiguration.hostapdConfig()` 直接渲染 hostapd 配置（5GHz ch149 / WPA2-CCMP / `max_num_sta=2` / 不写 `country_code`）
  - 车机设置里改过的热点名/密码不会再影响 DiPlay 的热点
- `allowRetention()` / `suppressRetentionForWired()` 只用于区分有线/无线（有线不保留 AP）：保留

### 3.1 状态值（CarPlayStatus 序列）

| 路径 | 状态序列 |
|---|---|
| 无线 | `DiscoveringMfi` → `MfiReady` → `StartingHotspot` → `HotspotReady` → `WaitingForPairedIphone` → `ConnectingBluetooth` → `RunningWireless` → `WirelessActive`（异常 → `WirelessActiveFallback`） |
| 有线 | `DiscoveringMfi` → `MfiReady` → `DiscoveringIphone` → `RequestingIphonePermission` → `SelectingConfiguration` → `WaitingForReenumeration` → `OpeningDataPaths` → `Pairing` → `ConnectingControl` → `RunningControl` |

（这些是底层 `CarPlayStatus`；UI 不直接展示它们，而是由 `ConnectionProgress.status()` 映射为 3.2 的 `ConnectionStep` + `ConnectionTask` 展示当前环节。）

### 3.2 状态机（ConnectionOrchestrator）

**控制状态**（粗粒度，管流程 / 生命周期）：

```
                     ┌──────────┐
                     │   Idle   │
                     └────┬─────┘
                          │ prepare()
                          ▼
                     ┌───────────┐
                     │ Preparing │
                     └────┬──────┘
                          │ start()
                          ▼
               ┌─────────────────────┐
               │  PermissionsNeeded   │──── 用户拒绝 ──→ Failed
               └──────────┬──────────┘
                          │ 用户同意
                          ▼
      ┌────────────────────────────────────────┐
      │ Connecting(transport, step, task, ...)  │◄──────── 点击重试 / 自动重连
      │   transport : WIRED / WIRELESS          │
      │   step : ConnectionStep（当前环节）      │
      │   task : ConnectionTask + state + detail│
      └──────┬───────────────────────┬─────────┘
        成功 │                       │ 失败
             ▼                       ▼
      ┌──────────┐            ┌──────────┐
      │ Running  │            │  Failed  │
      └────┬─────┘            └──────────┘
           │ 断开 / 用户停止
           ▼
      ┌──────────┐
      │   Idle   │
      └──────────┘
```

**状态自带连接方式**：`transport`（有线/无线，以及决定步骤序列的通道 `ConnectionChannel`：`WIRED` / `WIRELESS` / `PIONEER_WIRELESS`）是**状态字段本身**——Orchestrator 在状态进入 `Preparing` / `Connecting` 那一刻就把配置快照写进状态，之后每次状态发射都带着它；UI **只读状态**，不需要读配置、也不知道 `CarPlayRuntimeConfig` 的存在。

**Connecting 的内部粒度**：`Connecting` 不是一个不透明状态，而是带 `step` + `task` 的复合状态（`ConnectionProgressSnapshot`，通过 StateFlow 推给 UI）：

| 通道 | 步骤序列（`ConnectionStep`） |
|---|---|
| 先锋无线（`PIONEER_WIRELESS`） | `PREPARATION` → `NETWORK` → `DEVICE` → `CONTROL` → `WIRELESS_BOOTSTRAP` → `WIRELESS_JOIN` → `SESSION` → `VIDEO` |
| 其它无线 | `PREPARATION` → `NETWORK` → `DEVICE` → `CONTROL` → `SESSION` → `VIDEO` |
| 有线 | `PREPARATION` → `DEVICE` → `CONTROL` → `NETWORK` → `SESSION` → `VIDEO` |

每个环节在 UI 上对应一句文案（现有 zh-rCN 字符串，可直接沿用）：

| Step | 先锋无线 | 有线 / 其它 |
|---|---|---|
| `PREPARATION` | 系统就绪与准备 | 准备连接 |
| `NETWORK` | 准备车机热点 | 建立网络 |
| `DEVICE` | 连接 iPhone 蓝牙 | 连接 iPhone |
| `CONTROL` | 完成蓝牙认证 | 配对与认证 |
| `WIRELESS_BOOTSTRAP` | 引导无线连接 | — |
| `WIRELESS_JOIN` | 等待 iPhone 入网 | — |
| `SESSION` | 建立 CarPlay 会话 | 启动 CarPlay |
| `VIDEO` | 输出首帧 | 输出首帧 |

另外每个环节下还可以带子任务 hint（现有 `detail` 机制），例如 `WIRELESS_LINK` 的 `vehicle_bluetooth_wait` → “正在连接车机蓝牙…”、`WIRELESS_NETWORK` 的 `vehicle_wifi_enabling` / `vehicle_wifi_wait` → 开启车机 Wi-Fi / 等待热点就绪。

- 每个 step 下挂 `ConnectionTask`（`ConnectionTaskState`：`PENDING / RUNNING / COMPLETE / REUSED / RETRYING / FAILED / CANCELLED / SKIPPED`），带 `detail`（如 `vehicle_hotspot` / `vehicle_bluetooth` / `vehicle_auth` …）
- `ConnectionProgressSnapshot` 还带：`transport`（+ 通道）、`attempt`、`outcome`（`CONNECTING / RETRYING / FAILED / COMPLETE / CANCELLED`）、`waitingForUser`、`failure`、`device`，以及**时间戳**（不是耗时，见下）
- 底层 `CarPlayStatus`（3.1）→ 通过 `ConnectionProgress.status()` 映射到 `ConnectionStep` + `ConnectionTask`；**UI 不需要解析 CarPlayStatus 或日志字符串**

**连接方式与设备身份**（UI 能显示什么、什么时候能显示）：

| 信息 | 字段 | 何时已知 | 来源 |
|---|---|---|---|
| 连接方式（有线 / 无线） | 状态自带 `transport: WIRED / WIRELESS`（+ 通道 `WIRED / WIRELESS / PIONEER_WIRELESS`） | 进入 `Preparing` / `Connecting` 时由 Orchestrator 写入状态，状态全程携带；**UI 只读状态** | 配置快照，仅 Orchestrator 读取 |
| 设备名（无线） | `device.displayName` | 无线 `DEVICE` / `WIRELESS_LINK` 阶段蓝牙连上后（对端已配对时）；如配置了 `wirelessBluetoothDeviceAddress`，至少地址先已知 | `BluetoothDevice.name` / 先锋 SDK `PioneerAdapter.paired()` → `PairedDevice(name, address)` |
| 设备标识（有线） | `device.address` | 有线 `DEVICE` 阶段 USB 枚举后，只有 USB 节点路径（`UsbDevice.deviceName`，如 `/dev/bus/usb/001/002`）+ Apple `vendorId=0x05AC`；**没有用户可见名称** | `UsbManager` |
| 设备名 / 型号 / 蓝牙 MAC（权威） | `device.displayName` / `device.deviceId` / `device.wifiMac` / `device.model` | AirPlay `SETUP`（`SESSION` 末段，接近 `VIDEO`）；代码已有 `AirPlayDeviceInfo(name, deviceId, wifiMac, model)` 回调（`onDeviceInfo`，目前只透传 UI/日志），接入进度快照即可 | iPhone 自报 |

规则：
- UI **只依赖状态**：步骤序列、文案、耗时全部从状态推导（`transport`/通道决定用哪套 step，`device` 决定显示哪台设备）；不读 `CarPlayRuntimeConfig`、不读偏好、不调系统 API
- `device` 允许为 **null / 不完整**：连接尚未发生时车机无从知道是谁要连，UI 在未知时回退显示“iPhone / 新设备”，已知后（蓝牙对端或 AirPlay SETUP）替换为真实名称
- UI 文案由状态里的 `transport` + 当前 step + 已知 `device` 组合，例如：“正在通过无线连接 · 张三的 iPhone — 等待 iPhone 入网”；失败态也保留 `transport` 与已识别的 `device`，便于用户判断是哪台设备、以哪种方式失败
- 有线在 `SESSION` 之前只可能显示“iPhone（USB）”或 USB 路径，不要在有线初始阶段假装知道设备名

**状态是全量快照（不是增量事件）**：每次发射都带**完整的当前画面**——完整 step 列表（每步带状态与时间戳）、完整 task 列表、`transport`、`device`、`attempt`、`outcome`。UI 不做事件回放，也不需要日志。

```text
StepProgress {                      // 每个 ConnectionStep 一份
  step          : ConnectionStep
  state         : PENDING / RUNNING / COMPLETE / FAILED / SKIPPED
  enteredAtMs   : Long?             // 进入该环节的时刻（单调时钟）
  finishedAtMs  : Long?             // 完成/失败/跳过的时刻
}
ConnectionProgressSnapshot {
  transport, attempt, outcome, device, failure,
  steps : List<StepProgress>,       // 全量
  tasks : List<TaskProgress>,       // 同样带 startAtMs / endAtMs
  attemptStartedAtMs, ...
}
```

**耗时：状态只带时间戳，UI 自己算**

- 状态**不携带 `durations` / `elapsedMillis`**（那是点时刻值，晚订阅会看到陈旧读数）
- 当前环节耗时 = `now − enteredAtMs`；已完成环节耗时 = `finishedAtMs − enteredAtMs`；总耗时 = `now − attemptStartedAtMs`（重试时另带 `firstAttemptStartedAtMs`）
- UI 用一个 200–500ms 的本地 ticker 更新 `now`（读同一个 `SystemClock.elapsedRealtime()` 时基）再渲染；Orchestrator **只在该换环节时发一次新状态**，不为刷新读数定时发射
- 切换时只做一次 `clock()` 记时间戳（O(1)、无可变累计），不会出现“漏累计导致耗时错乱”

**中途打开 UI（晚订阅）**：能补回，前提是状态里必须保留每步的 `state + enteredAtMs + finishedAtMs`（而不是只有一个 `stepEnteredAtMs`）

- 状态由 **Application 作用域**的 Orchestrator 持有（`StateFlow`），与 Activity / ViewModel 无生命周期绑定；UI 晚打开、被销毁重建、切到后台再回来，订阅后立刻拿到 `StateFlow` 的当前值 = 完整画面
- 例子：后台已走到 `WIRELESS_JOIN`（`PREPARATION` / `NETWORK` / `DEVICE` / `CONTROL` / `WIRELESS_BOOTSTRAP` 已完成），此时打开 UI 立刻显示：前面各环节 `COMPLETE` + 各自耗时（`finishedAtMs − enteredAtMs`）、当前环节“等待 iPhone 入网”+ 实时耗时（`now − enteredAtMs`）、已识别的 `device`
- 跳过/复用的环节用 `SKIPPED` / task `REUSED` 表达（如热点复用命中），UI 照样能画出来
- 进入 `Running` 时保留本轮 attempt 的 step 时间线，因此连接建立之后才打开 UI 也能看到完整过程；重试则状态整体切到新 attempt（`attempt + 1`、`firstAttemptStartedAtMs` 保留）
- 进程被杀 = 连接也断，状态无需持久化，天然不会出现“状态与连接不一致”
- 反面做法（不要做）：只发增量事件/日志让 UI 累积、或让 UI 订阅中途才开始记录 → 晚打开的 UI 补不回历史

**状态说明**：

| 状态 | 含义 | UI 表现 |
|------|------|---------|
| Idle | 未启动 | 无 |
| Preparing | 预热：读取偏好、本地 MFI 证书加载 | 文字提示"正在准备…" |
| PermissionsNeeded | 缺少必要权限 | 弹出系统权限对话框 |
| Connecting(step, task) | 连接进行中；**`step` 是当前环节，`task` 是当前子任务（含 `detail`）** | 进度条 + 当前 step 标题 + 当前 task 的 detail 文案 + 已耗时 |
| Running | 连接已建立，session 就绪；**连接由 Orchestrator 持有直到断开 / 失败**（没有“交棒给 Host”这一步） | StartupActivity 在前台时 `startActivity(CarPlayHostActivity)` 并 `finish()`；Host 只是观察者，可随时销毁 / 返回，连接不受影响 |
| Failed | 连接失败 | 显示错误原因 + 可重试按钮 |

---

## 四、时序

```
时间 →
                                主线程                          后台线程
────────────────────────────────────────────────────────────────────────────────
入口触发 (BootReceiver / USB / 蓝牙 / 图标) → 拉起 DiPlay 进程
进程创建
Application.onCreate()          ═════ ~10ms
  Thread: DiPlayBootstrap         │                                ═══ MFi 预热
  Thread: PioneerRootSession      │                                ═══ root 通道拉起
  ConnectionOrchestrator.prepare  ═══ 读取偏好、预检
  if (shouldAutoConnect())        ═══
    ConnectionOrchestrator.start() ═══  ← 在 Application 中触发，不依赖 UI
      权限检查                     ═══
      权限齐 → beginConnection()  │                                ═══ 开始建立连接
                                  │                                ═══ 热点早准备 (PREPARE)
  startActivity(StartupActivity)  │  ← 可选：只负责展示进度
                                  │
StartupActivity.onCreate()       ═════ ~20-30ms（可后到，不影响连接）
  setContentView(极简进度布局)     ═══
  订阅 ConnectionOrchestrator     ═══
  state = Connecting (渲染进度)   ═══                                 ═══ MFI 认证
                                  │                                ═══ 热点复用/启动 (HotspotReady)
                                  │                                ═══ 蓝牙 RFCOMM iAP2
                                  │                                ═══ 发送 StartSession
                                  │                                ═══ iPhone 连入热点
                                  │                                ═══ AirPlay 会话 (SETUP)
                                  │                                ═══ type-130 iAP2 隧道
                                  │                                ═══ WirelessActive
                                  │
  state = Running                 ═══
    startActivity(CarPlayHost)    │
    finish()                      ═══
                                  │
CarPlayHostActivity.onCreate()   ═════ ~50ms (精简后)
  registerReceiver                 ═══
  挂载 Surface                     ═══
  （连接已在进行中）                 ═══
════════════════════════════════════════════════════════════════════════════════
从进程创建到开始建立连接：约 50-80ms（主线程无阻塞）
```

---

## 五、核心逻辑

### 5.1 Application 早期初始化

`Application.onCreate()` 在进程启动时立即执行，不等待任何 Activity，**只做 CarPlay 连接相关的事**：

1. **后台线程并行**：
   - `DiPlayBootstrap.ensure()` —— MFi 认证证书从 assets 复制到 noBackupFilesDir（首次约 5ms，后续 `ready==true` 时瞬间返回）。它已经是 `@Synchronized` + `@Volatile`，天然线程安全，不必串行阻塞主线程
   - `PioneerRootSession.start()` —— **root 通道拉起**：拉起 root helper 并完成握手（唯一一个 root 进程，见第六章）
2. `ConnectionOrchestrator.prepare()` —— 读取连接偏好、准备连接状态机
3. `if (shouldAutoConnect()) ConnectionOrchestrator.start()` —— 满足自动连接条件时，连接就从这里开始（**不经过任何 Activity**）

其它与 CarPlay 连接无关的初始化（崩溃记录、统计、更新检查、HUD 仪表、车机适配、设置页、外观主题等）全部移出连接关键路径。

### 5.2 ConnectionOrchestrator 连接编排器

生命周期绑定 Application，不依赖任何 Activity。对外通过 StateFlow 暴露状态。

核心要点：
- **`start()` 在 `Application.onCreate()` 中调用（触发源只负责拉起进程），不由任何 UI 页面调用**
- 状态：Idle / Preparing / PermissionsNeeded / Connecting / Running / Failed；**连接由 Orchestrator 持有直到断开 / 失败**（没有“交棒给 Host”这一步）
- 状态变更通过 StateFlow 推送给 UI，UI 销毁不影响后台连接；`Connecting` 携带 `ConnectionProgressSnapshot`（step / task / detail / 时间戳），UI 据此显示“当前环节”并自己算耗时
- `beginConnection()` 在独立线程执行，不阻塞主线程
- `startCarPlay()` 内部仍然会调用一次 `DiPlayBootstrap.ensure()` 作为兜底——此时预热早已完成，瞬间返回

### 5.3 StartupActivity 启动页

**只读订阅状态，不调用 `ConnectionOrchestrator.start()`**。只做四件事：

1. **呈现进度**：订阅 `ConnectionOrchestrator` 的 StateFlow（`ConnectionProgressSnapshot`），渲染当前 `ConnectionStep`（环节）+ 当前 `ConnectionTask`（含 `detail`）与耗时，并用**状态里的** `transport` + `device`（可能为未知）标出“哪种连接方式 / 哪台设备”——UI 只读状态，不读配置、不碰系统 API
2. **申请权限**：当状态为 `PermissionsNeeded` 时，调用系统权限对话框
3. **跳转 Host**：当状态为 `Running` 时，`startActivity(CarPlayHostActivity)` 然后 `finish()` 自己；Host 只是呈现层，销毁 / 返回不影响后台连接（Orchestrator 仍为 Running）
4. **操作入口**：切换连接方式（无线 / USB 有线）、切换设备、断开 / 取消连接（调 Orchestrator 命令），以及设置页入口

页面被销毁/回收不影响后台连接。启动页的布局、状态映射与交互规则见**第八章**；无需 `DiPlayActivity` 的数千行 View 构建代码。使用 `Theme.NoDisplay` 或带 `windowBackground` 的主题避免白屏。

### 5.4 DiPlayBootstrap.ensure() 不再串行

它被放在主线程 `DiPlayActivity.onCreate()` 中同步执行是当前阻塞来源之一。新方案中：

- `Application.onCreate()` 里丢到后台线程预热
- `startCarPlay()` 里仍然保留一次调用作为兜底——此时通常预热已完成，`ready==true` 瞬间返回
- 即使极端情况下预热还没跑完，`@Synchronized` 保证线程安全，短暂等锁（通常 < 1ms）

### 5.5 与现有代码的衔接

| 组件 | 变更 |
|------|------|
| `StartupActivity`（新增） | 启动页：只读订阅状态渲染连接进度 + 连接操作（切换方式 / 切换设备 / 断开 / 取消）+ 设置入口；不负责触发连接 |
| `SettingsActivity`（新增，`DiPlayActivity` 的仅设置子类） | 原 DiPlay 设置页整体迁入：概览 / 车机适配 / 连接 / 权限 / 显示 / 音频 / 导航 / 车辆 / 语言 / 诊断 / 高级 / 关于，含搜索、分类侧栏与日夜切换；继承 `DiPlayActivity` 的渲染，覆盖 `settingsHost = true`（不启动连接 / 热点，返回直接 `finish`）；顶栏「设置」落在设置概览（`SettingsActivity.intent()`，可带 `category` 决定落地分类）；启动页点击不可用的连接方式直达「连接设置」页（`SettingsActivity.connectionIntent()`，`page=connection`），返回直接 `finish` 回启动页；页面全屏显示；`DiPlayActivity` 不再作为主页 / 连接页入口 |
| `ConnectionOrchestrator`（新增） | 接管连接调度，在 `Application.onCreate()` 中触发 `start()`，取代 `DiPlayActivity` 的 connect 链路和 `CarPlayBackgroundSession` |
| `CarPlayHostActivity` | 保留 Surface 视频渲染；精简 `onCreate` 中非连接必需的初始化 |
| `AndroidManifest.xml` | 注册 `DiPlayApplication`；Launcher 入口改为无界面触发入口（如 `DiPlayLauncherActivity`），由它调 `start()` 并拉起 `StartupActivity` 显示进度；入口不再做 Disclaimer 门禁（暂时屏蔽） |
| `PioneerRootSession` / `PioneerRootSessionHelper` | 唯一 root 入口，由 `Application.onCreate()` 后台线程最早启动；helper 删除连接无关的 operation（`APPLICATIONS` / `ADB` / `DIAGNOSTIC` / `HUD_*` / `HOTSPOT_INTENT`），详见第六章 |
| `HotspotProbeHelper` | 保留；合并关键路径上的 `sh()` 调用，缩短 hotspot lane 占用 |
| `PioneerBlueforceHost` | 改为跨会话复用（连接结束不杀 host） |
| `PioneerVehicleHotspot` / `PioneerHotspotRetention` | 热点跨会话常驻：连接结束不关 AP；连接前只做状态检查，就绪则 `resume()` 复用；去掉定时关闭 retention 的配置 |
| `PioneerHotspotConfiguration` | SSID/密码按现有规则生成一次后固化在 app prefs，之后不再读系统 AP 配置比对/迁移；固定 5GHz；启动时 AP 已停就直接 `setWifiApConfiguration(固化值)` |
| `MfiTarget` | 只保留 `LOCAL` 离线证书；删除 `USB_CH341` / `I2C` / `REMOTE`（含 `Ch341UsbHost`、`LinuxI2cTransport`、`RemoteMfiAuthenticationClient`、`RequestingMfiPermission` 状态）——无线不再有任何 USB 权限要求 |
| `PioneerBluetoothBootstrap` | 拆成「连接就绪」+「认证就绪」两段：`attachWireless` + Bonjour 与 `authenticate` 并行，`StartSession` 前再等认证 |
| `bindVpn()` | 从 ROOT 模块挪出，与热点启动并行，`attach` 前就绪 |
| 热点校验 `validateReadyLight()/validateReady()` | 去重（当前 5 次 → 自启动不验；复用前 1 次轻校验 + StartSession 前 1 次确认） |
| `locationProvider.start()` | 移出 `startPhone()`，改为连接开始后台并行（仅 `locationReportingEnabled`） |
| `runWireless` 的 boot gate | 删除 `awaitBootCompletedIfNeeded()`（`config.waitForBootCompleted` / `sys.boot_completed` 等待）与 `WaitingForSystemBoot` 状态 |

不再兼容 DiPlay 原有的场景：旧主页 / 旧连接页 / 新手指引 / 备份 / HUD / 车机适配 / 外观主题 / 更新等全部从连接链路中移除（旧主页、旧连接页删除；设置拆成独立的 `SettingsActivity`，只作为启动页的二级入口，不在连接关键路径上，详见 8.7）。

---

## 六、root 进程策略（新方案）

> **结论**：常驻 root 进程只有 **1 个**（`PioneerRootSessionHelper`，uid 0，32 位 ART），跨 CarPlay 会话复用，生命周期 1:1 绑定主进程；主进程只在启动时与它握手一次，之后每次操作走一条 LocalSocket 上的长度前缀 JSON 帧。root 侧只保留**连接必需**的 operation / lane，与 CarPlay 连接无关的能力从 root helper 移除。

### 6.1 进程模型

| 特性 | 新方案沿用 / 调整 |
|---|---|
| 数量 | 1 个常驻 root Java 进程（`app_process` 起，uid 0，32 位） |
| 复用 | 跨 CarPlay 会话复用，重连不重启 root |
| 唯一入口 | 应用侧只有 `PioneerRootSession`（`start()` / `request()` / `status()`） |
| 幂等 | `start()`：已有 READY 缓存直接返回；描述符仍 `PENDING` 且未过 60s 不重复派发 |
| 防重叠 | helper 先 `FileLock` 抢 `files/root-init/owner.lock`，抢不到即 `ROOT_SERVICE_OWNER_BUSY`，永不出现两个 root owner |
| 生命周期绑定 | 描述符带 `boot_id + appPid + appStart + apk + uid + token`；helper 的 monitor 每 10s `requireOwner()`；owner 死/换 → 关所有 socket → 写 `CLOSED` → `exit(0)` |
| 应用侧进程 | 仍是单进程（manifest 无 `android:process`），连接跑在 Application 起的后台线程里，不新增应用进程 |

```mermaid
flowchart TD
    subgraph APP["DiPlay 主进程（单进程）"]
        A1["Application.onCreate()<br/>后台线程：PioneerRootSession.start()"]
        A2["连接线程：CarPlayController<br/>各 lane 调用方（热点 / VPN / 回调 / PROBE）"]
    end
    subgraph ROOT["root helper（唯一常驻，uid 0）"]
        R1["owner.lock（FileLock）"]
        R2["LocalServerSocket<br/>diplay-root-{uuid}"]
        R3["lane 线程池（见 6.4）"]
        R4["按需起短命子进程（见 6.5）"]
        R5["monitor：每 10s requireOwner"]
    end

    A1 -->|"固件 root Binder（仅拉起一次）"| R1
    R1 --> R2 --> R3 --> R4
    A2 <-->|"LocalSocket：长度前缀 JSON 帧"| R2
    R5 -.->|"owner 死/换 → 关 socket → 写 CLOSED → exit(0)"| X["root 退出；下次请求重新握手"]
```

### 6.2 拉起与握手（只做一次）

```mermaid
flowchart TD
    A["Application.onCreate() 后台线程<br/>PioneerRootSession.start()"] --> B["写 files/root-init/{token}.json<br/>PENDING（token / package / uid / apk / boot / appPid / appStart / expiresAt+60s）"]
    B --> C["固件 root Binder：pioneer.pfilesdoperator transact(14)<br/>app_process -Xnodex2oat --compiler-filter=interpret-only ... PioneerRootSessionHelper desc.json"]
    C --> D["helper 校验：描述符路径/属主 uid/token/apk/设备策略/时间窗(≤60s)"]
    D --> E["FileLock 抢 owner.lock"]
    E --> F["LocalServerSocket（diplay-root-{uuid}）"]
    F --> G["回写同一 JSON：state=READY / socket / pid / rootStart / readyAtMs / ipcVersion"]
    G --> H["app 侧 FileObserver 看到 READY → 缓存 endpoint"]
    H --> I["可发请求：HOTSPOT_WARM / HOTSPOT / TASK / CALLBACK / PROBE / PING / CANCEL"]
```

### 6.3 主进程 ↔ root 交互协议

- **通道**：抽象命名空间 `LocalSocket("diplay-root-{uuid}")`，一次请求一条连接，用完即关
- **帧**：`4 字节大端长度 + UTF-8 JSON`；`ipcVersion = 1`；请求 ≤ 16KB，响应 ≤ 4MB
- **请求字段**：`id(uuid) / version / token / operation / payload / deadlineMs`
- **校验**：peer UID == owner uid、peer PID == owner.appPid、token 一致；`deadlineMs ∈ (now, now+180s]`
- **应答两帧**：先 `accepted`（已受理，副作用可能开始），再 `result`（`ok` + result 或 `error` + `completion`）
- **completion**：`COMPLETED / FAILED / NOT_STARTED / UNKNOWN`；**UNKNOWN 绝不自动重放**（app 侧抛 `CompletionUnknown`）
- **取消**：app 按 deadline 停止等待，并向同一 endpoint 发 `CANCEL`；helper 侧到期定时器同样取消
- **失效**：IO 失败或 peer 变化 → 清 endpoint 缓存，下次请求重新握手（同一请求不重放）

```mermaid
sequenceDiagram
    participant App as DiPlay 主进程
    participant Root as root helper（1 个常驻）

    App->>Root: request(operation, payload, deadlineMs)
    Root-->>App: accepted
    Root-->>App: result（ok / error + completion）
    App->>Root: CANCEL(requestId)（仅超时或取消、且未确认完成时）
```

### 6.4 root 内并发车道（新方案裁剪后）

| lane | worker | 承载 | 新方案 |
|---|---|---|---|
| `hotspot` | 1（+ CAS 单槽） | `HOTSPOT`、`HOTSPOT_WARM` | **保留**（无线关键路径；预热现直接走 `HOTSPOT` 的 `PREPARE`） |
| `init` | 2 | `TASK`：vpn-permission / usb-permission-probe / vpn-firewall | **保留**（无线 VPN、有线 USB 授权） |
| `callbacks` | 1 | `CALLBACK`（无线串口归属 / 回调修复） | **保留**（无线） |
| `tools` | 1 | `PROBE`（WIFI_POLICY 等） | **保留**（只留连接需要的 PROBE） |
| `control` | 2 | `PING` / `CANCEL` | **保留** |
| `input` | 2 | 接收连接、校验、派发 | **保留** |
| `applications` | 1 | `APPLICATIONS`（设置页应用管理） | **删除**（连接无关） |
| `diagnostics` | 1 | `DIAGNOSTIC` | **删除**（连接无关） |
| — | — | `ADB`、`HUD_START/LEASE/STATUS/RELEASE`、`HOTSPOT_INTENT` | **删除**（调试 / HUD / probe 应用专用） |

**单槽语义（重要）**：`HOTSPOT` 与 `HOTSPOT_WARM` 共用同一个单槽，天然串行——热点 lane 预热（`HOTSPOT_WARM`）未释放时到达的 `HOTSPOT` 返回 `ROOT_IPC_HOTSPOT_BUSY`（`completion=NOT_STARTED`，安全可重试），`HotspotRootWorker` 每 100ms 重试直到 180s deadline。所以**热点 lane 预热要先发、而且要短**。

### 6.5 子进程策略

root 进程内已有 root 权限 + 多线程（6.4 的 lane 线程池）；子进程不是为"拿 root 权限"或"并发"而生，而是为下面三点，新方案按"**能不 fork 就不 fork，但不能为省 fork 而牺牲可终止性**"裁剪：

| 子进程 | 谁起 | 生命周期 | 新方案 |
|---|---|---|---|
| `pioneer-command-runner` + `sh -c`（`ndc` / `iptables` / `ip` / `wl` / `ifconfig` / hostapd 等） | root 进程 hotspot lane | 每条命令一次 | **保留**；优化：合并 `sh()` 命令、减少关键路径命令数 |
| `pioneer-dhcp`（C，随 APK 打包） | root 进程 hotspot lane 启动的分离 shell 守护（同一守护随后拉起 hostapd） | 热点存活期间（app 的 LocalSocket 断开即退出并清理 hostapd/规则） | **新增**；替代系统 Tethering 的 dnsmasq |
| `prepareTail` / `widen` 的并行子任务 | root 进程 hotspot lane 的分离 shell | 每次 `PREPARE`/`START` 数秒 | **新增**；防火墙+ndc 登记与起播并行（不受 `pioneer-command-runner` 进程组回收影响） |
| `blueforce-callback-repair`（C，读 `/proc`、`ptrace`） | root 进程 CALLBACK lane | 每次审计 / 修复一次 | **保留**（无线串口归属） |
| `blueforce-host` | **app 进程**（同 UID 独立可执行文件） | 无线连接期间存活 | **保留**；优化：跨会话复用，连接结束不杀 |
| `IphoneUsbGrantTool` 等 `app_process` 工具 | app 经 adb shell（uid 2000） | 每次一次 | 仅平台需要的场景（如有线 USB 授权）保留 |

为什么不能"直接在 root 进程里用线程做"：

1. **要做的事是外部程序**：`sh` / `iptables` / `ndc` 是系统命令，`blueforce-callback-repair` 是 C 程序；Java 只能 `ProcessBuilder`。要改只能 JNI/Netlink 重写（工作量与机型差异大，且解决不了第 2 点）。
2. **需要"硬杀 + 整组回收"**：`pioneer-command-runner` 负责整组 `setpgid` + `PR_SET_CHILD_SUBREAPER` + `PR_SET_PDEATHSIG` + `kill(-child, SIGKILL)` + `waitpid(-1)` + 轮询 `.cancel` + `fcntl` 操作锁；线程 `interrupt()` 停在阻塞 ioctl/wait 上不管用，`Thread.stop()` 已废弃，无法保证"180s 内一定停住且不留孤儿进程继续改 iptables 规则"。
3. **崩溃/污染隔离**：root helper 跨会话常驻、崩溃即断；`ptrace` / 读进程内存等高风险动作放入短命子进程，崩了只死子进程，root 仍能报 `UNKNOWN` 并拒绝重放。
4. **换身份 / 绕 namespace**：`IphoneUsbGrantTool` 是 shell uid 2000，不能放进 root 进程；`blueforce-host` 是同 UID 独立可执行文件，用来绕过 app 进程 linker namespace 加载 `/system/lib/libblueforce.so`。

**明确不做**：不把 `blueforce-callback-repair` 这类 C 二进制改成 JNI 塞进 root 进程（省一次 fork 但失去 hard-kill 与崩溃隔离，收益不匹配）。

### 6.6 root 启动加速要点

1. **最早发起**：`Application.onCreate()` 第一波后台线程里，与 `DiPlayBootstrap.ensure()` 并行；不等 Activity、不等权限检查、不等配置读取。root READY 是无线链路所有 root 操作（热点 / VPN / 回调 / PROBE）的前置依赖。
2. **保留 `-Xnodex2oat` + `interpret-only`**：避免 dex2oat 阻塞 READY，不要改回全量 AOT。
3. **READY 立刻发 `PREPARE`（热点复用命中时不需要）**：只写 hostapd 配置、放行 `bcm1`、`ndc` 登记并清理上次中断残留的扫描抑制（不启动 AP/不切信道，防火墙/ndc 重活由 helper 放后台）；它与真正的 `HOTSPOT`/`START` 共用单槽，所以预热必须短。
4. **常驻不重启**：跨 CarPlay 会话复用同一个 root helper，重连不再付 `app_process` 冷启动 + 握手成本。
5. **减少 root 侧 fork**：热点关键路径每条 `sh()` 一次 fork+exec（几十毫秒级），能合并的合并（已有 `sh("cmd1 && cmd2")` 合并形态），只读探针能移出关键路径的移出。
6. **root 内不跑连接无关的事**：HUD / 诊断 / ADB / 应用管理全部移除，避免占用 lane、拉长 helper 启动。

---

## 七、实施步骤

| 阶段 | 内容 | 影响 |
|------|------|------|
| Phase 1 | 创建 `ConnectionOrchestrator`，从现有代码抽取连接状态机 | 纯新增 |
| Phase 2 | 创建 `StartupActivity` + 极简进度布局 | 纯新增 |
| Phase 3 | 创建 `DiPlayApplication`，做 MFi 预热 | 新增 |
| Phase 4 | 在 `DiPlayApplication.onCreate()` 中接入自动连接判定并调用 `ConnectionOrchestrator.start()`；触发源只负责拉起进程 | 切换入口 |
| Phase 5 | 精简 `CarPlayHostActivity.onCreate()`，只保留连接必需初始化 | 减少 Host 创建耗时 |
| Phase 6 | 删除旧连接调度路径（`DiPlayActivity` 的 connect 链路、`CarPlayBackgroundSession`） | 清理 |
| Phase 7 | root 侧裁剪：helper 删除连接无关 lane/operation；合并热点关键路径 `sh()`；`blueforce-host` 跨会话复用 | 减少 root 侧工作与 fork |
| Phase 8 | 热点跨会话常驻：连接结束不关 AP；连接前只做状态检查，就绪则复用；去掉 retention 定时关闭 | 第二次及以后连接跳过热点启动 |
| Phase 9 | MFI 只保留 LOCAL：删除 CH341 / I2C / REMOTE 分支及其 USB 授权路径 | 简化 Phase 1；无线不再需要 USB 权限 |
| Phase 10 | 无线起手并行化与简化：BT 连接/认证拆分、bindVpn 挪位、热点校验去重、locationProvider 并行；状态机加 Running；删重复的 2.2/3.1；修正 Pioneer 蓝牙 bootstrap 位置 | 缩短连接耗时 + 文档去重 |
| Phase 11 | 热点名/密码固化 + 固定 5GHz：生成一次存 app prefs；去掉读回比对、SSID 迁移、band 切换、validateReady 凭据比对 | 热点检查/启动流程简化 |
| Phase 12 | 拆分 `SettingsActivity`：`SettingsActivity` 继承 `DiPlayActivity` 并以 `settingsHost` 仅设置模式运行，原设置页（含全部分类 / 搜索 / 主题切换）整体搬到 `SettingsActivity`，启动页「设置」入口指向它 | 设置独立且全屏，启动页与旧主页彻底解绑 |
| Phase 13 | 暂时屏蔽 Disclaimer：删除启动 / 入口处的 `acceptedForCurrentVersion()` 门禁、不展示 `DisclaimerScreen`、设置-关于不放免责声明入口（代码保留） | 启动与进入设置不再被免责声明阻断 |

---

## 八、启动页 UI 设计（StartupActivity）

> 启动页不是“首页”，而是**连接控制台**：只回答 4 个问题——连没连上 / 连的是哪台 iPhone / 用哪种方式 / 现在到哪一步；另外提供 4 个操作：切换连接方式、切换设备、断开连接、进设置。

### 8.1 设计原则

- **只读状态 + 发命令**：UI 只订阅 `ConnectionProgressSnapshot` 渲染；所有操作（连接 / 取消 / 断开 / 切换方式 / 切换设备 / 去授权）都只是调用 `ConnectionOrchestrator` 的命令，UI 不参与连接逻辑，也不读配置、不查蓝牙
- **车机场景**：横屏、余光和颠簸下可读；触控目标 ≥ 56dp（主按钮 64dp）；一屏不滚动；一屏最多 1 个主按钮
- **状态优先**：状态标题、设备、当前环节三样信息是第一眼必须看到的；步骤链是第二层细节
- **轻量**：不内嵌设置项、不放主页入口、不显示日志；只有「设置」一个二级入口
- **沿用现有视觉 token**：`DiPlayPalette`（深色 `#0C111B` 背景 / `#151E2C` 卡片 / `#A6C8FF` accent / `#7FCD9A` 完成 / `#FFC480` 警告 / `#BE2D2D` 危险），日/夜两套；文案复用 `strings_connection_progress.xml` 的 `connect_progress_*`

### 8.2 布局（横屏 Expanded：宽 ≥ 840dp；高 < 450dp 时使用紧凑度量）

TopBar（常规 54dp / 短屏 40dp，短屏隐藏 slogan，右上只保留版本号）+ **左栏：连接方式与操作（固定 280–360dp）** + **右主栏：连接进度/状态卡（约 60%）**。左右两栏卡片高度均随内容自适应、顶部对齐；设置入口固定在左栏底部，允许页面底部留空：

```
┌───────────────────────────────────────────────────────────────────────────────────────────┐
│ ◆ DiPlay  把 CarPlay 装进你的车机                                              v0.2.23 · 1234 │
├───────────────────────────────────────────────────────────────────────────────────────────┤
│ ┌─────────────────────────┐ ┌──────────────────────────────────────────────────────────┐  │
│ │ 连接方式                 │ │ 正在连接 · 无线                                00:06.3   │  │
│ │ ┌─────────┬───────────┐ │ │                                                          │  │
│ │ │ ● 无线   │ ○ USB 有线 │ │ │ ┌──┐ 张三的 iPhone                          [ 切换设备 ▾ ]│  │
│ │ └─────────┴───────────┘ │ │ │ │📱│ 蓝牙已配对 · 车机热点 · 5 GHz                      │  │
│ │  车机热点由 DiPlay 管理    │ │ │ └──┘                                                  │  │
│ │                         │ │ │                                                          │  │
│ │ ┌─────────────────────┐ │ │ │ ✓准备 ✓热点 ✓蓝牙 ✓认证 ●引导 ○入网 ○会话 ○首帧            │  │
│ │ │      取消连接        │ │ │ │  1.2s  0.4s  2.1s  0.8s  1.5s…                        │  │
│ │ └─────────────────────┘ │ │ │                                                          │  │
│ │                         │ │ │ 等待 iPhone 入网                                           │  │
│ │ 说明：切换方式会重新连接   │ │ │ 正在等待 iPhone 加入车机热点…                               │  │
│ └─────────────────────────┘ │ │ ▓▓▓▓▓▓▓▓▓▓▓▓▓░░░░░░░░░░░░░  5 / 8 步 · 预计约 4 秒        │  │
│ ┌─────────────────────────┐ │ └──────────────────────────────────────────────────────────┘  │
│ │          设置            │ │                                                              │
│ └─────────────────────────┘ │                                                              │
└───────────────────────────────────────────────────────────────────────────────────────────┘
```

| 区域 | 内容 | 说明 |
|---|---|---|
| TopBar 左 | Logo（32–40dp）+ `DiPlay` + slogan（一行小字，可截断） | 紧凑度量隐藏 slogan；slogan 走字符串资源便于改文案/本地化 |
| TopBar 右 | 版本 `v0.2.23 · 1234`（`PackageInfo`） | 仅展示版本；点版本 → 关于页 |
| 左栏 · 连接方式 | 分段控件 `无线` / `USB 有线`，选中=当前配置 | 不可用方式置灰并在下方显示原因；点击置灰项 → 打开连接设置 |
| 左栏 · 主操作 | 随状态变化的主按钮（见 8.4） | 连接中=取消连接；已连接=「进入 CarPlay」+「断开连接」并排；未连接=连接；失败=重试 |
| 左栏 · 说明 | 一行小字，如「切换方式会重新连接」 | 不堆设置项 |
| 左栏 · 设置 | 位于两张方框下方、左下角的 `DiPlayButton`（SECONDARY 样式，无 icon） | 点击进入 `SettingsActivity`；按钮下方允许留空；连接中 / 已连接均可用、不阻塞连接 |
| 右主栏 · 状态行 | 大字状态标题（`正在连接 · 无线` / `已连接` / `未连接` / `连接失败`）+ 右侧已用时间（UI 自己 ticker 算） | 时间来自 `attemptStartedAtMs`，距上次读数每 200–500ms 刷新 |
| 右主栏 · 设备行 | 头像 + 设备名（未知 → `iPhone`）+ 副信息（`蓝牙已配对 · 车机热点 · 5 GHz`）+ `切换设备 ▾` | **仅无线显示**：有线模式下 App 拿不到真实手机身份（`onDeviceInfo` 只来自 AirPlay 会话，回显的只是上次配对的手机），整行（含上下分隔线与「切换设备」）隐藏；整行可点（≥56dp） |
| 右主栏 · 步骤链 | 按 `transport`/通道取 `steps`：✓已完成（绿）/ ●当前（accent，脉动 + 耗时）/ ○待执行 / —跳过 / ✕失败 | **节点 = step，一一对应**：先锋无线 8 个节点（准备连接·开启热点·连接蓝牙·蓝牙认证·引导连接·加入热点·启动 CarPlay·显示画面）；有线 6 个节点（准备连接·连接 iPhone·配对认证·建立网络·启动 CarPlay·显示画面）——节点数、底部进度条段数和 `n / total 步` 三者一致 |
| 右主栏 · 当前环节 | 当前 step 标题（`等待 iPhone 入网`）+ task `detail` hint（`正在等待 iPhone 加入车机热点…`） | 文案来自 `ConnectionProgress.status()` 映射，UI 不解析 `CarPlayStatus` |
| 右主栏 · 进度条 | `n / total 步` + 进度条（**每一步一段**：无线 8 步画 8 段、有线 6 步画 6 段，段数与步数一致）+ 可选「预计还需约 X 秒」 | 每段按对应 step 的状态着色（完成=绿 / 进行=accent / 失败=红 / 未开始=暗）；有历史样本（baseline）才显示预计；无则显示「正在积累连接记录」 |

**短屏的紧凑度量（Expanded 但高 < 450dp，如小米 13 横屏 2400×1080@440dpi = 873×393dp）**：
仍用上面的左右双栏（左操作 / 右进度），只是整体收紧字号与间距（顶栏 40dp 无 slogan、状态标题 19sp、步骤链单行、主按钮 44dp）；左栏两张卡片和“设置”按钮、右栏状态卡都按内容高度自适应并顶部对齐，底部允许留空——**一屏完整显示，不滚动**。

**1280×720 @160dpi 车机屏适配（宽 ≥ 1100dp 且高 ≥ 600dp 的宽高屏）**：
这类屏幕虽然像素是 1280×720，但 1dp = 1px，dp 高度达到 720，直接使用手机短屏的度量会让组件显得过小。此形态启用独立的大屏度量缩放：以 600dp 为基准按 `高度 / 600` 取 1.1–1.5 倍（1280×720@160dpi 为 1.2 倍），字号、图标、间距、圆角一起等比放大；左栏连接方式框、信息提示框与右栏状态卡都按内容高度自适应、内部内容顶部对齐，“设置”按钮位于左栏两张方框下方，页面底部允许留空；右栏步骤链保持 6/8 节点单行不截断（8 节点标签使用较小字号），详情与进度固定在步骤链下方——**一屏完整显示，不滚动**。

**Compact（宽 < 840dp，竖屏或窄屏，如手机竖屏）**：单栏纵向

```
┌───────────────────────────────────────────────────────┐
│ ◆ DiPlay                                   ⚙ 设置     │ 48dp，slogan 隐藏/截断
├───────────────────────────────────────────────────────┤
│ 正在连接 · 无线                          00:06.3      │
│ 📱 张三的 iPhone                          [切换设备 ▾] │
│ ● 等待 iPhone 入网   ▓▓▓▓▓▓▓░░░░░  5 / 8 步  约 4 秒   │ ← 步骤链折叠为「当前环节 + n/8」；点开看完整步骤
│ 正在等待 iPhone 加入车机热点…                           │
├───────────────────────────────────────────────────────┤
│ [ ● 无线 | ○ USB 有线 ]              [ 取消连接 ]       │ ← 底部固定操作条
└───────────────────────────────────────────────────────┘
```

- 大字体（fontScale ≥ 1.5）：步骤链一律折叠为 `当前环节 + n/8 + 进度条`；按钮允许两行
- RTL（阿语）整体镜像；TalkBack 读作「连接进度，第 5 步，共 8 步，等待 iPhone 入网」

### 8.3 状态 → 页面表现

| 状态 | 主区 | 主按钮 | 连接方式 / 设备 | 自动行为 |
|---|---|---|---|---|
| Idle（未连接 / 用户断开后） | 标题「未连接」+ 上次方式（无线时另显示上次设备） | **连接** | 可切换方式、可切换设备（仅无线） | 不自动重连（用户意图） |
| Preparing | 「正在准备…」 | 无（或转圈） | 显示 | — |
| PermissionsNeeded | 权限卡：缺少的权限列表 + 一句原因（如「需要通知权限」「需要附近设备权限」） | **去授权**（逐个弹系统框） | 显示 | 授权完成自动继续 |
| Connecting(step, task) | 8.2 完整状态卡（步骤链 + 当前环节 + hint + 耗时 + 进度） | **取消连接** | 可切换（见 8.4） | 进入 Running 自动跳 Host |
| Running（已连接） | 绿色「已连接」+ 设备 + 方式 + 连接总耗时 | **进入 CarPlay**（accent 主按钮）+ 断开连接（次按钮） | 可切换 | 若本页在前台 → `startActivity(CarPlayHostActivity)` 并 `finish()`；用户从 Host 返回时本页重新显示此状态，点「进入 CarPlay」经 `ConnectionOrchestrator.enterHost()` 再次前置 / 重建 Host（Host 只是渲染层，重新挂载同一个后台会话） |
| Failed | 失败卡：`连接失败 · 环节：连接 iPhone 蓝牙` + 原因 + 一句建议（可跳设置） | **重试** | 可切换方式再试 | — |

**有线没有“已接入”信号**：控制器只能轮询 `UsbManager` 的设备列表（`WaitingForIphone` → 20 s 后 `IphoneNotListed`，两者都置 `waitingForUser = true`、`current = DEVICE`）。有线模式的状态标题统一为指令式文案「请确保 iPhone 已通过 USB 连接车机」：Idle / Preparing / Connecting（无论是否已检测到 iPhone）都用这一句，连上（Running）才切回「已连接 · USB 有线」，失败显示「连接失败」；`transport == WIRED && waitingForUser && current == DEVICE` 时还隐藏计时胶囊，详情条主文案「等待 iPhone 接入」+ 副文案「插上后会自动继续连接，请在 iPhone 上允许 CarPlay」。设备行整体不显示（见上表），不让“上次使用的手机”冒充当前设备。另外：Idle（含取消连接 / 断开连接之后）步骤链与底部进度条一律重置为全 Pending（`0 / N 步`，全部暗色），不再残留上一轮已完成的绿色线段。检测到 iPhone 后（USB 授权 → 配对 → 控制通道 → 会话 → 首帧）恢复正常的步骤/进度展示。

### 8.4 交互规则

**切换连接方式（无线 / USB 有线）**

- 点另一段 → 立即生效：Orchestrator 记录新的 `transport` 并重连；若正在 Connecting 先取消当前尝试，若已 Running 则断开当前 CarPlay 会话后按新方式重连；按钮下方提示「正在切换到 USB 有线连接…」
- 记住为默认方式（与设置页「连接方式」是同一个偏好，双向同步）
- 不可用：无线未配置热点凭据/模式 → 段置灰 + 「去连接设置」；有线未配置 iPhone USB 设备（`iphoneDevices` 为空）→ 同样处理；**可用性也由状态给出**（`availableTransports` + 不可用原因），UI 不读配置
- 切换不弹二次确认（切换本身就是重连，多一步确认只会更慢）；**断开**才需要确认

**断开连接 / 取消连接**

- Connecting：主按钮是「取消连接」→ 直接取消（低风险），回 Idle，清掉「自动连接」在本进程内不再触发
- Running：主按钮是「断开连接」→ 二次确认对话框「断开 CarPlay 连接？」[取消] [断开（危险色）] → 确认后 `disconnect()` → Idle；保留上次设备与方式；主按钮变「连接」
- 断开后本进程不自动重连；下次进程启动仍按 `shouldAutoConnect()` 自动连

**设备切换（选择要连的哪台 iPhone）**

- 入口：设备行 `切换设备 ▾` 或整行点击（≥56dp）
- 形式：居中弹层（宽 420–480dp）或右侧 BottomSheet：
  - 标题「选择要连接的 iPhone」
  - 列表项 ≥ 64dp：头像 + 设备名 + 副行（MAC 尾号 · 最近使用时间）+ 标签（`当前连接` / `上次使用` / `已配对`）；当前项打勾
  - 底部：「重新扫描」/「去蓝牙设置配对」
- 行为：选中另一台 → 连接中则取消当前并直接连新的；已连接（Running）时弹确认（会中断 CarPlay）；选中后状态进入 Connecting，卡片显示「正在切换到 李四的 iPhone…」
- 无设备：设备行显示「未发现已配对 iPhone」+ 引导「先在手机蓝牙里与车机配对」，「切换设备」禁用
- 候选列表本身也放进状态（`deviceChoices: List<DeviceChoice>`，含 `address`、`name`、`lastUsedMs`、`bonded`、`onCarBluetooth`），UI 不自己查 `BluetoothAdapter`/先锋 SDK
- 复用现有 `StartupPhonePicker` 的决策逻辑（多部已配对且无法判断哪台在车上蓝牙时倒计时默认连上次使用），只是把模态对话框改成启动页内的设备行 + 弹层

**连接建立后**

- 状态进入 Running 且启动页在前台 → 自动进 `CarPlayHostActivity`（见 5.3）并 `finish()`
- 用户从 Host 返回 → 启动页重建，订阅 StateFlow 直接得到 Running → 显示「已连接」卡（设备 / 方式 / 总耗时 / 断开）
- 已连接时启动页左栏并排显示「进入 CarPlay」（accent 主按钮）与「断开连接」（次按钮）：点「进入 CarPlay」→ `ConnectionOrchestrator.enterHost()` → 若 Host 实例还在，`singleTask` + `REORDER_TO_FRONT` 直接前置；若 Host 已销毁，重建 Host 并通过 `CarPlayBackgroundSession` 重新挂载同一个后台会话（不会重新建连）；没有活动会话（例如仅调试预览）时只弹一句提示，不跳转

**设置入口**

- TopBar `⚙ 设置` → 打开 `SettingsActivity`（落在设置概览）；启动页不内嵌设置项
- 左栏「连接方式」里置灰（不可用）的一项 → 直接打开 `SettingsActivity` 的「连接设置」页（`page=connection`：选择连接方式 / 车机热点 / 配对 iPhone），不经过设置分类落地页（那个页面里还有一个多余的「打开连接设置」按钮），返回直接回启动页

**版本 / Logo / slogan**

- TopBar 左：Logo + `DiPlay` + slogan（默认占位「把 CarPlay 装进你的车机」）；TopBar 右：`v0.2.23 · 1234`，点击进「关于」
- 许可信息留在设置-关于，不在启动页；**免责声明相关页面与门禁当前暂时屏蔽（见 8.7）**

### 8.5 UI 需要的状态字段（全部来自 `ConnectionProgressSnapshot`）

| 字段 | 用途 |
|---|---|
| `transport` / `channel` | 选步骤序列与文案（8 步 / 6 步）；分段控件选中态 |
| `steps: List<StepProgress>`（`state`、`enteredAtMs`、`finishedAtMs`）+ `current` | 步骤链、已完成耗时、当前耗时 |
| `tasks`（`detail`、`state`） | hint 副文案 |
| `device`（`displayName?` / `address?` / `model?` / `source`） | 设备行；未知时回退「iPhone」 |
| `deviceChoices`（新增） | 切换设备弹层列表 + 自动选择倒计时 |
| `availableTransports` + 不可用原因（新增） | 分段控件可用性；点击置灰项跳设置 |
| `attemptStartedAtMs` / `firstAttemptStartedAtMs` | 本页计时 |
| `outcome` / `attempt` / `failure` / `waitingForUser` | 状态标题、失败卡、重试提示 |

### 8.6 不做

- 不在启动页放主页入口 / 应用列表 / 主题 / 外观 / 更新 / 备份
- 不显示日志、不显示 `CarPlayStatus` 原文、不显示 `deviceName` 是 USB 路径的有线“设备名”
- 同一屏只有一个主按钮；不在启动页内嵌热点配置等设置项

### 8.7 旧页面的去向（主页 / 连接页等）

| 现有页面 / 组件 | 新方案 | 说明 |
|---|---|---|
| `DiPlayActivity` → `page == "home"`（旧主页：无线 CarPlay 卡片、连接手机、选择 iPhone、断开、品牌区、各功能入口） | **不再使用（删除）**，由 `StartupActivity` 取代 | 连接状态 / 进度 / 当前设备 / 连接·取消·断开·重试 / 切换设备 / 切换连接方式 / 设置入口 / Logo·slogan·版本 全部在启动页；其余入口（备份、更新、反馈、主题、车机适配、HUD 等）并入设置 |
| `DiPlayActivity` → `page == "connection"`（连接页 `connectionSetup()`：选择连接方式、配对 iPhone、连接 / 通过 USB 连接、热点详情） | **不再使用（删除）** | 「连接方式 + 热点模式 + 热点详情 / 现有 Wi-Fi 凭据」并入 设置 → 连接；「连接」「通过 USB 连接」按钮删除（连接由 `Application.onCreate()` 自动发起，或启动页主按钮触发）；「选择 iPhone」并入启动页设备切换 |
| `DiPlayActivity` → `page == "setup"`（新手指引） | 不再作为启动路径；删除或降级为设置内的一次性引导 | — |
| `page == "backup"` | 移入设置 | — |
| `CarPlayHostActivity` 里的连接等待画面（`ProjectionWaitingView` / `paintWaitingScreen` 的“正在连接…”） | **不再承担连接进度展示** | 连接中的进度只在 `StartupActivity`；Host 只在 `Running` 后才打开，仅保留空画面兜底 |
| `DiPlayActivity` 的设置部分（`page == "settings"` + 各 `SettingsSection`） | **拆出独立的 `SettingsActivity`**（`DiPlayActivity` 子类，`settingsHost = true`） | 原 DiPlay 设置页整体（概览 / 车机适配 / 连接 / 权限 / 显示 / 音频 / 导航 / 车辆 / 语言 / 诊断 / 高级 / 关于 + 搜索 / 分类侧栏 / 日夜切换）搬到 `SettingsActivity`；`settingsHost` 模式不启动旧建连 / 热点，顶层返回直接 `finish`；旧主页 / 连接页不再进入 |
| `DisclaimerScreen` / `page == "disclaimer"` / `Disclaimer.acceptedForCurrentVersion()` 门禁（`DiPlayLauncherActivity`、`DiPlayActivity`、`BootReceiver`、`Analytics` 里的引用） | **暂时屏蔽** | 启动与入口不再因免责声明拦截或弹页；`acceptedForCurrentVersion()` 按「已同意」处理（门禁判断直接删掉）；设置-关于里暂不放免责声明入口；代码 / 文案 / 页面保留，后续需要时再接回 |
| `StartupPhonePicker`（对话式选 iPhone + 倒计时） | 决策逻辑保留，UI 并入启动页「切换设备」弹层 | — |
| `ConnectionProgressPanel` / `strings_connection_progress.xml` | 文案与进度模型复用（新启动页参考其 step 网格与 ticker） | UI 是新页面，不复用它的 View 构建代码 |

结论：**旧主页和旧连接页都不再使用**；设置页是独立的 `SettingsActivity`（启动页唯一的二级页面），承载原 DiPlay 设置页整体（`settings_host` 模式，全屏），`CarPlayHostActivity` 只负责已连接后的 CarPlay 画面呈现。

---

## 九、实现状态

> 分支 `feature/optimize-startup-speed`。原则：先落“新状态机 + 新启动页 + 进程入口”，再按阶段替换旧执行路径，保证每一步都能编译、可回退。

### 9.1 已完成

| 内容 | 代码位置 | 说明 |
|---|---|---|
| 步骤 / 任务时间戳 | `shared/.../progress/ConnectionProgress.kt` | 新增 `StepTiming(enteredAtMs, finishedAtMs)`、`ConnectionTaskSnapshot.startedAtMs/endedAtMs`、`ConnectionProgressSnapshot.stepTimings/attemptStartedAtMs`；`observeTelemetry` 支持多观察者（原先单观察者会被覆盖） |
| 新 UI 状态模型 | `shared/.../progress/ConnectionUiState.kt` | `ConnectionPhase`、`ConnectionStepProgress`（含状态与时间戳）、`ConnectionDevice`、`ConnectionDeviceChoice`、`ConnectionTransportOption`、`withProgress()`、`toStepProgress()`；单测 `ConnectionUiStateTest`（含“晚订阅看到已完成步骤和时间戳”） |
| 连接编排器 | `common/.../bootstrap/ConnectionOrchestrator.kt` | 应用级单例，`StateFlow<ConnectionUiState>`；命令：`start/retry/cancel/disconnect/selectTransport/selectDevice/refresh/reconnect`；绑定连接方产生的 `ConnectionProgress` 并折叠为 UI 状态；切换方式 / 设备时持久化偏好并在连接中自动重连；`start()` 不再启动 Host，只在 `onConnectionReady()` 后打开 Host；`install()` 把已配对设备枚举放到后台线程（`refreshFast()` + `refreshDevicesAsync()`），应用启动路径不再碰蓝牙栈 |
| 连接执行体（应用级 owner） | `common/.../bootstrap/CarPlayConnectionRuntime.kt` | 单线程 `diplay-connection-owner` 应用作用域 owner：在没有任何 Activity 的情况下构建并启动 `CarPlayRuntimeConfig`、`AirPlayConfig`、`AndroidMediaSink`、`CarPlayMediaEngine`、`CarPlayController`、会话与前台服务；进度在首帧（stream 110）记 `firstFrame()`；失败 / ControlEnded 走 1s→15s 退避自动重试（`wifiResetRequired` 不自动重试）；`restart()` 在 owner 队列里先停旧 controller 再启动；Host 断开时 `onHostDetached()` 把 controller 的 UI 监听切回后台监听 |
| 画面配置 | `CarPlayConnectionRuntime.createAirPlayConfig()` / `buildViewAreas()` | 真实显示尺寸（Host 传入的窗口尺寸 → 上次尺寸 → `maximumDetectedDisplay` → 默认显示 metrics）、物理尺寸、显示 / UI 缩放（超规格时按解码器能力回退）、安全区、圆角、Dock、侧栏、分屏（含分屏历史）、旋转屏幕方形画布（turning screen 的 view areas）、HEVC 可用性、图标；`AirPlayConfig.main` 与 `CarPlaySessionDisplay` 都带上 view areas 与 display rotation；Host 在尺寸变化 / 设置变化重连时把当前窗口尺寸传给 `reconnect(displaySize=…)`，分屏、旋转后重建不会再用旧的全屏尺寸 |
| 新启动页 | `common/.../StartupActivity.kt` + `res/values*/strings_startup_screen.xml` + `res/drawable/ic_dp_settings.xml` | 按第八章：顶栏（Logo / slogan / 版本）、左下“设置”按钮（`DiPlayButton` 的 SECONDARY 样式、无 icon）、状态卡（标题 + 本地 ticker 算耗时、设备行 + 切换设备弹层、步骤链、当前环节 + hint、进度条）、连接操作区（无线/USB 分段、唯一主按钮）；各卡片高度随内容自适应、内容顶部对齐，底部允许留空；断开需确认、取消连接直接生效；`transport`/`steps`/`device` 全部来自状态；宽屏双栏 / 紧凑单栏；紧凑布局或大字体（fontScale ≥ 1.5）时步骤链折叠为「当前环节 + n/总数 + 进度条」，可点开「查看全部步骤」；启动页只呈现和发命令，不再自己打开 Host |
| 独立设置页 | `common/.../SettingsActivity.kt`（`DiPlayActivity` 的 `settingsHost = true` 子类） | 原 DiPlay 设置页整体搬到 `SettingsActivity`：概览 / 车机适配 / 连接 / 权限 / 显示 / 音频 / 导航 / 车辆 / 语言 / 诊断 / 高级 / 关于，含搜索、分类侧栏与日夜切换；全屏显示（沿用原 `applyFullscreenMode` / 系统栏策略）；`settingsHost` 模式不启动旧建连 / 热点，返回在设置顶层直接 `finish`；启动页左下「设置」按钮落在概览；点击不可用的连接方式时用 `SettingsActivity.connectionIntent()`（`page=connection`）直接打开「连接设置」页，返回即回启动页 |
| 进程入口 | `common/.../bootstrap/DiPlayApplication.kt` + Manifest | 注册 `android:name`；`onCreate` 安装编排器并在后台线程预热 `DiPlayBootstrap.ensure()`（LOCAL MFI 证书）与 `PioneerRootSession.start()`（唯一 root 通道） |
| 入口路由 | `DiPlayLauncherActivity`、`StartupActivity`、`CarPlayHostActivity.showDiPlayHome()`、`LauncherBubble`、`NavigationWidget`、`WheelKeyServiceReset` | 桌面图标 → `StartupActivity`；有进行中的会话仍直接回 Host；从 Host 返回的默认 home 改为 `StartupActivity`；`page=settings` → `SettingsActivity`；悬浮球 / 导航组件未连接时打开 `StartupActivity`；按键服务重启命令改为拉起 `DiPlayLauncherActivity`，统一走启动路由 |
| Host 只做渲染层 | `CarPlayHostActivity`（`runtimeManaged` 路径） | `onCreate` 若已有后台会话则直接附着（`CarPlayBackgroundSession` 新增 observer 与 `updateViewForHost()`：只更新视图尺寸 / display，不抢 owner）；没有会话且已安装编排器时只跳回 `StartupActivity` 并 `finish`，不再自己建连或申请权限；设置保存 / 尺寸变化 / 重连统一调用 `ConnectionOrchestrator.reconnect()`；断开走 `ConnectionOrchestrator.disconnect()`；Host 销毁时只把 controller 监听切回后台，不断开连接 |
| 进度共享 | `CarPlayHostActivity.startCarPlay()` / `adoptBackgroundSession()` → `ConnectionOrchestrator.bindProgress()` | 启动页与 Host 看同一份进度；`bindProgress` 会回放当前快照 |
| Disclaimer 暂时屏蔽 | `Disclaimer.kt`、`DiPlayLauncherActivity`、`DiPlayActivity`、`BootReceiver` | `Disclaimer.launchGatePassed()` 置为 true：启动 / 入口不再被免责声明页拦截；`acceptedForCurrentVersion()`（同意记录）保持不变，依赖同意的分析上报因此在屏蔽期间保持关闭 |
| 触发源只唤醒 + 自动连接集中判定 | `ConnectionOrchestrator.onWake(WakeSource)`；`DiPlayLauncherActivity`、`BootReceiver`、`PhoneBluetoothReceiver`、`UsbAttachActivity`、`CarPlayHostActivity`（USB 拔出） | 触发源只上报 `WakeSource`（`LAUNCHER / BOOT / BLUETOOTH_ACL / USB_ATTACH_IPHONE / USB_DETACH_WIRELESS`），是否连接、用哪种方式、去重、权限 / 已选设备 / 先锋适配等条件都收敛到 `onWake`；`onWake` 返回 false 时调用方显示 `StartupActivity`；已在 Connecting 时重复唤醒直接返回 false（不重复发起连接）；`StartupActivity` 不读 `autoConnect`；蓝牙 15s 去重与“启动失败不写入去重”语义保留；`BootReceiver` 不再依赖 `sys.boot_completed` 或 boot gate 定时器 |
| 权限门禁（PermissionsNeeded） | `ConnectionOrchestrator.start()/missingPermissions()/onPermissionsResult()`；`StartupActivity` | 每次 `start()` 先按当前方式计算所需运行时权限（`RECORD_AUDIO` + 无线 `WirelessPermissions.required(hotspotMode, sdk)` / 有线 `WiredPermissions.required(sdk)`）；缺权限时状态置 `PERMISSIONS_NEEDED` 并带上 `missingPermissions`，不启动任何连接；启动页显示缺少的权限（中文名）+「去授权」主按钮，自动弹系统权限框（同一缺权限集合只弹一次），授权返回后 `onPermissionsResult()` 权限齐了就用挂起的唤醒来源继续 `start()`；单测 `ConnectionOrchestratorTest` |
| 连接方式可用性 | `ConnectionOrchestrator.transportOptions()/wirelessOption()`；`StartupActivity.renderControls()` | 无线未配置（MANUAL 缺 SSID/密码、EXISTING_WIFI 缺 SSID）时 `available=false` + `TransportUnavailable`；启动页置灰对应分段，点击置灰项直接打开 `SettingsActivity` 的「连接设置」页（`page=connection`）；`selectTransport()` 拒绝不可用方式 |
| 设备身份（AirPlay） | `CarPlayConnectionRuntime.backgroundListener().onDeviceInfo` / `CarPlayHostActivity.createSessionListener()` → `ConnectionOrchestrator.onDeviceInfo()` | 监听 `AirPlaySessionListener.onDeviceInfo(session, info)`，把 iPhone SETUP 给出的 `name / deviceId / wifiMac / model` 折进 `ConnectionUiState.device`（`DeviceIdentitySource.AIRPLAY`），启动页设备行显示真实名字 / 型号；未收到前回退蓝牙偏好 |
| USB 插入 trampoline | `UsbAttachActivity`（Manifest `${applicationName}.IphoneUsbAttachActivity` alias 指向它）+ `ConnectionOrchestrator.onWake(USB_ATTACH_IPHONE)` | 系统 `USB_DEVICE_ATTACHED` 不再直接进 Host：trampoline 只调 `onWake(USB_ATTACH_IPHONE)`（同时把持久化方式切到 USB 有线），由编排器决定是否自动连接；`onWake` 返回 false（未开启自动连接 / 等待权限）时打开 `StartupActivity` |
| 默认连接方式生效 | `ConnectionOrchestrator.currentTransport()` | 通过 `DiPlayPreferences.autoConnectWireless()` 解析「上次使用 / 无线 / USB」，设置里选的默认连接方式在下一次启动生效 |
| MFI 只保留 LOCAL | `pioneer-adapter/.../PioneerRootSessionHelper.java` 及各 MFI 适配层 | 删除 CH341 / I2C / REMOTE 分支及其 USB 授权路径；无线不再申请 USB 权限；设置页对应开关移除 |
| 无线起手并行化与简化 | `CarPlayController`、`WirelessStartupPolicy`、`ConnectionTasks`、`PioneerVehicleHotspot` / `OwnedPioneerHotspot` | Pioneer 蓝牙拆成 RFCOMM/iAP2 与 SSID 后认证两段并行；`locationProvider.start()` 移后台；bind VPN 不再与 root 握手串行；删除重复 ready 校验；删除 `sys.boot_completed` 等待（`WaitingForSystemBoot` / `SYSTEM_BOOT` / `BOOT_COMPLETED_TIMEOUT` 一并删除） |
| root 进程裁剪 | `pioneer-adapter/.../PioneerRootSessionHelper.java`、`PioneerRootHotspotService.java` | 只保留 `input / control / init / hotspot / tools / callbacks` 车道；operation 白名单只剩 `HOTSPOT / HOTSPOT_WARM / TASK / CALLBACK / PROBE / CANCEL / PING`；hotspot action 只剩 `PREPARE / START / FIREWALL / STATUS / STOP`（hostapd + 自建 DHCP 路线，已删除 EARLY_AP / LOCAL_ONLY / STOP_OWNED / RELEASE 与 first-select gate）；一个常驻 root 进程、多线程，不再为“获取 root / 并发”fork 短命进程（需要可终止性的命令才 fork） |
| 热点跨会话常驻 + 凭据固化 + hostapd 自建 AP | `PioneerHotspotRetention`、`OwnedPioneerHotspot`、`PioneerVehicleHotspot`、`PioneerHotspotConfiguration`、`HotspotProbeHelper`、`PioneerDhcpLink`、`pioneer_dhcp.c` | 连接结束不关 AP；下一次连接只检查状态并复用；hostapd 直接在 `bcm1` 上起 5GHz（不经过系统 Tethering/wpa_supplicant），`pioneer-dhcp` 只发地址不发网关/DNS；删除 `EarlyApStartup` / `PioneerLocalOnlyPolicy` / `HotspotPrewarmAuthorization` / `HotspotRequestIdentity` / `pioneer-ap-frequency-gate`；热点名 / 密码首次按规则生成后固化，不再读回系统 AP 配置 |

### 9.2 尚未完成 / 已知取舍

| 项 | 现状 / 依赖 |
|---|---|
| `DiPlayActivity` 源码与旧单测 | 旧主页 / 连接页 / 新手引导 / 备份页源码仍在（新流程不再进入；仅作为「更多设置」的完整设置页保留，并以 `settings_host` 模式运行）。91 个旧单测直接依赖 `DiPlayActivity` 的私有方法与页面；彻底删除它需要先迁移这些测试（约 60 个设置相关测试可改指向 `SettingsActivity`，旧主页 / 连接页相关测试随页面删除） |
| Host 内 legacy 建连路径 | `CarPlayHostActivity` 在未安装编排器（无 `Application` 测试 / 旧工具直接构造）时仍走旧建连逻辑，供组件测试使用；生产路径全部为 `runtimeManaged`。后续可把测试迁到 fake runtime 后删除 |
| root 旧类 | `PioneerRootApplications`、`PioneerRootDiagnostics`、`PioneerRootHudService` 及其辅助类仍在仓库（root helper 不再分发 `APPLICATIONS / DIAGNOSTIC / HUD_*` operation，已无生产调用），后续连同其单测一并删除 |
| 集群地图流（cluster map） | 目前 runtime 构建的 `AirPlayConfig` 只带主屏配置，`cluster` 为 null；依赖 Host 内部状态（ADB 路由探测、小窗模式）的 cluster 流配置尚未迁移到 `CarPlayConnectionRuntime`。该功能默认关闭（`cluster_map_enabled=false`），需要时再把 `clusterDisplayConfig()` 抽成不依赖 Activity 的 helper 补上 |
| 自动连接判定进 `Application.onCreate()` | Android 的 `Application.onCreate` 拿不到启动 Intent / 广播来源，因此仍由触发源在进程起来后调用 `onWake`（Warm/Hot 启动时 `Application` 只创建一次，效果等同）；USB 插入 Activity 已改为 trampoline（见 9.1） |

### 9.3 验证（本机）

| 范围 | 结果 |
|---|---|
| `:common:compileDebugKotlin` / `:shared:compileDebugKotlin` / `:automotive:compileDebugKotlin` / `:pioneer-adapter:compileDebugKotlin` / `:pioneer-adapter:compileDebugJavaWithJavac` / `:mobile:assembleDebug` | 通过（`:mobile:` 通过 `DIPLAY_AUTH_ASSETS_DIR` 指向主仓库 `.private/runtime-assets` 的离线 MFI 认证资源构建） |
| `:common:testDebugUnitTest`（2832 项，28 skipped） | 仅 `CarPlayBonjourDualStackTest.dualLanThenSingleP2pThenDualLanServesAirPlayInfo` 失败（该用例在主仓库 `main` 上同样失败，多地址监听 socket，环境相关，与本次改动无关） |
| `:shared:testDebugUnitTest`（3067 项，3 skipped） | `orchestration*`、`CarPlayController*`、`vehicle.adapters.pioneer.wireless*` 等本次涉及用例全部通过；全量仅 7 个 network/IPv6 socket 用例失败（`WirelessAddressFamilyTest`×4、`ScreenStreamPeerTest`、`AirPlayDualListenerTest`、`AirPlayTcpAcceptTest`，在主仓库 `main` 上同样失败，环境相关） |
| `:pioneer-adapter:testDebugUnitTest` / `:automotive:testDebugUnitTest` | 通过 |
| 新增 / 更新单测 | `ConnectionOrchestratorTest`（权限门禁 / 方式可用性 / AirPlay 设备身份 / Host 只在 ready 后打开）、`SettingsActivityTest`（独立 Activity、连接 / 显示设置持久化、热点模式与凭据校验、不触发建连）、`ConnectionUiStateTest`；更新 `PhoneBluetoothReceiverTest`、`PioneerUsbAttachReceiverTest`、`LauncherIntentTest`、`CarPlayHostSettingsTest`、`HostSettingsDisconnectTest`、`CarPlayScreenTest`、`StartupPhonePickerLifecycleTest`、`WirelessPermissionRefusalTest`、`SmoothVideoHostLifecycleTest`、`ExternalIntentExtrasTest`、`StartupDiagnosticSnapshotTest`、`WheelKeyServiceResetTest`、`PioneerHotspotConfigurationTest`、`PioneerRootHotspotServiceTest` 等 |

**小米 13 实机（2400×1080@440dpi 横屏 = 873×393dp，Expanded + 紧凑度量）UI 验证**：新增仅 debug 源集的 `StartupUiMockReceiver`（`common/src/debug/.../bootstrap/StartupUiMockReceiver.kt`，正式包不包含）与 `ConnectionOrchestrator.debugPreview()`，用广播把伪造的 `ConnectionUiState` 推给启动页，无需车机/热点即可验证全部状态：

```
adb shell am broadcast -a com.shilapi.xcertplay.debug.STARTUP_UI_MOCK \
  -p com.gtmc.app.fengyunyx.b819 --es scenario connecting_wireless --ei step 4
```

场景：`idle` / `connecting_wireless`（先锋无线 8 步，可 `--ei step N` 指定当前步骤）/ `connecting_wired`（6 步）/ `running_wireless` / `failed` / `permissions_needed`（会触发系统权限框）/ `permissions_card`（只显示权限卡）。预置状态下真实进度不会覆盖它；下一次真实命令（连接 / 取消 / 切换方式 / 切换设备 / 授予权限）会清除预置并回到真实编排器。

实测确认：左右双栏（左操作 / 右进度）、顶栏版本号、左下设置按钮、各卡片高度自适应且内容顶部对齐、步骤链（无线 4 列×2 行 / 有线 3 列×2 行）、当前环节 + 进度条 + n / total 步、耗时 ticker、`未连接 / 正在连接 / 已连接 / 连接失败 / 需要授权` 各状态都能在一屏内完整显示，无滚动。
