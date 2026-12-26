/* L1-215: 用 eventId=0（GENERAL_ON_FINISH_START_BT, argc=1）验证 onBTEvent 的调用约定是否生效 */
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
    jam("=== l1_215 loaded pid=%d",getpid());
    void* I=dlopen("libiosmgr.so",RTLD_NOW|RTLD_NOLOAD); if(!I){ jam("no lib"); return; }
    SelfFn sf=(SelfFn)dlsym(I,"_ZN7android6IOSMgr4selfEv");
    EvFn ev=(EvFn)dlsym(I,"_ZN7android6IOSMgr9onBTEventEiiPKl");
    if(!sf||!ev){ jam("no syms"); return; }
    void** sl=sf(); if(!sl||!*sl){ jam("null"); return; }
    int a[3]={0,0,0};
    jam("ev(0,1) = %d", ev(*sl,0,1,a));
    usleep(400000);
    jam("ev(0x72,1) = %d", ev(*sl,0x72,1,a));
    usleep(400000);
    jam("ev(0xcf,3) = %d", ev(*sl,0xcf,3,a));
    jam("l1_215 done");
}
