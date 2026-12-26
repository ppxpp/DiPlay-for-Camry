/* L1-264: read-only dump of MediaManagerData source vector + token array */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_264.log"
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
    void* data=getData(); jam("data=%p",data); if(!data) return 0;

    uint32_t count = *(uint32_t*)((char*)data+0x10);
    uint32_t items = *(uint32_t*)((char*)data+0x14);
    uint32_t arr   = *(uint32_t*)((char*)data+0x18);
    jam("count=%u items=%08x arr=%08x", count, items, arr);
    if(count>64) count=64;
    for(uint32_t i=0;i<count;i++){
        int sid = *(int*)(uintptr_t)(items + i*4);
        uint32_t tok = *(uint32_t*)(uintptr_t)(arr + i*8 + 4);
        char buf[64]="(null)";
        if(tok && tok>0x10000) { strncpy(buf,(char*)tok,63); buf[63]=0; }
        jam("  idx=%u sid=%d tokenPtr=%08x token=%s", i, sid, tok, buf);
    }
    jam("done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_264 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run_thread,0);
}
