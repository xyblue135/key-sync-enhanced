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

**状态**：✅ **已解决**（5.4.2 起，uinput 全链路接通）

### 解法

通过 Shizuku 的用户服务在 **shell 进程（uid 2000）** 里执行一个原生守护进程，
由它打开 `/dev/uinput` 创建一个**真实的内核输入设备**，事件从内核 `InputReader`
进入系统——不再经过 `IInputManager.injectInputEvent`。

链路：

```
应用进程 (uid 10xxx)
   │ bindUserService + Messenger
   ▼
Shizuku shell 进程 (uid 2000)
   │ 二进制经 Binder 传入（14KB）→ 写入 /data/local/tmp/keytap
   │ 启动 keytap serve
   ▼
/dev/uinput → /dev/input/event13（name=fts_ts）
   ▲
   │ 每帧完整触点状态
```

### 实测对比（Redmi M098FE / Android 17）

| 字段 | 旧注入路径 | **uinput 路径** | 真实手指 |
| --- | --- | --- | --- |
| `deviceId` | `-1` | **`44`（系统真实分配）** | `8` |
| `devName` | `Virtual` | **`fts_ts`（与真实面板同名）** | `fts_ts` |
| `isVirtualDevice` | true | **false** | false |
| `latency` | 10–30ms（中位 11） | **5–14ms（中位 6）** | 2–12ms（中位 6） |
| `hist` | 3–4 偏多 | **0:10 1:22 2:6** | 0:8 1:36 2:13 3:1 |
| `pressure/size/major` | 1.00 / 0.00 / 0.0 | 1.00 / 0.00 / 0.0 | 1.00 / 0.00 / 0.0 |

### 实现过程中踩到的五个坑

1. **`UI_SET_ABSBIT` 不够**：只声明轴存在，范围仍是 0，坐标无法表达。必须用
   `UI_ABS_SETUP` 写 absinfo。
2. **缺 `INPUT_PROP_DIRECT`**：不设会被当成鼠标/触摸板，`mode - POINTER` 而非 `DIRECT`。
3. **坐标空间是 1:100**：面板 raw 空间是像素的 100 倍，传像素值会让触摸落在左上角。
4. **内核会去重**：未变化的 `ABS_MT_POSITION` 与 `ABS_MT_SLOT` 被丢弃，调试时容易误判为写入失败。
5. **Shizuku 13 的类契约**：反编译 `ShizukuServiceStarter` 确认是
   `loadClass → getConstructor(Context) → newInstance → cast IBinder`，
   所以用户服务类必须**继承 `Binder` 并带 `(Context)` 构造器**，继承 `Service` 必然
   `ClassCastException`。

另外两处与该问题无关但同样致命的坑：

- **R8 会裁掉反射才用的构造器**：必须加 keep 规则，否则 release 包抛
  `InstantiationException: java.lang.Class<f2.h1> cannot be instantiated`。
- **Shizuku 服务进程缺少 `ext_data_rw` 组**：读不了 `/sdcard/Android/data/<pkg>/files`，
  因此二进制改走 Binder 传输（静态链接 2.1MB 降到动态链接 14KB 后才可行）。

### 仍未对齐的细节

| 项 | 真实面板 | 虚拟设备 |
| --- | --- | --- |
| `Classes` | `KEYBOARD \| TOUCH \| TOUCH_MT` | `TOUCH \| TOUCH_MT` |
| `Identifier` | `bus=0x001c, vendor=0x0000, product=0x0000` | `bus=0x0006, vendor=0x1234, product=0x5678` |
| KeyLayoutFile | `/system/usr/keylayout/Generic.kl` | 无 |

这三项可通过给虚拟设备补 `KEY_*` 码与对齐 `bus/vendor/product` 消除，属于收尾打磨。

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