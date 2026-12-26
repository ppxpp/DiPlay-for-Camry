/* L1-202: 按 iapDeviceManagerInit 的顺序，把各个 LibInit 先跑一遍，再跑 ctrlInit。
 * 依据: ctrlInit 里 iapMutexCreate() 连续失败(3/4)，怀疑 mutex 池没初始化。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*Fn)(void);
__attribute__((constructor)) void init(void){
    jam("=== l1_202 loaded pid=%d",getpid());
    void* L=dlopen("libiap_middleware_dio.so",RTLD_NOW|RTLD_NOLOAD);
    if(!L) L=dlopen("/system/lib/libiap_middleware_dio.so",RTLD_NOW);
    if(!L){ jam("no lib"); return; }
    const char* order[]={"iaplogInit","iapMsgBufLibInit","iapModuleStartCtrlInfoInit","iapTaskLibInit","iapMutexLibInit","iapCondLibInit","iapSemLibInit"};
    for(int i=0;i<7;i++){ Fn f=(Fn)dlsym(L,order[i]); if(f) jam("%s() = %d",order[i],f()); else jam("%s missing",order[i]); }
    Fn ctrl=(Fn)dlsym(L,"iapDeviceCtrlGetCmdCtrlDataInit");
    if(ctrl) jam("iapDeviceCtrlGetCmdCtrlDataInit() = %d", ctrl());
    Fn ini=(Fn)dlsym(L,"iapInit"); Fn st=(Fn)dlsym(L,"iapStart");
    if(ini) jam("iapInit(no-arg) = %d", ini());
    if(st)  jam("iapStart() = %d", st());
    jam("l1_202 done");
}
