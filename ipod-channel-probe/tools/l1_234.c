/* L1-234: 在 connectmanager 内直接投递原生 CM_DeviceRequest，复现真机 iPod 接入的两段式请求：
 *   1) sourceType=0xd(USB undefined)  -> CM_SourceiPod::setStatus(1)（启动就绪定时器）
 *   2) sourceType=1(iPod), cardNo+hidPath -> setStatus(3) -> notifyConnectStatus
 *      -> SmartPhoneDeviceService::usb_connect4iPod(src,cardNo,hidPath)
 * 为覆盖端口不确定性，connType=2(USB2) 与 1(USB1) 交替尝试。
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

#define LOGF "/data/local/tmp/l1_234.log"
#define FAKE_HID "/dev/hidraw0"
#define FAKE_CARD 0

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

typedef void* (*NewFn)(unsigned int);
typedef void  (*CtorFn)(void*);
typedef int   (*SetToCstrFn)(void*, const char*);
typedef void* (*GetHolderFn)(void);
typedef void  (*PostFn)(void*, void*);

static uint32_t base = 0;
static NewFn o_new; static CtorFn o_ctor; static SetToCstrFn o_setto;
static GetHolderFn o_getq; static PostFn o_post;
static void* g_queue;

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

static void emit_one(int connType, int src, int withHid) {
    if (!g_queue) return;
    void* req = o_new(0x118);
    if (!req) return;
    memset(req, 0, 0x118);
    o_ctor(req);
    *(int*)((char*)req + 0x0c) = 1;        /* action ADD */
    *(int*)((char*)req + 0x10) = src;      /* 0xd 或 1 */
    *(int*)((char*)req + 0x14) = connType; /* 2=USB2,1=USB1 */
    if (withHid) {
        *(int*)((char*)req + 0x28) = FAKE_CARD;
        *(int*)((char*)req + 0x2c) = 0x5ac;
        *(int*)((char*)req + 0x30) = 0x12a8;
        o_setto((char*)req + 0x38, FAKE_HID);
    }
    o_post(g_queue, req);
    jam("post conn=%d src=%d%s req=%p", connType, src, withHid ? " +card/hid" : "", req);
}

static void* run_thread(void* a) {
    sleep(2);
    void* holder = o_getq ? o_getq() : 0;
    g_queue = holder ? *(void**)holder : 0;
    jam("holder=%p queue=%p", holder, g_queue);
    if (!g_queue) { jam("queue null -> ConnectManagerThread not constructed"); return 0; }

    for (int i = 0; i < 6; i++) {
        int ct = (i & 1) ? 1 : 2;
        emit_one(ct, 0x0d, 0);
        usleep(250000);
        emit_one(ct, 1, 1);
        usleep(250000);
    }
    jam("done");
    return 0;
}

__attribute__((constructor)) void init(void) {
    jam("=== l1_234 loaded pid=%d", getpid());
    base = find_base("/system/bin/connectmanager");
    jam("base=%08x", base); if (!base) return;
    o_new   = (NewFn)dlsym(RTLD_DEFAULT, "_Znwj");
    o_setto = (SetToCstrFn)dlsym(RTLD_DEFAULT, "_ZN7android7String85setToEPKc");
    o_ctor  = (CtorFn)(uintptr_t)((base + 0x1d8d0) | 1);
    o_getq  = (GetHolderFn)(uintptr_t)((base + 0x21b88) | 1);
    o_post  = (PostFn)(uintptr_t)((base + 0x21de4) | 1);
    jam("new=%p setTo=%p ctor=%p getq=%p post=%p", o_new, o_setto, o_ctor, o_getq, o_post);
    pthread_t th; pthread_create(&th, 0, run_thread, 0);
}
