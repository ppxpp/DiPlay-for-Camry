/* L1-189: 连调 iapDeviceCtrlGetCmdCtrlDataInit() 三次，判断返回值 2 是句柄还是错误 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*Fn)(void);
__attribute__((constructor)) void init(void){
    jam("=== l1_189 loaded pid=%d",getpid());
    void* L=dlopen("libiap_middleware_dio.so",RTLD_NOW|RTLD_NOLOAD);
    if(!L){ L=dlopen("/system/lib/libiap_middleware_dio.so",RTLD_NOW); }
    if(!L){ jam("no lib"); return; }
    Fn f=(Fn)dlsym(L,"iapDeviceCtrlGetCmdCtrlDataInit");
    if(!f){ jam("no sym"); return; }
    jam("ctrlInit#1 = %d", f());
    jam("ctrlInit#2 = %d", f());
    jam("ctrlInit#3 = %d", f());
    jam("l1_189 done");
}
