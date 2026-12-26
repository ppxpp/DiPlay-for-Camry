/* L1-244: 在 SMARTPHONEPlayer 内直接按 libipod.so 基址+偏移调用 IpodDeviceManager */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>

#define LOGF "/data/local/tmp/l1_244.log"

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

static uint32_t find_base(const char* n){
    FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0;
    char l[512]; uint32_t bb=0xffffffffu;
    while(fgets(l,sizeof(l),f)){
        if(!strstr(l,n)) continue;
        unsigned long a,b,o; char p[8];
        if(sscanf(l,"%lx-%lx %7s %lx",&a,&b,p,&o)!=4) continue;
        if(o==0 && a<bb) bb=(uint32_t)a;
    }
    fclose(f); return bb==0xffffffffu?0:bb;
}

typedef void* (*GetInstFn)(void);
typedef void  (*InitFn)(void*);
typedef void* (*CreateDevFn)(void*, int);
typedef void* (*FindFn)(void*, int);

static void* run_thread(void* a){
    sleep(1);
    uint32_t base = find_base("/system/lib/libipod.so");
    if(!base) base = find_base("libipod.so");
    jam("libipod base=%08x", base);
    if(!base) return 0;

    GetInstFn  getInst = (GetInstFn)(uintptr_t)(base + 0x2728c + 1);
    InitFn     init    = (InitFn)(uintptr_t)(base + 0x275cc + 1);
    CreateDevFn create = (CreateDevFn)(uintptr_t)(base + 0x273d8 + 1);
    FindFn     find    = (FindFn)(uintptr_t)(base + 0x27368 + 1);
    jam("getInst=%p init=%p create=%p find=%p", getInst, init, create, find);

    void* mgr = getInst();
    jam("manager=%p", mgr);
    if (mgr) {
        if (find) { void* d0=find(mgr,0); jam("before create find(0)=%p", d0); }
        init(mgr);
        jam("initialize returned");
        void* d = create(mgr, 0);
        jam("createDevice(0)=%p", d);
        if (find) { void* d1=find(mgr,0); jam("after create find(0)=%p", d1); }
    }
    jam("done");
    return 0;
}

__attribute__((constructor)) void init(void){
    jam("=== l1_244 loaded pid=%d", getpid());
    pthread_t th; pthread_create(&th,0,run_thread,0);
}
