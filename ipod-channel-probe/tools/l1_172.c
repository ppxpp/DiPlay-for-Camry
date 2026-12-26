/* L1-172: 触发 IOSMgr / AndrMgr 单例构造（它们的构造函数里会 registerConnectListener），
 * 然后回读 SmartPhoneDeviceService 的监听者数量，确认 SPD 是否终于"有人听"。
 * 只调用 self()，不做任何 connect 动作。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void* (*SelfFn)(void);
static void dump_spd(const char* tag){
    void* L=dlopen("libSmartPhoneDeviceService.so",RTLD_NOW|RTLD_NOLOAD);
    if(!L){ jam("%s: no SPD",tag); return; }
    SelfFn f=(SelfFn)dlsym(L,"_ZN7android23SmartPhoneDeviceService4selfEv");
    if(!f){ jam("%s: no self",tag); return; }
    void* o=f();
    uint32_t* p=(uint32_t*)o;
    jam("%s: SPD=%p listeners=%u array=%08x connected=%08x hidPath0=%08x", tag, o, p[0x24/4], p[0x20/4], p[0x64/4], p[0x54/4]);
}
__attribute__((constructor)) void init(void){
    jam("=== l1_172 loaded pid=%d",getpid());
    dump_spd("before");
    void* I=dlopen("libiosmgr.so",RTLD_NOW|RTLD_NOLOAD);
    jam("libiosmgr=%p",I);
    if(I){ SelfFn s=(SelfFn)dlsym(I,"_ZN7android6IOSMgr4selfEv"); jam("IOSMgr::self=%p",s); if(s){ void* o=s(); jam("IOSMgr=%p",o);} }
    void* A=dlopen("libandrmgr.so",RTLD_NOW|RTLD_NOLOAD);
    jam("libandrmgr=%p",A);
    if(A){ SelfFn s=(SelfFn)dlsym(A,"_ZN7android7AndrMgr4selfEv"); jam("AndrMgr::self=%p",s); if(s){ void* o=s(); jam("AndrMgr=%p",o);} }
    dump_spd("after");
    jam("l1_172 done");
}
