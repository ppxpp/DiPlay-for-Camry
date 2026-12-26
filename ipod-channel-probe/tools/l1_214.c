/* L1-214: 直接投递 DEVICE_ON_CONNECTION_RESULT 事件（IOSMgr::onBTEvent eventId=0xCF, argc=3）
 * 依据真机日志：该事件 → BitDataChanged BD2 |= 0x40|0x80 → MCU 才认 0x1F。 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void** (*SelfFn)(void);
typedef int (*EvFn)(void*,int,int,int*);
__attribute__((constructor)) void init(void){
    jam("=== l1_214 loaded pid=%d",getpid());
    void* I=dlopen("libiosmgr.so",RTLD_NOW|RTLD_NOLOAD);
    if(!I){ jam("no iosmgr"); return; }
    SelfFn sf=(SelfFn)dlsym(I,"_ZN7android6IOSMgr4selfEv");
    EvFn ev=(EvFn)dlsym(I,"_ZN7android6IOSMgr9onBTEventEiiPKl");
    jam("self=%p onBTEvent=%p",sf,ev);
    if(!sf||!ev) return;
    void** sl=sf(); if(!sl||!*sl){ jam("null"); return; }
    void* ios=*sl;
    int a1[3]={0,0,0};  jam("onBTEvent(0xCF,3,{0,0,0}) = %d", ev(ios,0xCF,3,a1));
    usleep(500000);
    int a2[3]={0,1,0};  jam("onBTEvent(0xCF,3,{0,1,0}) = %d", ev(ios,0xCF,3,a2));
    jam("l1_214 done");
}
