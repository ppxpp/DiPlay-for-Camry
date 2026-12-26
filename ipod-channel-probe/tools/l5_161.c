/* L5-161: 在 sysd 内调用 NPuComHandlerProxy::ChangeBitData(NPuComChangeBDByBYTE&)，
 * 试探 key 编码。日志 "===BitDataChanged=== BD1..BD5" 会直接显示 old->new，可即时判断。
 * 真实 iPod 插入时出现: BD2 28->68->e8（0x40、0x80 两个位被置起）
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*Fn)(void* self,const void* st);
struct BD8 { uint32_t key; uint8_t val; uint8_t notify; uint16_t pad; };
static Fn g;
static void* run(void* a){
    uint32_t keys[6]={2,0x00000002+0,19,0x13,0x02000000,0x0002};
    for(int i=0;i<6;i++){
        struct BD8 st; st.key=keys[i]; st.val=0xE8; st.notify=1; st.pad=0;
        int r=g(0,&st);
        jam("ChangeBitData(key=%08x,val=E8,notify=1) -> %d", keys[i], r);
        usleep(900000);
    }
    jam("l5_161 done"); return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l5_161 loaded pid=%d",getpid());
    void* N=dlopen("libNPuComHandler.so",RTLD_NOW|RTLD_NOLOAD);
    if(!N) N=dlopen("/system/lib/libNPuComHandler.so",RTLD_NOW);
    jam("libNPuComHandler=%p",N); if(!N) return;
    g=(Fn)dlsym(N,"_ZN18NPuComHandlerProxy13ChangeBitDataER20NPuComChangeBDByBYTE");
    jam("ChangeBitData=%p",g); if(!g) return;
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
}
