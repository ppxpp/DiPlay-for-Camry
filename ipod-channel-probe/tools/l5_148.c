/* L5-148: 参数映射测试：5 参 sendSourceDirectCommand(0x11,0x22,0x33,0x44,0x55)
 * 看 logcat 里 "Send TPxx D0.xx D1.xx D2.xx D3.xx" 如何对应，从而确定 TP/各 D 字节的取参顺序。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*Fn5)(void*,int,int,int,int,int);
static Fn5 g5;
static void* run(void* a){
    jam("5(11,22,33,44,55) -> %d", g5(0,0x11,0x22,0x33,0x44,0x55));
    usleep(1200000);
    jam("5(51,90,05,1F,01) -> %d", g5(0,0x51,0x90,0x05,0x1F,0x01));
    usleep(1200000);
    jam("l5_148 done"); return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l5_148 loaded pid=%d",getpid());
    void* S=dlopen("libsysdIF.so",RTLD_NOW|RTLD_NOLOAD);
    if(!S) S=dlopen("/system/lib/libsysdIF.so",RTLD_NOW);
    if(!S){ jam("no libsysdIF"); return; }
    g5=(Fn5)dlsym(S,"_ZN12MediaLibrary10SysdSender23sendSourceDirectCommandEhhhhh");
    jam("f5=%p",g5); if(!g5) return;
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
}
