/* L1-232: connectmanager 内伪造 Apple iPod uevent + 自动触发
 *  在 L1-231 基础上增加触发线程：周期性向一个存在的 kobject 写 "add"，
 *  让内核 netlink 广播一条真实 uevent，再由 findParam hook 改写成 2-1.1 Apple 设备。
 *  事件序列（3 条）：
 *    ev1: parseUSBUndefined -> post(src=0xd) -> CM_SourceiPod::setStatus(1)
 *    ev2: parseiPod, DEVNAME=snd/pcmC0D0c -> cardNo
 *    ev3: parseiPod, DEVNAME=hidraw0      -> ready -> post(src=1) -> setStatus(3)
 *         -> notifyConnectStatus -> usb_connect4iPod(src=1,cardNo,hidPath)
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <errno.h>
#include <sys/mman.h>
#include <time.h>

#define LOGF "/data/local/tmp/l1_232.log"
#define FAKE_DEVPATH "/devices/soc0/soc/2100000.aips-bus/2184200.usb/ci_hdrc.1/usb2/2-1/2-1.1"

static pthread_mutex_t g_lk = PTHREAD_MUTEX_INITIALIZER;
static int g_n = 0;
static void jam(const char* fmt, ...) {
    if (g_n > 6000) return;
    FILE* f = fopen(LOGF, "a");
    if (!f) return;
    pthread_mutex_lock(&g_lk);
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
    fprintf(f, "[%ld.%03ld] ", (long)ts.tv_sec, ts.tv_nsec/1000000);
    va_list ap; va_start(ap, fmt); vfprintf(f, fmt, ap); va_end(ap);
    fputc('\n', f);
    g_n++;
    pthread_mutex_unlock(&g_lk);
    fclose(f);
}

typedef const char* (*FindParamFn)(void* self, const char* name);
typedef void (*OnDataAvailFn)(void* self, void* client);
static FindParamFn  o_findParam;
static OnDataAvailFn o_onDataAvailable;
static volatile int g_devname_n = 0;
static volatile int g_evt_n = 0;
static volatile int g_active  = 1;   /* 注入后默认开启伪造 */

static const char* my_findParam(void* self, const char* name) {
    if (!name) return o_findParam(self, name);
    if (!g_active) return o_findParam(self, name);
    int action = -1; if (self) action = *(int*)((char*)self + 0xc);
    if (!strcmp(name, "PRODUCT"))      { jam("ev%d act%d PRODUCT->5ac/12a8/100", g_evt_n, action); return "5ac/12a8/100"; }
    if (!strcmp(name, "DEVPATH"))      { jam("ev%d act%d DEVPATH->fake 2-1.1", g_evt_n, action); return FAKE_DEVPATH; }
    if (!strcmp(name, "DEVTYPE"))      return "usb_device";
    if (!strcmp(name, "INTERFACESUM")) return "1";
    if (!strcmp(name, "ACTION"))       return "add";
    if (!strcmp(name, "SUBSYSTEM"))    return "usb";
    if (!strcmp(name, "DEVNAME")) {
        int n = __sync_fetch_and_add(&g_devname_n, 1);
        const char* v = (n & 1) ? "hidraw0" : "snd/pcmC0D0c";
        jam("ev%d act%d DEVNAME#%d -> %s", g_evt_n, action, n, v);
        if (n >= 1) { g_active = 0; jam("*** fake window closed (2 DEVNAME delivered)"); }
        return v;
    }
    return o_findParam(self, name);
}

static void my_onDataAvailable(void* self, void* client) {
    if (g_active) {
        int e = __sync_fetch_and_add(&g_evt_n, 1) + 1;
        jam("=== event #%d devname_n=%d", e, g_devname_n);
    }
    if (o_onDataAvailable) o_onDataAvailable(self, client);
}

static const char* kTrig[] = {
    "/sys/class/net/lo/uevent",
    "/sys/class/hidraw/hidraw0/uevent",
    "/sys/devices/virtual/switch/switch_it68013_for_uevent/uevent",
    "/sys/class/sound/card0/uevent",
    0
};

static void* trigger_thread(void* arg) {
    sleep(2);
    /* 定时器窗口很短：setStatus(1) 后必须在窗口内补齐 cardNo+hidPath，
       因此 3 条事件用 300ms 节奏连续注入，而不是 2s。 */
    for (int round = 0; round < 8; round++) {
        int ok = 0;
        for (int i = 0; kTrig[i]; i++) {
            int fd = open(kTrig[i], O_WRONLY);
            if (fd < 0) continue;
            int r = write(fd, "add", 3);
            int er = errno;
            close(fd);
            if (r > 0) { jam("trigger r%d %s ok (devname_n=%d)", round, kTrig[i], g_devname_n); ok = 1; break; }
            else jam("trigger r%d %s write failed r=%d errno=%d", round, kTrig[i], r, er);
        }
        if (!ok) jam("trigger r%d no writable kobject", round);
        if (g_devname_n >= 2) { jam("ready: got 2 DEVNAME, stop triggering"); break; }
        usleep(300000);
    }
    jam("trigger thread done evt=%d devname_n=%d", g_evt_n, g_devname_n);
    return 0;
}

static uint32_t find_base(const char* n) {
    FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0;
    char l[512]; uint32_t bb=0;
    while(fgets(l,sizeof(l),f)){
        if(strstr(l,n)){ unsigned long s,e,o; char p[8];
            if(sscanf(l,"%lx-%lx %7s %lx",&s,&e,p,&o)==4 && strstr(l,"r-x")==0 && o==0){ bb=(uint32_t)s; break; }
        }
    }
    fclose(f); return bb;
}

__attribute__((constructor)) void init(void){
    jam("=== l1_232 loaded pid=%d", getpid());
    uint32_t b = find_base("/system/bin/connectmanager");
    jam("base=%08x", b); if(!b) return;

    void* hs = dlopen("libsysutils.so", RTLD_NOW);
    o_findParam      = (FindParamFn)dlsym(hs,  "_ZN12NetlinkEvent9findParamEPKc");
    o_onDataAvailable= (OnDataAvailFn)dlsym(hs,"_ZN15NetlinkListener15onDataAvailableEP12SocketClient");

    uintptr_t pf = b + 0x30e50, pd = b + 0x30e20;
    if (!o_findParam)       o_findParam = (FindParamFn)*(uintptr_t*)pf;
    if (!o_onDataAvailable) o_onDataAvailable = (OnDataAvailFn)*(uintptr_t*)pd;
    jam("orig findParam=%p onDataAvailable=%p", o_findParam, o_onDataAvailable);
    if (!o_findParam) { jam("findParam null, abort"); return; }

    mprotect((void*)(pf & ~0xfffUL), 0x2000, PROT_READ|PROT_WRITE|PROT_EXEC);
    *(uintptr_t*)pf = (uintptr_t)my_findParam;
    if (o_onDataAvailable) *(uintptr_t*)pd = (uintptr_t)my_onDataAvailable;
    jam("hooks installed");

    pthread_t th; pthread_create(&th, 0, trigger_thread, 0);
    jam("trigger thread started");
}
