
## 1. 项目是什么

- 路径：`D:\2document\00_github\key-sync-enhanced`
- 安卓端「键盘鼠标 → 触屏」映射工具：把物理键鼠输入翻译成游戏内的触摸事件并注入。
- 注入依赖 **Shizuku**（免 root 的 ADB 级权限），所以设备上必须先激活 Shizuku 并授权，另需「悬浮窗」权限。
- **本产品不要求 root**：不需要 Magisk / KernelSU、不解锁 BL。注入走 Shizuku 的 ADB 级权限。
  实验中的内核级注入（`/dev/uinput`）同样只用 shell 身份，见 §8.0 与 §8.1.3。
- 这是 **KeySync 的增强分支**（enhanced fork），在原始运行时之上加了一层「预设层」，并持续做了可用性改造。

构建配置（`app/build.gradle.kts`）：

| 项 | 值 |
|---|---|
| namespace | `com.devoid.keysync`（只决定 R 类与源码路径，不参与系统身份识别） |
| applicationId | `com.mori.screenhelper` |
| compileSdk / targetSdk | 36 |
| minSdk | 29 |
| versionCode / versionName | 135 / `5.5.0-android16` |
| debug 变体 | applicationId 后缀 `.fpsdebug`，versionName 后缀 `-debug` |
| Kotlin / Java | 17 |

### 1.0 为什么包名是 `com.mori.screenhelper`

本应用需要「悬浮窗 + 读取已安装应用 + 注入触摸」的权限组合，本身容易被安全软件标记。
原来的包名 `com.devoid.keysync` 与桌面名「键位同步」和 GitHub 上的公开项目同名，只要游戏方
把这个名字列进黑名单，`getInstalledPackages()` 一比对就命中。

因此 5.2 起改用中性标识：

| | 值 |
|---|---|
| 包名 | `com.mori.screenhelper` |
| 桌面名 | 屏幕助手 |
| 通知 Action | `com.mori.screenhelper.action.*` |

三点说明：

- **只改一次，不会每次发版都换。** 改包名等于换一个应用：无法覆盖安装，必须先卸载，
  而卸载会清空所有配置（预设 / 按键布局 / 宏）。每次换名意味着每次都要重装，
  这比被检测更糟。
- **`namespace` 没动**。它只影响生成的 R 类和源码目录，不参与系统层的应用身份识别。
- **升级路径**：先导出映射备份 → 卸载旧包 → 安装新版 → 导入备份。
- 包名只是**一层**。反作弊也常查「是否申请了 `QUERY_ALL_PACKAGES` + 悬浮窗」这种权限组合，
  那是功能依赖，改包名解决不了。


依赖要点：Jetpack Compose（含 `constraintlayout-compose`）、Hilt 2.55（KSP）、kotlinx-serialization、DataStore Preferences、Navigation Compose、Shizuku API。

### 1.1 设置页结构

设置页只保留 3 个顶部页签：**预设 / 模式 / 维护**，可点标签或左右滑动切换，每页各自滚动。

| 页签 | 内容 |
|---|---|
| 预设 | 预设列表（切换 / 重命名 / 复制 / 导出 / 删除）、新建、导入 / 导出全部 |
| 模式 | 全局玩法槽：简易 + 方案1，可用「+」继续新增方案 + 高级功能行（仅方案显示）+ ESC/Tab 回瞄准 / M 键地图光标 / 防甩动保护（均带开关）+ 显示与操作 |
| 维护 | 删除键位数据、关闭悬浮窗、恢复默认设置、关于；低频与危险操作集中在这里 |

「模式」页的功能行右侧是**齿轮 + 开关**：高级功能行是模式门控开关，ESC/Tab、M 键、防甩动保护是各自的便捷开关。方案名可改，可用「+」新增方案（最多 8 个）；当前方案用主色边框标出。点齿轮进入详情页配置细节；模式只做运行时门控，不覆盖功能自身的开关，切回其他方案不会丢配置。切到简易模式时高级功能行会整体隐藏，只保留基础设置。

| 齿轮入口 | 详情页内容 |
|---|---|
| 宏 | 快速切枪宏（触发键 / 序列 / 每步按住默认 10ms）、快速合盾、扇贝盾、扇贝盾冲刺、点击宏、快速近战（默认 80ms，收在宏页底部） |
| 按键辅助 | R ↔ 右键换位（1/2 / X）、按 3 切近战与随机连点延迟、Shift 取消静步 |
| F 交互唤出光标 | 开关、左键触发间隔（默认 1000ms，100–3000ms 可调） |
| F 光标滚轮操控 | 开关、每格滑动距离、方向反转、上/下滑触发键（默认鼠标滚轮上/下） |
| Alt+D 拖拽丢弃 | 开关、拖拽速度进度条（1–100，默认 ×25） |
| 鼠标双范围 | 高级层一条手绘不规则轮廓控制视角触点活动范围（越界会贴边，不再跑左半屏），一个小方形控制每次回中的随机落点；两者位置相对 ` 按钮，移动 ` 时整体跟随，也可在 ` 的齿轮设置里用滑杆调偏移与大小 |
| 拟人化 | WASD（默认开）/ 其他按键开关、偏移强度、WASD 晃动、换向过渡（时长可调）、WASD 随机间隔区间（默认 200–300ms）、落点半径随机延伸 + ≤ ±2.5° 方向偏移 |
| ESC / Tab 关闭背包回瞄准 | 行内开关；详情页可调回瞄准延迟（默认 110ms，50–1000ms） |
| M 键开关地图并切光标 | 行内开关；第一次按 M 开图并立即切出鼠标，第二次按 M 点 ESC 映射位置并收回鼠标 |
| 防止大幅甩动导致视角问题 | 行内总开关；详情页可调单帧断点阈值、输入锁存、屏幕尺寸缓存，总开关关闭后三项都不生效 |
| 显示与操作 | 悬浮窗透明度、顶部状态提示条、光标渲染刷新率（默认 60Hz，可调 15–144Hz）、按钮默认大小、指针灵敏度 |

齿轮详情页复用原来的分区卡片，顶部页签仍在；左上角返回或系统返回都会回到「模式」，不会直接退出设置。分区标题旁标有「预设级 / 全局」，预设级分区统一提示“改动需点右上角保存”，全局分区为“立即生效并保存”。点「保存」后停留在当前页，不会退回上一级。

「按键辅助」等业务设置先暂存，点右上角「保存」才写回当前预设；返回或切换预设时选「放弃修改」不会留下半套设置。切换预设、新建预设时若有未保存修改，会先询问「保存并继续 / 放弃修改 / 取消」。

鼠标相关开关属于设备级全局设置（不同鼠标各自调一次即可），改动立即生效并保存，不随预设切换。

### 1.2 与上游 KeySync 的主要区别

上游 KeySync 解决的是「键鼠事件 → 触屏注入」的运行时；本仓库是它的增强分支，重点补预设层、辅助功能和输入兼容性修复。注入方式与 Shizuku 依赖相同。

| 能力 | 上游 KeySync | 本仓库 Enhanced |
|---|---|---|
| 多预设 | 单一布局 | 多套布局 / 绑定 / 宏，可切换、重命名、复制、删除 |
| 预设导入导出 | 无 | 单预设 / 全部导出；导入生成独立副本，重复 id 自动重映射 |
| 内置布局 | 无 | 22 个 JSON 预设（通用 / FPS / MOBA / MMORPG / 动作 / 竞速），加载前校验并诊断键位冲突 |
| 按键辅助 | 无 | R ↔ 右键（1/2）、按 3 切近战（20–30ms 随机延迟）、Shift 取消静步、连按落点 |
| 点击宏 | 无 | 顺序点位点击，每宏独立开关，标准间隔 / 自定义间隔，间隔随机波动（默认开，5–10ms）；调度在独立 HandlerThread，不占用主线程 |
| 拟人化 | 无 | WASD / 其他按键抖动、强度、随机间隔；WASD 换向与推杆走贝塞尔弯道，落点半径随机外扩 + 小角度偏移 |
| 设置页 | 平铺开关 | 3 个顶部页签（预设 / 模式 / 维护）；模式页每个功能行带齿轮进入详情配置，基础设置也收在齿轮里；业务设置全量暂存，保存时一次写回；切换预设前确认未保存修改 |
| 玩法模式 | 无 | 简易 + 方案1（可「+」新增）；简易只保留基础映射，方案按勾选启用宏/辅助/快速近战/F 光标/滚轮/丢弃/拟人化；只做运行时门控，不覆盖单项开关 |
| 层级预览 | 无 | 已移除，避免运行时出现额外悬浮指示 |
| 光标落点 | 准心按钮位置 | 独立可拖动锚点，默认屏幕中心；左键 / 滚轮 / M / `` 唤出光标统一落在该点，拖回中心恢复默认 |
| 编辑交互 | 双击按钮打开设置框 | 双击按钮打开设置，单击调整大小，删除收进设置框；同一按键不可重复绑定到两个按钮 |
| 鼠标稳定性 | 相对位移 + 灵敏度 | 绝对坐标回退、单帧断点过滤（默认 240px，可调）、输入模式锁存、屏幕尺寸缓存、手绘轮廓活动区（跟随 ` 按钮）+ 小方形随机回中；越界溢出缓存后分片补发，快速甩枪不会少转一截 |
| 应用内更新 | 无 | GitHub Release 检查 → 下载 → 系统安装器 |
| 输入兼容性 | 原始实现 | 多指断指、触点几何补全、注入顺序、键码越界、WASD 掩码冲突等修复 |

---

## 2. 构建与验证

```powershell
.\gradlew.bat :app:compileDebugKotlin --console=plain -q
.\gradlew.bat :app:assembleDebug --console=plain -q
```

产物：`app/build/outputs/apk/debug/app-debug.apk`（约 31 MB）

环境依赖：`local.properties` 中 `sdk.dir=C\:\\Users\\xyblu\\AppData\\Local\\Android\\Sdk`

关于验证的现实情况：

- `app/src/test` 有 27 个 JVM 测试类（146 个用例），覆盖 `domain/` 下的纯状态机与 `model/` 的序列化；`app/src/androidTest` 有普通按钮与宏编号点的拖动回归测试（另保留模板测试）。
- 跑测试：`.\gradlew.bat :app:testDebugUnitTest --console=plain`。
- **`compileDebugKotlin` 不编译测试源集。** 只跑编译的话，测试代码引用了已删除的 API 也发现不了——本项目就发生过一次：两个测试文件引用了 `60d95b6` 删掉的 `ProfileSwitchHotkey` / `activationKeyCode` / `profileActivationRoutes`，导致整个测试源集编译失败，54 个用例**全部静默不执行**，而 `assembleDebug` 依旧通过。改完代码请跑 `testDebugUnitTest`，不要只跑 `compileDebugKotlin`。
- `service`、`domain/EventHandler`、`domain/EventManagerImpl` 与整条注入链路仍需真机验证；纯宏执行器、鼠标去重与滚轮归一化由 JVM 测试覆盖，拖动由 androidTest 覆盖。
- 注意 **Kotlin 未使用的 import 只是 warning，不会报错**，所以删函数后残留 import 不会被编译器抓出来。

---

## 3. 运行时架构

分三层：

1. **UI 层（Compose）** —— `MainScreen`（游戏列表 / 启动入口）、`SettingsScreen`（设置）、`AboutScreen`；悬浮层在 `ui/overlay/*`。
2. **状态层** —— `FloatingWindowStateManager`（Hilt 单例）持有全部 StateFlow：Profile、按键项、编辑态、按键显隐、拟人化、透明度等，并负责持久化与**旧数据迁移**。
3. **注入层** —— `EventHandler`（核心状态机）→ `EventManagerImpl` / `EventInjectorImpl` → 经 Shizuku 注入触摸事件。
4. **真实感层** —— `domain/injection/`：`TouchClock`（时间戳反推采集延迟）、`ContactDrift`（触点几何漂移）、`LandingAnchor`（落点锚定）、`IntervalSampler`（间隔分布）、`TouchDeviceResolver`（真实触摸屏 deviceId）。纯 Kotlin、无 Android 依赖之外的副作用，全部有单测约束分布形状。

关键文件职责：

| 文件 | 职责 |
|---|---|
| `service/FloatingBubbleService.kt` | 前台服务 + 悬浮窗（WindowManager overlay）+ **通知栏控制面** |
| `service/FloatingWindowStateManager.kt` | 全局状态中心（946 行）：Profile / 按键 / 编辑态 / 拟人化 / 迁移 / 持久化 |
| `domain/EventHandler.kt` | 键鼠事件 → 触摸事件的核心状态机（856 行）：WASD 摇杆、开火、倍镜、滚轮、拟人化 |
| `domain/EventManagerImpl.kt` | 触点集合 → `MotionEvent`：downTime 语义、历史采样、deviceId、触点几何、action 兜底 |
| `domain/injection/TouchRealism.kt` | `TouchClock` / `ContactDrift` / `LandingAnchor` / `IntervalSampler`，见 §8.1 |
| `domain/injection/TouchDeviceResolver.kt` | 真实触摸屏 deviceId 解析（纯函数选择规则，可单测） |
| `domain/MouseButtonTracker.kt` | 鼠标按钮位去重：把 `MotionEvent` 按钮与鼠标来源的 Back/Forward 键盘事件归一成一次边沿 |
| `domain/MouseInputs.kt` | 侧键 / 滚轮四向的私有键码、鼠标键码映射、滚轮小数累计 |
| `domain/EventInjectorImpl.kt` | 注入串行队列 + 高频 MOVE 合并（鼠标 125–1000Hz） |
| `domain/PendingMoves.kt` | 单触点位移累加批次，合并时保留总位移 |
| `domain/JoystickMotion.kt` | WASD 虚拟摇杆的「重锚点」逻辑（见 6.1，改动风险最高的小文件） |
| `domain/MultiModeTouchHandlerImpl.kt` | 点击 / 按住 / 滑动等手势模式 |
| `data/mapping/MappingPresetRepository.kt` | 读取 `data/mapping/*.json` 预设 |
| `data/local/DataStoreManager.kt` | DataStore 读写（单一配置仓） |
| `ui/overlay/FloatingWindow.kt` | `ItemsContainer`（按键渲染）、`EditToolbar`（编辑态操作条）、`MenuItems`（加号菜单） |
| `ui/overlay/ContainerItems.kt` | 单个可拖拽按键的渲染与手势 |

### 3.1 鼠标输入

鼠标链路与键盘分开，入口是 `FloatingWindowStateManager.onMouseEvent()`：

1. `FloatingBubbleService` 对 ComposeView 请求 **pointer capture**，用 `setOnCapturedPointerListener` + `setOnGenericMotionListener` 收事件。
2. **相对鼠标**（`SOURCE_MOUSE_RELATIVE`）直接把 `event.x / event.y` 当作增量；非相对源先取 `AXIS_RELATIVE_X/Y`，再回退到相邻 `rawX/rawY` 的差值。绝对坐标只用来算差值，不能直接当位移。
3. `EventHandler.handlePointerMove()` 分流：轮盘激活时转轮盘；射击模式乘 `pointerSensitivity` 转视角；光标模式 1:1 移动光标，**不拖动任何触点、也不注入点击**。
4. 注入走 `EventInjectorImpl` → `ShizukuSystemServerAPi`（见第 1 节）。

支持范围：

| 输入 | 私有键码 | 说明 |
|---|---|---|
| 左 / 右 / 中键 | LMB / RMB / MMB | `BUTTON_PRIMARY / SECONDARY / TERTIARY` |
| 侧键 1 / 侧键 2 | `-10006` / `-10007` | 后退 / 前进，可绑点击、按住和宏 |
| 滚轮上 / 下 / 左 / 右 | `-10008` ~ `-10011` | 上下取 `AXIS_VSCROLL`，左右取 `AXIS_HSCROLL` |

- 鼠标私有键码从 `-10002` 起，全部是负值，不与 Android `KeyEvent` 键码重叠；`mouseInputKeyCodes` 是唯一清单。
- **侧键去重**：同一颗侧键可能同时以 `MotionEvent.BUTTON_BACK/FORWARD` 和 `KeyEvent.KEYCODE_BACK/FORWARD` 到达。`mouseKeyAlias()` 只在 `source` 是鼠标时做别名，`MouseButtonTracker` 把两条路径归一成一次边沿，避免触发两次或误触发系统返回。
- **滚轮**：`ScrollTracker` 累计小数增量（高分辨率滚轮 / 触控板），方向反转时先归零，单次累计限制 ±16；只有满一格才产生一次点击。轮盘打开时滚轮优先控制轮盘，不再触发普通绑定。
- **1000Hz 高回报率**：注入用 `INJECT_INPUT_EVENT_MODE_ASYNC`，并用 `PendingMoves` 把同一触点两次 flush 之间的位移累加成一条 MOVE。**总位移不丢、中间采样点丢弃**，所以注入吞吐不足时是降采样而不是积压；`EventInjectorImpl` 的单线程队列保证 DOWN / MOVE / UP 不乱序。
- 宏的 45–95ms 点击与拟人化抖动循环（默认 1000ms，可调）不在这条路径上，和高回报率互不影响。
- **光标模式的按键语义**：光标模式（非射击模式）下左键/右键在**光标所在位置**注入一次原生点击（≥60ms），点击会落到该坐标上实际存在的东西——包括映射按钮。
- **按住拖动可用**：左键/右键保持按下时，触点会跟随光标一起移动，因此按住上下滑动、拖拽列表/滚动条都能正常工作；松开时才抬起触点。
- **已知且有意保留的行为**：如果光标恰好停在开火/右键按钮的屏幕位置上，切出鼠标后点击会**真实触发开火/开镜**。注入只能携带坐标与按压，游戏无法区分「UI 点击」和「开火」，因此不做区域屏蔽；想避免误触就把光标移开再点。中键/侧键不受影响，仍按各自绑定处理。
- **光标模式的可视化**：屏幕上显示的是一个 26dp 的半透明触摸指示圈（描边 + 中心点），不再是箭头图标，视觉上更接近「手指触点」。光标本身只做显示，点击坐标仍由 `pointerOffset` 计算。

### 3.2 鼠标按键数量的硬限制（G502 等）

Android 的 `MotionEvent` 只定义 5 个按钮位（PRIMARY / SECONDARY / TERTIARY / BACK / FORWARD），`MouseButtonTracker` 也只认这 5 位。**第 6 个及以后的鼠标键不可能通过 `buttonState` 进入本应用。**

| 按键 | 状态 |
|---|---|
| 左 / 右 / 中键、两个拇指侧键 | 原生支持 |
| 滚轮上下、左右倾斜 | 支持；横向需要硬件与 ROM 都实际上报 `AXIS_HSCROLL` |
| G502 的 DPI 加/减、狙击键、配置文件键、G Shift | **不支持**。多为固件级功能（狙击键只改传感器 DPI）或厂商私有 HID usage，Android `InputReader` 不产生事件，任何应用都拦不到 |
| 被板载配置映射成键盘键的额外键 | **可支持**。以普通 `KeyEvent` 到达，按一下即可绑定 |

**推荐做法（G502 等）**：在 PC 上用 Logitech G HUB 把额外键写入鼠标**板载内存**，映射成 `F13–F24` 这类手机上基本不用的键盘键；再把鼠标接到手机，在绑定窗口按一下就能当普通按键用，也能当宏触发键。G HUB 的映射不会在手机上生效，必须先写入板载内存。蓝牙连接的上报能力通常弱于 USB 接收器，测试时优先用接收器。

**排查方法**：

```powershell
adb shell getevent -l
```

逐个按鼠标键，观察落到哪个 `/dev/input/eventX`：

```
BTN_LEFT / BTN_RIGHT / BTN_MIDDLE  → 左 / 右 / 中键
BTN_SIDE / BTN_EXTRA               → 侧键 1 / 侧键 2
REL_WHEEL / REL_HWHEEL             → 滚轮上/下、左/右
KEY_F13 ... KEY_F24                → 额外键被当成键盘键（可绑定）
完全没有输出                        → 固件级功能，无解
```

真机验收流程见 §16。

### 3.3 应用内更新（自动检查 + 一键安装）

更新源就是本仓库：`github.com/xyblue135/key-sync-enhanced`。

- **启动时自动检查一次**：`MainActivity` 的 `LaunchedEffect(Unit)` 调用 `viewModel.checkForUpdates()`；只有发现新版本才弹窗，已是最新或网络失败都静默，不打扰。
- **弹窗内容**：新版本号 + Release 说明（截断 700 字），按钮「下载并安装」/「稍后」。「稍后」只隐藏本次弹窗，不会自动再弹。
- **手动检查**：关于页「检查更新」按钮，状态机为 `Idle → Checking → Available / UpToDate / Failed`，下载中为 `Downloading(progress)`。
- `data/external/GitHubReleaseClient.kt` 读取 `releases/latest`，解析 `tag_name`、`html_url`、`body` 与第一个 `.apk` 资源的 `browser_download_url`；只有标签没有 Release 时回退到 `tags` 第一项（此时没有 APK 直链，按钮退回「前往下载」）。
- `util/VersionComparator.kt` 只比较版本号核心（开头的点分数字），`v1.70-android16` 与 `1.70` 视为同一版本。**版本号必须保持数值递增**：`1.7` 会被判定为低于 `1.63`，所以「1.7」要写成 `1.70`。
- **下载与安装**：`data/remote/ApkInstaller.kt` 用系统 `DownloadManager` 下载（自动跟随后 302 跳转，通知栏有进度），保存到 `externalFilesDir/Download/updates/`；完成后通过 `FileProvider`（authority `${applicationId}.updates`，路径见 `res/xml/file_paths.xml`）拉起系统安装器。
- **安装权限**：需要 `REQUEST_INSTALL_PACKAGES`；未授权时跳转本应用的「安装未知来源应用」页面，并提示用户允许后重试。
- 需要 `INTERNET` 权限（查询与下载）；除启动检查与手动点击外，没有后台轮询。

### 3.4 预设导入导出

预设（键鼠布局 + 键位绑定 + 宏）支持两种方式带走：

| 方式 | 入口 | 说明 |
|---|---|---|
| 文件 | 预设卡片「导出到文件」/ 单预设导出对话框「保存为文件」/ 「从文件导入」/ 对话框「从文件选择」 | 走系统文件选择器（SAF），无需存储权限；跨设备拷贝 `.json` 即可 |
| 剪贴板 | 「复制全部预设」/ 导出对话框「复制」/ 导入对话框「粘贴」 | 适合快速分享单套预设 |

- 文件格式与剪贴板完全一致：单预设为 `Profile` JSON，全部预设为 `ProfileBundle { version: 1, profiles: [...] }`。
- 两种入口共用同一套校验：版本号、宏点位、重复触发键、预设 ID 去重、同名自动加「副本 N」。
- 导入一律作为**独立副本**加入，不覆盖现有预设；快捷键冲突时保留切入键但停用。
- 按键位置按「悬浮窗可用区域」的比例保存，不是按手机分辨率；换设备或可用区域比例不同时可能错位。导入前会弹出提示，导入后请进编辑态核对位置。
- 入口：设置页「预设」分组里的「导入 / 从文件导入 / 复制全部预设 / 导出到文件」。

### 3.5 拟人化（模拟人手）

目标是让注入触点在线迹、时序、触点参数上不再呈现机械规律，**默认保持零延迟**：只改位置与触点数值，不增加等待。唯一例外是 WASD 换向过渡（见下表），默认 60ms、可关闭，松手仍然立即 UP。

| 维度 | 行为 |
|---|---|
| 落点分布（普通按键） | **落点范围 = 按钮遮罩本身**（`EventHandler.jitterOffset()` → `LandingAnchor`，5.5.3 起）：半径 = 按钮半边长 × 0.92（留 8% 内边距不按空），在方形遮罩内**均匀**取点。旧实现半径 = `边长 × 0.18 × 强度`——按钮 120px、强度 50 时只有 10.8px，回放里永远是中心 18% 见方的一小块，这就是「调多大都还是子区域」的根因。强度滑杆不再缩小覆盖范围 |
| 落点分布（WASD） | 每次换向采样一次偏置：角度 ≤ ±1.2°、半径 ≥ 99.2%（`biasedDirection()`）；按住期间按「WASD 方向晃动」参数做 ≤ ±1.5° 的缓慢摆头（`jitterTarget()`）。**满值也不会压到慢走/死区** |
| 落点随机（WASD） | 每次换向 / 重新按下另采一次：半径只向外延伸（普通 0–5%、疾跑 0–3.5%），方向偏移 ≤ ±1.8°（疾跑 ±2.5°）；普通移动与疾跑都生效，用来消除「每次落在同一像素」的机械感 |
| 疾跑切换 | 默认不 release：按下 / 松开 Shift 时，从当前落点沿同一方向在 60ms 内拉到（或拉回）疾跑半径，和换向过渡共用开关与时长。关闭过渡后恢复「release + 在新落点重新 DOWN」的瞬移方式（个别浮动摇杆游戏只能这样触发疾跑） |
| 推力范围 | 每次换向或重新按下重采样一次：普通移动在基准的 1.00–1.08 倍之间（幅度随「WASD 晃动」缩放，只向上浮动，不会掉进慢走/死区）；疾跑在 `sprintScale`（默认 1.5）之上再上浮 0–12%，即 1.50–1.68 倍。同一段按住期间倍率不变 |
| 斜跑疾跑 | 斜跑不再叠加前向+横向距离（否则 W+D 会到 2.1 倍、超出摇杆边缘），而是和正方向落在同一圈上；斜跑的前向分量约为半径的 0.707 倍 |
| WASD 反向切换（5.5.9） | A↔D / W↔S 这类 180° 切换**随机选三种走法**：**LIFT** 抬指重按（30%，松开触点 18–40ms 后在新方向的随出发点按下，轨迹断开）、**CROSS** 穿心浅弧（25%，深度 3%–22% 弦长随机）、**NEAR_LINE** 几乎直线（45%，深度 1%–5% 弦长）。**已移除「贴外圈绕行」**：从 A 沿半径 R 绕半圈到 D 在轨迹上就是半个大圆，反复几次叠成完整圆环——真人不会以恒定半径绕半圈 |
| WASD 换向过渡 | 统一用二次贝塞尔曲线，首尾点精确落在目标落点；弯道方向、内切幅度与时长每次随机，默认 60ms（可调 40–200ms），补 6–18 个中间点。关闭后换向回到 8 向瞬移 |
| WASD 持键 | 开关打开时在「WASD 随机间隔」区间内均匀采样（默认 200–300ms），关闭时回落到通用间隔 ±20% 随机；只发 MOVE（`JoystickMotion.jitter()`），**绝不 reanchor**（见 6.1）。幅度随按下时长**指数衰减**（τ=1.2s，4.2s 归零），换向/重新按下时重置，见 §8.1.4 |
| WASD 松手 | **只有疾跑（含 Shift）松手才回中**：沿贝塞尔把触点收回中心再 UP，收回落点在「回中与出发点范围」圆内**面积均匀**取点。普通移动（单键、WA/WD 这类复合）直接放开触摸，不画那 80ms 的收回弧线。回中后可选**再补按一次 S**（`WASDGroup.releaseTap`，默认开，60–140ms 后从回中落点按下、推向 S、停 60–140ms 再抬起）——游戏读到的是「后退一步」，用于取消残留的奔跑状态。5.5.17 起「先松 Shift 再松方向」也会走同一套收尾（1200ms 记忆窗口） |
| WASD 起按 | 按下时的**出发点**也在同一个圆内均匀取点（限制在目标方向的半平面内，避免第一段位移方向相反）。旧实现固定落在目标方向 55%–75% 半径处，回放里是一束从中心放射的直线 |
| WASD 齿轮配置（5.5.9） | 点 WASD 组的设置齿轮可配：**方向随机偏移**（0–20°，默认 4°）、**起按点反向偏移**（0–100% 摇杆半径，默认 30%，按 A 时起点偏 D 侧）、**摇杆范围倍数**（0.3–2.0）、**回中与出发点范围**（0–150% 摇杆半径）、Shift 疾跑距离。存在 `DraggableItem.WASDGroup.angleJitterDeg / startBiasPercent / rangeScale / centerJitterPercent`，随预设保存 |
| 注入节奏（5.5.14） | `InjectionPacer` 的 4ms 最小间隔改成**按触点独立**（全局只剩 1ms 防同时间戳）。旧实现是全局单值，等于所有触点共享 250 事件/秒的配额——WASD 按住按面板频率发 MOVE 时会把鼠标的事件往后推，表现为「鼠标非常不跟手」。真实面板是每帧打包所有触点，不同触点同毫秒出现是正常的 |
| 出屏保护（5.5.14） | 所有注入点统一走 `clampToScreen()`：按键落点、脚本落点、WASD 起按点 / 落点 / 回中点。落点范围放大到整个按钮之后，贴边的按钮加抖动会跑到屏幕外——触点在屏幕边界之外是人手不可能做出的事 |
| 光标模式屏蔽 WASD（5.5.14） | 按 `` ` `` 唤出鼠标时不响应 WASD 与 Shift（默认开，设置页可关），并在切到光标模式时主动松开摇杆。避免点界面时误触摇杆 |
| 输入采样率（5.5.12） | `domain/injection/InputCadence.kt`：注入上报间隔默认**跟随当前显示刷新率**（本机 120Hz → 8ms），可在设置页「自动跟随屏幕刷新率」关掉后手动指定 60–240Hz。WASD 按住、静止段噪声、换向过渡步进三者共用同一个间隔。注册了 `DisplayManager.DisplayListener`，切换 display mode（游戏请求高刷）后自动重算 |
| WASD 长期按住（5.5.11） | 乱线收敛后进入「静止 0.4–1.6s → **一次连续微调**（3–7 帧、每帧 20–40ms，沿法线的 sin 包络小摆动 1–3.5px，同时半径 ×0.95–1.05）→ 静止」循环。**静止段也按面板频率上报**（±0.4px 噪声）——真机面板手指不动时照样报点，「一个点都不发」会让轨迹出现空白 |
| WASD 端点圆化（5.5.11） | 所有非 arc 路径都升成三次贝塞尔并对端点加横向 2–5px 偏移（≈10° 切向偏转）。旧实现二次贝塞尔在两端切线与弦重合，和下一条路径接起来就是尖点 |
| WASD 起按偏置扰动（5.5.10） | 反向偏置方向在 ±25° 内随机，避免 A/D 起点全落在同一条水平线上、把中心压成横向亮带 |
| 按钮尺寸范围 | 5.5.3 起 10–550dp（旧值 28–110dp）。落点范围按实际尺寸计算，小按钮也能用 |
| 普通按键持键 | HOLD / MIXED 同样按该间隔微抖，只对单点落位（`position == end`）生效；滑动类按键跳过，避免把触点拽回锚点 |
| TAP 点击 | 按住时长**对数正态**采样（中位数 62ms、σ=0.22、范围 50–125ms，`IntervalSampler.tapHoldMs()`）；中点补一帧 0.3–1.2px 位移 |
| 宏 / 切近战序列 | 每次点击的按住时长与间隔都采样；按住时长对数正态（中位数 55ms、范围 45–95ms）；切近战的间隔由预设的「连点间隔」决定（5–1000ms，默认 10ms），±10% 抖动 |
| 触点参数 | 按压期间**持续随机游走**（`ContactDrift`）：压力 `0.55–1.00` 且与 `size` 相关（`size = 0.62 + 压力×0.36 ± 0.015`），`touchMajor` 在 12–48px 内漂移、`touchMinor = major × 0.86–0.96`。旧实现只在 DOWN 采样一次、整段手势恒定 |
| 关闭行为 | 两路拟人化都关闭时恢复固定压力/面积；强度最低 1（几乎零偏移），不启动位置循环 |

拟人化是全局设置，对所有预设统一生效。4.0 起它不只改轨迹与触点参数：事件的 `deviceId`（真实触摸屏）、`eventTime`（反推采集延迟）、历史采样点数也一并真实化，见 §8.1 与 §14。

### 3.6 快捷换位（1/2 / X）与横竖屏投影

**快捷换位**是预设级开关（`Profile.quickSwapEnabled`，默认开启），键位固定，不需要任何手动配置：

| 按键 | 行为 |
|---|---|
| `1` / `2` | 任意一个都让「绑定 R 的按钮」与「绑定鼠标右键（`KEYCODE_RMC`）的按钮」互换屏幕位置 |
| `X` | 两者回到各自的 `anchorPosition` |

- 换位**带锁存**：未换位时按 1/2 任意一个换一次；已换位时再按都**不再换位**（只当普通按键透传），避免来回跳。
- `3` / `4` 固定用于近战流程，不参与换位。
- `X` 只在已换位时生效；还原后再按 1/2 才会再次交换。
- 锁存状态存在 `Profile.quickSwapLatched` 并持久化：重启后位置仍是换位状态，不会被误判成未换位而再跳一次。
- A / B 每次按键时按**当前绑定**实时解析，所以重绑 R 或右键后依然正确。
- 只改位置、不动绑定；刷新坐标走 `EventHandler.repositionItems()`，不会释放正在按的触点。
- 开关位置：设置页 →「按键辅助」→「R ↔ 右键（1/2 换位 / X 还原）」。
- 换位键本身仍会透传给游戏。
- 换位对象写死为 R 与鼠标右键，不再提供“双键交换对”自定义入口；需要换成别的按钮请自行改代码。

**ESC / Tab 关闭界面后回瞄准**（全局开关 `tab_esc_aim_enabled`，默认开启）：

- 物理 `ESC` 或 `Tab` 按下后，延迟 `tab_esc_aim_delay_ms`（默认 110ms，50–1000ms 可调）再切入射击模式；再过 150ms 幂等重建一次准心触点，避免界面切换瞬间注入的 DOWN 被游戏丢掉。
- 已经在射击模式时完全不动作，不影响用 Tab 看比分、ESC 开暂停菜单。
- 不吞按键，ESC/Tab 照常传给游戏。
- 光标模式下按 ` 仍然可以手动回瞄准，保留双向切换，避免用鼠标点 X 关闭界面后卡在光标模式。

**M 键开关地图并切光标**（全局开关 `map_mouse_toggle_enabled`，默认开启）：
- 第一次按 `M`：照常触发 M 键映射（打开地图），同时立即退出射击模式、切出鼠标；不再执行双指放大手势。
- 再按一次 `M`：不再触发 M，改为点击 `ESC` 按钮的映射位置（关图），随后进入射击模式、收回鼠标。
- 如此交替；开图后可以直接用鼠标点地图上的标记/道具。
- 开关位置：设置页 →「模式」→「M 键开关地图并切光标」。关闭后 `M` 恢复成普通映射键。
- 需要预设里有一个 `ESC` 按钮才会执行关图点击；没有时只切换鼠标模式。

**F 键光标双击**：

- 只在**光标模式**（非射击模式）且本次运行中已出现过鼠标输入时生效，射击模式下 F 保持原有映射。
- 按 `F` 在光标当前位置快速点两下：间隔约 90ms，每段按住时长沿用点击采样（50–125ms）。
- 触发后吞掉 F 本身的映射，不会再去点 F 按钮；适合开背包/地图后直接双击拾取或打开物品。

**F 交互后左键唤出光标**（全局开关 `f_cursor_click_enabled`，默认开启）：

- 射击模式下按 `F` 后开始计时，**默认 1000ms 内第一次按鼠标左键**会先切出光标，再把这一下左键按光标模式落在光标位置（适合开箱子/拾取）；间隔可在设置里调（100–3000ms）。
- 只用时间戳判断，不注册监听、不起定时器；窗口内**只触发一次**，触发后立即失效，狂按 F 不会叠加。
- 物理 `Tab` / `ESC`（回射击模式）、切换射击模式的按键、`M` 开关地图都会立刻清空这个窗口；光标模式、编辑态、暂停映射下不生效。
- 开关位置：设置页 →「模式」→「F 交互唤出光标」齿轮。

**F 光标滚轮操控**（全局开关 `f_scroll_control_enabled`，默认开启）：
- F 后左键唤出光标时同时接管滚轮：**全屏任意位置**都直接在光标当前位置上/下滑，不再区分左右半屏，也不需要放置锚点。
- 每格滚轮在光标处注入一次短滑（5 小步，每小步默认 7ms），每格结束只松开这一格的触点，光标位置不回退，下一格仍从光标当前点开始；连续滚轮逐格串行执行，不会变成多指缩放。
- 每格滑动距离可调（`f_scroll_swipe_px`，40–400px，默认 120）；每小步延迟可调（`f_scroll_step_delay_ms`，2–40ms，默认 7）；方向反转（`f_scroll_invert`，默认关闭，关闭时滚轮向下 = 手指向下滑）。
- 上/下滑触发键可自定义（`f_scroll_up_key_code` / `f_scroll_down_key_code`），默认就是鼠标滚轮向上 / 向下。
- 按 `ESC` / `Tab`、手动切回射击模式、或 `M` 收回光标时立即解除，滚轮恢复原来的上下映射。
- 编辑态分层：**按键层**显示普通按钮（可拖动），**高级层**显示光标落点与丢弃点；非当前层半透明预览且不接收触摸，避免互相抢拖动。

**光标落点**（`Profile.cursorSpawnX/cursorSpawnY`）：

- 进入光标模式时（左键唤起、滚轮唤起、`M` 开图、`` 手动切换）光标统一出现在「光标落点」，不再跟随准心按钮。
- 默认屏幕中心；在编辑态高级层拖动「光标」圆圈即可自定义，坐标按预设保存。
- 把「光标」圆圈拖回屏幕中心附近即清除自定义坐标，恢复默认。
- 与「丢弃点」相互独立，高级层同时显示两个标记。

**玩法模式（简易 + 方案）**：

- 设置页 →「模式」：默认「简易 + 方案1」两个槽，用「+」可继续新增方案（最多 8 个），切换后立即生效并持久化（`play_modes`、`current_play_mode`）。
- **简易**固定关闭宏、按键辅助、快速近战、F 光标、滚轮操控、Alt+D 丢弃和拟人化，只保留基础按键映射与鼠标。
- **方案**可改名，并分别勾选上述功能；模式只做运行时门控，不会覆盖各功能自己的开关，来回切换不丢单项配置。
- 简易模式下只显示「显示与操作」一项，其他高级功能行全部隐藏。

**Alt+D 拖拽丢弃**（`Profile.discardX/discardY` + 全局开关 `discard_drag_enabled`）：

- 编辑态「＋」→「工具」→「丢弃点」放置一个竖条标记（宽:高约 1:5），拖动即定位；非编辑态不渲染。
- 高级功能打开「Alt+D 拖拽丢弃」后生效。必须在**光标模式**（非射击模式）、且本次运行中出现过鼠标输入时，**按住 Alt 再按 D** 才触发；单按 D 不受影响。
- 动作序列：在光标当前位置按下左键 → 12 步拖到丢弃点 → 停 70ms → 松开 → 70ms 后光标回到起点。
- 拖拽速度可调（全局设置 `discard_drag_speed`，×1–×100，默认 ×25）；只缩放移动阶段，按下与停顿时长不变，保证游戏有足够时间识别“放下”。高倍速下会自动减少插值步数，避免 `delay(1ms)` 的最小粒度把速度封顶。
- 协程取消或异常时也会强制松开触点，避免鼠标卡在按下状态；开关默认关闭。

**按 3 切近战**（`Profile.tapSequence234Enabled`，默认开启）：按一次 `3` 依次点击 `2 → 4 → 3`。

- **前提：** 游戏会按携带情况重排四个格子：**单枪时近战在 2、双枪时近战在 4、双枪+手枪时近战在 3**。在这个固定顺序里，三种布局的近战位都只出现一次（分别在 2、4、3），所以最终一定停在近战上。
- **点空位不会切走当前武器，没有副作用**——这是固定顺序能通用的前提：单枪时点 4/3、双枪时点 3 都不会影响结果。
- **真正的问题是近战位被点第二次**：刀已经在手上时再点同一格，游戏会收回刀、切回主武器 1。所以一轮里近战位只出现一次，绝不补第二轮。
- **游戏内需要关闭「快速切枪」**：它会在切换后自动切回主武器，破坏最后落在近战上的结果。
- 间隔按预设可调（`tapSequence234GapMinMs` / `tapSequence234GapMaxMs`，默认 20–30ms）：每段延迟在区间内随机；太小可能被游戏合并或切枪冷却吞掉。按住时长自动取间隔的一半（限制 5–80ms）。
- 没有开大/对调的额外延迟或补点：按一次 3 就只执行这一轮。
- 三个按钮缺一就不接管，`3` 保持原行为；重复按 3 不会叠加。
- 开关位置：设置页 →「按键辅助」→「按 3 切近战（2 → 4 → 3）」。

**按键序列宏**：设置页 →「按键辅助」里有四组宏，都默认开启、预设级、需要按住 Alt。

| 宏 | 触发 | 默认内容 |
|---|---|---|
| 快速切枪 | `Alt+9` | G502 快速切枪序列（按下/放开 1、多段 50/100/10ms、X 按下 1ms 再放开） |
| 快速合盾 | `Alt+8` | 按住 V 点 X 松开 V → 按住 G 点 X 松开 G，事件间隔 10ms |
| 扇贝盾 | `Alt+7` | 1 → G → V → X，间隔 5ms |
| 扇贝盾冲刺 | `Alt+6` | 1 → G → V → X → 鼠标右键（RMB），间隔 5ms |

- 文本格式每行一步：`D 1 50`（按下 1 等 50ms）、`U 1 50`（放开 1）、`T 1 50`（点击 1）、`W 50`（纯等待）；`RMB` 代表鼠标右键，`#` 开头为注释。也兼容旧格式 `1 50`（等价于 `T 1 50`）。
- 最多 128 步，单步延迟 0–5000ms；`T` 的按住时长默认 15ms（5–100ms 可调），`D/U` 不受影响。
- 触发键和序列里的 `1`–`9` 均指**主键盘左侧数字行**（`KEYCODE_1`…`KEYCODE_9`），不是小键盘（`KEYCODE_NUMPAD_*`）。小键盘在 NumLock 关闭时可能无效，**不推荐**把宏绑到小键盘数字上。
- 触发键可在设置页改成其他键；每个宏独立开关。
- 宏的中间步骤直接注入原始触点，**不参与** R/右键换位、按 3 切近战和连按落点；宏里的 1/X 不会翻转按钮布局或改变换位锁存。
- 宏**正常跑完后**，如果最后一步落在换位键（1/2）上，会补一次换位，等同于游戏里最后真的按了那个键。快速切枪宏默认以 1 结尾，所以整个宏只会换位一次（中间不换）。
- `D` 按下的触点会跨步骤保持，`U` 释放同一个触点；宏异常或中途退出时会把仍按着的触点全部松开。
- 宏运行期间重复按任意宏触发键会被忽略；暂停映射或进入编辑态会立即中止。

**快速近战**（`Profile.quickMeleeMacro`，默认关闭，按住循环）：

- 默认按住 `Alt+0`：每一轮点一次「快速近战键」的映射位置 → 等 `delayMs`（默认 80ms，20–1000ms 可调）→ 点一次 `1` 号键的映射位置。
- **按住触发键会一直循环**，松开立即停止；键盘长按产生的重复 DOWN 被直接吞掉，不会重复启动循环。
- 整个循环只有一条协程和一个状态位，没有额外监听或定时器，不会因为长按/狂按造成卡顿。
- 默认快速近战键为右侧小键盘 `num0`（`KEYCODE_NUMPAD_0`，设置页显示为 `NUM0`）；触发键与近战键都能在设置页修改，`1` 固定为主键盘数字行。
- 布局里必须同时有「快速近战键」和 `1` 号键对应的按钮，缺一个就不启动；编辑态、暂停映射时立即中止。
- 60 秒兜底：万一鼠标固件不发 UP 事件，循环也会自动停止，避免无限点击。

**连按落点**（`Profile.extraTapPoints`，每个按键最多 3 个）：

- 同一按键在 250ms 内连续按下时，第 2/3/4 次按下会让本体照常触发，**同时额外点击一个落点**；单按、慢按完全不变。
- 入口在按钮的双击设置框：「连按落点 n/3」→「添加连按落点」/「清空落点」。
- 添加后进入编辑布局，落点显示为带「键名·序号」的小圆圈，直接拖动定位；松手写回预设。
- 触点使用独立 pointer id，和宏、摇杆、普通按键互不干扰；点击按住时长沿用现有拟人化采样。

**按键唯一性**：同一按键不能再绑定到两个按钮（W/A/S/D 由摇杆组占用，同样算重复）。绑定框里命中已占用按键会显示红色提示并禁止确认；旧预设/导入数据里的重复键不阻断加载，保持“后绑定者生效”。

**点击宏**（`Profile.macros`，每个宏独立开关）：设置页 →「按键辅助」→「点击宏」里新增与编辑，进入「编辑布局」后拖动编号点定位。按一次触发键，依次点击各个位置。宏的定时回调跑在独立的 `key-sync-macro` HandlerThread 上，不占用主线程；触点和状态用锁保护，取消/重复释放都是幂等的。

- 间隔有两种模式，类似罗技宏：**标准间隔**（所有位置统一等待，默认 100ms，0–5000ms）与**自定义间隔**（每个位置单独设置到下一步的等待，0–5000ms）。
- 间隔随机波动默认开启：每段间隔额外叠加 5–10ms 随机值，可在宏编辑器里改区间；关掉后严格按设定间隔执行。
- 旧版本保存的宏没有间隔模式字段，升级后默认按原来的「自定义间隔」执行，节奏不变。
- 每次点击的按住时长采样 45–95ms，间隔从松开后开始计算；最后一步之后不再等待。

**编辑条默认收起为中间的圆球**：进入编辑态只显示一个居中的圆形齿轮球，不再占用右上角，放在右上角的自定义按键可以正常拖动、双击设置。点圆球展开操作条（`⠿ / ＋ / 显隐 / 提示 / 完成 / 收起`），展开后的长条同样**居中**显示，不会挤占右上角；按住 `⠿` 可移动；球本身也能拖动，点一下展开。手柄使用独立拖动手势，不会和按钮点击冲突；配置对话框打开期间底层按钮禁止拖动。

**触摸模式与配色**：单选列表和设置页下拉都用颜色区分，方便快速确认每个按钮是哪种模式。

| 模式 | 颜色 | 行为 |
|---|---|---|
| 点击 TAP | 绿 | 按下注入一次点击（按住时长 50–125ms），松开不会延长，适合开火一次/跳跃/切枪 |
| 按住 HOLD | 蓝 | 按下保持到松开，适合开镜、持续奔跑、按住屏息 |
| 混合 MIXED | 橙 | 按下立即生效，最少保持 200ms 才抬起；单击也会被拉长，**有明显延迟，不推荐使用**，列表里已标注 |
| 轮盘 WHEEL | 紫 | 按住打开轮盘，移动鼠标选择，松开确认；圆心默认为按钮位置，可在按钮设置里用「旋转中心偏移」把圆心移到屏幕中间 |
| 跟随全局 | 灰 | 使用设置页「普通按钮 / 可取消按钮」的全局触摸模式 |

**按钮齿轮**：编辑态下每个可配置按钮右上角显示一个小齿轮，点一下直接打开配置框（等价于双击按钮），非编辑态不渲染。

**双击编辑 / 删除**：编辑态下按钮周围不再显示齿轮和删除图标，避免小按钮旁边挂着大图标、也避免误触删掉映射。**双击**按钮才打开对应的设置框（绑定按键 / 点击模式 / 尺寸 / 滚轮半径 / 删除）；删除只在设置框底部提供。WASD 摇杆双击打开疾跑距离设置，删除同样在框内。

**单按钮尺寸**：每个按钮（通用按钮 / 固定键 / 可取消键）新增 `customSizeDp`，在双击打开的设置框里用滑块单独调节（28–110 dp），与全局 `buttonScale` 叠乘。位置坐标不受影响，触点中心由测量结果自动跟随，改大改小都不会让点击跑偏。

**横竖屏**：`projectLayout()` 检测基准与当前视口朝向是否一致。交叉时整体旋转 90°（横→竖顺时针、竖→横逆时针，两者互为逆运算），而不是把 X/Y 各自拉伸——后者会把横屏布局直接"搬"到竖屏，左右两侧按钮全部错位。同朝向的不同分辨率仍按轴独立缩放。

**分辨率数字差异**：预设记录的 `layoutScreenWidth/Height` 是**悬浮层可用区域**（扣掉状态栏/导航栏，例如 1200×2466），设备信息显示的是整块屏幕（1200×2608）。两者相差的就是系统栏高度，不是 bug。

**通知栏控制面**：屏幕上不再有常驻工具条，所有入口都在前台服务通知里。通知只保留 4 个 action：

| 位置 | Action | 行为 |
|---|---|---|
| 1 | 关闭 | 停止前台服务并移除悬浮窗，等价于设置页「恢复默认」上方的同名按钮；下次从应用重新启动 |
| 2 | 隐藏 / 显示 | 只控制悬浮窗按键的渲染 |
| 3 | 录制 / 停止 | 录制全量触点与按键轨迹，停止后存入回放库 |
| 4 | 编辑 / 退出 | 进入 / 退出编辑态；添加按键与提示条显隐都在编辑工具条里 |

**暂停映射已下线**：暂停后没有可靠的恢复入口（实践里经常忘了恢复，表现为“按键失灵”），因此第一个 action 改为直接「关闭悬浮窗」。HyperOS 上 action 一多就会把按钮压成「关…」甚至空白，所以常驻通知固定 **4 个 action、每个标签最多 2 个字**（关闭 / 隐藏 / 录制·停止 / 编辑）；回放库入口只保留在主界面播放图标和「轨迹已保存」通知里。

---

### 3.7 轨迹录制与回放

通知栏第三个按钮就是「录制」。点一下开始，再点「停止并保存」，轨迹会写进回放库；不再合成 MP4。

- **记录内容**：所有实际注入的触点轨迹（普通按键、WASD 摇杆、准心、轮盘、点击宏、连按落点、F 滑动、光标拖拽），以及所有物理按键 / 鼠标按键的按下与抬起。
- **回放库**：主界面右上角播放图标、通知栏「回放库」或保存通知都能进入。列表显示时间、时长、触点/按键数量与预设名，支持删除；开始前可选 0/3/5/10 秒倒计时，方便切回游戏。
- **回放方式**：按录制时的时间轴重新注入触点。每 16ms 采样、补最后一个位置，DOWN/MOVE/UP 按时间排序执行；回放期间映射自动暂停，结束后恢复。
- **停止**：回放中屏幕顶部有一个独立小窗「回放中 · 停止」，通知栏也有「停止回放」，回放库页面同样可以停止。
- **限制**：要求当前分辨率/方向与录制时一致（±2%），否则拒绝回放；单次录制最长 60 秒，最多保留 20 条。
- **风险**：原样重放会形成逐点、逐毫秒完全可复现的轨迹，属于强检测特征，只建议用于复查/调试，不要连续重复使用。
- **实现**：`TrajectoryRecorder` 记录 → `ReplayStore` 落盘 → `ReplayCoordinator` + `ReplayPlan` 重新注入。

## 4. 数据与持久化

DataStore 文件名为 `app_configurations`，键定义集中在 `DataStoreManager.companion`：

| 键 | 类型 | 说明 |
|---|---|---|
| `profiles` | String(JSON) | 所有 Profile —— **当前的主存储** |
| `active_profile_id` | String | 当前激活的 Profile |
| `keys_config` | String(JSON) | 全局 `AppConfig` |
| `buttons_config_<packageName>` | String(JSON) | 每个游戏一套按键布局（遗留路径，仍兼容） |
| `added_packages` | String(JSON) | 已加入的游戏包名列表 |
| `pointer_sensitivity` | Float | 鼠标灵敏度 |
| `overlay_opacity` | Float | 悬浮窗透明度 |
| `wasd_humanization` | Boolean | WASD 拟人化开关（全局） |
| `key_humanization` | Boolean | 其他按键拟人化开关（全局） |
| `humanization_strength_scale` | Int | 拟人化强度 1–100，默认 50（全局） |
| `humanization_strength` | Float | 旧版 0..1 强度，仅用于迁移到 `humanization_strength_scale` |
| `wasd_sway` | Int | WASD 方向晃动幅度 1–100，默认 50（全局，独立于整体强度） |
| `humanization_interval_ms` | Int | 其他按键的随机偏移间隔 ms，默认 1000（全局） |
| `wasd_jitter_random_enabled` | Boolean | WASD 是否使用自定义随机间隔区间，默认开启 |
| `wasd_jitter_min_ms` / `wasd_jitter_max_ms` | Int | WASD 随机间隔区间，默认 200 / 300 |
| `mouse_area_offset_x` / `mouse_area_offset_y` / `mouse_area_half` | Float | 鼠标活动范围中心相对 ` 按钮的偏移与半边长（屏幕 px，全局） |
| `landing_area_offset_x` / `landing_area_offset_y` / `landing_area_half` | Float | 回中随机落点范围中心相对 ` 按钮的偏移与半边长（屏幕 px，全局） |
| `f_scroll_up_key_code` / `f_scroll_down_key_code` | Int | F 滚轮上/下滑触发键，默认鼠标滚轮上/下 |
| `cursor_render_hz` | Int | 光标渲染刷新率，默认 60（15–144）；只影响显示 |

模型（`model/`）：

- `Profile`：`id` / `name` / `items` / `appConfig` / `quickSwapLatched` / `macros` / `layoutScreenWidth` / `layoutScreenHeight`。
  后两个字段是**布局保存时的屏幕分辨率基准**，`0` 表示未记录；横竖屏由宽高关系隐含决定。
- `DraggableItem`：拖拽按键，运行时及 Profile 保存的是**基准视口内的像素坐标**；含 `DraggableItem.FixedKey`，以及 `DraggableItemType` 的 `WASD_KEY` / `KEY` / `SHOOTING_MODE` / `WALK_TOGGLE` 等。
- `AppConfig`：`buttonScale`、`pointerSensitivity`、`deleteDataOnRemove`、`cancellableTouchMode`、`normalBtnTouchMode` 等。

预设资产：`data/` 通过 `sourceSets["main"].assets.srcDir("$rootDir/data")` 挂成 assets，`data/mapping/**` 共 24 个 JSON（含 `index.json` 索引），分类为 universal / fps / moba / mmorpg / action / racing 与 `templates/blank.json`。**新增预设不需要改 Kotlin**。

---

## 5. 硬性约束（改代码前必读）

1. **区分两种坐标格式**：内置 `MappingPreset` 资产按 `coordinateMode` 使用归一化或像素坐标；用户 `Profile` 保存基准视口内的像素坐标，并同时保存 `layoutScreenWidth/Height`。禁止混用两种 JSON 格式，禁止只改坐标单位而不做数据迁移。
2. **布局基准必须持久化**：每个 Profile 记住保存时的 `layoutScreenWidth/Height`；**加载/保存预设时不要用当前屏幕去覆盖已记录的基准**。无基准的历史数据目前按已知旧版本的 `2608×1200` 迁移；这是历史兼容假设，不适用于新数据。新布局保存时记录真实视口，后续如需支持其他旧设备，应单独设计迁移选择，不能擅自重解释已有数据。
3. 加载及旋转时统一通过 `projectLayout()` 投影。同朝向按扣除按键尺寸后的可移动范围分别换算 X/Y；**横竖屏交叉时必须整体旋转 90°**（横→竖顺时针、竖→横逆时针），禁止把两轴各自拉伸。运行期布局使用自己的 `layoutViewport`，不能把旧坐标直接标为新基准。WASD 的 center/w/a/s/d 由 Compose 重新测量，不参与投影。
4. **游戏界面优先横屏**。若确实需要竖屏使用，依赖 `projectLayout()` 的整体旋转，不要手工把横屏坐标改成竖屏坐标。
5. **快捷换位（`quickSwapEnabled`）只修改按钮的物理布局位置**，不改键位绑定与名称；A/B 按当前绑定实时解析（R 与 `KEYCODE_RMC`），位置恢复用 `anchorPosition`。换位对象与键位均写死，UI 不再提供自定义入口；旧 `swapPairs` 字段读入时直接忽略。<br>交换后刷新坐标只能调用 `EventHandler.repositionItems()`，**禁止调用 `updateKeyMapping()`**——后者会 `eventInjector.clear()` 释放全部触点，按一次换位键就会把正在按着的 W / 开火松开。
6. **拟人化的位置/轨迹层必须零延迟**：调整触点位置、轨迹、触点参数时**禁止**在事件生成路径上加等待、渐进、缓冲逻辑。抖动循环的间隔由 `humanization_interval_ms`（WASD 另用 `wasd_jitter_*` 区间）决定，它不阻塞按键响应路径。<br>**4.1 起的唯一例外是注入节奏整形**（`domain/injection/InjectionPacer.kt`）：相邻事件至少间隔 `MIN_EVENT_GAP_MS`（4ms，对应 250Hz 面板上报周期），同触点抬手后 18–48ms 才允许再次按下。它发生在注入队列的串行协程里、在事件内容已经构建完之后，因此不影响轨迹计算，也不阻塞键鼠回调；代价是极端连发场景（开火溢出补发的 6 条 MOVE）会被摊开到约 24ms。这条是时序真实性的必要成本，把 `MIN_EVENT_GAP_MS` 改成 0 即可完全关闭，但事件簇会立刻重新暴露。
7. 拟人化需**独立开关 + 强度滑杆（1–100）+ 偏移间隔滑杆（默认 1000ms）**，且**全局生效**（对所有预设统一），不要做成按预设存储。WASD 另有独立的「方向晃动」滑杆（1–100）；角度/半径扰动必须随参数缩放，半径不得低于 99%。
8. 键位交换热键必须保留；「预设切换热键」已被要求删除，不要加回来。
9. **全局功能配置放 `DataStoreManager`**（全局键），不要塞进 `Profile`。
10. `projectLayout()` 的位置投影与按键尺寸是两回事：位置按每轴可用范围换算，尺寸由 Compose 实测，禁止反复缩放缓存尺寸导致按钮越变越小。以 `LayoutProjectionTest` 的往返、旋转和边界用例为准。

---

## 6. 踩过的坑（回归风险清单）

### 6.1 Shift 跑步时「向后顿一下」——改动风险最高的地方

- 现象：纯 WASD 正常，叠加 Shift 疾跑就卡顿，像向后顿一下。
- 根因：`JoystickMotion.update()` 的重锚判定写成 `(lastMask or mask) and sprintBit != 0`（**用的是「或」**），导致疾跑期间**每一次** `update()` 都被判定为疾跑切换 → `release()` + 重新 `start()`（从中性位重新起拖），游戏就把这一串读成「松手后重新推杆」。以前 `update()` 只在物理按键事件时被调用，次数少所以看不出来；拟人化每 140ms 的抖动循环把它放大了。
- 修复：新增 `JoystickMotion.jitter()` —— **只发 MOVE，绝不 reanchor**；抖动循环改调它。同时修了两个隐患：`wasdMap` 没有对应项时停掉抖动循环；`updateKeyMapping()` / `clear()` 重置映射时调用 `stopWasdJitter()`。
- **红线：`jitter()` 与 `update()` 的职责必须保持分离。任何让抖动路径触发 reanchor 的改动都会复现这个 bug。**

### 6.2 通知栏相关（最近一次改动引入，尚未真机验证）

- **Android 12+ notification trampoline 限制**：`contentIntent` 必须用 `PendingIntent.getActivity`，不能先跳 Service/Receiver 再 `startActivity`，否则点击没有反应。
- action 用 `PendingIntent.getService`（startService 语义）而非 `getForegroundService`，避免引入「5 秒内必须 `startForeground`」的 `ForegroundServiceDidNotStartInTimeException` 义务。
- **每次 `onStartCommand` 都必须无条件调用 `startForeground()`**：通知 action 会重入 `onStartCommand`，缺一次就会被判定「未进入前台」而崩溃。`ACTION_STOP` 是唯一例外，它提前 `stopForeground(STOP_FOREGROUND_REMOVE)` + `stopSelf()` 并直接 return。
- **`keysVisible == false` 时编辑态会整个空掉**，所以「显示/隐藏按键」按钮必须在**编辑态操作条**里也有，不能只放通知栏。
- **从通知栏点「编辑布局」进编辑态时，通知栏收起的过程会抢走悬浮窗焦点**，此时 View 层 `setOnKeyListener` 收不到按键（按钮一直显示 ＋）。已在 `addOnWindowFocusChangeListener` 中镜像编辑态分支（`requestFocus` + `releasePointerCapture` + `clearActivePointers`），并补了 500ms 兜底重试。
- `R.drawable.logo_raw` **不能删**，`AboutScreen` 仍在引用。
- Android 13+ 通知栏是唯一控制面，启动悬浮窗前需 `POST_NOTIFICATIONS`；`MainActivity` 里用 `rememberLauncherForActivityResult(RequestPermission())` 的 `pendingLaunch` 模式实现「先授权，再启动」。

### 6.3 状态持久化的历史缺口

- `overlayOpacity` 旧代码只改 StateFlow 不落盘，重启即丢；已补 `FloatingWindowStateManager.saveOverlayOpacity()` 写穿。
- `overlayOrigin` 是 `FloatingWindowStateManager` 的运行期私有字段（由实测位置推出，见 `updateMeasuredPosition`），**不随 Profile 存储**；布局一致性依赖 Profile 的 `layoutScreenWidth/Height` 基准 + 实测重算。改动测量/缩放逻辑时两者要一起看。

### 6.3.1 重启后右上角按钮被往下挤（1.81 修复）

- 现象：只有贴近屏幕上边缘的一部分按钮（多在右上角）每次重启后被下移一截，左侧与右下角正常。
- 根因链条：
  1. 服务启动时悬浮窗尚未布局，`overlayViewport == null`，`applyActiveProfile()` 退回 `currentScreenSize()`（`WindowMetrics.bounds`，**整屏，含系统栏**），而预设保存的是**可用区域**坐标系。
  2. `LayoutProjection.position()` 把坐标归一化后 `coerceIn(0f, 1f)`；被拖到 `y<0`（编辑态允许压进上边缘）的按钮在归一化时成为负数，被压成 0，投影结果为 `margin = size*(scale-1)/2`。
  3. 悬浮层首帧到达时 `onOverlayFrame()` 立即 `persistActiveProfile()`，把这份被压平的坐标连同整屏基准写回预设，之后重启都停在新位置。
- 修复（三处，缺一不可）：
  1. `projectLayout` 在 `from ≈ to` 且未旋转时**原样返回**，不做归一化/夹取。
  2. `onOverlayFrame` **不再自动写盘**，只更新 viewport 并重新投影；持久化仅由用户操作触发。
  3. `persistActiveProfile` 只在完成首次投影后写 `items`，并用本次 apply 的 `layoutViewport` 作为基准；未投影时保留预设原有 items/layout，避免清空。
- 回归用例：`LayoutProjectionTest.sameSizeProjectionKeepsEdgeButtonsExactlyInPlace`（同尺寸必须保留负 y）。
- **红线：不要在 `from == to` 的路径上恢复归一化夹取，也不要在帧变化回调里写盘。**

### 6.4 批量改动的注意事项

仓库里 LF 与 CRLF 两种行尾同时存在，写脚本批量替换时必须按文件探测再还原，否则整个文件都会显示成改动。

- 读取 → 探测原文件是否含 `\r\n` → 归一化成 `\n` → `.Replace(旧, 新)` → 按探测结果还原 → 以 UTF-8 **无 BOM** 写回。
- 每个锚点替换前先断言匹配次数**恰好为 1**，否则抛错。静默匹配 0 次会让补丁看起来成功、实际没改。
- **here-string 的坑**：`@'...'@` **不包含末尾换行**，拼接 `$a + $b` 很容易把两行粘成一行（本项目就因此出过 `}                Card(` 的语法错误）。拼完记得显式补 `` `n ``。
- 临时脚本用完要删掉，不要留在仓库里。

### 6.5 输入焦点必须在悬浮窗手里（键鼠失效类问题的根因）

- **现象**：触摸一下屏幕后键鼠全失效；或者用键盘时手机的 `Ctrl+C/V` 没反应。
- **根因**：`TYPE_APPLICATION_OVERLAY` 窗口持有输入焦点时，所有 `KeyEvent` 先到本窗口，
  View 层 `setOnKeyListener` 处理完就结束了，不会继续派发给下层应用；反过来一旦丢焦点，
  `setOnKeyListener` 也收不到任何按键。
- **5.4.11 的处理**：
  - 丢焦点后 200/600/1500ms 各重试一次 `requestFocus()` + `requestPointerCapture()`（编辑态与暂停态除外）；
  - 暂停映射时窗口额外加 `FLAG_NOT_FOCUSABLE` 并 `clearFocus()`，键盘彻底回到当前应用。
- **红线：暂停分支的 flags 必须同时包含 `NOT_TOUCHABLE` 和 `NOT_FOCUSABLE`。**
  只加前者时窗口仍吞键盘，剪切板永远用不了。
- 已知残留：抢焦点是尽力而为，系统级对话框、通知栏展开、部分 ROM 的分屏焦点策略下仍可能抢不回来。

### 6.6 独立按键之间「连出一条长线」——查了两次，两个不同根因

- **现象**：快速交替按两个相距很远的按钮，轨迹回放里两者之间会出现一条直线。
- **根因一（5.4.6 修）**：`MotionEvent.ACTION_UP` / `ACTION_POINTER_UP` 的触点列表里**仍然包含正在抬起的那个触点**。照抄 `pointerCount` 发给守护进程，它就会以为那根手指还在按着，下一次在别处按下就被读成「同一根手指移动过去」。
  → `ShizukuSystemServerAPi.toDaemonFrame()` 按 action 过滤：`UP/CANCEL` 发空帧，`POINTER_UP` 去掉 `actionIndex`。
- **根因二（5.5.2 修）**：`pointerId` 被**立刻复用**。`PointerSlots.acquire()` 取最小空闲槽位，按 C 抬起后槽位立刻空出来，紧接着按 H 又拿到同一个号；而这两帧之间守护进程还没看到释放帧（上层把「抬 C」和「按 H」合进同一帧），于是它认为这根手指从 C 移到了 H。
  → `PointerSlots` 改 **LRU**（优先发未用过的槽位，刚释放的排到队尾）+ `keytap.c` 改成**先抬起、再新增** + `MAX_SLOTS` 10→16。
- **根因三（5.5.2 顺带修）**：`EventManagerImpl.removePointer()` 只前移了 `props/coords`，没有前移 `prevX/prevY`——它们存的是「上一帧第 i 个 slot 的坐标」，给 MOVE 补历史采样点时用来插值；错位后历史点会从**另一个触点**的位置插值过来，回退注入路径下同样画线。
- **红线：`pointerId` 绝不能在相邻两次按下之间复用。** 守护进程只认 id，不认别的。

---

## 7. 与下一个 AI 的协作建议

- **先读根目录的 [`AI交接文档.txt`](AI交接文档.txt)**。那里有完整背景、当前状态、红线清单、待办优先级和操作手册；本 README 只管代码结构。
- uinput 辅助程序的源码在 `tools/keytap/keytap.c`，构建命令已验证可逐字节复现，见 §10。
- **先 `Read` 再改**。状态耦合很重（`FloatingWindowStateManager` 946 行、`EventHandler` 856 行），凭猜测改动的代价很高。
- 涉及坐标 / 布局基准 / 预设加载 → 回看第 5 节。
- 涉及 WASD / 开火 / 注入触点 → 回看第 6.1 节。
- 涉及通知栏 / 前台服务 / 权限 → 回看第 6.2 节。
- 用户的既有偏好（已被明确要求过，不要回退）：
  - 中文沟通；
  - 功能迭代用版本号推进；
  - 每个功能要有**独立开关**，可按需启用/禁用；
  - 极端在意**跟手性**，拒绝任何引入延迟的实现；
  - 不喜欢屏幕上多余的常驻 UI（控制入口已迁到通知栏，屏幕无悬浮气泡）；
  - 不喜欢半透明窗口；偏好侧边栏常驻展开、按钮样式统一、面板间距充裕。

---

## 8. 检测风险与使用边界（重要）

本项目是外设模拟 / 输入注入工具。下面按「反作弊实际能读到什么」逐条说明现状、4.0 已经改掉了什么、还剩什么，以及为什么还有一层是这个产品形态本身带来的。

### 8.0 本产品不考虑 root

**路线约束（4.0 起写进契约）**：本项目只使用 **Shizuku（ADB 级权限）** 注入输入，不要求 root、不需要 Magisk / KernelSU、不加载内核模块、不对 `system_server` 或游戏进程做任何 hook。所有 release 包在未 root 的设备上必须完整可用。

这样定的原因不是能力不够，而是这四条工程约束：

1. **安装门槛**：Shizuku 只需要一次 ADB 授权，重启后由系统自动拉起；root 需要解锁 BL + 刷入 Magisk，对绝大多数用户不可行。
2. **可回滚**：注入层只碰 `IInputManager.injectInputEvent` 这一个公开 binder 接口，出问题断开 Shizuku 授权即可恢复原状；root 方案一旦写错 `uinput` 设备参数，触摸屏可能整体失效，只能靠 fastboot 救。
3. **系统完整性**：root 会改变 SELinux 状态、`ro.*` 属性、`/system` 校验与 SafetyNet/Play Integrity 结果，这些改动的副作用会扩散到支付、银行、OTA 等与本产品无关的场景。
4. **维护成本**：`uinput` 需要自己实现多点触控协议 B（slot / `SYN_REPORT` / 压力曲线），并且要和真实触摸屏共存；每台设备的触控面板参数都不同，等于给每个机型维护一份驱动。

因此本仓库**不提供**、也不计划提供 root 方案。需要更强隐藏能力时，请把本节的 8.1.3 当作「这条路能走多远」的说明，而不是待办项。

### 8.1 注入事件的真实感

反作弊能直接读到的字段只有几个：`getDeviceId()` / `getDevice()`、`getSource()`、`eventTime` 与 `SystemClock.uptimeMillis()` 的差、`getHistoricalSize()`、`pressure / size / touchMajor` 的分布、以及事件的时序形状。4.0 对这几个字段做了逐项处理。

| 字段 | 3.9 及以前 | 4.0 |
| --- | --- | --- |
| `deviceId` | 恒为 0，`InputDevice.getDevice(0)` 返回 null | 取真实触摸屏 id（`InputDevice.getDeviceIds()` 枚举，优先非 virtual 的 `SOURCE_TOUCHSCREEN`），`getDevice()` 不再为 null |
| `eventTime` | 等于注入瞬间，延迟 0–2ms | 按对数正态反推采集延迟，中位数 13ms、区间 4–45ms，手势内小幅游走并保证严格递增 |
| `getHistoricalSize()` | 恒为 0 | MOVE 事件按 4ms 上报周期补 1–3 个中间采样，时间戳落在 (downTime, eventTime) 内 |
| `pressure / size / touchMajor` | DOWN 采样一次后整段手势恒定 | **跟随真实面板**：先判定面板是否上报这些轴（`TouchPanelProfile`），不上报的轴输出系统合成值（压力 1.0、尺寸 0），上报的轴才做按压内漂移。Redmi M098FE 的 `fts_ts` 属于前者，注入值与真实手指完全一致 |
| 按键落点分布 | 每次按压独立二维高斯（帧间方差 ≈ 均匀采样） | 每个按钮一个稳定锚点 + Rayleigh 抖动，锚点按 2% 安全半径缓慢游走 |
| 点击 / 宏按住时长 | 分段均匀分布 | 对数正态（中位数 62ms / 55ms，保留长尾） |

实现集中在 `domain/injection/`：

- `TouchRealism.kt`：`TouchClock`（时间戳）、`ContactDrift`（触点几何）、`LandingAnchor`（落点锚定）、`IntervalSampler`（间隔分布）。纯 Kotlin，随机源可注入，`TouchRealismTest` 逐个约束分布形状。
- `TouchDeviceResolver.kt`：真实触摸屏 deviceId 解析，选择规则是纯函数，可单测。

**仍然存在、且 4.0 没有解决的字段**：

- 事件仍然经 `system_server` 的 `injectInputEvent` 投递，输入派发器侧能看到这条注入记录；应用层读不到，引擎侧只能通过上面这些字段侧信道推断。
- `getSource()` 恒为 `SOURCE_TOUCHSCREEN`，`getToolType()` 恒为 `FINGER`——真实设备若接了手写笔/鼠标会有混合来源，这里没有模拟。
- 多指手势里副触点的 `downTime` 与主触点一致（正确行为），但副触点的接触参数复用了同一组漂移状态，多指同时按下时相关性偏高。

### 8.1.1 悬浮窗与授权组合

- `SYSTEM_ALERT_WINDOW` + 前台服务 + Shizuku / ADB 授权，是很多游戏和反作弊会主动枚举的信号。
- 悬浮窗是 `TYPE_APPLICATION_OVERLAY + MATCH_PARENT` 全屏铺满。播放态虽然是 `FLAG_NOT_TOUCHABLE`（触摸穿透给游戏），但窗口本身仍然存在；4.0 把窗口 `title` 从默认的包名换成了中性描述（`overlay_window_title`），前台服务 subtype 文案也去掉了英文技术描述。
- **还没做**：把全屏单窗拆成「仅覆盖按键包围盒」的小窗。这件事必须真机验证（坐标原点、`getLocationOnScreen`、拖拽边界、编辑态都能被它带偏），没有验证前不动。

### 8.1.2 行为特征

- 4.0 把「每次重新撒点」改成了锚点模型：同一按钮的落点方差明显下降、随时间缓慢漂移，接近真人重复按键的形态。
- 5.4.7 修掉了最容易被读出来的一条：**轮盘曾经是数学意义上的正圆**（半径方差 0、每圈闭合误差 0、角增量恒为 30°）。真人绕圈做不到，而且判据一个手势就够。现在每次按住重新采样一条不规则闭合曲线（谐波 + 呼吸 + 圆心漂移 + 抖动），角度仍由滚轮格数决定，选中的项目不变。见 §14。
- 宏的节奏、WASD 换向曲线、开火连点这些仍然是程序生成的。拟人化能降低规律性，但消除不了。
- 5.4.8 让宏/连按/双击的**落点**也带抖动（锚点 + Rayleigh，最大 6px × 强度）：这些路径以前每一步都精确落在配置像素上，σ_x = σ_y = 0，是最省算力的一种判据。
- 5.4.10 修掉了一个更显眼的问题：Shizuku 的用户服务独立于应用生命周期，卸载重装/进程被杀后会留下**孤儿的 uinput 虚拟触摸屏**（实测累积 11 个同名 `fts_ts`）。现在建新设备前先清理孤儿进程。
- **仍未解决**：虚拟设备的 `bus/vendor/product` 仍是 uinput 默认的 `0x0006/0x1234/0x5678`，而真实面板是 `0x001c/0x0000/0x0000`。这是 `keytap.c` 里的编译期常量，改它要重新用 NDK 编译那个 14KB 的二进制。

### 8.1.4 晃动必须收敛，不能匀速循环

旧实现让 WASD 触点在按住期间无限播乱线。这条既是行为特征（按住十秒还在画同样的曲线），
也确实影响移动——乱线会把推动方向整体带偏，W 尤其明显。

5.4.11 起：晃动幅度按 1200ms 时间常数指数衰减，4.2 秒后完全静止；换向或重新按下时重置。
每个方向另有独立系数（W 默认 45%，其余 100%），可在设置页调整。
- 高回报率鼠标在注入端会降采样（保留总位移、丢弃中间采样点），极端情况下轨迹采样率与真实触摸不同。

### 8.1.3 root 为什么能做得更好（技术说明，非本产品路线）

这一节只解释边界，不代表代码里有对应实现。

1. **换掉投递通道**：用 `/dev/uinput` 建一个虚拟触摸屏，事件从 `EventReader` → `InputReader` 进入系统，和真实面板走同一条路径。`deviceId` 是真实存在的 `/dev/input/eventX`，时间戳由内核 `input_event` 打，`getHistoricalSize()` 由 `InputReader` 的批处理自然产生——上面 8.1 表格里所有「人工填字段」的问题一次性消失，因为字段不再由应用填。
2. **设备身份一致**：虚拟设备可以声明与真实面板相同的 `name`、`ABS_MT_*` 范围、报告速率和 `INPUT_PROP_DIRECT`，`InputDevice` 枚举里看不出多出来一个「奇怪设备」；配合运行时临时屏蔽真实屏节点，还能避免「两个触摸源同时出现」这种更明显的破绽。
3. **环境侧收口**：root 下可以不用 ADB 常驻（`su -c` 起服务），`adbd` / `init.svc.adbd` / `Settings.Global.ADB_ENABLED` 这些信号可以真正关掉；Magisk DenyList / Shamiko 能把 root 痕迹和本应用包名从目标进程的可见范围里摘掉。这些是 Shizuku 路线做不到的部分——Shizuku 的存在前提就是那条 adb 通道。
4. **代价同样真实**：需要解锁 BL；写错 `uinput` 参数会让触摸屏整体失效；SELinux 与 Play Integrity 状态被永久改变；每个机型要单独校准面板参数；系统 OTA 后可能全部失效。这就是 8.0 把它排除在路线之外的原因。

一句话总结：**Shizuku 路线能做到「事件字段看起来像真的」，root 路线才能做到「事件根本就是真的」。** 本产品选择前者。

### 8.2 安装包与权限面

- 侧载 APK（非应用商店）+ `REQUEST_INSTALL_PACKAGES` + 悬浮窗 + `QUERY_ALL_PACKAGES`（读取已安装应用用于选游戏），会被部分安全软件标为高风险；这是权限组合导致的，不等同于恶意代码。
- `QUERY_ALL_PACKAGES` 目前是功能依赖（游戏列表需要它），改成手填包名才能去掉，暂不调整。
- 应用内更新从 GitHub Release 下载 APK。Android 安装器会校验签名，不同签名的包无法覆盖已安装应用；但仓库账号若被入侵并发布新版本，仍有供应链风险。建议只从本仓库 Release 下载，并核对版本号与文件大小。

### 8.3 使用边界

- 多数竞技游戏的用户协议把键鼠映射、宏、自动点击视为外设模拟或作弊；被检测可能导致警告、回滚成绩或封号，风险由使用者承担。
- 不建议在排位、比赛、带内核反作弊的游戏里使用；不要用宏做自动压枪、连发这类明显非人类的操作。
- 本项目不读写游戏内存、不修改游戏文件、不注入游戏进程，只做系统级触摸注入；8.1 的改造只改变事件字段的统计形状，不会让它「不可检测」。

### 8.4 自测手段：事件探针（debug 构建）

`app/src/debug/java/com/devoid/keysync/debug/EventProbeActivity.kt` 是一个只在 debug 包里的采集器：全屏接管触摸，把每条事件的 `source / deviceId / 设备名 / toolType / 历史采样数 / eventTime 延迟 / downTime 差值 / 压力 / 接触尺寸 / 遮挡标记` 打印出来，并给出汇总。

用法：

1. 装 `app-debug.apk`，从桌面图标「事件探针」进入；
2. 先用**手指**在屏幕上划几下，记下基准（latency 6–25ms、`hist ≥ 1`、设备名非 null）；
3. 再开悬浮窗用**映射按键**注入，对比同样字段；
4. 「导出汇总」得到的文本就是这一版改动的对照基线，换来换去时可以直接比。

release 包不包含这个 Activity（只在 debug 源集与 `app/src/debug/AndroidManifest.xml` 里声明）。

---

## 9. 疑难杂症

记录与业务逻辑无关、由系统/安装时序引起、容易复发的问题。

### 9.1 版本更新后右上角映射整体下移（1.97 修复）

- **现象**：每次安装新版本后第一次启动，贴近屏幕上边缘（多在右上角）的映射整体下移一截；手动重启软件后恢复正常，预设数据本身没有变化。
- **根因**：悬浮窗是 `TYPE_APPLICATION_OVERLAY + MATCH_PARENT`，视觉位置和注入触点都以 `onOverlayFrame` 里 `getLocationOnScreen` 得到的窗口原点为基准。更新后第一次启动时，窗口常常在状态栏仍显示 / 安装器界面之上创建，被系统 inset 整体下移一个状态栏高度（`origin.y ≠ 0`）。
- **为什么重启就好**：`overlayOrigin` 是运行期私有字段，不写回预设；重启时窗口已经在游戏全屏环境里创建，origin 回到 0。所以这个偏移只影响「更新后第一次」的那个进程。
- **修复**：Android 11+ 给悬浮窗参数显式设置 `fitInsetsTypes = 0`、`fitInsetsSides = 0`，禁止拟合系统栏，窗口固定从屏幕左上角全屏开始（`FloatingBubbleService.init()`）。
- **排查手段**：仍偶发时看日志 `KeySyncLayout` 里的 `origin`，非 `(0,0)` 即命中此问题；必要时补一次强制 `updateViewLayout` 让窗口重新贴合。
- **红线**：不要靠「把坐标往上减一个状态栏高度」来修，这会在正常启动时反向偏移；问题在窗口原点，不在预设坐标。

---

## 10. 附录 A：keytap 重编与部署

`keytap` 是随包的 aarch64 动态链接二进制（14,064 字节），源码在
`tools/keytap/keytap.c`，随包文件在 `app/src/main/assets/keytap`。

```powershell
$ndk = "$env:LOCALAPPDATA\Android\Sdk\ndk\28.0.13004108"
$bin = "$ndk\toolchains\llvm\prebuilt\windows-x86_64\bin"

& "$bin\aarch64-linux-android29-clang.cmd" -O2 -Wall -Wextra `
    -o keytap_dyn keytap.c

Copy-Item keytap_dyn .\app\src\main\assets\keytap -Force
```

- 用 NDK 28.0.13004108 + 上述参数编出的产物是可复现的；5.5.2 起随包二进制为
  **14,704 字节**（加了设备标识与 slot 顺序的改动后变大）。
- 换 NDK 版本后大小/哈希会变，只要 `readelf` 显示 aarch64 动态链接、真机能
  建出设备即可。
- 不需要 `-static`（静态版约 2.1MB），动态版依赖系统 `libc.so / liblog.so`。
- **必须放 `assets/`，不能放 `jniLibs/`**：`extractNativeLibs=false` 时
  jniLibs 不会被打包成可读文件。

验证：

```bash
adb logcat -s KeytapUserService     # keytap ready: name=fts_ts raw=1199x2607 uid=2000
adb shell dumpsys input | grep -c 'bus=0x0006'      # 期望 0（不再有 uinput 默认标识）
adb shell dumpsys input | grep -c 'bus=0x001c'      # 期望 2（真实面板 + 虚拟屏）
adb shell ps -A | grep keytap                        # 期望 2 行
adb logcat -s UinputDaemon                           # frame ids=[5] → frame ids=[]
```

已知遗留：~~`keytap.c` 的 `bus/vendor/product` 仍是 uinput 示例默认值~~
**已在 5.5.2 解决**：现在写的是真实面板的标识
`bus=0x001c vendor=0x0000 product=0x0000 version=0x0000`（旧值为 uinput 示例
默认的 `0x0006/0x1234/0x5678`，等于自己声明「软件模拟」，而
`InputDevice.getVendorId()/getProductId()` 是公开 API）。
验证：`dumpsys input | grep -c 'bus=0x0006'` 应为 **0**，
`grep -c 'bus=0x001c'` 应为 **2**（真实面板 + 虚拟屏）。

## 11. 附录 B：CI / 发版与排障

发版流程：

```bash
# 1. 改 app/build.gradle.kts：versionCode +1，versionName = "X.Y.Z-android16"
# 2. 本地验证
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug

# 3. 提交、打 tag、推送（tag 必须等于 v{versionName}）
git add -A && git commit -m "feat(X.Y.Z): ..."
git tag -a vX.Y.Z-android16 -m "一句话"
git push origin master && git push origin vX.Y.Z-android16

# 4. 看流水线
gh run list --limit 3
```

CI 规则（`.github/workflows/`）：

- tag 触发 Release：先校验 `tag == v{versionName}`，再跑单测 + lint，用
  Secrets 里的 keystore 签 release APK，最后创建 GitHub Release；
- push master 触发 Android Checks（单测 + lint）；
- 签名 Secret：`KEYSTORE`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`；
- 本地没有 keystore 时 `assembleRelease` 会主动失败，避免误发未签名包。

构建卡住/增量编译异常：

```powershell
.\gradlew.bat --stop
# 关闭 Android Studio
Remove-Item -Recurse -Force .\app\build
.\gradlew.bat clean build -x test
```

SDK 路径在 `local.properties`：`sdk.dir=C:\Users\<user>\AppData\Local\Android\Sdk`。

装机与日志：

```bash
adb install -r app\build\outputs\apk\release\app-release.apk
adb shell dumpsys package com.mori.screenhelper | grep versionName
adb logcat -s UinputDaemon
adb logcat -s KeytapUserService
adb logcat -s EventProbe          # 仅 debug 包
```

## 12. 附录 C：预设 JSON 速查

预设源文件在 `data/mapping/`，构建时作为 assets 打包；运行时由
`MappingPresetRepository` 读取、校验、转换成内部 `DraggableItem`。

坐标两种模式：

```json
{ "coordinateMode": "normalized", "x": 0.80, "y": 0.82 }
{ "coordinateMode": "pixel", "targetWidth": 1080, "targetHeight": 2400, "x": 864, "y": 1968 }
```

常用 item 类型：

```json
{ "type": "KEY", "keyCode": "SPACE", "x": 0.80, "y": 0.82, "size": 0.055 }
{ "type": "FIXED", "itemType": "FIRE", "x": 0.91, "y": 0.70, "size": 0.06 }
{ "type": "CANCELABLE", "keyCode": "Q", "x": 0.80, "y": 0.70,
  "cancelX": 0.88, "cancelY": 0.78, "size": 0.05 }
{ "type": "WASD", "x": 0.04, "y": 0.63, "scale": 0.95,
  "centerX": 0.1025, "centerY": 0.6925 }
```

- WASD 是逻辑组，运行时自动算四个斜向；不要再单独添加 W/A/S/D KEY；
- FIXED 的 FIRE / SHOOTING_MODE / SCOPE 使用 AppConfig 里的全局按键；
- 加载时会检查重复 keyCode，冲突写入 Logcat：`Mapping conflict: keyCode ...`；
- 新增预设：复制 `templates/blank.json` → 改 `id/name/description/items` →
  放入分类目录 → 在 `data/mapping/index.json` 增加索引。

## 13. 附录 D：兼容性清单（历史已处理）

- **键盘状态容器**：固定数组改为 HashSet/HashMap，厂商特殊 keyCode 不再越界；
- **DataStore 容错**：`ignoreUnknownKeys / isLenient / coerceInputValues`，
  解析失败回退默认值，新增字段不会让旧配置读不出来；
- **多指 downTime**：整个手势共用一个 downTime，否则多指被拆成多次单指手势；
- **事件入队顺序**：无界 Channel + 主线程同步 `trySend` + 单消费者，UP 不会
  插到 DOWN 前面；重复 DOWN 降级为 MOVE；
- **按键状态机**：UP 后可靠回到 false，修复「隔次吞键」；
- **映射键空间**：`wasdMap` 与 `keyMap` 分离，修复 `KEYCODE_1=8=MASK_D` 冲突；
- **默认键位**：FIRE→左键、SCOPE→右键、SHOOTING_MODE→中键，修复左右键无反应；
- **重映射**：切换前 `eventInjector.clear()`，避免孤儿触点；
- **多指容量**：活动 pointer 上限 10 → 16；
- **触点几何**：补 touchMajor/Minor/toolMajor/Minor（24px），避免部分引擎忽略；
- **ACTION_POINTER 越界**：索引超出时降级为 ACTION_MOVE，避免整条手势被丢弃；
- **预设切换热键**：DOWN 走映射、UP 才切换；切换前拍快照、切换后重放按住的键，
  并恢复射击模式常驻触点；
- **鼠标瞄准**：捕获后读 `AXIS_RELATIVE_X/Y`，raw 差值兜底；灵敏度改为
  `3f × value`；
- **注入延迟**：ASYNC 注入、专用单线程队列、去掉每事件 sliceArray 分配；
- **预设系统**：稳定 JSON Schema、normalized/pixel 坐标、22 个内置预设、
  导入导出、冲突诊断、热键总开关默认关闭。

## 14. 附录 E：检测面速查

| # | 判据 | 说明 | 当前处理 |
| --- | --- | --- | --- |
| 1 | 落点方差 | 同一按钮多次按压的散布 | 稳定锚点 + Rayleigh 抖动 |
| 2 | 按住时长 | down→up 间隔分布 | 对数正态（中位 62ms，长尾 125ms） |
| 3 | 宏节奏 | 固定间隔/长尾 | 对数正态按住时长；间隔保留用户配置 |
| 4 | 摇杆轨迹 | 直线/圆弧/抖动幅度 | 弧线过渡 + Catmull-Rom 乱线 + 衰减晃动 |
| 5 | 轨迹节奏 | 每次相同步数/步长 | 步数 4–7、步间 14–34ms、补发 42–78px |
| 6 | 多指相关性 | 多指压力/面积同步变化 | 每触点独立漂移；本面板不上报压力，输出常量 |
| 7 | 轮盘几何 | 半径方差/闭合误差/角增量 | 每次按住重采样不规则闭合曲线 |
| 8 | 脚本落点 | 宏/连按坐标是否固定 | 复用落点锚点模型，最大 6px × 强度 |
| 9 | 回放一致性 | 同一段操作是否逐点重复 | 回放库原样重放，属于强特征，只用于复查 |
| 10 | 悬浮窗遮挡标记 | `FLAG_WINDOW_IS_OBSCURED` | 仍为 true，当前架构无法消除 |
| 11 | 虚拟设备标识 | `Identifier / sysfs 路径 / 热插拔` | 仍为 uinput 默认值，待 P1 处理 |
| 12 | 权限组合 | 悬浮窗 + 读应用列表 + 安装 APK + Shizuku | 包名/窗口标题已中性化，组合仍在 |

## 15. 附录 F：已知未解决

- **P1 虚拟设备标识**：`bus=0x0006 / vendor=0x1234 / product=0x5678` 仍是
  uinput 示例默认值，真实面板是 `0x001c/0x0000/0x0000`；`getVendorId()` 是公开
  API，改常量重编即可（步骤见 §10）。
- **P2 遮挡标记**：只要悬浮窗可见且与触摸点重叠，`FLAG_WINDOW_IS_OBSCURED`
  必为 true；`alpha=0` 会导致 NOT_VISIBLE → 输入不派发 → ANR，
  `TOUCH_OCCLUSION_NONE` 在 Android 17 已移除。唯一方向是缩小输入接收窗，
  但必须先把「摇杆几何测量」与「窗口尺寸」解耦，属于独立工程。
- **P3 其它**：宏节奏仍部分依赖用户配置；虚拟设备 Classes 与真实面板不完全
  一致；连点 cadence 仍是区间均匀采样，可改对数正态。

## 16. 附录 G：稳定性自检清单

发版前至少过一遍：

1. `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` 全绿；
2. 冷启动悬浮窗，确认通知栏 4 个按钮（关闭/隐藏/录制/编辑）文字完整；
3. 按下每个按键，确认无残留触点、无按键间连线；
4. 多指同时按 WASD + 开火 + 瞄准，确认三指都生效；
5. 触摸一次屏幕后键鼠仍可用（焦点交接）；
6. 开关一次暂停/编辑，确认 Ctrl+C/V 可用；
7. `dumpsys input | grep -c 'vendor=0x1234'` 为 1，`ps -A | grep keytap` 为 2；
8. 录一段 → 停止 → 回放库 → 回放，确认结束后映射恢复；
9. 旋转屏幕/重启应用，确认按钮位置和摇杆几何正常；
10. 卸载重装后确认没有残留虚拟触摸屏。

