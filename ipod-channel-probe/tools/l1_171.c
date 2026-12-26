/* L1-171（只读诊断）: 取 SmartPhoneDeviceService::self() 后 dump 对象前 0x70 字节，
 * 不做任何调用，用来判断单例对象是否已被正确构造（usb_connect4iPod 曾在 String8::setTo 崩溃）。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void* (*SelfFn)(void);
__attribute__((constructor)) void init(void){
    jam("=== l1_171 loaded pid=%d",getpid());
    void* S=dlopen("libSmartPhoneDeviceService.so",RTLD_NOW|RTLD_NOLOAD);
    if(!S) S=dlopen("/system/lib/libSmartPhoneDeviceService.so",RTLD_NOW);
    if(!S){ jam("no SPD lib"); return; }
    SelfFn f=(SelfFn)dlsym(S,"_ZN7android23SmartPhoneDeviceService4selfEv");
    jam("self=%p",f); if(!f) return;
    void* o=f();
    jam("obj=%p",o); if(!o) return;
    uint32_t* p=(uint32_t*)o;
    for(int i=0;i<0x70;i+=16){
        jam("+%02x: %08x %08x %08x %08x", i, p[i/4], p[i/4+1], p[i/4+2], p[i/4+3]);
    }
    jam("l1_171 done");
}
