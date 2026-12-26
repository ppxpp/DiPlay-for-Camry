/* L5-140: 只做 caution 门控解除 + 切 203 请求（单发子弹）
 * 目标进程: SMARTPHONEPlayer
 */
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
typedef void (*SrcCreateFn)(void* out,const void* listener);
typedef int (*ChgOnFn)(void* self,int disp,int id);
static void* g_src; static ChgOnFn g_chg;
static void* run(void* a){ jam("-> changeSourceOn(1,203)"); int r=g_chg(g_src,1,203); jam("<- changeSourceOn(1,203)=%d",r); return 0; }
__attribute__((constructor)) void init(void){
    jam("=== l5_140 loaded pid=%d",getpid());
    void* M=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD);
    if(!M){ jam("no mm"); return; }
    MmCreateFn mmc=(MmCreateFn)dlsym(M,"_ZN7android12MediaManager6createERKNS_2spINS_21IMediaManagerListenerEEE");
    CautionFn ca=(CautionFn)dlsym(M,"_ZN7android12MediaManager14onUICautionEndEv");
    SrcCreateFn sc=(SrcCreateFn)dlsym(M,"_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    g_chg=(ChgOnFn)dlsym(M,"_ZN7android6Source14changeSourceOnEii");
    if(!g_chg||!sc){ jam("missing chg=%p sc=%p",g_chg,sc); return; }
    if(mmc&&ca){ uint32_t ms=0,nul=0; mmc(&ms,&nul); if(ms) jam("onUICautionEnd=%d", ca((void*)(uintptr_t)ms)); }
    uint32_t sp=0,nul2=0; sc(&sp,&nul2); g_src=(void*)(uintptr_t)sp;
    jam("source obj=%08x",sp);
    usleep(200000);
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
    jam("l5_140 dispatched");
}
