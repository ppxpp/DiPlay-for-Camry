/* L1-258: 在 mediamanager 内 updateSourceToken(203, "ipod") */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_261.log"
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
typedef void  (*UpdTokFn)(void*, int, const char*);
static void* run_thread(void* a){
    sleep(1);
    uint32_t b=map_start("/system/bin/mediamanager");
    jam("bias=%08x",b); if(!b) return 0;
    GetDataFn getData=(GetDataFn)(uintptr_t)(b+0x1958d);
    UpdTokFn  upd    =(UpdTokFn)(uintptr_t)(b+0x19d45);
    jam("getData=%p upd=%p",getData,upd);
    void* data=*(void**)(uintptr_t)(b+0x5d810);   /* DAT_6d810 : MediaManagerData singleton */
    jam("data(direct)=%p (getData=%p)",data,getData);
    if(!data){ jam("data null"); return 0; }
    const char* tok = "ipod";     /* String8 == char* ; pass &tok as String8* */
    upd(data, 203, (void*)&tok);
    jam("updateSourceToken(203,'ipod') done");
    /* verify by reading through getSourceToken-like path? just re-call update with same */
    jam("done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_261 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run_thread,0);
}
