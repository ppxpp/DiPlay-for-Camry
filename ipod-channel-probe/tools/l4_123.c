#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void (*MmCreateFn)(void* out,const void* listener);
typedef int (*CautionFn)(void* self);
typedef int (*SetStsFn)(void* self,int id,int sts);
typedef void (*CreateFn)(void* out,const void* listener);
__attribute__((constructor)) void init(void){
    jam("=== l4_121 loaded pid=%d",getpid());
    void* M=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD);
    if(!M){ jam("no libmediamanager"); return; }
    MmCreateFn mmcreate=(MmCreateFn)dlsym(M,"_ZN7android12MediaManager6createERKNS_2spINS_21IMediaManagerListenerEEE");
    CautionFn caution=(CautionFn)dlsym(M,"_ZN7android12MediaManager14onUICautionEndEv");
    SetStsFn setsts=(SetStsFn)dlsym(M,"_ZN7android6Source14setMediaStatusEii");
    CreateFn screate=(CreateFn)dlsym(M,"_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    jam("mmcreate=%p caution=%p setMediaStatus=%p sourceCreate=%p",mmcreate,caution,setsts,screate);
    if(!mmcreate||!caution){ jam("missing MediaManager syms"); return; }
    uint32_t ms=0, nul=0;
    mmcreate(&ms,&nul);
    jam("MediaManager::create sp=%08x obj=%08x",ms,ms);
    if(!ms){ jam("MediaManager create failed"); return; }
    int r=caution((void*)(uintptr_t)ms);
    jam("MediaManager::onUICautionEnd() -> %d",r);
    if(screate&&setsts){
        uint32_t sp=0; screate(&sp,&nul);
        if(sp){ int s=setsts((void*)(uintptr_t)sp,203,3); jam("Source::setMediaStatus(203,3) -> %d",s); }
    }
    jam("l4_121 done");
}
