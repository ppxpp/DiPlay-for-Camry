/* L1-251: createDevice -> IpodData.setIpodDBReady(true) -> notifySourceEnable(1,true) */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_276.log"
static pthread_mutex_t g_lk=PTHREAD_MUTEX_INITIALIZER; static int g_n=0;
static void jam(const char* fmt,...){
    if(g_n>2000) return;
    FILE* f=fopen(LOGF,"a"); if(!f) return;
    pthread_mutex_lock(&g_lk);
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC,&ts);
    fprintf(f,"[%ld.%03ld] ",(long)ts.tv_sec,ts.tv_nsec/1000000);
    va_list ap; va_start(ap,fmt); vfprintf(f,fmt,ap); va_end(ap);
    fputc('\n',f); g_n++; pthread_mutex_unlock(&g_lk); fclose(f);
}
static uint32_t map_start(const char* n){
    FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0;
    char l[512]; uint32_t bb=0xffffffffu;
    while(fgets(l,sizeof(l),f)){
        if(!strstr(l,n)) continue;
        unsigned long a,b,o; char p[8];
        if(sscanf(l,"%lx-%lx %7s %lx",&a,&b,p,&o)!=4) continue;
        if(a<bb) bb=(uint32_t)a;
    } fclose(f); return bb==0xffffffffu?0:bb;
}
typedef void* (*FindFn)(void*,int);
typedef void  (*DbReadyFn)(void*,int);
typedef int   (*IsReadyFn)(void*);
typedef void  (*NotifySrcFn)(void*,int,int);
typedef void* (*CreateDevFn)(void*,int);

static void* run_thread(void* a){
    sleep(1);
    uint32_t ms=map_start("/system/lib/libipod.so");
    uint32_t b = ms? ms-0x3000 : 0;
    jam("bias=%08x",b); if(!b) return 0;
    void* m_self=*(void**)(uintptr_t)(b+0x4d0c0);
    jam("m_self=%p",m_self); if(!m_self) return 0;

    FindFn find=(FindFn)(uintptr_t)(b+0x27369);
    CreateDevFn create=(CreateDevFn)(uintptr_t)(b+0x273d9);
    DbReadyFn setReady=(DbReadyFn)(uintptr_t)(b+0x2d331);
    IsReadyFn isReady=(IsReadyFn)(uintptr_t)(b+0x2d32b);
    NotifySrcFn notify=(NotifySrcFn)(uintptr_t)(b+0x27bf5);

    void* dev=find(m_self,0);
    jam("dev=%p",dev);
    if(!dev){ dev=create(m_self,0); jam("created dev=%p",dev); }
    if(dev){
        void* (*devInit)(void*)=(void*(*)(void*))(uintptr_t)(b+0x263b5);
        jam("call IpodDevice::initialize(%p)",dev);
        void* r=devInit(dev);
        jam("IpodDevice::initialize -> %p",r);
    }
    if(dev){
        void* data=*(void**)((char*)dev+8);
        jam("dev+8(IpodData)=%p",data);
        if(data){
            jam("isReady before=%d", isReady(data));
            setReady(data,1);
            jam("isReady after=%d", isReady(data));
        }
        void* src=*(void**)((char*)dev+0x1c);
        jam("dev+0x1c=%p",src);
    }
    jam("call notifySourceEnable(1,1)");
    notify(m_self,1,1);
    jam("notify done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_276 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run_thread,0);
}
