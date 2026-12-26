/* L1-185: 全新进程里第一次调用就带上正确参数 iapInit(2, 0x1340) */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*Fn2)(int,int);
typedef int (*Fn)(void);
__attribute__((constructor)) void init(void){
    jam("=== l1_185 loaded pid=%d",getpid());
    void* L=dlopen("libiap_middleware_dio.so",RTLD_NOW|RTLD_NOLOAD);
    if(!L){ L=dlopen("/system/lib/libiap_middleware_dio.so",RTLD_NOW); jam("fresh dlopen=%p",L); }
    if(!L){ jam("no lib"); return; }
    Fn2 i2=(Fn2)dlsym(L,"iapInit");
    Fn  st=(Fn)dlsym(L,"iapStart");
    jam("iapInit=%p iapStart=%p",i2,st);
    if(i2) jam("iapInit(2,0x1340) = %d", i2(2,0x1340));
    if(st) jam("iapStart() = %d", st());
    jam("l1_185 done");
}
