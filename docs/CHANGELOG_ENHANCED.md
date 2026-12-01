# KeySync Enhanced Changelog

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
