/* L5-150: 调 MediaManager::onUIResumed()，用于恢复 SwitchManager 的 resume 门控 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void (*MmCreateFn)(void* out,const void* listener);
typedef int (*ResumeFn)(void* self);
__attribute__((constructor)) void init(void){
    jam("=== l5_151 loaded pid=%d",getpid());
    void* M=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD);
    if(!M){ jam("no libmediamanager"); return; }
    MmCreateFn c=(MmCreateFn)dlsym(M,"_ZN7android12MediaManager6createERKNS_2spINS_21IMediaManagerListenerEEE");
    ResumeFn r=(ResumeFn)dlsym(M,"_ZN7android12MediaManager11onUIResumedEv");
    jam("create=%p onUIResumed=%p",c,r);
    if(!c||!r) return;
    uint32_t ms=0,nul=0; c(&ms,&nul);
    jam("mm=%08x",ms);
    if(ms) jam("onUIResumed=%d", r((void*)(uintptr_t)ms));
    jam("l5_151 done");
}
