/* L5-146: 重复发送 TP51 D0.90 D1.05 D2.1F（首次调用可能只做初始化，实测第4次才出帧）*/
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*Fn4)(void*,int,int,int,int);
static Fn4 g_f;
static void* run(void* a){
    for(int i=0;i<6;i++){ int r=g_f(0,0x51,0x90,0x05,0x1F); jam("TP51#%d -> %d",i+1,r); usleep(900000); }
    jam("l5_146 done"); return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l5_146 loaded pid=%d",getpid());
    void* S=dlopen("libsysdIF.so",RTLD_NOW|RTLD_NOLOAD);
    if(!S) S=dlopen("/system/lib/libsysdIF.so",RTLD_NOW);
    if(!S){ jam("no libsysdIF"); return; }
    g_f=(Fn4)dlsym(S,"_ZN12MediaLibrary10SysdSender23sendSourceDirectCommandEhhhh");
    jam("fn=%p",g_f); if(!g_f) return;
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
}
