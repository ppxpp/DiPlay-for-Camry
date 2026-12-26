/* L1-187: 逐个调用 iAP 中间件的子初始化，定位 iapInit 返回 4 的具体失败步骤 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*Fn)(void);
typedef int (*Fn3)(int,int,int);
__attribute__((constructor)) void init(void){
    jam("=== l1_187 loaded pid=%d",getpid());
    void* L=dlopen("libiap_middleware_dio.so",RTLD_NOW|RTLD_NOLOAD);
    if(!L){ L=dlopen("/system/lib/libiap_middleware_dio.so",RTLD_NOW); }
    if(!L){ jam("no lib"); return; }
    Fn mtx=(Fn)dlsym(L,"iapMutexCreate");
    Fn3 sem=(Fn3)dlsym(L,"iapSemCreate");
    Fn ctrl=(Fn)dlsym(L,"iapDeviceCtrlGetCmdCtrlDataInit");
    Fn task=(Fn)dlsym(L,"iapTaskLibInit");
    jam("mutexCreate=%p semCreate=%p ctrlInit=%p taskLib=%p",mtx,sem,ctrl,task);
    if(task) jam("iapTaskLibInit() = %d", task());
    if(mtx)  jam("iapMutexCreate() = %d", mtx());
    if(sem)  jam("iapSemCreate(2,0,1) = %d", sem(2,0,1));
    if(ctrl) jam("iapDeviceCtrlGetCmdCtrlDataInit() = %d", ctrl());
    jam("l1_187 done");
}
