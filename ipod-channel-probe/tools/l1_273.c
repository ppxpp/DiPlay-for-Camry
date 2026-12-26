/* L1-250: 用正确的 load_bias (maps_start - 0x3000) 调 IpodDeviceManager::createDevice
 *  libipod PT_LOAD#1: vaddr=0x3000 p_offset=0  => load_bias = maps_start - 0x3000
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>

#define LOGF "/data/local/tmp/l1_273.log"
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
/* first mapping start of module */
static uint32_t map_start(const char* n){
    FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0;
    char l[512]; uint32_t bb=0xffffffffu;
    while(fgets(l,sizeof(l),f)){
        if(!strstr(l,n)) continue;
        unsigned long a,b,o; char p[8];
        if(sscanf(l,"%lx-%lx %7s %lx",&a,&b,p,&o)!=4) continue;
        if(a<bb) bb=(uint32_t)a;
    }
    fclose(f); return bb==0xffffffffu?0:bb;
}
typedef void* (*CreateDevFn)(void*, int);
typedef void* (*FindFn)(void*, int);
typedef void  (*InitFn)(void*);

static void* run_thread(void* a){
    sleep(1);
    uint32_t ms = map_start("/system/lib/libipod.so");
    uint32_t bias = ms ? ms - 0x3000 : 0;
    jam("maps_start=%08x load_bias=%08x", ms, bias);
    if(!bias) return 0;

    void* m_self   = *(void**)(uintptr_t)(bias + 0x4d0c0);
    void* m_media  = *(void**)(uintptr_t)(bias + 0x4d0c4);
    jam("m_self=%p mMediaManager=%p", m_self, m_media);

    CreateDevFn create = (CreateDevFn)(uintptr_t)(bias + 0x273d9);
    FindFn     find   = (FindFn)(uintptr_t)(bias + 0x27369);
    InitFn     init   = (InitFn)(uintptr_t)(bias + 0x275cd);

    if (m_self) {
        jam("before: find(0)=%p", find(m_self,0));
        init(m_self);
        jam("initialize done");
        void* d = create(m_self, 0);
        jam("createDevice(0)=%p", d);
        jam("after : find(0)=%p", find(m_self,0));
        jam("m_self now=%p", *(void**)(uintptr_t)(bias + 0x4d0c0));
    } else jam("m_self==0, skip");
    jam("done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_273 loaded pid=%d", getpid());
    pthread_t t; pthread_create(&t,0,run_thread,0);
}
