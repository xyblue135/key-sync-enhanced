# KeySync Enhanced Changelog

> 5.2–5.4.6 只写在提交信息里，本文件从 5.4.7 起恢复记录。历史查询用 `git log --oneline`。

## 5.5.1-android16 — 2026-12-02

修复 HyperOS 通知栏按钮显示不全（「关…」、空白按钮）。

- 常驻通知恢复为 **4 个 action**，去掉 5.5.0 新增的第 5 个「回放库」；
  回放库入口保留在主界面播放图标和「轨迹已保存」通知里；
- 标签统一压到 2 个字：关闭 / 隐藏（显示）/ 录制（停止）/ 编辑；
- 修复 `TrajectoryVideoRenderer` 删除后遗留的字符串。

## 5.5.0-android16 — 2026-12-02

把「录制 → 合成 MP4」改成「录制 → 回放库 → 按原始时间轴重新注入」。

### 1. 移除视频合成

- 删除 `TrajectoryVideoRenderer`（MediaCodec / MediaMuxer / 相册写入 / 渲染通知），
  录制停止后不再生成视频；
- 移除 `file_paths.xml` 的 Movies 条目与相关字符串。

### 2. 回放库

- `ReplayStore`：`filesDir/replays/<id>.json` 存完整轨迹，`index.json` 存列表元数据；
  单条录制包含触点轨迹、按键、按钮布局快照与预设名，最多保留 20 条，超出删最旧；
- 新页面「录制回放库」（主界面右上角播放图标 / 通知栏「回放库」/ 保存通知）：
  列表、删除、开始前倒计时 0/3/5/10 秒；
- 保存通知「轨迹已保存」，点击直接进入回放库。

### 3. 回放执行

- `ReplayPlan` 把按触点分组的轨迹重排成统一时间轴：每 16ms 采样、补最后一个位置、
  合并 DOWN/MOVE/UP 后按时间排序，最多 30000 个事件；
- `ReplayCoordinator` 复用与正常映射**同一个** `EventInjector`，按时间轴重新注入；
- 回放期间强制暂停映射，结束后恢复用户原来的暂停状态；
- 顶部独立小窗「回放中 / 倒计时 · 停止」，通知栏同时提供「停止回放」。

### 4. 限制与风险

- 回放要求当前分辨率/方向与录制时一致（±2%），否则拒绝执行；
- 原样重放会形成完全可复现的轨迹（时间、坐标逐点相同），属于强检测特征，
  只建议用于复查/调试，不要当作日常操作连续使用；
- 回放期间物理键鼠不再映射，避免和录制触点同时注入。

## 5.4.11-android16 — 2026-12-02

### 1. 垂直灵敏度独立设置（默认 1/5）

旧实现两轴共用一个 `sensitivity`（`3f × pointerSensitivity`）。手游的俯仰角一般被限制在
±60° 左右、行程远小于水平，同一个倍数作用在纵向会表现为「鼠标往上一抬就大幅甩镜」。

- `AppConfig.aimVerticalScale`（默认 **0.2**，范围 0.05–1.0），随预设保存；
- 射击模式里 `dx * sensitivity`、`dy * sensitivity * aimVerticalScale`；
- 设置页新增「垂直灵敏度（相对水平）」滑杆，紧挨原来的灵敏度滑杆。

### 2. WASD 每方向偏移系数 + W 默认调小到 45%

八个方向共用一个「乱线幅度」时，W 最吃亏：它是主要移动方向，乱线幅度稍大就表现为
「推着不动 / 起步一顿」。

- 新增 5 个系数：`W / A / S / D / 斜向(WA/WD/SA/SD)`，各自乘在全局乱线幅度上；
- 默认 **W = 45%**，其余 100%（对向同按 W+S / A+D 取两者较大的一个）；
- 设置页「WASD 拟人化」下新增 5 个滑杆，0–200% 可调，独立持久化到 DataStore。

### 3. 晃动随按住时长衰减（不再匀速一直晃）

旧实现的乱线循环是无限的：按住十秒还在画同样的曲线。

真实拇指推住摇杆后，前一两秒有比较明显的角度/幅度游走，指腹压稳之后就不动了。

- `swayEnvelope()`：时间常数 1200ms 的指数衰减，4200ms 后归零；
- 衰减期间整条乱线路径按比例朝意图点收缩（不是某一帧突然停），低于 0.4% 后停止推点、
  转入低频空转；
- 换向 / 重新按下时把计时归零，所以连续操作时每一段都是「先动后静」。

### 4. 键盘焦点：剪切板可用 + 触摸后自动抢回

两个独立问题，同一个根因——**输入焦点在悬浮窗手里**。

- **剪切板**：暂停映射时窗口只加了 `FLAG_NOT_TOUCHABLE`，没加 `FLAG_NOT_FOCUSABLE`，
  物理键盘的按键仍然被本窗口吃掉，`Ctrl+C/V` 到不了任何应用。现在暂停时同时加
  `FLAG_NOT_FOCUSABLE` 并 `clearFocus()`，键盘完全回到当前应用。
- **触摸一次屏幕后键鼠失效**：手指点一下游戏画面，焦点从悬浮窗转到游戏窗口，之后
  View 层 `setOnKeyListener` 收不到按键；而原来的恢复逻辑只在"已经持有焦点"时才生效。
  现在丢失焦点后在 200 / 600 / 1500ms 各重试一次 `requestFocus()` + `requestPointerCapture()`
  （编辑态与暂停态除外）。

### 版本

5.4.10 → 5.4.11（versionCode 133 → 134）。

---

## 5.4.10-android16 — 2026-12-02

### 问题（真机实测发现）

在设备上 `dumpsys input` 数了一遍：**11 个同名 `fts_ts` 触摸屏**，全部是
`bus=0x0006 vendor=0x1234 product=0x5678 version=0x0001`。

- `0x1234/0x5678` 是所有 uinput 示例代码的默认值，等于写着「我是软件模拟的」；
- 11 个同名设备本身也不存在任何真实机型会有的形态。

根因不是代码逻辑，是**生命周期**：Shizuku 的用户服务进程独立于应用。应用卸载重装
或进程被杀之后，老的 `com.mori.screenhelper:keytap` 及其 `keytap serve` 子进程变成
`ppid=1` 的孤儿，一直睡在 `epoll_wait` 里；每个孤儿都持有自己的 `/dev/uinput` fd，
设备就一直留在输入设备列表里。实测同样的孤儿进程也有 11 组。

这条比任何轨迹特征都容易被读到：`InputDevice.getVendorId()/getProductId()` 是公开
API，游戏枚举一遍输入设备就能看到重复的触摸屏和 uinput 默认标识。

### 改动

- `KeytapUserService.startDaemon()` 在**建新设备之前**先调用 `killStaleSiblings()`：
  `ps -A -o PID,PPID,NAME` 里名字是 `keytap` 或以 `:keytap` 结尾、且既不是自己也不是
  自己孩子的进程，一律 `kill -9`。必须"先清后建"，否则会把自己刚起的守护进程杀掉。
- `UinputDaemon.stop()` 补发 `MSG_STOP`：只 unbind 不会回收设备，uinput 设备是守护
  进程持有的 fd 建出来的，进程活着设备就一直在。

### 遗留

`bus/vendor/product` 仍是 uinput 默认值——它在 `keytap.c` 里是编译期常量
（`usetup.id.bustype = BUS_VIRTUAL`），改成真实面板的 `bus=0x001c vendor=0x0000
product=0x0000` 需要重新用 NDK 编译这个二进制。设备数量的问题本轮已解决。

---

## 5.4.9-android16 — 2026-12-02

### 问题

`handleScrollBinding()` 里的滚轮方向绑定是一次完整的点按，但它直接注入 `mapping.position`——绕过了普通按键的 `humanizedMap()`。于是滚轮每转一格，触点都精确落在按钮中心，和第 1 格、第 100 格完全重合。

### 改动

- 落点改走 `humanizedMap(mapping).position`，与普通按键共用落点锚点模型。
- 开关仍跟随「其他按键拟人化」，关掉后与旧版一致。

---

## 5.4.8-android16 — 2026-12-02

### 问题

宏步骤、连按落点、双击这些**脚本触点**直接使用配置里的精确像素：

```kotlin
eventInjector.injectPointer(pointer, position, scripted = true)   // position 来自配置
```

于是跑到第 300 次时，第 300 次的落点和第 1 次**在同一像素**：σ_x = σ_y = 0。这是「几何理想性」判据里最便宜的一条——不需要模型，不需要采样量，同一目标点重复出现时看坐标是否变化即可。

### 改动

- 新增 `EventHandler.scriptedLanding(position)`：复用已有的落点锚点模型（稳定锚点 + Rayleigh 抖动，锚点按 2% 半径游走），最大半径 `6px × 拟人化强度`。
- 锚点身份键由**目标像素**推出，所以同一个目标点永远映射到同一个手感锚点（换布局才换锚点）。
- 接入四条路径：宏每一步（`macroRunner.down`）、连按单个落点（`tapExtraPoint`）、连按序列（`tapExtraPointsSequential`）、双击（`doubleTapExtraPoint`，两下各自采样）、快速切枪宏（`pressSeqPointer`）。
- 开关跟随「其他按键拟人化」，关掉后行为与旧版逐字节一致。

### 为什么不点空

真人在同一目标点的散布标准差约 1–2px，锚点 + Rayleigh 在本半径下的总偏移 ≤ 9px。即便目标是屏幕上的小按钮，9px 也只占 1200px 宽度的 0.75%。

---

## 5.4.7-android16 — 2026-12-02

### 问题

轮盘（`TouchMode.WHEEL`）的触点轨迹是一条**数学意义上的正圆**：

```kotlin
// 旧：滚轮驱动
val x = wheelCenter.x + wheelRadius * cos(rad)
val y = wheelCenter.y + wheelRadius * sin(rad)
// 旧：鼠标拖拽驱动
wheelOffset = withinWheel(wheelOffset + position, wheelRadius)   // 超出即沿半径投影回圆周
```

三条判据全部为理想值，而且一个手势就能测出来：

| 判据 | 旧值 | 真人量级 |
| --- | --- | --- |
| 半径标准差 σ_r | **0.000 px** | 1–3 px（R≈100） |
| 每圈闭合误差 | **0.000 px** | 数 px |
| 角增量 | **恒 30.000°** | 有抖动 |

拖拽路径更直白：只要鼠标在外圈绕，`withinWheel()` 会把每个采样点**沿半径方向投影到同一个半径**，于是画出的是圆规画的圆。

### 改动

- 新增 `domain/injection/WheelOrbit.kt`：每次按住轮盘重新采样一条**不规则闭合曲线**作为可达边界。
  - 一阶谐波 1.8%–4.0% R（拇指朝不同方向伸到的距离不同）；
  - 二阶谐波 1.0%–2.4% R（虎口方向的两处内凹）；
  - 呼吸 ±1.2%，0.10–0.22Hz（按住不动时指腹蠕动）；
  - 圆心随机游走 ≤2% R（手腕微动）；
  - 高通抖动 <0.3% R（指纹脊线与触控 IC 噪声）；
  - 切向噪声 ±0.01 rad（≈0.6°）。
- `handleScroll()` 改为 `placeAtAngle()`：**角度仍由滚轮格数精确决定**，只有半径被改掉。
- `handlePointerMove()` 的轮盘分支改为 `placeAtIntent()`：到边界后贴着这条不规则曲线走，不再投影到正圆；意图位移的存储上限放宽到 1.15R，往回拉时没有死区。
- 落指不再精确落在圆心：采样 3%–7% R 的偏移（真机在正中心 `atan2(0,0)` 是无定义角）。
- `stopWheel()` / `updateKeyMapping()` / `clear()` 调用 `WheelOrbit.end()`。

### 为什么不影响功能

30° 一格的扇区判定需要的角度精度远低于本改动引入的误差：切向噪声 0.6° + 圆心漂移换算约 2.8°，合计 <3.4°，只占半格（15°）的两成。`WheelOrbitTest.angleStillDecidesTheSector` 锁住这条上限。

### 测试

`WheelOrbitTest` 8 个用例，全部是**反证旧实现会失败**：半径标准差、圈间闭合、贴边曲线半径分布、同角度静置时半径不再恒定、边界连续性与幅度、每次按下重新采样、圆心漂移有界、`end()` 后回退到普通几何。

### 版本

5.4.6 → 5.4.7（versionCode 129 → 130）。

## 5.1-android16 — 2026-12-02

把 5.0 的「按键包围盒缩窗」换成**用户可配置的输入接收窗**。

5.0 的包围盒方案实测无效：按键横跨屏幕两侧（WASD 左下、开火右下、背包右上），包围盒本身就接近全屏，代码里的 85% 保护直接退回全屏。

### 改动

- 播放态窗口改为固定小矩形：停靠角（左上/右上/左下/右下）+ 宽高（8–480dp，默认 60×30dp）。
- 该矩形是「输入接收窗」：播放态不渲染任何按键，只作为键盘焦点与指针捕获的宿主。
- **编辑态仍为全屏**，拖按键的体验与原来完全一致。
- 新增设置项「输入接收窗」（透明度分组内）：四个角按钮 + 宽高滑杆，改动立即生效。
- 新增 DataStore 键：`overlay_sink_corner` / `overlay_sink_width_dp` / `overlay_sink_height_dp`。

### 预期效果

系统只把「输入接收窗」覆盖区域内的触摸标记为被遮挡，屏幕其余部分 `obs=false`。相较原来 100% 全屏，被标记面积降到用户自选的一小块。

### 注意

- 播放态窗口 alpha 仍为 0.01（几乎不可见，但必须非 0，否则窗口变 `NOT_VISIBLE` 会失去输入派发并 ANR）。
- 光标圆圈不再显示（窗口太小，无法覆盖全屏绘制）。
- 按键尺寸不再由 Compose 实测，抖动半径使用配置值。

### 版本

5.0 → 5.1（versionCode 116 → 117）。

## 5.0-android16 — 2026-12-01

把「消除 `FLAG_WINDOW_IS_OBSCURED`」真正落地。前三个方案全部被真机实测证伪后，改用窗口几何。

### 遮挡标记的完整规律（逐条验证）

| 窗口状态 | `obs` | 输入能力 |
| --- | --- | --- |
| 无窗口 | `false` | — |
| `alpha=0`（系统标 `NOT_VISIBLE`） | `false` | ❌ 失去输入派发，ANR |
| `alpha=0.01`（`VISIBLE`，4.9 尝试） | **`true`** | ✅ 正常 |
| `alpha=0.8`（`VISIBLE`） | **`true`** | ✅ 正常 |
| 遗留的 `NOT_VISIBLE` 僵尸窗口 | `false` | 不影响 |

**结论：只要窗口可见且与触摸点重叠，`obs` 就是 `true`，与 alpha 无关。** 且 Android 17 已移除 `TOUCH_OCCLUSION_NONE` 常量与 `mTouchOcclusionMode` 字段（反射两条路都抛 `NoSuchFieldException`），应用侧无法声明「本窗口不遮挡」。

### 改动

- 新增 `targetWindowRect()`：播放态返回「所有按键位置包围盒 + 62dp 内边距」，编辑态与关闭缩窗时返回全屏。
- 包围盒覆盖超过屏幕 85% 时退回全屏——缩窗无收益，也能避免自愈逻辑反复重排。
- 新增 `applyWindowRect()` / `physicalScreenRect()`；`fillPhysicalDisplay()` 改为二者的组合。
- **修正自愈逻辑**：原实现一旦发现窗口不是全屏就强制铺回全屏，会让缩窗永远失效；现在自愈目标是 `targetWindowRect()`。
- 视口仍按物理屏幕上报（`onOverlayFrame`），仅窗口原点是真实左上角——避免缩窗把鼠标活动范围、落点半径一起压小。

### 代价（已知并已确认接受）

- 光标圆圈与按键在同一个窗口里，跟到包围盒外会被裁掉。
- 播放态窗口 alpha 仍为 0.01（按键几乎不可见）；编辑态自动恢复 alpha=1，可正常拖动。

### 版本

4.9 → 5.0（versionCode 115 → 116）。

## 4.8-android16 — 2026-12-01

4.7 的遮挡模式设置没有生效，原因抓到了：

```
java.lang.NoSuchFieldException: No field TOUCH_OCCLUSION_NONE
  in class Landroid/view/WindowManager$LayoutParams;
```

Android 17 的 `LayoutParams` 已不再公开声明该常量。改为**直接给 setter 传字面值 0**（AOSP 中 `TOUCH_OCCLUSION_NONE = 0`），setter 也不可用时退回写私有字段 `mTouchOcclusionMode`，两者都失败才放弃并记 warning。

### 同时发现：4.6 留下了僵尸窗口

`dumpsys input` 里出现两个 `输入辅助` 窗口，分属两个 pid：

| alpha | inputConfig | ownerPid |
| --- | --- | --- |
| 0.799805 | NOT_TOUCHABLE | 当前实例 |
| **0** | **NOT_VISIBLE** | **已死进程 22765** |

4.6 把窗口 alpha 置 0 后被系统标为 `NOT_VISIBLE`，进程被杀（安装覆盖）后该窗口记录仍滞留在 WindowManager 里，`am force-stop` 也清不掉。这是 alpha 归零方案的另一笔代价，需要重启才能清除。

### 版本

4.7 → 4.8（versionCode 113 → 114）。

## 4.7-android16 — 2026-12-01

4.6 用「窗口 alpha 归零」消除遮挡标记，实测有效（69/69 `obs=false`），但**把映射功能一起弄坏了**：alpha=0 让 WindowManager 把窗口标成 `NOT_VISIBLE`，不可见窗口不参与输入派发，系统向它派键盘事件时直接 ANR：

```
ANR in com.devoid.keysync
reason: Input dispatching timed out (Application does not have a XX window)
```

W 键一次都没有注入。**该方案作废**，改用遮挡模式。

### 改动

- 移除播放态 alpha 归零逻辑（`hide_overlay_in_play` 保留但不再生效）。
- 新增 `applyTouchOcclusionNone()`：反射调用 `WindowManager.LayoutParams.setTouchOcclusionMode(TOUCH_OCCLUSION_NONE)`，声明本窗口不遮挡下层触摸。
- 窗口保持可见、`NOT_TOUCHABLE`（触摸穿透）、可获焦点（收键鼠）——功能完全不变，只是不再让下层事件带 `FLAG_WINDOW_IS_OBSCURED`。
- 两个符号都是 `@hide`，反射失败时保持系统默认并记一条 warning，不影响功能。

### 待验证

`obs` 是否变为 `false`，且映射键仍能正常注入（这是 4.6 缺的那一半）。

### 版本

4.6 → 4.7（versionCode 112 → 113）。

## 4.6-android16 — 2026-12-01

**定位到目前最大的检测面**：悬浮窗会让下层窗口的每个触摸事件带上 `FLAG_WINDOW_IS_OBSCURED`。这是游戏能直接读到的"屏幕上有别的应用在绘制"的证据，比前面调的所有字段都关键。

### 受控对照（同一会话，悬浮窗运行中）

| | 手指 `fts_ts`（58 条） | 注入 `Virtual`（27 条） |
| --- | --- | --- |
| `obs` | **true** | **true** |
| `pressure` | 1.00 恒定 | 1.00 恒定 |
| `size` | 0.00 | 0.00 |
| `major` | 0.0 | 0.0 |
| `latency` | 2–12ms（中位 6） | 2–13ms（中位 11） |
| `hist` | 0:8 1:36 2:13 3:1 | 0:4 1:8 2:3 3:5 4:7 |

关键点：**手指事件也是 `obs=true`**。上一轮手指是 `obs=false`，唯一差别是那时悬浮窗没运行。所以遮挡标记来自悬浮窗本身，与注入通道无关。

同时确认 4.5 的几何修正生效：注入与真实的 `pressure/size/major` 已完全一致。

### 改动

- 新增全局开关 `hide_overlay_in_play`（默认开）：播放态把悬浮窗 `alpha` 置 0。
- 窗口的 `touchOcclusionMode` 是 `USE_OPACITY`，alpha 归零后不再计入遮挡；`NOT_TOUCHABLE`（触摸穿透）与键盘焦点行为保持不变，功能不受影响。
- 编辑态不受影响，仍然可见、可拖动；`addView` 之后立即同步一次 alpha，避免出现可见的一帧。
- 入口：`FloatingWindowStateManager.setHideOverlayInPlay()`。

### 待验证

alpha=0 是否真的让 `obs` 变 `false`——需要「隐藏模式下手指触摸」的对照样本。若仍为 `true`，则必须缩小窗口尺寸（把 `frame` 从全屏改为按键包围盒）。

### 版本

4.5 → 4.6（versionCode 111 → 112）。

## 4.5-android16 — 2026-12-01

注入事件与真实手指的首次真机逐字段对照（Redmi M098FE，59 条注入事件 vs 174 条真实事件）。**三项 4.0–4.4 的假设被实测推翻**，逐条修正。

### 推翻一：`deviceId` 填不进投递事件

| | `deviceId` | `devName` |
| --- | --- | --- |
| 真实手指 | 8 | `fts_ts` |
| 注入事件 | **-1** | **`Virtual`** |

`MotionEvent.obtain()` 的 deviceId 槽位在经 Shizuku → `injectInputEvent` 进入系统后会被 InputDispatcher 按注入来源重新归属到 `Virtual` 设备。**应用层无法伪造事件归属设备**，`TouchDeviceResolver` 只能用于「判断真实触摸屏是谁」，不能改变注入事件的 deviceId。该字段确认不可改善，已从改良清单移除。

### 推翻二：`MotionRange` 不能判断面板是否上报压力

4.3 用 `InputDevice.getMotionRanges()` 判断，结果恒为 FULL：InputReader 会给触摸源补 AXIS_PRESSURE / AXIS_TOUCH_MAJOR 的默认范围，即使设备一个值都不发。实测注入出来的是 `p=0.82–1.00 / size=0.90–0.99 / major=22–28`，而真实手指是常量 `1.00 / 0.00 / 0.0`。

修正：`TouchDeviceResolver.panelProfile()` 固定返回 `TouchPanelProfile.MINIMAL`，只输出系统合成值。新增 `describePanelAxes()` 仅用于排查，不能作为判定依据。

### 推翻三：采集延迟不该按"采样到上报"建模

注入链路是「应用 → Shizuku binder → system_server → InputDispatcher → 应用」，本身要 5–10ms。4.4 设成中位数 2ms 后，投递侧实测仍落在 5–24ms（真实手指 1–10ms）。
修正：中位数降到 1ms、上限收到 4ms，让总延迟尽量贴近真实区间；剩余差额是注入路径的固有开销，改不掉。

### 探针修复

- 同一条事件被记录两次：`dispatchTouchEvent` 和根布局的 `setOnTouchListener` 各记一次。已移除 listener。
- 顶部新增「注入画像」与「声明轴」两行，便于以后排查。

### 待确认

注入事件 118 条全部 `obs=true`，而上一轮真实手指（悬浮窗未运行）为 `obs=false`。两种成因尚未分离：悬浮窗导致，还是注入路径本身导致。需要「悬浮窗运行中 + 手指触摸」的对照样本。

### 版本

4.4 → 4.5（versionCode 110 → 111）。

## 4.4-android16 — 2026-12-01

用事件探针做了真机对照（Redmi M098FE，174 条真实手指事件），修正 4.0 的采集延迟模型——原来调大了，方向是错的。

### 实测数据

手指事件的 `SystemClock.uptimeMillis() - eventTime` 分布：

```
1ms:12  2ms:25  3ms:11  4ms:5  5ms:44  6ms:68  7ms:2  8ms:1  9ms:4  10ms:2
```

中位数 5–6ms、上限 10ms。真实链路（IC 采样 → 内核 → InputReader → 应用）本来就很短。4.0 把注入侧人为延迟设成中位数 13ms，再叠加投递开销后落到 15–18ms，**比真实最大值还高**，等于把「延迟恒为 0」换成了「延迟是唯一超标的项」。

### 修正

- `TouchClock` 默认延迟从 `中位数 13ms / σ0.30 / 4–45ms` 改为 `中位数 2ms / σ0.55 / 0–7ms`：只模拟「采样到上报」这一段，投递开销交给系统自己加。
- 手势内延迟游走幅度同步收窄到 ±0.35ms，避免相邻事件时间戳抖动过大。

### 同时确认的三条

- **遮挡标记不中**：174 条事件全部 `obs=false part=false`，即使悬浮窗存在。原因是窗口带 `NOT_TOUCHABLE`，Android 计算遮挡时跳过不可触摸的窗口。**全屏悬浮窗不会给游戏打 `FLAG_WINDOW_IS_OBSCURED`**，这一项可以从风险清单里划掉。
- **触点几何 4.3 修正正确**：174 条全部 `p=1.00 size=0.00 major=0.0`，与 `TouchPanelProfile` 推断一致。
- **历史采样点数对得上**：`hist=0:7, 1:131, 2:35, 3:1`；0 的 7 条都是 DOWN/UP（本就不带历史点），MOVE 普遍 1–2 个。

### 测试与版本

- `TouchRealismTest` 的延迟用例改为约束实测范围（0–7ms、非恒定、多数非零），并修正原用例把 DOWN 的调用间隔算进延迟的问题。单测总数 186。
- 版本号 4.3 → 4.4（versionCode 109 → 110）。

## 4.3-android16 — 2026-12-01

真机实测驱动的修正。在 Redmi M098FE（`fts_ts` 面板）上抓了真实触摸数据流，发现 4.0 的「触点几何漂移」在这类面板上是**反向优化**。

### 实测依据

`getevent` 抓到的真实触摸序列：

```
BTN_TOUCH=1, BTN_TOOL_FINGER=1
ABS_MT_TRACKING_ID=0x9d10
ABS_MT_POSITION_X=0x695a, ABS_MT_POSITION_Y=0x19c76
SYN_REPORT
（MOVE 阶段只有 POSITION_X/Y + SYN）
ABS_MT_TRACKING_ID=-1, BTN_TOUCH=0
```

`getevent -p` 声明了 `ABS_MT_TOUCH_MAJOR(0x30)`，但**整段手势一次都没有下发**；`ABS_MT_PRESSURE(0x3a)` 根本没有声明。系统对这类事件合成的 `PointerCoords` 是：`pressure` 恒 1.0、`size` / `touchMajor` / `touchMinor` 恒 0。

4.0 往这三个字段里注入 0.55–1.0 的压力与 12–48px 的接触直径，等于在「全是常量」的字段里制造了唯一会变的异常项。

### 修正

- 新增 `domain/injection/TouchPanelProfile.kt`：按触摸源声明的 `MotionRange` 判定面板是否上报压力/尺寸，纯 Kotlin，规则可单测。
- `TouchDeviceResolver.panelProfile()`：从解析出的真实触摸屏设备读取轴声明，推导画像。
- `ContactDrift` 接受画像：未上报的轴一律输出系统合成值（压力 1.0、尺寸 0），上报的轴才做漂移。
- `EventManagerImpl` 的拟人化关闭分支改用 `panelDefault()`，不再回到「压力 1.0 + 24px 接触面积」这组真实设备上不存在的组合。
- 结果：在 `fts_ts` 这类面板上，注入事件的压力/尺寸/接触直径与真实手指完全一致（1.0 / 0 / 0）。

### 另外两条实测结论

- **鼠标节奏**：G502 经扩展坞接入，418 个 SYN 包，间距中位数 8ms、最小 5.54ms、无一条 ≤1ms。4.1 定的 4ms 最小间隔低于真实硬件下限，无需调整。
- **键盘节点**：G316 键盘为 `event8`，两个鼠标为 `event9`/`event11`，G502 复合键盘接口为 `event12`，耳机媒体键为 `event13`；6 个节点全部可被 shell 读取。

### 测试与版本

- `TouchRealismTest` 新增 3 个用例（最小画像下几何恒定、`panelDefault` 与系统合成一致、画像按声明轴推导），并修正原漂移用例改用 `FULL` 画像。单测总数 187。
- 版本号 4.2 → 4.3（versionCode 108 → 109）。

## 4.2-android16 — 2026-12-01

宏与注入节奏的协调。4.1 的抬手落指间隔（18–48ms）会波及用户显式配置的宏：点击宏全部复用同一个触点号（`macroPointerId = 1_000_000`），连点间隔配成 10ms 时会被拉到 20–50ms，等于改了用户的宏。4.2 把「脚本节奏」和「人手节奏」分成两类。

### 脚本触点走独立策略

- `InjectionPacer.waitFor()` 新增 `scripted` 参数：脚本事件只受面板物理最小间隔（4ms）约束，不叠加人手抬落间隔。
- `EventInjector.injectPointer` / `releasePointer` 新增 `scripted` 形参（默认 false），一路传到注入队列。
- 标记为脚本的触点：点击宏（`macroPointerId`）、按键序列宏（`seqPointerBase` 号段）、ESC 批量落点与双击（`extraTapPointerBase` 号段）。普通按键、摇杆、开火回中保持人手节奏。
- 依据：用户把宏配成 10ms 连点是他自己的选择，把它拉长到 30ms 属于改功能；而宏的规律性本身不是拟人化能负责的部分。脚本触点仍受 4ms 物理下限约束，避免同毫秒事件簇。

### 文档

- `InjectionPacerTest` 增加 3 个用例（脚本跳过抬落间隔、脚本仍受面板周期约束、脚本抬手不污染普通触点），单测总数 183。
- 版本号 4.1 → 4.2（versionCode 107 → 108）。

## 4.1-android16 — 2026-12-01

时序真实性版本。4.0 处理了「事件自己填的字段」，4.1 处理「事件与事件之间的距离」——后者不需要任何模型就能读出来，而且比字段更难用随机数蒙过去。

### 注入节奏整形（新文件 `domain/injection/InjectionPacer.kt`）

- 相邻注入事件至少间隔 `MIN_EVENT_GAP_MS = 4ms`，对应 250Hz 触摸面板的上报周期。此前开火溢出补发会在同一个循环里连发 6 条 MOVE，时间戳只差 0–1ms，物理上不可能出现。
- 同一触点 `UP` 之后至少等 18–48ms（对数正态，中位数 26ms）才允许再次 `DOWN`。此前回中逻辑是 `releasePointer()` 紧接着 `injectPointer()`，两条事件背靠背在同一毫秒内；真实抬手再落指最快也要 18ms 左右，短间隔同点 UP/DOWN 还可能被引擎读成双击。
- 等待发生在注入队列的串行协程里、事件内容构建完成之后，因此不阻塞键鼠回调，也不影响轨迹计算。`clear()` 与注入失败恢复都会 `pacer.reset()`。
- `TouchClock` 增加时间戳最小间隔下限（与 pacer 同一个 4ms），并修正了原先 `lastEventTime + 1` 会让人为连发事件只差 1ms 的问题。

### 轨迹节奏去固定化

- WASD 松手回中：写死的「4 步 × 20ms」改为采样——步数 4–7（中位数 5），每步 14–34ms（中位数 21ms）。这是全项目最规整的一段轨迹，每次松手完全一致。
- 开火回中补发：写死的「每 60px 一段、最多 6 段」改为 42–78px 区间采样、最多 8 段。此前同一段位移每次都拆成相同条数、相同步长。
- 拟人化空转的 `delay(200L)` 改为 180–260ms 采样，去掉固定周期。

### 多指触点几何解耦

- `EventManagerImpl` 的 `ContactDrift` 从「整个管理器共用一个实例」改为「每个触点索引一个实例」。此前多指同时按下时，所有触点的压力、接触面积、接触直径同步变化，相关性为 1；真实多指各自独立。

### 文档

- README §5 第 6 条硬性约束更新：位置/轨迹层仍是零延迟，但明确记录注入节奏整形是唯一例外及其代价（极端连发被摊开到约 24ms），并说明把 `MIN_EVENT_GAP_MS` 设为 0 可完全关闭。
- 新增 `InjectionPacerTest`（9 个用例）：约束最小间隔、抬手间隔只计一次、多触点互不干扰、reset 语义、WASD 回中采样范围。
- 版本号 4.0 → 4.1（versionCode 106 → 107）。单测总数 180。

## 4.0-android16 — 2026-12-01

「事件真实感」版本。目标是把反作弊能直接读到的几个字段从「固定值」换成「采样自真实分布的随机过程」，并把改动量化成可对照的基线。**不引入 root**，路线约束见 README §8.0。

### 注入事件身份（`domain/injection/`）

- `TouchDeviceResolver`：注入事件的 `deviceId` 不再恒为 0，改为枚举 `InputDevice.getDeviceIds()` 后选真实触摸屏（优先非 virtual 的 `SOURCE_TOUCHSCREEN`）。`InputDevice.getDevice(deviceId)` 从此返回真实设备而不是 null；解析失败时回退到 0，保持旧行为。
- `TouchClock`：`eventTime` 按对数正态反推采集延迟（中位数 13ms，4–45ms），手势内小幅游走，并保证严格递增且不超过真实当前时刻；`ACTION_DOWN` 的 `downTime == eventTime` 语义保持不变。
- 历史采样：`ACTION_MOVE` 按 4ms 上报周期补 1–3 个中间采样（`MotionEvent.addBatch`），`getHistoricalSize()` 不再恒为 0。坐标在上一帧与当前帧之间线性插值，时间戳严格落在 `(downTime, eventTime)` 内。
- `ContactDrift`：`pressure / size / touchMajor / touchMinor` 在按压期间随机游走，压力与接触面积相关，`touchMajor > touchMinor`；不再「DOWN 时采样一次、整段手势恒定」。
- 以上四项统一由 `EventManagerImpl` 的构造参数注入，默认值即生产行为；随机源可替换，便于测试。

### 行为层（`EventHandler`）

- 按键落点从「每次都重新二维高斯采样」改为 `LandingAnchor` 锚点模型：每个按钮一个稳定手感锚点，首次按压时在按钮内 55% 半径处圆盘采样，之后每次按压最多游走 2% 安全半径，叠加 Rayleigh 抖动。重复按同一按钮的落点方差显著下降，长时间使用才会换位置——这是真人的分布形状，旧实现的高方差反而是机器特征。
- 锚点按按钮身份（类型 + 位置 + 落点）索引，不同按钮互不干扰。
- `TapPulse` / `ClickMacroRunner` 的按住时长改为对数正态采样（中位数 62ms / 55ms，范围 50–125ms / 45–95ms），直方图从平坦变成中位数密集 + 长尾。

### 窗口与清单特征

- 悬浮窗 `WindowManager.LayoutParams.title` 由默认的包名/类名改为中性描述（新资源 `overlay_window_title`），避免在 `dumpsys window` 与无障碍窗口列表里直接暴露产品身份。
- 前台服务 `specialUse` 的 subtype 文案从英文技术描述改为中文中性描述；通知渠道描述去掉产品名。

### 自测工具

- 新增 debug-only `EventProbeActivity`（`app/src/debug/`）：全屏采集并逐条打印 `source / deviceId / 设备名 / toolType / 历史采样数 / eventTime 延迟 / downTime 差值 / 压力 / 接触尺寸 / 遮挡标记`，提供「导出汇总」。手指事件与注入事件可并排对照，作为每次改动的前后基线。release 包不含该 Activity。

### 文档与测试

- README §8 重写：新增「本产品不考虑 root」的路线约束与四条工程理由、「root 为什么能做得更好」的技术边界说明、字段级改造前后对照表。
- 新增 `docs/DETECTION_SURFACE.md`：检测面清单、每项对应的代码位置、验证方法与当前状态。
- 新增 `TouchRealismTest`（13 个用例）：约束时间戳单调性与延迟分布、触点几何漂移、落点方差、间隔分布形状、设备选择规则。
- 版本号 3.9 → 4.0（versionCode 105 → 106）。

## 1.48-android16 — 2026-10-28

### UI

- Added home-screen Device Info card: physical resolution, logical dp size, density, diagonal, orientation, device model and Android version; expandable, one-tap copy.
- The card shows the overlay viewport next to the active profile's layout baseline and flags a mismatch — a mismatch rescales every saved position on load, which is the usual explanation for buttons that "moved by themselves" after rotating or switching devices.

### Overlay controls

- The overlay top status prompt (preset · mode · last input) is now toggleable and persisted globally (`status_bar_visible` in DataStore). Toggle available in Settings, in the edit toolbar and from the notification bar; unlike `keysVisible`, "off" survives a service restart.

### Runtime

- WASD joystick entries are rebuilt once Compose measures the layout (`EventHandler.refreshWasdGeometry()`). `updateKeyMapping()` runs before the first layout pass, so after a rotation or viewport change the joystick origin and sprint offsets were stale; walking survived, sprint did not (its injection point must land outside the actual on-screen centre to cross the game's sprint threshold). Only WASD entries are rewritten; plain keys and the aim contact are untouched.
- Tests: added `StatusBarSettingTest`, `DeviceInfoTest`; extended `LayoutProjectionTest`.

### Release

- Fixed GitHub Actions: removed `android-actions/setup-android@v3`, whose interactive `sdkmanager --licenses` handshake exits 1 on current runners (every push since 1.45 had failed in ~30s). Licenses are now accepted by writing hash files into `$ANDROID_HOME/licenses/`; `actions/setup-java` bumped v4 → v5.
- First tag-based release: `v1.48-android16`.

### 1.46 (backfilled)

- Fixed landscape clipping of left-side buttons by unifying the overlay window coordinate system (commit `a66d2ec`).

## 1.42-enhanced — development snapshot

### Preset system

- Added human-readable Mapping Preset Schema v1.
- Added preset catalog/index.
- Added normalized and pixel coordinate modes.
- Added symbolic Android key-code resolution.
- Added 22 bundled keyboard presets.
- Added universal / FPS / MOBA / MMORPG / Action / Racing categories.
- Added in-app preset selection for installed games.

### Compatibility

- Replaced fixed keyboard-state arrays with maps/sets.
- Added mapping conflict detection.
- Added tolerant DataStore JSON parsing.
- Improved MotionEvent event timestamps.
- Increased active pointer capacity from 10 to 16.
- Improved direction-aware gesture interpolation.

### Scope

This release intentionally focuses on keyboard presets, mapping persistence, and compatibility. It does not claim support for mapping features that the current Runtime does not actually implement.
