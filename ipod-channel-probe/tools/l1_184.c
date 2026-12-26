/* L1-184: 在"全新进程"里第一次调用 iapInit/iapStart，判断返回值 4 是否表示"已初始化" */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*Fn)(void);
__attribute__((constructor)) void init(void){
    jam("=== l1_184 loaded pid=%d",getpid());
    void* L=dlopen("libiap_middleware_dio.so",RTLD_NOW|RTLD_NOLOAD);
    jam("noload=%p",L);
    if(!L){ L=dlopen("/system/lib/libiap_middleware_dio.so",RTLD_NOW); jam("fresh dlopen=%p",L); }
    if(!L) return;
    Fn ini=(Fn)dlsym(L,"iapInit"), st=(Fn)dlsym(L,"iapStart");
    jam("iapInit=%p iapStart=%p",ini,st);
    if(ini) jam("iapInit() = %d", ini());
    if(st)  jam("iapStart() = %d", st());
    jam("l1_184 done");
}
