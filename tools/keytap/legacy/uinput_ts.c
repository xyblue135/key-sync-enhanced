/*
 * uinput_ts —— 用 /dev/uinput 创建一个虚拟触摸屏，并从 stdin 接收指令注入触摸。
 *
 * 目的：验证「不 root、仅靠 shell(uid 2000) 身份」能否在 Android 17 上
 * 创建内核级输入设备。如果可行，注入事件的 deviceId / 时间戳 / 历史采样
 * 都将由内核与 InputReader 产生，而不是由应用层伪造。
 *
 * 用法：
 *   uinput_ts info                     打印建好的设备信息后退出
 *   uinput_ts tap X Y [holdMs]         单击一次
 *   uinput_ts swipe X1 Y1 X2 Y2 [ms]   直线滑动
 *   uinput_ts hold X Y                 按下不抬（配合外部 kill）
 *
 * 屏幕坐标使用内核坐标空间；建设备时按传入的 maxX/maxY 设定范围。
 * 编译：aarch64-linux-android<API>-clang -O2 -o uinput_ts uinput_ts.c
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

/* 命令行参数按"屏幕像素"给出，内部要换算到设备的原始坐标空间。
   面板 raw 空间是 SCALE 倍于像素（实测 fts_ts: 1200x2608 -> 119999x260799）。 */
#define PX_SCALE 100

static int px_to_raw_x(int px) { return px * PX_SCALE; }
static int px_to_raw_y(int py) { return py * PX_SCALE; }

static int fd = -1;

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
    if (getenv("UINPUT_VERBOSE")) {
        fprintf(stderr, "emit type=%d code=%d value=%d\n", type, code, value);
    }
    return 0;
}

static int sync_report(void) {
    return emit(EV_SYN, SYN_REPORT, 0);
}

/* 按下：协议 B，slot 0，分配 tracking id */
static void touch_down(int x, int y) {
    emit(EV_ABS, ABS_MT_SLOT, 0);
    emit(EV_ABS, ABS_MT_TRACKING_ID, 1);
    emit(EV_ABS, ABS_MT_POSITION_X, x);
    emit(EV_ABS, ABS_MT_POSITION_Y, y);
    emit(EV_KEY, BTN_TOUCH, 1);
    sync_report();
}

static void touch_move(int x, int y) {
    emit(EV_ABS, ABS_MT_POSITION_X, x);
    emit(EV_ABS, ABS_MT_POSITION_Y, y);
    sync_report();
}

static void touch_up(void) {
    emit(EV_ABS, ABS_MT_SLOT, 0);
    emit(EV_ABS, ABS_MT_TRACKING_ID, -1);
    emit(EV_KEY, BTN_TOUCH, 0);
    sync_report();
}

static int setup_abs(int axis, int min, int max) {
    if (ioctl(fd, UI_SET_ABSBIT, axis) < 0) {
        fprintf(stderr, "UI_SET_ABSBIT(%d) failed: %s\n", axis, strerror(errno));
        return -1;
    }
    /* UI_SET_ABSBIT 只声明轴存在；范围必须通过 UI_ABS_SETUP 写入，
       否则 getevent 里 max=0，坐标无法表达，系统也不会当成触摸屏。 */
    struct uinput_abs_setup abs_setup;
    memset(&abs_setup, 0, sizeof(abs_setup));
    abs_setup.code = (unsigned short) axis;
    abs_setup.absinfo.minimum = min;
    abs_setup.absinfo.maximum = max;
    abs_setup.absinfo.fuzz = 0;
    abs_setup.absinfo.flat = 0;
    abs_setup.absinfo.resolution = 0;
    if (ioctl(fd, UI_ABS_SETUP, &abs_setup) < 0) {
        fprintf(stderr, "UI_ABS_SETUP(%d) failed: %s\n", axis, strerror(errno));
        return -1;
    }
    return 0;
}

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: %s info|tap|swipe|hold ...\n", argv[0]);
        return 2;
    }

    int max_x = 119999;
    int max_y = 260799;
    const char *name = "screenhelper-ts";

    fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) {
        fprintf(stderr, "open /dev/uinput failed: %s\n", strerror(errno));
        return 3;
    }

    if (ioctl(fd, UI_SET_EVBIT, EV_KEY) < 0) { perror("UI_SET_EVBIT EV_KEY"); return 4; }
    if (ioctl(fd, UI_SET_EVBIT, EV_ABS) < 0) { perror("UI_SET_EVBIT EV_ABS"); return 4; }
    if (ioctl(fd, UI_SET_EVBIT, EV_SYN) < 0) { perror("UI_SET_EVBIT EV_SYN"); return 4; }
    if (ioctl(fd, UI_SET_KEYBIT, BTN_TOUCH) < 0) { perror("UI_SET_KEYBIT BTN_TOUCH"); return 4; }

    /* INPUT_PROP_DIRECT：声明这是"直接接触"类设备（触摸屏），不设的话
       InputReader 会把它当鼠标/触摸板处理，坐标语义完全不同。 */
    if (ioctl(fd, UI_SET_PROPBIT, INPUT_PROP_DIRECT) < 0) {
        perror("UI_SET_PROPBIT INPUT_PROP_DIRECT");
        return 4;
    }

    if (setup_abs(ABS_MT_SLOT, 0, 9) < 0) return 5;
    if (setup_abs(ABS_MT_TRACKING_ID, 0, 65535) < 0) return 5;
    if (setup_abs(ABS_MT_POSITION_X, 0, max_x) < 0) return 5;
    if (setup_abs(ABS_MT_POSITION_Y, 0, max_y) < 0) return 5;

    struct uinput_setup usetup;
    memset(&usetup, 0, sizeof(usetup));
    usetup.id.bustype = BUS_VIRTUAL;
    usetup.id.vendor = 0x1234;
    usetup.id.product = 0x5678;
    usetup.id.version = 1;
    strncpy(usetup.name, name, UINPUT_MAX_NAME_SIZE - 1);
    usetup.ff_effects_max = 0;

    if (ioctl(fd, UI_DEV_SETUP, &usetup) < 0) {
        perror("UI_DEV_SETUP");
        return 6;
    }
    if (ioctl(fd, UI_DEV_CREATE) < 0) {
        perror("UI_DEV_CREATE");
        return 7;
    }
    /* 等 InputReader 枚举到新设备。太短会在设备注册完成前丢事件。 */
    msleep(1200);

    const char *cmd = argv[1];

    if (strcmp(cmd, "info") == 0) {
        printf("device created: name=%s maxX=%d maxY=%d\n", name, max_x, max_y);
        fflush(stdout);
        msleep(300);
        ioctl(fd, UI_DEV_DESTROY);
        close(fd);
        return 0;
    }

    if (strcmp(cmd, "raw") == 0 && argc >= 5) {
        /* raw TYPE CODE VALUE —— 直接写一条事件，用于排查内核丢弃了哪类事件 */
        int type = atoi(argv[2]);
        int code = atoi(argv[3]);
        int value = atoi(argv[4]);
        int rc = emit(type, code, value);
        emit(EV_SYN, SYN_REPORT, 0);
        printf("raw type=%d code=%d value=%d rc=%d\n", type, code, value, rc);
        fflush(stdout);
        msleep(500);
        ioctl(fd, UI_DEV_DESTROY);
        close(fd);
        return 0;
    }

    if (strcmp(cmd, "loop") == 0) {
        /* 持续存活并周期点击，方便外部同时用 getevent 观察。
           坐标每次变化，排除"内核去重"的干扰。 */
        int x0 = px_to_raw_x(argc >= 3 ? atoi(argv[2]) : 600);
        int y0 = px_to_raw_y(argc >= 4 ? atoi(argv[3]) : 1300);
        printf("looping around %d,%d\n", x0, y0);
        fflush(stdout);
        for (int i = 0;; i++) {
            int x = x0 + (i % 40) * 1000;
            int y = y0 + (i % 40) * 1000;
            touch_down(x, y);
            msleep(70);
            touch_up();
            msleep(800);
        }
    }

    if (strcmp(cmd, "selftest") == 0) {
        /* 持续存活并周期性点击：给 InputReader 充分时间枚举设备，
           同时方便外部用 getevent / logcat 对照。 */
        int x = px_to_raw_x(argc >= 3 ? atoi(argv[2]) : 600);
        int y = px_to_raw_y(argc >= 4 ? atoi(argv[3]) : 1300);
        int times = argc >= 5 ? atoi(argv[4]) : 8;
        printf("selftest at %d,%d x%d\n", x, y, times);
        fflush(stdout);
        for (int i = 0; i < times; i++) {
            touch_down(x, y);
            msleep(70);
            touch_up();
            printf("tap %d\n", i + 1);
            fflush(stdout);
            msleep(700);
        }
        msleep(300);
        ioctl(fd, UI_DEV_DESTROY);
        close(fd);
        return 0;
    }

    if (strcmp(cmd, "tap") == 0 && argc >= 4) {
        int x = px_to_raw_x(atoi(argv[2]));
        int y = px_to_raw_y(atoi(argv[3]));
        int hold = argc >= 5 ? atoi(argv[4]) : 60;
        touch_down(x, y);
        msleep(hold);
        touch_up();
        printf("tap %d,%d hold=%dms\n", x, y, hold);
        fflush(stdout);
        msleep(200);
        ioctl(fd, UI_DEV_DESTROY);
        close(fd);
        return 0;
    }

    if (strcmp(cmd, "swipe") == 0 && argc >= 6) {
        int x1 = px_to_raw_x(atoi(argv[2])), y1 = px_to_raw_y(atoi(argv[3]));
        int x2 = px_to_raw_x(atoi(argv[4])), y2 = px_to_raw_y(atoi(argv[5]));
        int dur = argc >= 7 ? atoi(argv[6]) : 300;
        int steps = 20;
        touch_down(x1, y1);
        for (int i = 1; i <= steps; i++) {
            msleep(dur / steps);
            touch_move(x1 + (x2 - x1) * i / steps, y1 + (y2 - y1) * i / steps);
        }
        touch_up();
        printf("swipe %d,%d -> %d,%d\n", x1, y1, x2, y2);
        fflush(stdout);
        msleep(200);
        ioctl(fd, UI_DEV_DESTROY);
        close(fd);
        return 0;
    }

    if (strcmp(cmd, "hold") == 0 && argc >= 4) {
        int x = px_to_raw_x(atoi(argv[2]));
        int y = px_to_raw_y(atoi(argv[3]));
        touch_down(x, y);
        printf("holding at %d,%d; kill to release\n", x, y);
        fflush(stdout);
        for (;;) {
            msleep(200);
            touch_move(x, y);
        }
    }

    fprintf(stderr, "unknown command: %s\n", cmd);
    ioctl(fd, UI_DEV_DESTROY);
    close(fd);
    return 2;
}