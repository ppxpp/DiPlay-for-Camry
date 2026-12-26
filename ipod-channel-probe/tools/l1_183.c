/* L1-183: 直接调 iapInit() / iapStart()，记录返回值，定位 iAP 栈启动到哪一步失败 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*Fn)(void);
__attribute__((constructor)) void init(void){
    jam("=== l1_183 loaded pid=%d",getpid());
    void* L=dlopen("libiap_middleware_dio.so",RTLD_NOW|RTLD_NOLOAD);
    if(!L){ jam("lib not loaded"); return; }
    Fn ini=(Fn)dlsym(L,"iapInit");
    Fn st=(Fn)dlsym(L,"iapStart");
    jam("iapInit=%p iapStart=%p",ini,st);
    if(ini) jam("iapInit() = %d", ini());
    if(st) jam("iapStart() = %d", st());
    if(st) jam("iapStart() again = %d", st());
    jam("l1_183 done");
}
