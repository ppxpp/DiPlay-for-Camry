/* L1-231: connectmanager 内伪造 Apple iPod uevent（改写 findParam 返回值）
 *  - PRODUCT      -> 5ac/12a8/100           (Apple VID/PID，getDeviceType 判定 iPod)
 *  - DEVPATH      -> .../usb2/2-1/2-1.1     (USB2 端口，决定 parser 与 m_ConnectionType==2)
 *  - DEVTYPE      -> usb_device
 *  - INTERFACESUM -> 1                       (跳过"设备级 add 直接 return"分支)
 *  - ACTION       -> add
 *  - SUBSYSTEM    -> usb
 *  - DEVNAME      -> 交替 snd/pcmC0D0c / hidraw0
 *                    (parseiPod 需要 cardNo + hidPath 两个都到齐才 ready)
 * 其它字段一律透传。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#include <sys/mman.h>
#include <time.h>

#define LOGF "/data/local/tmp/l1_231.log"
#define FAKE_DEVPATH "/devices/soc0/soc/2100000.aips-bus/2184200.usb/ci_hdrc.1/usb2/2-1/2-1.1"

static pthread_mutex_t g_lk = PTHREAD_MUTEX_INITIALIZER;
static int g_n = 0;
static void jam(const char* fmt, ...) {
    if (g_n > 4000) return;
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

static const char* my_findParam(void* self, const char* name) {
    if (!name) return o_findParam(self, name);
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
        return v;
    }
    return o_findParam(self, name);
}

static void my_onDataAvailable(void* self, void* client) {
    int e = __sync_fetch_and_add(&g_evt_n, 1) + 1;
    jam("=== event #%d devname_n=%d", e, g_devname_n);
    if (o_onDataAvailable) o_onDataAvailable(self, client);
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
    jam("=== l1_231 loaded pid=%d", getpid());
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
}
