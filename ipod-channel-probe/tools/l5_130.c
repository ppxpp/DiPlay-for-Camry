/* L5-130: 一次性完成 203 合法状态上报 + caution 门控解除 + 源切换请求
 * 目标进程: SMARTPHONEPlayer
 * 结果: /data/local/tmp/smm_hijack_result.txt
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void (*SrcCreateFn)(void* out,const void* listener);
typedef int (*RegFn)(void* self,const void* item);
typedef int (*SetStsFn)(void* self,int id,int sts);
typedef int (*ChgOnFn)(void* self,int disp,int id);
typedef void (*Str8Ctor)(void* obj,const char* s);
typedef void (*MmCreateFn)(void* out,const void* listener);
typedef int (*CautionFn)(void* self);
static void* g_src; static ChgOnFn g_chg;
static void* run_chg(void* a){
    jam("-> changeSourceOn(1,203) ...");
    int r=g_chg(g_src,1,203);
    jam("<- changeSourceOn(1,203) = %d", r);
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l5_130 loaded pid=%d",getpid());
    void* M=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD);
    void* U=dlopen("libutils.so",RTLD_NOW|RTLD_NOLOAD);
    if(!M){ jam("no libmediamanager"); return; }
    SrcCreateFn screate=(SrcCreateFn)dlsym(M,"_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    RegFn reg=(RegFn)dlsym(M,"_ZN7android6Source14registerSourceERKNS_12MMSourceItemE");
    SetStsFn setsts=(SetStsFn)dlsym(M,"_ZN7android6Source14setMediaStatusEii");
    g_chg=(ChgOnFn)dlsym(M,"_ZN7android6Source14changeSourceOnEii");
    MmCreateFn mmcreate=(MmCreateFn)dlsym(M,"_ZN7android12MediaManager6createERKNS_2spINS_21IMediaManagerListenerEEE");
    CautionFn caution=(CautionFn)dlsym(M,"_ZN7android12MediaManager14onUICautionEndEv");
    Str8Ctor s8=U?(Str8Ctor)dlsym(U,"_ZN7android7String8C1EPKc"):0;
    jam("syms create=%p reg=%p setSts=%p chgOn=%p mmCreate=%p caution=%p",screate,reg,setsts,g_chg,mmcreate,caution);
    if(!screate||!setsts||!g_chg) return;
    uint32_t sp=0,nul=0;
    screate(&sp,&nul);
    if(!sp){ jam("source create failed"); return; }
    g_src=(void*)(uintptr_t)sp;
    jam("source obj=%08x mService=%08x", sp, *(uint32_t*)(uintptr_t)(sp+0x10));
    if(reg&&s8){
        uint32_t s8obj[2]={0,0}; s8(s8obj,"ipod1");
        struct{uint32_t a,b,c,d;} item; item.a=0; item.b=(uint32_t)(uintptr_t)s8obj; item.c=2; item.d=0;
        jam("registerSource(ipod1) = %d", reg(g_src,&item));
    }
    jam("setMediaStatus(203,3) = %d", setsts(g_src,203,3));
    if(mmcreate&&caution){
        uint32_t ms=0; mmcreate(&ms,&nul);
        if(ms) jam("onUICautionEnd = %d", caution((void*)(uintptr_t)ms));
        else jam("MediaManager create failed");
    }
    usleep(300000);
    pthread_t t; if(pthread_create(&t,0,run_chg,0)==0) pthread_detach(t);
    jam("l5_130 dispatched");
}
