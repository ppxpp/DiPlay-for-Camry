/* L5-147: 复刻 l5_143 的调用节奏（实测能真正出帧），把第4发换成 5 参版本，
 * 目标帧: TP51 D0.90 D1.05 D2.1F D3.01  (= 源 0x1F 状态 0x01)
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*Fn4)(void*,int,int,int,int);
typedef int (*Fn5)(void*,int,int,int,int,int);
static Fn4 g4; static Fn5 g5;
static void* run(void* a){
    jam("c1 4(50,00,1F,00) -> %d", g4(0,0x50,0x00,0x1F,0x00)); usleep(900000);
    jam("c2 4(51,90,05,00) -> %d", g4(0,0x51,0x90,0x05,0x00)); usleep(900000);
    jam("c3 4(90,05,1F,00) -> %d", g4(0,0x90,0x05,0x1F,0x00)); usleep(900000);
    if(g5) jam("c4 5(51,90,05,1F,01) -> %d", g5(0,0x51,0x90,0x05,0x1F,0x01));
    else jam("c4 skipped: no 5-arg symbol");
    usleep(1200000);
    jam("c5 4(50,00,19,00) -> %d", g4(0,0x50,0x00,0x19,0x00));
    usleep(900000);
    jam("l5_147 done"); return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l5_147 loaded pid=%d",getpid());
    void* S=dlopen("libsysdIF.so",RTLD_NOW|RTLD_NOLOAD);
    if(!S) S=dlopen("/system/lib/libsysdIF.so",RTLD_NOW);
    if(!S){ jam("no libsysdIF"); return; }
    g4=(Fn4)dlsym(S,"_ZN12MediaLibrary10SysdSender23sendSourceDirectCommandEhhhh");
    g5=(Fn5)dlsym(S,"_ZN12MediaLibrary10SysdSender23sendSourceDirectCommandEhhhhh");
    jam("f4=%p f5=%p",g4,g5); if(!g4) return;
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
}
