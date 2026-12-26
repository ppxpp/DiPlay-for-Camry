/* L1-284: 在 SMP 内走“原生”的 iPod 源状态通知链路：
 *   SysdSender::sendSourceStatusByByte(this=NULL, ID=1(iPod), value, 0)
 * 内部 = NPuComHandlerProxy::SendPerSourceStatusNotify -> TP49 帧发给 MCU。
 * 目的：验证 MCU 是否因为缺少 TP49“iPod 已就绪”而拒回 TP50 D0.1F。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <dlfcn.h>
#include <pthread.h>
#define LOGF "/data/local/tmp/l1_284.log"
static void jam(const char* fmt,...){
    FILE* f=fopen(LOGF,"a"); if(!f)return;
    va_list ap; va_start(ap,fmt); vfprintf(f,fmt,ap); va_end(ap);
    fputc('\n',f); fclose(f);
}
typedef void (*Sfn)(void*,int,unsigned char,int);
typedef void (*Dcmd)(void*,unsigned char,unsigned char);
static void* run(void* x){
    sleep(1);
    void* h=dlopen("libsysdIF.so",RTLD_NOW|RTLD_NOLOAD); if(!h) h=dlopen("/system/lib/libsysdIF.so",RTLD_NOW);
    jam("libsysdIF=%p",h);
    Sfn s=(Sfn)dlsym(RTLD_DEFAULT,"_ZN12MediaLibrary10SysdSender22sendSourceStatusByByteE32NP_UCOM_SOC_SRC_STATUS_CHANGE_IDhb");
    Dcmd d=(Dcmd)dlsym(RTLD_DEFAULT,"_ZN12MediaLibrary10SysdSender17sendDirectCommandEhh");
    jam("sendSourceStatusByByte=%p sendDirectCommand=%p",s,d);
    if(s){
        // ID: 0=USB, 1=iPod ; 依次试 1(ON) / 3
        for(int v=1;v<=3;v+=2){ jam("-> TP49 iPod status value=%d",v); s(0,1,(unsigned char)v,0); usleep(400000); }
        jam("-> TP49 USB status value=1"); s(0,0,1,0); usleep(300000);
    }
    if(d){
        jam("-> sendDirectCommand(0x00,0x1F)");
        d(0,0x00,0x1F);
    }
    jam("done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_284 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run,0);
}
