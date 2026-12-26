/* L5-133: 在 sysd 进程内向 MCU 上报 "iPod 源状态"（TPE9/TPEB 通道）
 * 目标进程: sysd  —— 只有 sysd 持有所需 NPuCom 通道，其它进程调用会静默失败（实测）
 * 观察: logcat 中 "Send TPE9"/"Send TPEB" 的 D0.. 字节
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
typedef int (*By2Fn)(int id1,int id2,int b1,int b2,int flag);
static By1Fn g_b1; static By2Fn g_b2;
static void* run(void* a){
    /* 先用已知源(usb1=9)校准编码：如果这条能在 logcat 看到 TPE9，说明通道可用 */
    if(g_b1){
        jam("byByte(9,1,1) = %d", g_b1(9,1,1));
        usleep(600000);
        /* iPod 源 0x1F 的几种候选状态写法 */
        int vals[4]={1,3,0x11,0x10};
        for(int i=0;i<4;i++){ jam("byByte(0x1F,%d,1) = %d", vals[i], g_b1(0x1F,vals[i],1)); usleep(600000); }
    }
    if(g_b2){
        jam("by2Byte(1,0x1F,0,0,1) = %d", g_b2(1,0x1F,0,0,1));
        usleep(600000);
        jam("by2Byte(0x1F,0x1F,1,0,1) = %d", g_b2(0x1F,0x1F,1,0,1));
        usleep(600000);
    }
    jam("l5_133 done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l5_133 loaded pid=%d",getpid());
    void* S=dlopen("libsysdIF.so",RTLD_NOW|RTLD_NOLOAD);
    if(!S) S=dlopen("/system/lib/libsysdIF.so",RTLD_NOW);
    jam("libsysdIF=%p",S);
    if(!S) return;
    g_b1=(By1Fn)dlsym(S,"_ZN12MediaLibrary10SysdSender22sendSourceStatusByByteE32NP_UCOM_SOC_SRC_STATUS_CHANGE_IDhb");
    g_b2=(By2Fn)dlsym(S,"_ZN12MediaLibrary10SysdSender23sendSourceStatusBy2ByteE32NP_UCOM_SOC_SRC_STATUS_CHANGE_IDS1_hhb");
    jam("byByte=%p by2Byte=%p",g_b1,g_b2);
    if(!g_b1&&!g_b2) return;
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
}
