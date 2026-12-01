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

**状态**：blocked（P0）
**实测设备**：同上

### 现象

| | `deviceId` | `devName` |
| --- | --- | --- |
| 真实手指 | `8` | `fts_ts` |
| 注入事件 | **`-1`** | **`Virtual`** |

`MotionEvent.obtain()` 的 deviceId 槽位在经 Shizuku → `injectInputEvent` 进入系统后，会被 InputDispatcher 按注入来源重新归属到 `Virtual` 设备。**应用层无法伪造事件归属设备。**

`TouchDeviceResolver` 只能用于判断"真实触摸屏是谁"，不能改变注入事件的 deviceId。

### 为什么 blocked

在 `injectInputEvent` 这条路径上不存在解法——设备归属由 system_server 决定，参数无法穿透。

### 待验证的出路

用 `/dev/uinput` 创建一个虚拟触摸屏，事件从内核 `InputReader` 进入系统：

- `deviceId` 是真实的 `/dev/input/eventX`
- 时间戳由内核 `input_event` 打
- `getHistoricalSize()` 由 `InputReader` 批处理自然产生
- **注入记录（`injectInputEvent`）整条消失**

**实测发现**：`adb shell`（uid 2000，属组含 `3011(uhid)`）**可以打开 `/dev/uinput` 写入**（`exec 3>/dev/uinput` 成功，标签 `u:object_r:uhid_device:s0`）。建设备还需 `UI_DEV_SETUP` / `UI_DEV_CREATE` 两个 ioctl，纯 shell 工具做不到，需要随包分发 native helper 并以 shell 身份执行。

注意：这不属于 root 路线（不需要 Magisk），但与本项目 README §8.0 的路线约束有张力，需单独决策。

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