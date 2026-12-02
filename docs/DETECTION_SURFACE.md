# 检测面清单（DETECTION SURFACE）

本文列出反作弊在**应用层**能读到的信号，以及每一类信号在本仓库里的现状、代码位置和验证方法。
所有结论都以「应用进程能合法读到的数据」为界：不讨论内核、系统服务侧或引擎私有埋点。

配套工具：`app/src/debug/java/com/devoid/keysync/debug/EventProbeActivity.kt`（debug 包内，「事件探针」图标）。

---

## 1. 事件字段

| # | 字段 | 反作弊怎么读 | 3.9 及以前 | 4.0 | 代码位置 |
| --- | --- | --- | --- | --- | --- |
| 1.1 | `deviceId` / `getDevice()` | 对比 `InputDevice.getDevice(id)`，注入事件拿不到设备对象 | 恒 0，`getDevice(0) == null` | 真实触摸屏 id，`getDevice()` 非 null | `injection/TouchDeviceResolver.kt`、`EventManagerImpl.createMotionEvent` |
| 1.2 | `eventTime` 延迟 | `SystemClock.uptimeMillis() - event.getEventTime()`，真实值 6–25ms | 0–2ms 常数 | 对数正态，中位数 13ms，4–45ms，手势内游走且严格递增 | `injection/TouchRealism.kt` `TouchClock` |
| 1.3 | `getHistoricalSize()` | 真实面板每帧 1–3 个中间采样 | 恒 0 | MOVE 补 1–3 个，时间戳落在 `(downTime, eventTime)` | `EventManagerImpl.appendHistoricalSamples` |
| 1.4 | `pressure / size / touchMajor` | 分布形状与相关性 | DOWN 采样一次，整段恒定 | **跟随面板能力**：面板不上报的轴输出系统合成值（压力 1.0、尺寸 0），上报的轴才做漂移 | `injection/TouchPanelProfile.kt`、`ContactDrift` |
| 1.5 | `getSource()` / `getToolType()` | 混合输入源（笔、鼠标、触摸） | 恒 `SOURCE_TOUCHSCREEN` + `FINGER` | 未改（见 §4） | `EventManagerImpl.createMotionEvent` |
| 1.6 | `downTime` 语义 | 同一手势内必须一致 | 正确 | 正确，且与 `eventTime` 的差值固定为采集延迟 | `EventManagerImpl` |
| 1.7 | 事件时间序列 | 等间隔、零抖动、同毫秒连发 | 由注入节奏决定，连发无间隔 | 最小间隔 4ms + 抬手 18–48ms 后才允许落指；宏/序列等脚本触点只受 4ms 约束 | `injection/InjectionPacer.kt` |

## 2. 行为字段

| # | 字段 | 反作弊怎么读 | 3.9 及以前 | 4.0 | 代码位置 |
| --- | --- | --- | --- | --- | --- |
| 2.1 | 按键落点方差 | 同一按钮多次按压的散布 | 每次独立二维高斯，方差接近理论上限 | 稳定锚点 + Rayleigh 抖动，锚点按 2% 安全半径游走 | `EventHandler.jitterOffset` / `LandingAnchor` |
| 2.2 | 按住时长分布 | 点击 down→up 间隔直方图 | 分段均匀 | 对数正态（中位数 62ms，长尾到 125ms） | `injection/IntervalSampler.tapHoldMs` |
| 2.3 | 宏节奏 | 固定间隔、固定长尾 | 均匀 + 用户抖动区间 | 对数正态按住时长；间隔仍由用户配置决定 | `ClickMacroRunner.sampleMacroHoldDuration` |
| 2.4 | 摇杆轨迹 | 直线/圆弧/抖动幅度 | 贝塞尔 + 乱线路径 + 慢速摆动 | 未改 | `EventHandler` / `JoystickMotion` / `WasdScribblePath` |
| 2.5 | 空闲行为 | 长时间零输入后突然高频 | 由用户行为决定 | 未改 | — |
| 2.6 | 轨迹节奏固定值 | 每次相同的步数与步长 | WASD 回中固定 4 步×20ms；回中补发固定 60px/段 | 步数 4–7、步间 14–34ms；补发 42–78px/段 | `EventHandler` + `IntervalSampler` |
| 2.7 | 多指触点相关性 | 多指压力/面积同步变化 | 全管理器共用一个 `ContactDrift`，相关性 1 | 每个触点独立漂移状态 | `EventManagerImpl.contactDrifts` |
| 2.8 | 轮盘轨迹几何 | 半径标准差 / 每圈闭合误差 / 角增量方差 | `中心 + R·(cosθ, sinθ)`：σ_r = 0、闭合误差 0、30° 恒定；拖到外圈时被**沿半径投影回圆周** | 每次按住重采样一条不规则闭合曲线（谐波 + 呼吸 + 圆心漂移 + 抖动），角度仍由调用方决定 | `injection/WheelOrbit.kt` |
| 2.9 | 脚本触点落点 | 宏/连按每一步的坐标是否每次都相同 | 精确等于配置像素：σ_x = σ_y = 0 | 复用落点锚点模型（锚点 + Rayleigh，最大半径 6px × 强度） | `EventHandler.scriptedLanding` |
| 2.10 | 回放一致性 | 同一段操作重复出现时，逐点坐标与时间是否完全相同 | — | 5.5.0 的录制回放会**原样**重放时间轴（每 16ms、坐标不变） | `ReplayCoordinator` / `ReplayPlan` |

> 2.10 是主动引入的风险：回放库的用途是复查/调试，连续重复同一条回放会形成
> σ=0 的理想轨迹，比正常映射更容易被服务端统计识别；不建议把它当作日常操作方式。

### 2.1 几何理想性：比噪声更便宜的一条判据

噪声类字段（压力、延迟、间隔）需要较多采样才能统计；**几何理想性一个手势就能判定**，而且判据极其便宜：

```
σ_r  = 0.000 px      ← 半径方差，正圆为 0
|p₁₂ − p₀| = 0.000 px ← 闭合误差，正圆每圈回到同一点
Δθ   = 30.000°       ← 角增量方差，滚轮格数为定值时无抖动
σ_x, σ_y = 0         ← 宏/连点每次都落同一像素
```

真人数据的 σ_r 通常在 1–3px（半径 100px 量级），宏类重复点击的落点散布 2–8px。因此**"数学上完美的圆/直线/等间距"本身就是指纹**，且不需要任何模型就能检出。

| 位置 | 状态 | 说明 |
| --- | --- | --- |
| 轮盘（滚轮驱动 + 拖拽驱动） | ✅ 5.4.7 | `WheelOrbit` |
| 按键落点 | ✅ 4.0 | `LandingAnchor` |
| WASD 摇杆轨迹 | ✅ 2.x–4.x | 贝塞尔回中 + 乱线路径 + 方向偏置 |
| 宏每步落点 | ✅ 5.4.8 | `EventHandler.scriptedLanding()` |
| 连按落点 / 双击 | ✅ 5.4.8 | 同上 |
| 滚轮方向绑定点按 | ✅ 5.4.9 | `handleScrollBinding` 改走 `humanizedMap` |

## 3. 环境指纹

| # | 信号 | 反作弊怎么读 | 现状 | 备注 |
| --- | --- | --- | --- | --- |
| 3.1 | 悬浮窗 | `FLAG_WINDOW_IS_OBSCURED` / 窗口层枚举 | `TYPE_APPLICATION_OVERLAY` + `MATCH_PARENT` 全屏；播放态 `FLAG_NOT_TOUCHABLE` | 拆小窗需要真机验证（见 §4） |
| 3.2 | 窗口 title | `dumpsys window` / 无障碍窗口列表 | 4.0 改为中性描述 `overlay_window_title` | `FloatingBubbleService.init()` |
| 3.3 | 前台服务 | `specialUse` subtype 文案 | 4.0 改为中文中性描述 | `AndroidManifest.xml` |
| 3.4 | 包名 / 标签 | `getInstalledPackages` 与黑名单比对 | `com.devoid.keysync`、标签「键位同步」 | 4.0 未改：改包名会破坏覆盖安装链路，属于发版决策 |
| 3.5 | 权限组合 | `QUERY_ALL_PACKAGES` + 悬浮窗 + 安装 APK | 全在 | `QUERY_ALL_PACKAGES` 是游戏列表功能依赖 |
| 3.6 | Shizuku / ADB | `Settings.Global.ADB_ENABLED`、`moe.shizuku.privileged.api` 可见性 | Shizuku 为本产品前提 | 见 README §8.0 / §8.1.3 |
| 3.7 | 悬浮窗之外的窗口 | 焦点抢占、指针捕获 | 播放态 `requestFocus()` + `requestPointerCapture()` | 编辑态才可触摸 |
| 3.8 | 残留的虚拟触摸屏 | 枚举 `InputDevice` 数同名设备 | 每次重装/重启都遗留一个孤儿守护进程 + 一个 uinput 设备；实测累积 11 个 | 5.4.10 起建新设备前先清理孤儿进程；`stop()` 补发 `MSG_STOP` |
| 3.9 | 虚拟设备标识 | `getVendorId()/getProductId()/getVersion()` | `bus=0x0006 vendor=0x1234 product=0x5678`——uinput 示例代码的默认值 | **未解决**：常量写在 `keytap.c` 里，需要用 NDK 重编二进制；真实面板是 `bus=0x001c vendor=0x0000 product=0x0000` |

## 4. 已知未解决项

1. **投递通道**：默认路径仍经 `system_server` 的 `IInputManager.injectInputEvent`，输入派发器侧保留注入记录，且 `deviceId` 会被重新归属为 `Virtual`。5.4.2 起可选用 `/dev/uinput` 虚拟触摸屏（`fts_ts`，dev 44）——由 Shizuku（uid 2000）打开 `/dev/uinput`，**不需要 root**，`deviceId` / 延迟 / 历史采样点三项与真实手指对齐。两条路都读不到 §1 之外的字段。
2. **输入源单一**：`getSource()` / `getToolType()` 恒为触摸屏 + 手指，不模拟笔/鼠标混合来源。
3. **多指相关**：多指同时按下时共用同一组 `ContactDrift` 状态，接触参数相关性偏高。
4. **全屏单窗**：拆成「仅覆盖按键包围盒」的小窗需要真机验证坐标原点、拖拽边界和编辑态，未验证前不动。
5. **包名与签名**：属于发版身份策略，不是代码缺陷；要换就是一次「新包名 + 新签名」的迁移，会切断覆盖安装。

## 5. 验证方法

### 5.1 事件探针（推荐）

1. `./gradlew :app:assembleDebug`，安装 `app-debug.apk`；
2. 打开「事件探针」，先用手指在屏幕上划几下，记下基准行；再用悬浮窗映射按键注入，对比同样的字段；
3. 「导出汇总」输出：
   - `eventTime 延迟区间`：手指应落在 6–25ms，注入改造后应落在 4–45ms 且有波动；
   - `平均历史点`：手指 ≥ 1，注入改造后 ≥ 1；
   - `devName`：改造后不再是 `null`。

### 5.2 adb 侧快照

```bash
adb shell dumpsys input | grep -A3 "Touch"        # 设备清单与 id
adb shell dumpsys window windows | grep -iE "overlay|输入辅助"  # 窗口 title 与层级
adb shell dumpsys activity services com.devoid.keysync          # 前台服务与 subtype
```

### 5.3 回归门槛

改动 §1 任一项后，至少跑：

```bash
./gradlew :app:testDebugUnitTest    # TouchRealismTest 会先失败
./gradlew :app:assembleDebug        # 探针可用
```

`TouchRealismTest` 锁的是分布形状而不是具体数值：任何一项退回固定值或均匀随机，用例都会失败。

---

## 6. 路线边界

本产品**不使用 root**（README §8.0）。§1 的改造是「让应用填的字段看起来像硬件填的」；`/dev/uinput` 虚拟触摸屏是「让字段根本由内核填」——这条在 5.4.2 已经走通，但走的是 Shizuku 提供的 **shell（uid 2000）** 权限，不是 root：`/dev/uinput` 对 shell 可写（SELinux 标签 `u:object_r:uhid_device:s0`），而 `/dev/input/*` 仍只读。因此本产品的能力边界是「shell 能做到什么」，而不是「root 能做到什么」。详见 README §8.1.3。

### 6.1 实测：真机上的权限边界（Redmi M098FE / Android 17 / SDK 37）

用 `adb shell`（uid 2000，属组含 `1004(input)`、`3011(uhid)`）逐项验证：

| 能力 | 结果 | 说明 |
| --- | --- | --- |
| 读 `/dev/input/event*` | **允许** | 8 个节点全部 `getevent -p` 成功；这是「无窗口收键」方案的前提 |
| 写 `/dev/input/event*` | **拒绝** | `sendevent /dev/input/event6 0 0 0` → Permission denied（SELinux `input_device` 只给读） |
| 打开 `/dev/uinput` 写 | **允许** | `exec 3>/dev/uinput` 成功，标签 `u:object_r:uhid_device:s0`；但仍需 native ioctl 才能建设备 |
| 触摸屏节点 | `event6` = `fts_ts`，`INPUT_PROP_DIRECT` | ABS_MT_POSITION_X max 119999 / Y max 260799（对应 1200×2608 物理像素，约 1:100） |
| `app_process` 起 Shizuku | 被 SIGKILL | 来自 `/data/app` 的 classpath 被拒；复制到 `/data/local/tmp` 后仍在数秒内被杀 |

结论：**无窗口收键在权限上可行**（读 evdev 允许），但**直写触摸屏不可行**，注入仍必须走 `IInputManager.injectInputEvent`。`/dev/uinput` 可打开说明 shell 身份具备「建设备」的权限基础，但那需要随包分发 native helper 并通过 shell 身份执行，属于独立工程，且与本产品路线冲突。

### 6.2 实测：真实触摸面板的事件结构（`fts_ts`，1200×2608）

扩展坞接入键鼠后的设备清单：

| 节点 | 名称 | 用途 |
| --- | --- | --- |
| `event6` | `fts_ts` | 触摸屏（基准） |
| `event8` | Logitech G316 | 键盘 |
| `event9` | Logitech G316 Mouse | 鼠标 |
| `event11` | Logitech G502 HERO | 鼠标（REL 全轴） |
| `event12` | G502 ... Keyboard | G502 复合键盘接口 |
| `event13` | EDIFIER W820NB | 耳机媒体键 |

**真实触摸屏只下发位置与 tracking id：**

```
BTN_TOUCH=1 / BTN_TOOL_FINGER=1 / ABS_MT_TRACKING_ID / ABS_MT_POSITION_X / ABS_MT_POSITION_Y / SYN
```

`ABS_MT_TOUCH_MAJOR` 虽在 `getevent -p` 中声明，但数据流里一次都未出现；`ABS_MT_PRESSURE` 未声明。**结论：真实手指事件在应用侧的 `pressure` 恒 1.0、`size`/`touchMajor`/`touchMinor` 恒 0。** 任何在这些字段上做"随机漂移"的注入都会成为唯一的异常项——这条直接推翻了对 4.0 设计的直觉判断，催生 4.3 的 `TouchPanelProfile`。

**鼠标上报节奏（G502，125–180Hz 实际到位）：** SYN 包间距中位数 8ms、最小 5.54ms、无一条 ≤1ms。`InjectionPacer.MIN_EVENT_GAP_MS = 4` 低于该硬件下限，不会造成"过快"特征。