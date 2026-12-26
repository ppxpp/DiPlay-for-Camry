/* L1-182: 直接调用 libiap_middleware_dio.so 的 iapInit()，观察返回值，
 * 判断 _initIAP 里那个 "iapInit(...)error" 是不是因为"已初始化"或参数无关。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*InitFn)(void);
typedef int (*Init2Fn)(int,int);
__attribute__((constructor)) void init(void){
    jam("=== l1_182 loaded pid=%d",getpid());
    void* L=dlopen("libiap_middleware_dio.so",RTLD_NOW|RTLD_NOLOAD);
    jam("libiap_middleware_dio=%p",L);
    if(!L) return;
    InitFn f=(InitFn)dlsym(L,"iapInit");
    jam("iapInit=%p",f); if(!f) return;
    jam("iapInit() = %d", f());
    jam("iapInit() again = %d", f());
    Init2Fn g=(Init2Fn)f;
    jam("iapInit(2,0x1340) = %d", g(2,0x1340));
    jam("l1_182 done");
}
