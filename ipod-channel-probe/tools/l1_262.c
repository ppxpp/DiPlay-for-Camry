/* L1-262: getData() only + dump structure (no destructive write) */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_262.log"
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
typedef void* (*GetDataFn)(void);
static void* run_thread(void* a){
    sleep(1);
    uint32_t b=map_start("/system/bin/mediamanager");
    jam("bias=%08x",b); if(!b) return 0;
    GetDataFn getData=(GetDataFn)(uintptr_t)(b+0x1958d);
    void* data=getData();
    jam("data=%p",data);
    if(!data) return 0;
    /* dump first 0x40 bytes */
    for(int i=0;i<0x40;i+=16){
        jam("+%02x: %08x %08x %08x %08x", i,
            *(uint32_t*)((char*)data+i), *(uint32_t*)((char*)data+i+4),
            *(uint32_t*)((char*)data+i+8), *(uint32_t*)((char*)data+i+12));
    }
    /* data+0x14 = SortedVector<sourceId>; data+0x18 = array ptr (per getSourceToken) */
    jam("vec@0x14=%p arr@0x18=%p", *(void**)((char*)data+0x14), *(void**)((char*)data+0x18));
    jam("done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_262 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run_thread,0);
}
