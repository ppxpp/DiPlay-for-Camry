/* L1-272: 只读验证 GetEventID(ev+0xc)，不调 ReqEvent */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_272.log"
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
typedef void* (*NewFn)(unsigned);
typedef void  (*CtorFn)(void*, void*);
typedef int   (*GetIdFn)(void*);
static void* run_thread(void* a){
    sleep(1);
    uint32_t b=map_start("libNPuComHandler.so");
    uint32_t p=map_start("libPCommonLib.so");
    jam("bias=%08x pcl=%08x",b,p); if(!b||!p) return 0;
    NewFn  nw=(NewFn)dlsym(RTLD_DEFAULT,"_Znwj");
    CtorFn ctor=(CtorFn)(uintptr_t)(b+0x20138);
    GetIdFn gid =(GetIdFn)(uintptr_t)(p+0x20b64);   /* NPEvent::GetEventID */
    uint8_t ev[0x24]; memset(ev,0,sizeof ev);
    *(uint32_t*)ev=4; ev[4]=0; ev[5]=0x1F; ev[6]=0; ev[7]=0;
    ev[0xc]=0x37;
    void* obj=nw(0x24); ctor(obj, ev);
    int id=gid(obj);
    jam("ev[0xc]=0x37 -> GetEventID=%d (0x%x)", id, id);
    /* try also 0 without ctor override */
    uint8_t ev2[0x24]; memset(ev2,0,sizeof ev2);
    *(uint32_t*)ev2=4; ev2[4]=0; ev2[5]=0x1F; ev2[0xc]=0x1F;
    void* obj2=nw(0x24); ctor(obj2, ev2);
    int id2=gid(obj2);
    jam("ev[0xc]=0x1F -> GetEventID=%d (0x%x)", id2, id2);
    jam("done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_272 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run_thread,0);
}
