/* L1-271: 只读 GetEventID（不调 ReqEvent），探 vtable 布局 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_271.log"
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
static void* run_thread(void* a){
    sleep(1);
    uint32_t b=map_start("libNPuComHandler.so");
    jam("bias=%08x",b); if(!b) return 0;
    NewFn  nw =(NewFn)dlsym(RTLD_DEFAULT,"_Znwj");
    CtorFn ctor=(CtorFn)(uintptr_t)(b+0x20138);
    uint8_t ev[0x24]; memset(ev,0,sizeof ev);
    *(uint32_t*)ev=4; ev[4]=0; ev[5]=0x1F; ev[6]=0; ev[7]=0;
    void* obj=nw(0x24);
    ctor(obj, ev);
    void** vt=*(void***)obj;
    jam("obj=%p vtable=%p", obj, vt);
    for(int i=2;i<12;i++) jam("  vt[%d]=%p", i, vt[i]);
    jam("done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_271 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run_thread,0);
}
