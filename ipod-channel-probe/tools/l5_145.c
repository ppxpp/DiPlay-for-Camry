/* L5-145: 从 mediamanager 向 MCU 发送 TP51 D0.90 D1.05 D2.1F D3.00（USB1 设备信息=iPod）
 * 已验证该 API 能真正出帧（logcat: Send TP51 D0.90 D1.05 D2.1F D3.00）
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*Fn4)(void*,int,int,int,int);
__attribute__((constructor)) void init(void){
    jam("=== l5_145 loaded pid=%d",getpid());
    void* S=dlopen("libsysdIF.so",RTLD_NOW|RTLD_NOLOAD);
    if(!S) S=dlopen("/system/lib/libsysdIF.so",RTLD_NOW);
    if(!S){ jam("no libsysdIF"); return; }
    Fn4 f=(Fn4)dlsym(S,"_ZN12MediaLibrary10SysdSender23sendSourceDirectCommandEhhhh");
    jam("fn=%p",f); if(!f) return;
    int r=f(0,0x51,0x90,0x05,0x1F);
    jam("TP51(90,05,1F) -> %d",r);
    jam("l5_145 done");
}
