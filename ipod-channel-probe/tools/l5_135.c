/* L5-135: 在 sysd 内直接走 NPuComHandlerProxy 发 TP51(源状态) 帧。
 * SendSourceStatusNotify(NPuComSrcStatus&, signed char) 的载荷 = 7 字节：
 *   [0..3]=field0  [4..5]=field1  [6]=flag
 * 日志 "Send TP51 D0.90 D1.05 D2.x D3.x" 对应 field0=0x00000590。
 * 目的：向 MCU 声明"USB1 上有一台 iPod（0x1F）在位"，看其是否放行 TP50 D1.1F。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*StatusNotifyFn)(void* self,const void* st,int flag);
struct SrcSt { uint32_t f0; uint16_t f1; } __attribute__((packed));
static StatusNotifyFn g_f;
static int send_one(uint16_t f1,int flag){
    struct SrcSt st; st.f0=0x00000590u; st.f1=f1;
    int r=g_f(0,&st,flag);
    jam("TP51 f0=0x00000590 f1=0x%04x flag=%d -> %d", f1, flag, r);
    return r;
}
static void* run(void* a){
    /* 先观察：不同 f1（D2/D3）组合 */
    send_one(0x0000,1); usleep(700000);
    send_one(0x001F,1); usleep(700000);   /* D2=1F */
    send_one(0x1F00,1); usleep(700000);   /* D3=1F */
    send_one(0x031F,1); usleep(700000);
    jam("l5_135 done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l5_135 loaded pid=%d",getpid());
    void* N=dlopen("libNPuComHandler.so",RTLD_NOW|RTLD_NOLOAD);
    if(!N) N=dlopen("/system/lib/libNPuComHandler.so",RTLD_NOW);
    jam("libNPuComHandler=%p",N);
    if(!N) return;
    g_f=(StatusNotifyFn)dlsym(N,"_ZN18NPuComHandlerProxy22SendSourceStatusNotifyER15NPuComSrcStatusa");
    jam("SendSourceStatusNotify=%p",g_f);
    if(!g_f) return;
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
}
