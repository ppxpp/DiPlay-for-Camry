/* L5-180: 用 NPuComSendChangeBD（11 字节全量 BD）复现真机插入时的位图
 * 真机日志: BD1 24 BD2 28->68->e8 BD3 00 BD4 40 BD5 50
 * 目标: 让 sysd 真的发出 "===BitDataChanged=== ..." 帧
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*AllFn)(void* self,const void* bd);
static AllFn g;
static void* run(void* a){
    uint8_t bd[11]={0x24,0xE8,0x00,0x40,0x50,0,0,0,0,0,0};
    jam("ChangeBitData(all11) bd=%02x %02x %02x %02x %02x ...", bd[0],bd[1],bd[2],bd[3],bd[4]);
    int r=g(0,bd);
    jam("-> %d", r);
    usleep(1000000);
    uint8_t bd2[11]={0x24,0x28,0x00,0x40,0x50,0,0,0,0,0,0};
    jam("restore bd2=%02x %02x ... -> %d", bd2[0],bd2[1], g(0,bd2));
    jam("l5_180 done"); return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l5_180 loaded pid=%d",getpid());
    void* S=dlopen("libsysdIF.so",RTLD_NOW|RTLD_NOLOAD);
    if(!S) S=dlopen("/system/lib/libsysdIF.so",RTLD_NOW);
    if(!S){ jam("no libsysdIF"); return; }
    g=(AllFn)dlsym(S,"_ZN12MediaLibrary10SysdSender13ChangeBitDataER18NPuComSendChangeBD");
    jam("ChangeBitData(all)=%p",g); if(!g) return;
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
}
