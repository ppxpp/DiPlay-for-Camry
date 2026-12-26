/* L1-174: 修正 ABI —— SmartPhoneDeviceService::self() 返回的是 sp<SPD>&（指针的指针），
 * 需要解引用一次才是真正的对象。重新 dump 真实对象。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void** (*SelfFn)(void);
__attribute__((constructor)) void init(void){
    jam("=== l1_174 loaded pid=%d",getpid());
    void* L=dlopen("libSmartPhoneDeviceService.so",RTLD_NOW|RTLD_NOLOAD);
    if(!L) L=dlopen("/system/lib/libSmartPhoneDeviceService.so",RTLD_NOW);
    if(!L){ jam("no SPD"); return; }
    SelfFn f=(SelfFn)dlsym(L,"_ZN7android23SmartPhoneDeviceService4selfEv");
    if(!f){ jam("no self"); return; }
    void** slot=f();
    jam("self() -> %p (slot), *slot=%p", slot, slot?*slot:0);
    if(!slot||!*slot) return;
    uint32_t* p=(uint32_t*)*slot;
    jam("obj=%p vtable=%08x", *slot, p[0]);
    for(int i=4;i<0x70;i+=16) jam("+%02x: %08x %08x %08x %08x", i, p[i/4], p[i/4+1], p[i/4+2], p[i/4+3]);
    jam("listeners=%u arr=%08x connected0=%08x hid0=%08x card0=%08x",
        p[0x24/4], p[0x20/4], p[0x64/4], p[0x54/4], p[0x5c/4]);
    jam("l1_174 done");
}
