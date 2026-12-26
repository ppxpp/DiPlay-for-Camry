#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void (*CreateFn)(void* out,const void* listener);
typedef int (*RegFn)(void* self,const void* item);
typedef int (*SetStsFn)(void* self,int id,int sts);
typedef int (*ChgOnFn)(void* self,int disp,int id);
typedef void (*Str8Ctor)(void* obj,const char* s);
static void* g_src; static ChgOnFn g_chg;
static void* run_chg(void* a){
    int r=g_chg(g_src,1,203);
    jam("changeSourceOn(1,203) -> %d", r);
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l4_120 loaded pid=%d",getpid());
    void* M=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD);
    void* U=dlopen("libutils.so",RTLD_NOW|RTLD_NOLOAD);
    if(!M){ jam("no libmediamanager"); return; }
    CreateFn create=(CreateFn)dlsym(M,"_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    RegFn reg=(RegFn)dlsym(M,"_ZN7android6Source14registerSourceERKNS_12MMSourceItemE");
    SetStsFn setsts=(SetStsFn)dlsym(M,"_ZN7android6Source14setMediaStatusEii");
    g_chg=(ChgOnFn)dlsym(M,"_ZN7android6Source14changeSourceOnEii");
    Str8Ctor s8=U?(Str8Ctor)dlsym(U,"_ZN7android7String8C1EPKc"):0;
    jam("create=%p reg=%p setMediaStatus=%p changeSourceOn=%p s8=%p",create,reg,setsts,g_chg,s8);
    if(!create||!setsts){ jam("missing syms"); return; }
    uint32_t sp_out=0,sp_null=0;
    create(&sp_out,&sp_null);
    if(!sp_out){ jam("create failed"); return; }
    g_src=(void*)(uintptr_t)sp_out;
    uint32_t svc=*(uint32_t*)(uintptr_t)(sp_out+0x10);
    jam("create sp=%08x srcObj=%08x mService=%08x",sp_out,sp_out,svc);
    uint32_t s8obj[2]={0,0};
    if(s8) s8(s8obj,"ipod1");
    struct{uint32_t a,b,c,d;} item; item.a=0; item.b=(uint32_t)(uintptr_t)s8obj; item.c=2; item.d=0;
    if(reg){ int rr=reg(g_src,&item); jam("registerSource(ipod1) -> %d",rr); }
    int r=setsts(g_src,203,3);
    jam("setMediaStatus(203,3) -> %d",r);
    int r2=setsts(g_src,203,3);
    jam("setMediaStatus(203,3) again -> %d",r2);
    jam("l4_120 done");
}
