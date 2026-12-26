#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/ipod_read.log"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int(*SetUsbFn)(void*,int,int,int);
static void* run(void* a){
    void* h=dlopen("libSourceSts.so",RTLD_NOW|RTLD_NOLOAD);
    jam("srcsts102 libSourceSts=%p",h);
    if(!h) return 0;
    SetUsbFn f=(SetUsbFn)dlsym(h,"_ZN12MediaLibrary12LibSourceSts16setUsb1SourceStsENS_16SOURCE_ON_STATUSENS_30SOURCE_STS_USB1_CONNECT_DEVICEENS_20SOURCE_STS_PLAY_PARTE");
    jam("setUsb1=%p",f);
    if(!f) return 0;
    for(int on=1;on<=2;on++){
      for(int dev=1;dev<=9;dev++){
        int r=f(0,on,dev,1);
        jam("setUsb1(on=%d,dev=%d,play=1) -> %d",on,dev,r);
        usleep(900000);
      }
    }
    jam("srcsts102 done");
    return 0;
}
__attribute__((constructor)) void init(void){ jam("=== srcsts102 loaded pid=%d",getpid()); pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t); }
