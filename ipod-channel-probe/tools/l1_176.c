/* L1-176: 先把 connected[0] 归零，制造一次"干净"的接入沿，再调 usb_connect4iPod。
 * 目的：排除 "WTF !!!! you give me two usb connect !!!!" 导致监听者不动作。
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
static SelfFn g_self; static Conn4Fn g_conn;
static void* run(void* a){
    void** slot=g_self(); if(!slot||!*slot){ jam("SPD null"); return 0; }
    void* spd=*slot;
    uint8_t* c=(uint8_t*)spd+0x64;
    jam("before: connected0=%u hid0=%08x", *c, *(uint32_t*)((uint8_t*)spd+0x54));
    *c=0;                                   /* 清 connected[0]，制造接入沿 */
    jam("cleared connected0=0");
    int r=g_conn(spd,0,0,"/data/local/tmp/fake_hidraw",0);
    jam("<- usb_connect4iPod=%d after connected0=%u", r, *c);
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_176 loaded pid=%d",getpid());
    void* L=dlopen("libSmartPhoneDeviceService.so",RTLD_NOW|RTLD_NOLOAD);
    if(!L) L=dlopen("/system/lib/libSmartPhoneDeviceService.so",RTLD_NOW);
    if(!L){ jam("no SPD"); return; }
    g_self=(SelfFn)dlsym(L,"_ZN7android23SmartPhoneDeviceService4selfEv");
    g_conn=(Conn4Fn)dlsym(L,"_ZN7android23SmartPhoneDeviceService16usb_connect4iPodEiiPKcb");
    if(!g_self||!g_conn){ jam("missing syms"); return; }
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
}
