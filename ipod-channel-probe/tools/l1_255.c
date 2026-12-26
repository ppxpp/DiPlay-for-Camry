/* L1-254: 调 IPODPlayerService::active(self, display=1, screen=0) 走完整激活流程 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_255.log"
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
typedef void (*ActiveFn)(void*, int, int);
static void* run_thread(void* a){
    sleep(1);
    uint32_t ms=map_start("/system/lib/libipod.so");
    uint32_t b= ms? ms-0x3000:0;
    jam("bias=%08x",b); if(!b) return 0;
    void* player=*(void**)(uintptr_t)(b+0x4d0f0);
    void* pipod=(void*)*(void**)(uintptr_t)(b+0x4d010);
    void* gdev=(void*)*(void**)(uintptr_t)(b+0x4d020);
    void* midmod=(void*)*(void**)(uintptr_t)(b+0x4d0cc);
    jam("self=%p pIpodPlayer=%p g_deviceIF=%p IpodMiddleModule=%p", player, pipod, gdev, midmod);
    if(!player && pipod) player=pipod;
    if(!player){ jam("player null"); return 0; }
    ActiveFn active=(ActiveFn)(uintptr_t)(b+0x37141);
    jam("call active(player,1,0)");
    active(player,1,0);
    jam("active returned");
    /* read ready flags: player[display+0x34], display=0..2 */
    jam("player+0x34=%d player+0x35=%d player+0x36=%d",
        *(unsigned char*)((char*)player+0x34),
        *(unsigned char*)((char*)player+0x35),
        *(unsigned char*)((char*)player+0x36));
    jam("done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_255 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run_thread,0);
}
