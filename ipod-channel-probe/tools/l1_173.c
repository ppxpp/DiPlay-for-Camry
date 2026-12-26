/* L1-173: 对比 libSmartPhoneDeviceService.so 与 libSmartPhoneDeviceService_remote.so 两个 self() 实例 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void* (*SelfFn)(void);
static void probe(const char* lib){
    void* L=dlopen(lib,RTLD_NOW|RTLD_NOLOAD);
    if(!L){ L=dlopen(lib,RTLD_NOW); }
    if(!L){ jam("%s: dlopen fail",lib); return; }
    SelfFn f=(SelfFn)dlsym(L,"_ZN7android23SmartPhoneDeviceService4selfEv");
    if(!f){ jam("%s: no self",lib); return; }
    void* o=f();
    if(!o){ jam("%s: self null",lib); return; }
    uint32_t* p=(uint32_t*)o;
    jam("%s -> obj=%p vt=%08x listeners=%u arr=%08x connected=%08x hid0=%08x card0=%08x",
        lib,o,p[0],p[0x24/4],p[0x20/4],p[0x64/4],p[0x54/4],p[0x5c/4]);
}
__attribute__((constructor)) void init(void){
    jam("=== l1_173 loaded pid=%d",getpid());
    probe("libSmartPhoneDeviceService.so");
    probe("/system/lib/libSmartPhoneDeviceService_remote.so");
    probe("libSmartPhoneDeviceService_remote.so");
    jam("l1_173 done");
}
