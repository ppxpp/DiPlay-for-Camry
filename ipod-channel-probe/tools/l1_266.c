/* L1-266: sysd 内伪造 TPD2 D0.1F 事件 -> NPuComHandler::ReqEvent */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_266.log"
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
typedef int (*ReqEventFn)(void*, void*);
static void* run_thread(void* a){
    sleep(1);
    uint32_t b=map_start("libNPuComHandler.so");
    jam("bias=%08x",b); if(!b) return 0;
    void* handler=*(void**)(uintptr_t)(b+0x2b054);
    ReqEventFn req=(ReqEventFn)(uintptr_t)(b+0x18311);
    jam("handler=%p ReqEvent=%p",handler,req);
    if(!handler){ jam("handler null"); return 0; }
    uint8_t ev[0x24]; memset(ev,0,sizeof ev);
    *(uint32_t*)(ev+0x00)=4;      /* type */
    ev[0x04]=0;
    ev[0x05]=0x1F;                /* D0 = 1F */
    ev[0x06]=0x00;                /* D2 */
    ev[0x07]=0x00;                /* D4 */
    jam("calling ReqEvent(type=4 D0=1F D2=00 D4=00)");
    int r=req(handler, ev);
    jam("ReqEvent -> %d", r);
    jam("done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_266 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run_thread,0);
}
