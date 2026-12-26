#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void (*CtorFn)(void*);
typedef int (*Usb1Fn)(void*,int,int,int);
static void* g_o; static Usb1Fn g_f;
static void* run(void* a){
    for(int dev=1;dev<=9;dev++){
        for(int play=0;play<=2;play++){
            int r=g_f(g_o,1,dev,play);
            jam("usb1(on=1,dev=%d,play=%d)=%d",dev,play,r);
            usleep(400000);
        }
    }
    jam("l4_126 sweep done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l4_126 loaded pid=%d",getpid());
    void* S=dlopen("libSourceSts.so",RTLD_NOW|RTLD_NOLOAD);
    if(!S){ S=dlopen("/system/lib/libSourceSts.so",RTLD_NOW); }
    jam("libSourceSts=%p",S);
    if(!S) return;
    CtorFn ctor=(CtorFn)dlsym(S,"_ZN12MediaLibrary12LibSourceStsC1Ev");
    g_f=(Usb1Fn)dlsym(S,"_ZN12MediaLibrary12LibSourceSts16setUsb1SourceStsENS_16SOURCE_ON_STATUSENS_30SOURCE_STS_USB1_CONNECT_DEVICEENS_20SOURCE_STS_PLAY_PARTE");
    jam("ctor=%p setUsb1=%p",ctor,g_f);
    if(!g_f) return;
    static uint32_t obj[32];
    if(ctor) ctor(obj);
    g_o=obj;
    pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t);
}
