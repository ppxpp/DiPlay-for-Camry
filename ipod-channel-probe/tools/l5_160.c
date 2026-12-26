/* L5-160: 在 sysd 内调用 LibSourceSts 的 sendSourceStatusByByte，验证能否真正发出 TPE9 帧。
 * 交替 1/0，以触发"边沿"发送（实测断开设备时 MCU 侧出现 TPE9 D0.01/D0.00）。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*By1Fn)(int id,int val,int flag);
static By1Fn g;
static void* run(void* a){
    int ids[3]={0,0,0};
    int vals[6]={0,1,0,1,0,1};
    for(int i=0;i<6;i++){
        int r=g(ids[i%3],vals[i],1);
        jam("byByte(id=%d,val=%d,1) -> %d", ids[i%3], vals[i], r);
        usleep(800000);
    }
    /* 再试 id=1..4 各一次 val=1 */
    for(int id=1;id<=4;id++){ jam("byByte(id=%d,val=1,1) -> %d", id, g(id,1,1)); usleep(700000); }
    jam("l5_160 done"); return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l5_160 loaded pid=%d",getpid());
    void* S=dlopen("libsysdIF.so",RTLD_NOW|RTLD_NOLOAD);
    if(!S) S=dlopen("/system/lib/libsysdIF.so",RTLD_NOW);
    if(!S){ jam("no libsysdIF"); return; }
    g=(By1Fn)dlsym(S,"_ZN12MediaLibrary10SysdSender22sendSourceStatusByByteE32NP_UCOM_SOC_SRC_STATUS_CHANGE_IDhb");
    jam("byByte=%p",g); if(!g) return;
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
}
