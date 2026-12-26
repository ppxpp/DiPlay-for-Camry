/* L1-256: mediamanager 内直调 Source::create + changeSourceOn(1,203) */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_256.log"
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
typedef void* (*CreateFn)(void*);            /* returns sp<Source> (single ptr) */
typedef int   (*ChgOnFn)(void*, int, int);
typedef int   (*ChgOffFn)(void*, int, int);
static void* run_thread(void* a){
    sleep(1);
    uint32_t ms=map_start("/system/lib/libmediamanager.so");
    uint32_t b= ms? ms-0x7000:0;
    jam("bias=%08x (maps=%08x)",b,ms); if(!b) return 0;
    CreateFn  create =(CreateFn)(uintptr_t)(b+0x25e39);
    ChgOnFn   on     =(ChgOnFn)(uintptr_t)(b+0x26099);
    ChgOffFn  off    =(ChgOffFn)(uintptr_t)(b+0x260e5);
    jam("create=%p on=%p off=%p",create,on,off);
    void* sp=create(0);
    jam("Source::create()=%p", sp);
    if(!sp){ jam("create null"); return 0; }
    /* sp<Source> is a single pointer in arm ABI; try both raw and deref */
    void* src = *(void**)sp;
    jam("candidate src=*(sp)=%p ; sp itself=%p", src, sp);
    void* use = (src && ((uintptr_t)src > 0x10000)) ? src : sp;
    jam("using src=%p", use);
    jam("getCurrentSource-ish probe: *(src)=%p *(src+4)=%p", *(void**)use, *(void**)((char*)use+4));
    int r1 = on(use, 1, 203);
    jam("changeSourceOn(1,203)=%d", r1);
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_256 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run_thread,0);
}
