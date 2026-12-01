# 已知问题与跟踪清单

本文记录**实测确认、但当前架构下尚未解决**的问题。每条都附真机数据与已验证过的失败尝试，避免后人重复踩坑。

对应 GitHub Issues 见仓库 Issues 页。状态：`open` / `blocked` / `wontfix`。

---

## ISSUE-001 悬浮窗结构特征：`FLAG_WINDOW_IS_OBSCURED` 无法消除

**状态**：open（P0）
**实测设备**：Redmi M098FE / Android 17 (SDK 37) / `fts_ts`

### 现象

悬浮窗存在时，**下层窗口（游戏）收到的每个触摸事件都带 `FLAG_WINDOW_IS_OBSCURED`**：

```
手指 touch → probe: obs=true
注入 touch → probe: obs=true
```

窗口未运行时同一面板为 `obs=false`。这是任意应用一行代码即可判定的悬浮窗证据。

### 已排除的方案（全部实测证伪）

| 方案 | 结果 |
| --- | --- |
| `alpha = 0` | 窗口被标 `NOT_VISIBLE`，不再参与输入派发，系统派键盘事件时 **ANR** |
| `alpha = 0.01` | `obs` 仍为 `true` |
| `alpha = 0.8`（默认） | `obs` 仍为 `true` |
| `TOUCH_OCCLUSION_NONE`（`setTouchOcclusionMode`） | `NoSuchFieldException`：Android 17 已移除该常量与方法 |
| 反射写 `mTouchOcclusionMode` | `NoSuchFieldException`：字段同样已移除 |
| 窗口缩到按键包围盒 | 按键横跨屏幕两侧，包围盒 ≈ 全屏，代码保护逻辑退回全屏 |

### 结论

**只要屏幕上存在"可见且与触摸点重叠"的窗口，`obs` 必然为 `true`。** 这是 InputDispatcher 的机制，不是配置问题。

### 待验证的出路

零窗口：Shizuku 起 shell 进程直读 `/dev/input/event*` 收键鼠，注入仍走 `IInputManager.injectInputEvent`，应用侧不创建任何窗口。

已验证的地基：
- shell（uid 2000）属 `input` 组，8 个 `/dev/input/event*` 全部 `READ_OK`
- 键盘 `event8`（G316）、鼠标 `event11`（G502）可读完整 `EV_KEY` + `MSC_SCAN` + `REL_X/Y`

待验证：
- Shizuku 起的 shell 进程能否长期存活（此前 `app_process` 被 SIGKILL）
- 无窗口后按键会直接投递给游戏（移动端游戏多半忽略，但需实测）

---

## ISSUE-002 注入事件 `deviceId` 恒为 `Virtual`，无法伪装来源

**状态**：open（P0）——**uinput 路径已实测可行，待集成**

### 现象

| | `deviceId` | `devName` |
| --- | --- | --- |
| 真实手指 | `8` | `fts_ts` |
| 注入事件 | **`-1`** | **`Virtual`** |

`MotionEvent.obtain()` 的 deviceId 槽位在经 Shizuku → `injectInputEvent` 进入系统后，会被 InputDispatcher 按注入来源重新归属到 `Virtual` 设备。**应用层无法伪造事件归属设备。**

`TouchDeviceResolver` 只能用于判断"真实触摸屏是谁"，不能改变注入事件的 deviceId。

### ✅ 已验证的解法：`/dev/uinput`（不需要 root）

用 adb shell（uid 2000，属组含 `3011(uhid)`）实测通过：

1. `open("/dev/uinput", O_WRONLY)` 成功（标签 `u:object_r:uhid_device:s0`）
2. `UI_SET_EVBIT` (EV_KEY/EV_ABS/EV_SYN) + `UI_SET_KEYBIT(BTN_TOUCH)` 成功
3. `UI_SET_PROPBIT(INPUT_PROP_DIRECT)` 成功 —— 不设会被当成鼠标/触摸板
4. `UI_ABS_SETUP` 设置 `ABS_MT_SLOT / TRACKING_ID / POSITION_X / POSITION_Y` 的范围 ——
   **只调 `UI_SET_ABSBIT` 不够**，范围会是 0，坐标无法表达
5. `UI_DEV_SETUP` + `UI_DEV_CREATE` 成功

系统中表现为真实设备：

```
Device 20: screenhelper-ts
  Classes: TOUCH | TOUCH_MT
  Sources: TOUCHSCREEN
  IsVirtualDevice: false
  Motion Ranges: X 0..1199.990, Y 0..2607.990, PRESSURE 0..1
  Touch Input Mapper (mode - DIRECT)  DeviceType: TOUCH_SCREEN
```

应用侧收到的 MotionEvent（实测）：

| 字段 | 注入路径 | uinput 路径 | 真实手指 |
| --- | --- | --- | --- |
| `deviceId` | -1 | **29（真实分配）** | 8 |
| `devName` | Virtual | **screenhelper-ts** | fts_ts |
| `latency` | 10–30ms | **1–3ms** | 1–12ms |
| `pressure/size/major` | 1.00 / 1.00 / 0.0 | **1.00 / 0.00 / 0.0** | 1.00 / 0.00 / 0.0 |
| `isVirtualDevice` | true | **false** | false |

### 踩过的坑（复现时会再遇到）

- **坐标空间**：面板 raw 空间是像素的 100 倍（1200×2608 → 119999×260799）。传像素值必须 ×100，
  否则触摸落在屏幕左上角约 (12,19) 处，会被状态栏吃掉。
- **内核会去重**：`ABS_MT_POSITION_X/Y` 与 `ABS_MT_SLOT` 在值未变化时被内核丢弃。调试时看到
  "只有 TRACKING_ID 和 BTN_TOUCH" 就是在固定坐标连点造成的假象。
- **枚举时机**：`UI_DEV_CREATE` 后需等约 1s 让 InputReader 完成枚举，过早写入会丢事件。

### 集成待办

- 设备命名：当前 `screenhelper-ts`，可改为与真实面板一致（如 `fts_ts`）进一步混同
- 二进制分发：随包放入 native libs / assets，由 Shizuku 起 shell 进程复制到
  `/data/local/tmp`（shell 可写且允许执行），再从那里启动
- 进程间协议：stdin 写命令 / stdout 回执，或改用本地 socket
- 失败回退：uinput 不可用时退回 `injectInputEvent`

**这不属于 root 路线**：不需要 Magisk、不解锁 BL，只用到用户已经授予的 Shizuku shell 身份。

---

## ISSUE-003 历史采样点数偏多

**状态**：open（P2）

| | `hist` 分布 |
| --- | --- |
| 真实手指（58 条） | `0:8  1:36  2:13  3:1` |
| 注入事件（27 条） | `0:4  1:8  2:3  3:5  4:7` |

真实事件绝大多数只有 1 个历史点，注入事件在 3–4 个上明显偏多。原因是注入频率低于应用消费频率时，InputDispatcher 会把多条 MOVE 合并成一条并累积历史点。

可能的方向：把 `InjectionPacer.MIN_EVENT_GAP_MS` 从 4ms 提到 8ms（与实测面板上报周期一致），代价是鼠标瞄准路径延迟增加。

---

## ISSUE-004 注入事件延迟中位数高于真实

**状态**：open（P3）

| | `latency`（`uptimeMillis - eventTime`） |
| --- | --- |
| 真实手指 | 2–12ms，中位 **6** |
| 注入事件 | 2–13ms，中位 **11** |

注入链路本身是「应用 → Shizuku binder → system_server → InputDispatcher → 应用」，往返 5–10ms。`TouchClock` 的模拟延迟已降到中位 1ms、上限 4ms，剩余差额是路径固有开销。

**结论**：在 `injectInputEvent` 路径上无解；只有 ISSUE-002 的 uinput 方案能消除。

---

## 已解决项（供对照）

| 项 | 状态 |
| --- | --- |
| 触点几何（压力/尺寸/接触直径） | ✅ 与真实手指完全一致 `1.00 / 0.00 / 0.0` |
| 事件最小间隔 | ✅ 4ms 下限低于硬件真实下限（鼠标实测 8ms 中位、5.54ms 最小） |
| 按键落点方差 | ✅ 稳定锚点 + 缓慢游走，接近真人 |
| 点击/宏按住时长 | ✅ 对数正态分布 |
| 宏节奏被拉长 | ✅ `scripted` 通道保住用户配置的间隔 |
| 窗口 title / FGS 描述 | ✅ 已中性化 |