/* L1-190: 复现 iapDeviceCtrlGetCmdCtrlDataInit 内部用的创建参数 iapSemCreate(2,1,2) 与 iapMutexCreate() */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*Fn3)(int,int,int);
typedef int (*Fn)(void);
__attribute__((constructor)) void init(void){
    jam("=== l1_190 loaded pid=%d",getpid());
    void* L=dlopen("libiap_middleware_dio.so",RTLD_NOW|RTLD_NOLOAD);
    if(!L){ L=dlopen("/system/lib/libiap_middleware_dio.so",RTLD_NOW); }
    if(!L){ jam("no lib"); return; }
    Fn3 sem=(Fn3)dlsym(L,"iapSemCreate");
    Fn  mtx=(Fn)dlsym(L,"iapMutexCreate");
    jam("sem=%p mtx=%p",sem,mtx);
    if(sem){ jam("iapSemCreate(2,1,2) = %d", sem(2,1,2)); jam("again = %d", sem(2,1,2)); }
    if(mtx){ jam("iapMutexCreate() = %d", mtx()); }
    if(sem){ jam("iapSemCreate(2,1,2) #3 = %d", sem(2,1,2)); }
    jam("l1_190 done");
}
