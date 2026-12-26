/* L1-274: remove(0) -> createDevice(0) 重建设备，触发 203 初始化 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_274.log"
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
typedef void* (*CreateFn)(void*,int);
typedef void* (*FindFn)(void*,int);
typedef int   (*RemoveFn)(void*,int);
static void* run_thread(void* a){
    sleep(1);
    uint32_t ms=map_start("/system/lib/libipod.so");
    uint32_t b= ms? ms-0x3000:0;
    jam("bias=%08x",b); if(!b) return 0;
    void* m=*(void**)(uintptr_t)(b+0x4d0c0);
    jam("m_self=%p",m); if(!m) return 0;
    FindFn find=(FindFn)(uintptr_t)(b+0x27369);
    RemoveFn rem=(RemoveFn)(uintptr_t)(b+0x27449);
    CreateFn cr=(CreateFn)(uintptr_t)(b+0x273d9);
    void* d0=find(m,0); jam("before dev=%p",d0);
    int r=rem(m,0); jam("remove(0)=%d",r);
    void* d1=find(m,0); jam("after remove dev=%p",d1);
    void* d2=cr(m,0); jam("createDevice=%p",d2);
    jam("find(0)=%p",find(m,0));
    jam("done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_274 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run_thread,0);
}
