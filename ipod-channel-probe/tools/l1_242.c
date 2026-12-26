/* L1-242: 在 SMARTPHONEPlayer 内补 IpodDeviceManager 初始化 + createDevice(0)
 * 前提：connectmanager 已走完 usb_connect4iPod（connected[0]=1）。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#include <time.h>

#define LOGF "/data/local/tmp/l1_242.log"

static pthread_mutex_t g_lk = PTHREAD_MUTEX_INITIALIZER;
static int g_n=0;
static void jam(const char* fmt,...){
    if(g_n>2000) return;
    FILE* f=fopen(LOGF,"a"); if(!f) return;
    pthread_mutex_lock(&g_lk);
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC,&ts);
    fprintf(f,"[%ld.%03ld] ",(long)ts.tv_sec,ts.tv_nsec/1000000);
    va_list ap; va_start(ap,fmt); vfprintf(f,fmt,ap); va_end(ap);
    fputc('\n',f); g_n++;
    pthread_mutex_unlock(&g_lk); fclose(f);
}

typedef void* (*GetInstFn)(void);
typedef void  (*InitFn)(void*);
typedef void* (*CreateDevFn)(void*, int);
typedef void* (*FindFn)(void*, int);

static void* run_thread(void* a){
    sleep(1);
    void* h = dlopen("libipod.so", RTLD_NOW);
    jam("dlopen libipod h=%p err=%s", h, h?"-":dlerror());
    if (!h) return 0;

    GetInstFn  getInst = (GetInstFn)dlsym(h, "_ZN14media_lib_ipod17IpodDeviceManager11getInstanceEv");
    InitFn     init    = (InitFn)dlsym(h, "_ZN14media_lib_ipod17IpodDeviceManager10initializeEv");
    CreateDevFn create = (CreateDevFn)dlsym(h, "_ZN14media_lib_ipod17IpodDeviceManager12createDeviceEi");
    FindFn     find    = (FindFn)dlsym(h, "_ZN14media_lib_ipod17IpodDeviceManager17findByDeviceIndexEi");
    jam("syms getInst=%p init=%p create=%p find=%p", getInst, init, create, find);

    if (getInst) {
        void* mgr = getInst();
        jam("manager=%p", mgr);
        if (mgr && init) { init(mgr); jam("initialize done"); }
        if (mgr && find) {
            void* d0 = find(mgr, 0);
            jam("findByDeviceIndex(0)=%p", d0);
        }
        if (mgr && create) {
            void* d = create(mgr, 0);
            jam("createDevice(0)=%p", d);
            if (find) jam("after create find(0)=%p", find(mgr, 0));
        }
    }
    jam("done");
    return 0;
}

__attribute__((constructor)) void init(void){
    jam("=== l1_242 loaded pid=%d", getpid());
    pthread_t th; pthread_create(&th,0,run_thread,0);
}
