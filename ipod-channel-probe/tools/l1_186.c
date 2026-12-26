/* L1-186: 先注册 tagging 回调（iapRegTaggingCallback），再 iapInit(2,0x1340)/iapStart()。
 * 依据: 固件字符串 "iapInitTaggingBackupData: Init func is NULL" —— 怀疑 init 需要先注册该回调。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
static int dummy_cb(int a,int b,void* c){ (void)a;(void)b;(void)c; return 0; }
typedef int (*RegCbFn)(void*);
typedef int (*Fn2)(int,int);
typedef int (*Fn)(void);
__attribute__((constructor)) void init(void){
    jam("=== l1_186 loaded pid=%d",getpid());
    void* L=dlopen("libiap_middleware_dio.so",RTLD_NOW|RTLD_NOLOAD);
    if(!L){ L=dlopen("/system/lib/libiap_middleware_dio.so",RTLD_NOW); jam("fresh dlopen=%p",L); }
    if(!L){ jam("no lib"); return; }
    RegCbFn reg=(RegCbFn)dlsym(L,"iapRegTaggingCallback");
    Fn2 ini=(Fn2)dlsym(L,"iapInit");
    Fn  st=(Fn)dlsym(L,"iapStart");
    jam("reg=%p init=%p start=%p",reg,ini,st);
    if(reg) jam("iapRegTaggingCallback(dummy) = %d", reg((void*)dummy_cb));
    if(ini) jam("iapInit(2,0x1340) = %d", ini(2,0x1340));
    if(st)  jam("iapStart() = %d", st());
    jam("l1_186 done");
}
