/* L1-265: mediamanager 内 MediaManager::create + onUICautionEnd（解除 SwitchManager+0x96 门控） */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_265.log"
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
typedef void (*CreateFn)(void* out, void* listener);
typedef int  (*CautionFn)(void* self);
static void* run_thread(void* a){
    sleep(1);
    uint32_t ms_=map_start("/system/lib/libmediamanager.so");
    uint32_t b= ms_? ms_-0x7000:0;
    jam("libmm maps=%08x bias=%08x",ms_,b); if(!b) return 0;
    CreateFn create=(CreateFn)(uintptr_t)(b+0x20fc9);
    CautionFn caution=(CautionFn)(uintptr_t)(b+0x2142d);
    jam("create=%p caution=%p",create,caution);
    uint32_t out=0, nul=0;
    jam("call MediaManager::create(&out,&nul)");
    create(&out,&nul);
    jam("MediaManager*=%p", (void*)(uintptr_t)out);
    if(out){
        int r=caution((void*)(uintptr_t)out);
        jam("onUICautionEnd -> %d", r);
    }
    jam("done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_265 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run_thread,0);
}
