# KeySync Enhanced Changelog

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
