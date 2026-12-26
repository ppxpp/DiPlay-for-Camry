#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void (*CreateFn)(void* out, const void* listener);
typedef int (*RegFn)(void* self, const void* item);
typedef void (*Str8Ctor)(void* obj, const char* s);
__attribute__((constructor)) void init(void){
    jam("=== l35_117 loaded pid=%d",getpid());
    void* M=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD);
    void* U=dlopen("libutils.so",RTLD_NOW|RTLD_NOLOAD);
    jam("mm=%p utils=%p",M,U);
    if(!M) return;
    CreateFn create=(CreateFn)dlsym(M,"_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    RegFn reg=(RegFn)dlsym(M,"_ZN7android6Source14registerSourceERKNS_12MMSourceItemE");
    Str8Ctor s8=U?(Str8Ctor)dlsym(U,"_ZN7android7String8C1EPKc"):0;
    if(!create||!reg) { jam("missing create/reg"); return; }
    uint32_t sp_out=0, sp_null=0;
    create(&sp_out,&sp_null);
    uint32_t svc = sp_out? *(uint32_t*)(uintptr_t)(sp_out+0x10) : 0;
    jam("create sp=%08x mService=%08x", sp_out, svc);
    if(!sp_out) return;
    uint32_t s8obj[2]={0,0}; if(s8) s8(s8obj,"ipod1");
    jam("String8 obj=%08x/%08x", s8obj[0], s8obj[1]);
    const char* name="ipod1";
    struct { uint32_t a,b,c,d; } item;
    item.a=0; item.b=(uint32_t)(uintptr_t)s8obj; item.c=2; item.d=0;
    int r=reg((void*)(uintptr_t)sp_out,&item);
    jam("L1(String8obj) ret=%d", r);
    item.b=(uint32_t)(uintptr_t)name;
    r=reg((void*)(uintptr_t)sp_out,&item);
    jam("L3(raw) ret=%d", r);
    jam("l35_117 done");
}
