/* L1-203: 先补齐 iAP 中间件的 LibInit（顺序同 iapDeviceManagerInit），再走 IOSMgr::initInstance。*/
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*Fn)(void);
typedef void** (*SelfFn)(void);
typedef int (*InitInstFn)(void*,const char*,const char*,int);
__attribute__((constructor)) void init(void){
    jam("=== l1_203 loaded pid=%d",getpid());
    void* L=dlopen("libiap_middleware_dio.so",RTLD_NOW|RTLD_NOLOAD);
    if(!L) L=dlopen("/system/lib/libiap_middleware_dio.so",RTLD_NOW);
    if(!L){ jam("no iap lib"); return; }
    const char* order[]={"iaplogInit","iapMsgBufLibInit","iapModuleStartCtrlInfoInit","iapTaskLibInit","iapMutexLibInit","iapCondLibInit","iapSemLibInit"};
    for(int i=0;i<7;i++){ Fn f=(Fn)dlsym(L,order[i]); if(f) jam("%s() = %d",order[i],f()); }
    Fn ctrl=(Fn)dlsym(L,"iapDeviceCtrlGetCmdCtrlDataInit");
    if(ctrl) jam("ctrlInit() = %d", ctrl());
    void* I=dlopen("libiosmgr.so",RTLD_NOW|RTLD_NOLOAD);
    if(!I){ jam("no iosmgr"); return; }
    SelfFn self=(SelfFn)dlsym(I,"_ZN7android6IOSMgr4selfEv");
    InitInstFn inst=(InitInstFn)dlsym(I,"_ZN7android6IOSMgr12initInstanceEPKcS2_i");
    jam("iosmgr self=%p inst=%p",self,inst);
    if(!self||!inst) return;
    void** slot=self(); if(!slot||!*slot){ jam("IOSMgr null"); return; }
    jam("IOSMgr=%p",*slot);
    jam("initInstance() = %d", inst(*slot,"iPod","Virtual",0));
    Fn st=(Fn)dlsym(L,"iapStart");
    if(st) jam("iapStart() = %d", st());
    jam("l1_203 done");
}
