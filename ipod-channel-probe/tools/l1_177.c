/* L1-177: 读出 SPD 的 3 个监听者对象及其 vtable，确认到底是谁在监听 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void** (*SelfFn)(void);
__attribute__((constructor)) void init(void){
    jam("=== l1_177 loaded pid=%d",getpid());
    void* L=dlopen("libSmartPhoneDeviceService.so",RTLD_NOW|RTLD_NOLOAD);
    if(!L){ jam("no SPD"); return; }
    SelfFn f=(SelfFn)dlsym(L,"_ZN7android23SmartPhoneDeviceService4selfEv");
    if(!f) return;
    void** slot=f(); if(!slot||!*slot) return;
    uint32_t* p=(uint32_t*)*slot;
    uint32_t n=p[0x24/4], arr=p[0x20/4];
    jam("listeners=%u arr=%08x", n, arr);
    for(uint32_t i=0;i<n && i<8;i++){
        uint32_t obj=*(uint32_t*)(uintptr_t)(arr+i*4);
        uint32_t vt=obj?*(uint32_t*)(uintptr_t)obj:0;
        jam("  [%u] obj=%08x vtable=%08x", i, obj, vt);
    }
    jam("l1_177 done");
}
