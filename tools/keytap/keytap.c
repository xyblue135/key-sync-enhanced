/*
 * keytap —— 通过 /dev/uinput 提供内核级触摸注入（不依赖 root，仅需 shell 身份）。
 *
 * 设计要点：
 * 1. 设备在进程启动时创建一次并长期保活。InputReader 枚举新设备约需 1 秒，
 *    在此期间写入的事件会被丢弃，因此创建后先预热，再打印 READY。
 * 2. 命令走 stdin，一行一帧，直接表达"当前所有触点"的完整状态：
 *        f <n> <id>:<x>:<y> <id>:<x>:<y> ...
 *    由本进程对比上一帧算出每个 slot 的按下/移动/抬起，避免上层重复实现协议 B。
 * 3. 坐标使用面板 raw 空间。调用方负责把像素换算成 raw。
 * 4. 内核会对未变化的 ABS_MT_POSITION 去重，因此只有真正变化的坐标才会出现在
 *    内核事件流里——这是正常现象，不是丢事件。
 *
 * 用法：
 *    keytap serve <name> <maxX> <maxY>     常驻，stdin 读帧命令，stdout 回 READY / OK
 *    keytap selftest <x> <y> <times>       自检：创建设备并连点若干次
 *    keytap info                           创建设备并打印信息后销毁
 */
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <linux/input.h>
#include <linux/uinput.h>

/* 16 个 slot，与上层 EventManager 的 maxPointers 一致。
   旧值 10 会让「同时按住的按键数超过 10」时新触点被静默丢弃（表现为某个键偶尔不响应）。 */
#define MAX_SLOTS 16

static int fd = -1;
/* slot -> 逻辑触点 id；-1 表示该 slot 空闲 */
static int slot_owner[MAX_SLOTS];
/* 上一帧各 slot 的坐标，用于跳过未变化的写入 */
static int slot_x[MAX_SLOTS];
static int slot_y[MAX_SLOTS];
static int next_tracking = 1;

static void msleep(long ms) {
    struct timespec ts;
    ts.tv_sec = ms / 1000;
    ts.tv_nsec = (ms % 1000) * 1000000L;
    nanosleep(&ts, NULL);
}

static int emit(int type, int code, int value) {
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = (unsigned short) type;
    ev.code = (unsigned short) code;
    ev.value = value;
    ssize_t n = write(fd, &ev, sizeof(ev));
    if (n != (ssize_t) sizeof(ev)) {
        fprintf(stderr, "write type=%d code=%d value=%d -> %zd (%s)\n",
                type, code, value, n, strerror(errno));
        return -1;
    }
    return 0;
}

static int setup_abs(int axis, int min, int max) {
    if (ioctl(fd, UI_SET_ABSBIT, axis) < 0) return -1;
    /* UI_SET_ABSBIT 只声明轴存在；范围必须用 UI_ABS_SETUP 写入，
       否则 getevent 里 max=0，坐标无法表达，系统也不会当成触摸屏。 */
    struct uinput_abs_setup setup;
    memset(&setup, 0, sizeof(setup));
    setup.code = (unsigned short) axis;
    setup.absinfo.minimum = min;
    setup.absinfo.maximum = max;
    return ioctl(fd, UI_ABS_SETUP, &setup) < 0 ? -1 : 0;
}

/*
 * 创建设备并预热。返回 0 成功。
 * name 为空时使用默认名。maxX/maxY 为面板 raw 坐标上限。
 */
static int create_device(const char *name, int max_x, int max_y) {
    fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) {
        fprintf(stderr, "open /dev/uinput failed: %s\n", strerror(errno));
        return -1;
    }

    if (ioctl(fd, UI_SET_EVBIT, EV_KEY) < 0) { perror("UI_SET_EVBIT EV_KEY"); return -1; }
    if (ioctl(fd, UI_SET_EVBIT, EV_ABS) < 0) { perror("UI_SET_EVBIT EV_ABS"); return -1; }
    if (ioctl(fd, UI_SET_EVBIT, EV_SYN) < 0) { perror("UI_SET_EVBIT EV_SYN"); return -1; }
    if (ioctl(fd, UI_SET_KEYBIT, BTN_TOUCH) < 0) { perror("UI_SET_KEYBIT BTN_TOUCH"); return -1; }

    /* INPUT_PROP_DIRECT 声明"直接接触"设备。不设会被当成鼠标/触摸板处理。 */
    if (ioctl(fd, UI_SET_PROPBIT, INPUT_PROP_DIRECT) < 0) {
        perror("UI_SET_PROPBIT INPUT_PROP_DIRECT");
        return -1;
    }

    if (setup_abs(ABS_MT_SLOT, 0, MAX_SLOTS - 1) < 0) { perror("ABS_MT_SLOT"); return -1; }
    if (setup_abs(ABS_MT_TRACKING_ID, 0, 65535) < 0) { perror("ABS_MT_TRACKING_ID"); return -1; }
    if (setup_abs(ABS_MT_POSITION_X, 0, max_x) < 0) { perror("ABS_MT_POSITION_X"); return -1; }
    if (setup_abs(ABS_MT_POSITION_Y, 0, max_y) < 0) { perror("ABS_MT_POSITION_Y"); return -1; }

    struct uinput_setup usetup;
    memset(&usetup, 0, sizeof(usetup));
    /* 与真实面板对齐（本机 fts_ts 实测 bus=0x001c vendor=0x0000 product=0x0000
       version=0x0000）。uinput 示例代码的默认值 bus=0x0006/0x1234/0x5678 是一个
       公开可见的「我是软件模拟」标签：InputDevice.getVendorId()/getProductId()
       是普通公开 API，枚举一遍输入设备就能看到。bus 0x1c = BUS_SPI，真实触摸屏
       走 SPI 很常见。 */
    usetup.id.bustype = 0x001c;
    usetup.id.vendor = 0x0000;
    usetup.id.product = 0x0000;
    usetup.id.version = 0x0000;
    const char *use_name = (name && name[0]) ? name : "keytap";
    strncpy(usetup.name, use_name, UINPUT_MAX_NAME_SIZE - 1);

    if (ioctl(fd, UI_DEV_SETUP, &usetup) < 0) { perror("UI_DEV_SETUP"); return -1; }
    if (ioctl(fd, UI_DEV_CREATE) < 0) { perror("UI_DEV_CREATE"); return -1; }

    for (int i = 0; i < MAX_SLOTS; i++) {
        slot_owner[i] = -1;
        slot_x[i] = -1;
        slot_y[i] = -1;
    }

    /* 给 InputReader 约 1 秒完成枚举；过早写入的事件会被丢弃。 */
    msleep(1000);
    return 0;
}

static void destroy_device(void) {
    if (fd >= 0) {
        ioctl(fd, UI_DEV_DESTROY);
        close(fd);
        fd = -1;
    }
}

/* 把当前帧的触点集合写入内核：新增按下、坐标变化、消失抬起。
 *
 * 顺序很关键：**先抬起已经消失的触点，再新增**。
 * 旧实现把「抬起」放在最后，于是同一帧里「C 抬起 + H 按下」时，上层还没发出释放帧，
 * 新触点就可能拿到刚空出来的 slot；内核只看到这个 slot 的坐标从 C 跳到了 H，
 * 判定为同一根手指移动——轨迹上就是一条跨越屏幕的长线。
 * 先抬后按可以让每次新增都拿到 tracking_id 全新的 slot。
 */
static void apply_frame(const int *ids, const int *xs, const int *ys, int count) {
    int used[MAX_SLOTS];
    for (int i = 0; i < MAX_SLOTS; i++) used[i] = 0;

    /* 1. 标记本帧仍然存在的触点占用的 slot */
    for (int i = 0; i < count; i++) {
        for (int s = 0; s < MAX_SLOTS; s++) {
            if (slot_owner[s] == ids[i]) { used[s] = 1; break; }
        }
    }

    /* 2. 抬起已消失的触点（必须排在新增之前，见函数头注释） */
    for (int s = 0; s < MAX_SLOTS; s++) {
        if (slot_owner[s] != -1 && !used[s]) {
            emit(EV_ABS, ABS_MT_SLOT, s);
            emit(EV_ABS, ABS_MT_TRACKING_ID, -1);
            slot_owner[s] = -1;
            slot_x[s] = -1;
            slot_y[s] = -1;
        }
    }

    /* 3. 更新仍存在的触点坐标 */
    for (int i = 0; i < count; i++) {
        for (int s = 0; s < MAX_SLOTS; s++) {
            if (slot_owner[s] == ids[i]) {
                /* 内核会去重未变化的坐标，这里主动跳过以减少无效写入 */
                if (slot_x[s] != xs[i] || slot_y[s] != ys[i]) {
                    emit(EV_ABS, ABS_MT_SLOT, s);
                    emit(EV_ABS, ABS_MT_POSITION_X, xs[i]);
                    emit(EV_ABS, ABS_MT_POSITION_Y, ys[i]);
                    slot_x[s] = xs[i];
                    slot_y[s] = ys[i];
                }
                break;
            }
        }
    }

    /* 4. 新出现的触点找空 slot 按下 */
    for (int i = 0; i < count; i++) {
        int found = 0;
        for (int s = 0; s < MAX_SLOTS; s++) {
            if (slot_owner[s] == ids[i]) { found = 1; break; }
        }
        if (found) continue;
        for (int s = 0; s < MAX_SLOTS; s++) {
            if (slot_owner[s] == -1) {
                slot_owner[s] = ids[i];
                slot_x[s] = xs[i];
                slot_y[s] = ys[i];
                emit(EV_ABS, ABS_MT_SLOT, s);
                emit(EV_ABS, ABS_MT_TRACKING_ID, next_tracking++);
                if (next_tracking > 60000) next_tracking = 1;
                emit(EV_ABS, ABS_MT_POSITION_X, xs[i]);
                emit(EV_ABS, ABS_MT_POSITION_Y, ys[i]);
                used[s] = 1;
                break;
            }
        }
    }

    /* 4. BTN_TOUCH 跟随"是否有触点"，再统一 SYN */
    emit(EV_KEY, BTN_TOUCH, count > 0 ? 1 : 0);
    emit(EV_SYN, SYN_REPORT, 0);
}

static int serve(int max_x, int max_y, const char *name) {
    if (create_device(name, max_x, max_y) < 0) return 10;
    printf("READY %s %d %d\n", (name && name[0]) ? name : "keytap", max_x, max_y);
    fflush(stdout);

    char line[4096];
    int ids[MAX_SLOTS], xs[MAX_SLOTS], ys[MAX_SLOTS];

    while (fgets(line, sizeof(line), stdin)) {
        if (line[0] == 'q') break;
        if (line[0] != 'f') continue;

        int count = 0;
        char *p = line + 1;
        /* 格式：f <n> <id>:<x>:<y> ...  n 仅作校验，实际按解析到的数量处理 */
        while (*p == ' ') p++;
        /* 跳过数量字段 */
        while (*p && *p != ' ') p++;
        while (*p == ' ') p++;

        while (*p && count < MAX_SLOTS) {
            int id = 0, x = 0, y = 0;
            int got = sscanf(p, "%d:%d:%d", &id, &x, &y);
            if (got != 3) break;
            ids[count] = id;
            xs[count] = x;
            ys[count] = y;
            count++;
            /* 跳到下一个空格 */
            while (*p && *p != ' ') p++;
            while (*p == ' ') p++;
        }

        apply_frame(ids, xs, ys, count);
        printf("OK\n");
        fflush(stdout);
    }

    /* stdin 关闭：抬起所有触点并销毁设备 */
    {
        int none = 0;
        apply_frame(&none, &none, &none, 0);
    }
    destroy_device();
    return 0;
}

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: %s serve <name> <maxX> <maxY> | info | selftest <x> <y> <n>\n", argv[0]);
        return 2;
    }

    const char *cmd = argv[1];

    if (strcmp(cmd, "serve") == 0) {
        const char *name = argc >= 3 ? argv[2] : "";
        int max_x = argc >= 4 ? atoi(argv[3]) : 119999;
        int max_y = argc >= 5 ? atoi(argv[4]) : 260799;
        return serve(max_x, max_y, name);
    }

    if (strcmp(cmd, "info") == 0) {
        int max_x = 119999, max_y = 260799;
        if (create_device("", max_x, max_y) < 0) return 10;
        printf("device created %dx%d\n", max_x, max_y);
        fflush(stdout);
        msleep(200);
        destroy_device();
        return 0;
    }

    if (strcmp(cmd, "selftest") == 0) {
        int max_x = 119999, max_y = 260799;
        if (create_device("", max_x, max_y) < 0) return 10;
        int x = argc >= 3 ? atoi(argv[2]) : 60000;
        int y = argc >= 4 ? atoi(argv[3]) : 130000;
        int times = argc >= 5 ? atoi(argv[4]) : 5;
        for (int i = 0; i < times; i++) {
            int one_id[1] = { 1 };
            int one_x[1] = { x + i * 1000 };
            int one_y[1] = { y };
            apply_frame(one_id, one_x, one_y, 1);
            msleep(70);
            apply_frame(one_id, one_x, one_y, 0);
            msleep(600);
        }
        destroy_device();
        return 0;
    }

    fprintf(stderr, "unknown command: %s\n", cmd);
    return 2;
}