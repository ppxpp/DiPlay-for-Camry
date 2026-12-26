/* L1-279: 只读扫描 connectmanager 的 rw 段，找 CM_USBParser 实例候选
 * 特征: first word 指向 r-x 段(vtable)，+8 == 2 (USB2), +0x14 in 0..4 (m_eDevice) */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_279.log"
static pthread_mutex_t g_lk=PTHREAD_MUTEX_INITIALIZER; static int g_n=0;
static void jam(const char* fmt,...){
    if(g_n>4000) return;
    FILE* f=fopen(LOGF,"a"); if(!f) return;
    pthread_mutex_lock(&g_lk);
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC,&ts);
    fprintf(f,"[%ld.%03ld] ",(long)ts.tv_sec,ts.tv_nsec/1000000);
    va_list ap; va_start(ap,fmt); vfprintf(f,fmt,ap); va_end(ap);
    fputc('\n',f); g_n++; pthread_mutex_unlock(&g_lk); fclose(f);
}
typedef struct { uint32_t s,e; char perm[8]; } Seg;
static Seg g_seg[512]; static int g_nseg=0;
static void load_maps(void){
    FILE* f=fopen("/proc/self/maps","r"); if(!f) return;
    char l[512];
    while(fgets(l,sizeof l,f)){
        unsigned long s,e; char p[8];
        if(sscanf(l,"%lx-%lx %7s",&s,&e,p)!=3) continue;
        if(g_nseg<512){ g_seg[g_nseg].s=(uint32_t)s; g_seg[g_nseg].e=(uint32_t)e; strncpy(g_seg[g_nseg].perm,p,7); g_nseg++; }
    }
    fclose(f);
}
static int in_rx(uint32_t a){ for(int i=0;i<g_nseg;i++) if(g_seg[i].s<=a&&a<g_seg[i].e) return strchr(g_seg[i].perm,'x')!=0; return 0; }
static void* run(void* x){
    sleep(1);
    load_maps();
    jam("=== scan rw segments for CM_USBParser ===");
    int cand=0;
    for(int i=0;i<g_nseg;i++){
        if(!strchr(g_seg[i].perm,'w')) continue;
        if(strstr(g_seg[i].perm,"x")) continue;
        for(uint32_t a=g_seg[i].s; a+0x18<g_seg[i].e; a+=4){
            uint32_t vt=*(uint32_t*)(uintptr_t)a;
            if(!vt) continue;
            if(!in_rx(vt)) continue;
            uint32_t f8=*(uint32_t*)(uintptr_t)(a+8);
            uint32_t f14=*(uint32_t*)(uintptr_t)(a+0x14);
            uint32_t f10=*(uint32_t*)(uintptr_t)(a+0x10);
            if(f8==2 && f14<=4){
                jam("CAND obj=0x%08x vt=0x%08x +8=%u +0x10=%u +0x14=%u +0x18=%u", a, vt, f8, f10, f14, *(uint32_t*)(uintptr_t)(a+0x18));
                cand++;
                if(cand>40){ jam("...too many"); break; }
            }
        }
    }
    jam("total candidates=%d", cand);
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_279 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run,0);
}
