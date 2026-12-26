#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void (*MmCreateFn)(void* out,const void* listener);
typedef int (*CautionFn)(void* self);
static void* g_mm; static CautionFn g_c;
static void* run(void* a){
    for(int i=0;i<5;i++){
        int r=g_c(g_mm);
        jam("onUICautionEnd #%d -> %d",i+1,r);
        usleep(900000);
    }
    jam("l4_124 done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l4_124 loaded pid=%d",getpid());
    void* M=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD);
    if(!M){ jam("no libmediamanager"); return; }
    MmCreateFn mmcreate=(MmCreateFn)dlsym(M,"_ZN7android12MediaManager6createERKNS_2spINS_21IMediaManagerListenerEEE");
    g_c=(CautionFn)dlsym(M,"_ZN7android12MediaManager14onUICautionEndEv");
    if(!mmcreate||!g_c){ jam("missing syms create=%p caution=%p",mmcreate,g_c); return; }
    uint32_t ms=0,nul=0; mmcreate(&ms,&nul);
    jam("MediaManager sp=%08x",ms);
    if(!ms) return;
    g_mm=(void*)(uintptr_t)ms;
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
}
