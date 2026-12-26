/* L1-230: connectmanager 内部 uevent 解析探测（只观察，不改写）
 *  hook GOT:
 *    0x30e50  NetlinkEvent::findParam(char const*) const
 *    0x30e20  NetlinkListener::onDataAvailable(SocketClient*)
 *  目的：确认 uevent 是否到达 connectmanager、被查询的字段与取值、以及事件 action。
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
#include <android/log.h>

#define LOGF "/data/local/tmp/l1_236.log"

static pthread_mutex_t g_lk = PTHREAD_MUTEX_INITIALIZER;
static int g_n = 0;
static void jam(const char* fmt, ...) {
    { char _b[512]; va_list _a; va_start(_a,fmt); vsnprintf(_b,sizeof _b,fmt,_a); va_end(_a);
      __android_log_print(3,"PioneerCM","%s",_b); }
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

static int interested(const char* n) {
    static const char* k[] = {"PRODUCT","DEVPATH","DEVTYPE","INTERFACESUM",
                              "DEVNAME","ACTION","SUBSYSTEM","TYPE","DRIVER"};
    for (unsigned i=0;i<sizeof(k)/sizeof(k[0]);i++) if (!strcmp(n,k[i])) return 1;
    return 0;
}

static const char* my_findParam(void* self, const char* name) {
    const char* r = o_findParam(self, name);
    if (name && interested(name)) {
        int action = -1;
        if (self) action = *(int*)((char*)self + 0xc);
        jam("FP act=%d %-13s = %s", action, name, r ? r : "(null)");
    }
    return r;
}

static void my_onDataAvailable(void* self, void* client) {
    jam("=== onDataAvailable this=%p client=%p", self, client);
    if (o_onDataAvailable) o_onDataAvailable(self, client);
}

static uint32_t find_base(const char* n) {
    FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0;
    char l[512]; uint32_t bb=0xffffffffu;
    while(fgets(l,sizeof(l),f)){
        if(!strstr(l,n)) continue;
        unsigned long s,e,o; char p[8];
        if(sscanf(l,"%lx-%lx %7s %lx",&s,&e,p,&o)!=4) continue;
        if(o==0 && s<bb) bb=(uint32_t)s;
    }
    fclose(f); return bb==0xffffffffu?0:bb;
}

__attribute__((constructor)) void init(void){
    jam("=== l1_230 loaded pid=%d", getpid());
    uint32_t b = find_base("/system/bin/connectmanager");
    jam("base=%08x", b); if(!b) return;

    void* hs = dlopen("libsysutils.so", RTLD_NOW);
    o_findParam = (FindParamFn)dlsym(hs, "_ZN12NetlinkEvent9findParamEPKc");
    o_onDataAvailable = (OnDataAvailFn)dlsym(hs, "_ZN15NetlinkListener15onDataAvailableEP12SocketClient");
    jam("dlsym findParam=%p onDataAvailable=%p", o_findParam, o_onDataAvailable);

    uintptr_t pf = b + 0x30e50, pd = b + 0x30e20;
    if (!o_findParam) o_findParam = (FindParamFn)*(uintptr_t*)pf;
    if (!o_onDataAvailable) o_onDataAvailable = (OnDataAvailFn)*(uintptr_t*)pd;
    jam("orig findParam=%p onDataAvailable=%p", o_findParam, o_onDataAvailable);
    if (!o_findParam) { jam("findParam null, abort"); return; }

    mprotect((void*)(pf & ~0xfffUL), 0x2000, PROT_READ|PROT_WRITE|PROT_EXEC);
    *(uintptr_t*)pf = (uintptr_t)my_findParam;
    if (o_onDataAvailable) *(uintptr_t*)pd = (uintptr_t)my_onDataAvailable;
    jam("hooks installed");
}
