/* L5-143: 在 mediamanager 里直接调 SysdSender::sendSourceDirectCommand(4参)，
 * 目的：反解该 API 的参数顺序（tp,d0,d1,d2），从而能自己往 MCU 发 TP50/TP51 任意帧。
 * 目标进程: mediamanager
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
static Fn4 g_f;
static void* run(void* a){
    int cand[5][4]={{0x50,0x00,0x1F,0x00},{0x51,0x90,0x05,0x00},{0x90,0x05,0x1F,0x00},{0x51,0x90,0x05,0x1F},{0x50,0x00,0x19,0x00}};
    for(int i=0;i<5;i++){
        int r=g_f(0,cand[i][0],cand[i][1],cand[i][2],cand[i][3]);
        jam("sendDirectCommand4(%02x,%02x,%02x,%02x) -> %d",cand[i][0],cand[i][1],cand[i][2],cand[i][3],r);
        usleep(900000);
    }
    jam("l5_143 done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l5_143 loaded pid=%d",getpid());
    void* S=dlopen("libsysdIF.so",RTLD_NOW|RTLD_NOLOAD);
    if(!S) S=dlopen("/system/lib/libsysdIF.so",RTLD_NOW);
    jam("libsysdIF=%p",S); if(!S) return;
    g_f=(Fn4)dlsym(S,"_ZN12MediaLibrary10SysdSender23sendSourceDirectCommandEhhhh");
    jam("sendSourceDirectCommand4=%p",g_f); if(!g_f) return;
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
}
