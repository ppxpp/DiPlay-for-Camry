/* L5-141: 只做 203 合法化（create + registerSource(ipod1) + setMediaStatus(203,3)）
 * 用于 mediamanager 重启后的"第一阶段"：先把源标成 VALID，不动切源（切源是单发子弹）。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void (*CreateFn)(void* out,const void* listener);
typedef int (*RegFn)(void* self,const void* item);
typedef int (*SetStsFn)(void* self,int id,int sts);
typedef void (*Str8Ctor)(void* obj,const char* s);
__attribute__((constructor)) void init(void){
    jam("=== l5_141 loaded pid=%d",getpid());
    void* M=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD);
    void* U=dlopen("libutils.so",RTLD_NOW|RTLD_NOLOAD);
    if(!M){ jam("no libmediamanager"); return; }
    CreateFn create=(CreateFn)dlsym(M,"_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    RegFn reg=(RegFn)dlsym(M,"_ZN7android6Source14registerSourceERKNS_12MMSourceItemE");
    SetStsFn setsts=(SetStsFn)dlsym(M,"_ZN7android6Source14setMediaStatusEii");
    Str8Ctor s8=U?(Str8Ctor)dlsym(U,"_ZN7android7String8C1EPKc"):0;
    if(!create||!setsts){ jam("missing"); return; }
    uint32_t sp=0,nul=0; create(&sp,&nul);
    if(!sp){ jam("create failed"); return; }
    if(reg&&s8){
        uint32_t s8o[2]={0,0}; s8(s8o,"ipod1");
        struct{uint32_t a,b,c,d;} it; it.a=0; it.b=(uint32_t)(uintptr_t)s8o; it.c=2; it.d=0;
        jam("registerSource=%d",reg((void*)(uintptr_t)sp,&it));
    }
    jam("setMediaStatus(203,3)=%d", setsts((void*)(uintptr_t)sp,203,3));
    jam("l5_141 done");
}
