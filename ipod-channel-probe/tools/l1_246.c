/* L1-246: SMARTPHONEPlayer 内直调 usb_connect4iPod + IpodDeviceManager.createDevice */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>

#define LOGF "/data/local/tmp/l1_246.log"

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

typedef void** (*SelfFn)(void);
typedef int    (*Conn4Fn)(void*, int, int, const char*, int);
typedef void*  (*GetInstFn)(void);
typedef void   (*InitFn)(void*);
typedef void*  (*CreateDevFn)(void*, int);
typedef void*  (*FindFn)(void*, int);

static void* run_thread(void* a){
    sleep(1);
    uint32_t spd_b = find_base("libSmartPhoneDeviceService.so");
    uint32_t ipod_b = find_base("libipod.so");
    jam("spd_base=%08x ipod_base=%08x", spd_b, ipod_b);
    if(!spd_b || !ipod_b) return 0;

    SelfFn     self   = (SelfFn)(uintptr_t)(spd_b + 0xd66c + 1);
    Conn4Fn    conn4  = (Conn4Fn)(uintptr_t)(spd_b + 0xdc90 + 1);
    GetInstFn  getInst= (GetInstFn)(uintptr_t)(ipod_b + 0x2728c + 1);
    InitFn     init   = (InitFn)(uintptr_t)(ipod_b + 0x275cc + 1);
    CreateDevFn create= (CreateDevFn)(uintptr_t)(ipod_b + 0x273d8 + 1);
    FindFn     find   = (FindFn)(uintptr_t)(ipod_b + 0x27368 + 1);

    void** sp_ref = self();
    void* spd = sp_ref ? *sp_ref : 0;
    jam("self=%p spd=%p", sp_ref, spd);
    if (spd) {
        int r = conn4(spd, 0, 0, "/dev/hidraw0", 1);
        jam("usb_connect4iPod(0,0,/dev/hidraw0,1)=%d", r);
    }
    void* mgr = getInst();
    jam("mgr=%p", mgr);
    if (mgr) {
        jam("find(0) before=%p", find(mgr,0));
        init(mgr);
        jam("initialize done");
        void* d = create(mgr, 0);
        jam("createDevice(0)=%p", d);
        jam("find(0) after=%p", find(mgr,0));
    }
    jam("done");
    return 0;
}

__attribute__((constructor)) void init(void){
    jam("=== l1_246 loaded pid=%d", getpid());
    pthread_t th; pthread_create(&th,0,run_thread,0);
}
