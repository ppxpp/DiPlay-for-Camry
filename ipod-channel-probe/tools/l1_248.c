/* L1-248: 直接读 IpodDeviceManager::m_self，避免 getInstance 首次构造时 MediaManager::create 阻塞 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>

#define LOGF "/data/local/tmp/l1_248.log"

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

typedef void* (*CreateDevFn)(void*, int);
typedef void* (*FindFn)(void*, int);
typedef void  (*InitFn)(void*);
typedef void  (*GetInstFn)(void);

static void* run_thread(void* a){
    sleep(1);
    uint32_t b = find_base("libipod.so");
    jam("libipod base=%08x", b);
    if(!b) return 0;

    void* m_self = *(void**)(uintptr_t)(b + 0x4d0c0);
    void* m_media = *(void**)(uintptr_t)(b + 0x4d0c4);
    jam("m_self=%p mMediaManager=%p", m_self, m_media);

    CreateDevFn create = (CreateDevFn)(uintptr_t)(b + 0x273d8 + 1);
    FindFn     find   = (FindFn)(uintptr_t)(b + 0x27368 + 1);
    InitFn     init   = (InitFn)(uintptr_t)(b + 0x275cc + 1);
    GetInstFn  getInst= (GetInstFn)(uintptr_t)(b + 0x2728c + 1);

    if (!m_self) {
        jam("m_self==0 -> call getInstance (may block)");
        getInst();
        m_self = *(void**)(uintptr_t)(b + 0x4d0c0);
        jam("after getInstance m_self=%p", m_self);
    }
    if (m_self) {
        jam("find(0) before=%p", find(m_self,0));
        init(m_self);
        jam("initialize done");
        void* d = create(m_self, 0);
        jam("createDevice(0)=%p", d);
        jam("find(0) after=%p", find(m_self,0));
        jam("mMediaManager now=%p", *(void**)(uintptr_t)(b + 0x4d0c4));
    }
    jam("done");
    return 0;
}

__attribute__((constructor)) void init(void){
    jam("=== l1_248 loaded pid=%d", getpid());
    pthread_t th; pthread_create(&th,0,run_thread,0);
}
