# keytap —— 无 root 的内核级触摸注入辅助程序

`keytap` 是一个 **aarch64 动态链接的小程序**（14,064 字节），由 Shizuku 的 shell
身份（uid 2000）执行，通过 `/dev/uinput` 建立一个**真实的内核输入设备**。应用侧
不再调用 `IInputManager.injectInputEvent`，而是让事件从这块虚拟触摸屏进入系统。

它解决的是「注入痕迹」里最难伪造的三项：

| 字段 | 注入路径 | uinput 路径 | 真实手指 |
| --- | --- | --- | --- |
| `deviceId` | -1（或被重归属为 Virtual） | 系统真实分配 | 真实分配 |
| `devName` | `Virtual` | 与真实面板同名（`fts_ts`） | 面板名 |
| 事件延迟 | 10–30ms | 1–3ms（内核打时间戳） | 1–12ms |

**不需要 root。** `/dev/uinput` 对 shell 可写（SELinux 标签 `u:object_r:uhid_device:s0`），
而 `/dev/input/event*` 对 shell 仍是只读——这就是本方案的能力边界。

---

## 目录

```
tools/keytap/
├── keytap.c            当前随包二进制的源码（app/src/main/assets/keytap 的来源）
├── README.md           本文件
└── legacy/
    └── uinput_ts.c     最早的原型：验证「shell 能不能建触摸屏」
                        仅作存档，不要再用它构建随包二进制
```

随包二进制在 `app/src/main/assets/keytap`。

> ⚠ **必须放 `assets/`，不能放 `jniLibs/`。**
> `app/build.gradle.kts` 里的 AGP 配置是 `extractNativeLibs=false`，
> jniLibs 里的文件不会被打包成可读文件，运行期会报
> `packaged binary missing`。

---

## 构建（已验证可逐字节复现）

```powershell
$ndk = "$env:LOCALAPPDATA\Android\Sdk\ndk\28.0.13004108"
$bin = "$ndk\toolchains\llvm\prebuilt\windows-x86_64\bin"

& "$bin\aarch64-linux-android29-clang.cmd" -O2 -Wall -Wextra `
    -o keytap_dyn keytap.c
```

- 用 NDK **28.0.13004108** + `-O2 -Wall -Wextra` 编出的产物与仓库中的
  `app/src/main/assets/keytap` **SHA-256 完全一致**
  （`89D41889…B30E1C5E`，大小 14,064 字节）。
- 换 NDK 版本后大小/哈希会变，这不是问题；只要 `file`/`readelf` 显示
  aarch64 动态链接、且真机能正常建立设备即可。
- 不需要 `-static`：静态版约 2.1MB，没必要。动态版依赖系统的
  `libc.so / liblog.so`，Android 9+ 上都在。

部署到应用：

```powershell
Copy-Item keytap_dyn D:\2document\00_github\key-sync-enhanced\app\src\main\assets\keytap -Force
```

---

## 运行协议

```
keytap serve <name> <maxX> <maxY>   常驻：stdin 读帧命令，stdout 回 READY / OK
keytap selftest <x> <y> <times>     自检：创建设备并连点若干次
keytap info                         创建设备并打印信息后销毁
```

`serve` 模式每行一帧，直接表达「当前所有触点」的**完整状态**：

```
f <n> <id>:<x>:<y> <id>:<x>:<y> ...
```

由本进程对比上一帧，算出每个 slot 应该按下／移动／抬起，上层不需要实现协议 B。
坐标是面板 **raw** 空间（本机 `fts_ts` 为 1199×2607，对应像素约 1:100），
换算由 Kotlin 侧 `UinputDaemon.toPanelSpace()` 负责，并且要先按屏幕旋转做逆变换。

两个实现细节：

1. 设备创建后 InputReader 约需 **1 秒**才能枚举到，这期间写入的事件会被丢弃。
   因此 `serve` 建完设备先预热，确认可用后才打印 `READY`。
2. 内核会对未变化的 `ABS_MT_POSITION` 去重，所以「只有真正变化的坐标才出现在
   内核事件流里」是正常现象，不是丢事件。

---

## 验证

装好应用、启用内核级注入后：

```bash
# 1. 服务建立设备
adb logcat -s KeytapUserService
#    期望：keytap ready: name=fts_ts raw=1199x2607 uid=2000

# 2. 设备只应存在一个
adb shell dumpsys input | grep -c 'vendor=0x1234'
#    期望：1（大于 1 说明有孤儿进程，见下）

# 3. 进程只应有两行
adb shell ps -A | grep keytap
#    期望：用户服务进程 + keytap serve 子进程

# 4. 注入帧
adb logcat -s UinputDaemon
#    期望：按下 frame ids=[5] → 抬起 frame ids=[] → 换键 frame ids=[7]
```

---

## 已知遗留：设备标识仍是 uinput 示例默认值

`keytap.c` 第 100–109 行：

```c
usetup.id.bustype = BUS_VIRTUAL;   /* 0x0006 */
usetup.id.vendor  = 0x1234;
usetup.id.product = 0x5678;
usetup.id.version = 1;
```

真机面板 `fts_ts` 的标识是：

```
Identifier: bus=0x001c, vendor=0x0000, product=0x0000, version=0x0000
```

`0x1234 / 0x5678` 是**所有 uinput 示例代码的默认值**，等于自己声明「我是软件模拟的」；
而 `InputDevice.getVendorId() / getProductId()` 是公开 API，游戏枚举一遍输入设备就能读到。
这比任何轨迹特征都好读。

改法：把上面四行换成真实值 → 重新编译 → 覆盖 `assets/keytap` → 装机确认
`dumpsys input` 里的 `Identifier` 变成 `bus=0x001c, vendor=0x0000, product=0x0000`。

---

## 孤儿进程与残留设备

Shizuku 的用户服务进程**独立于应用生命周期**。应用卸载重装或进程被杀之后，老的
`<包名>:keytap` 及其 `keytap serve` 子进程会变成 `ppid=1` 的孤儿，一直睡在
`epoll_wait` 里；每个孤儿都持有一个 `/dev/uinput` fd，设备就一直留在输入设备列表里。

实测曾累积到 **11 个**同名 `fts_ts`，全部带 uinput 默认标识——这是比轨迹更显眼的特征。

`KeytapUserService.startDaemon()` 现在会**先清理再建新设备**
（`killStaleSiblings()`：名字是 `keytap` 或以 `:keytap` 结尾、且既不是自己也不是
自己孩子的进程，一律 `kill -9`）。顺序不能反，否则会把自己刚起的进程一起杀掉。

`UinputDaemon.stop()` 也会补发 `MSG_STOP`：只 unbind 不会回收设备，因为设备是
守护进程持有的 fd 建出来的。
