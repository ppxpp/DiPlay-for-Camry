/* L1-181: SPD 设好 hidPath 后，调用 IOSMgr::initInstance("iPod","Virtual",0)
 * 目的：让 iAP 栈真正起来（预期会去 open 我们给的 fifoPath）。
 * 注意：self() 返回的是 &gInstance，需要解引用一次。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void** (*SelfFn)(void);
typedef int (*Conn4Fn)(void*,int,int,const char*,int);
typedef int (*InitInstFn)(void*,const char*,const char*,int);
static SelfFn g_spd_self,g_ios_self; static Conn4Fn g_conn; static InitInstFn g_init;
static void* run(void* a){
    /* 1) SPD: 干净接入沿 */
    void** sslot=g_spd_self(); if(!sslot||!*sslot){ jam("SPD null"); return 0; }
    void* spd=*sslot;
    *((uint8_t*)spd+0x64)=0;
    int r=g_conn(spd,0,0,"/data/local/tmp/fake_hidraw",0);
    jam("usb_connect4iPod=%d connected0=%u hid0=%08x", r, *((uint8_t*)spd+0x64), *(uint32_t*)((uint8_t*)spd+0x54));
    /* 2) IOSMgr */
    void** islot=g_ios_self(); if(!islot||!*islot){ jam("IOSMgr null"); return 0; }
    void* ios=*islot;
    jam("IOSMgr obj=%p -> initInstance(\"iPod\",\"Virtual\",0)", ios);
    int r2=g_init(ios,"iPod","Virtual",0);
    jam("<- initInstance=%d", r2);
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_181 loaded pid=%d",getpid());
    void* S=dlopen("libSmartPhoneDeviceService.so",RTLD_NOW|RTLD_NOLOAD);
    void* I=dlopen("libiosmgr.so",RTLD_NOW|RTLD_NOLOAD);
    jam("SPD=%p IOS=%p",S,I); if(!S||!I) return;
    g_spd_self=(SelfFn)dlsym(S,"_ZN7android23SmartPhoneDeviceService4selfEv");
    g_conn=(Conn4Fn)dlsym(S,"_ZN7android23SmartPhoneDeviceService16usb_connect4iPodEiiPKcb");
    g_ios_self=(SelfFn)dlsym(I,"_ZN7android6IOSMgr4selfEv");
    g_init=(InitInstFn)dlsym(I,"_ZN7android6IOSMgr12initInstanceEPKcS2_i");
    jam("syms spd_self=%p conn=%p ios_self=%p init=%p",g_spd_self,g_conn,g_ios_self,g_init);
    if(!g_spd_self||!g_conn||!g_ios_self||!g_init) return;
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
}
