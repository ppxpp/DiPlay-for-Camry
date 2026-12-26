#include <stdio.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/ipod_read.log"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
static void* run(void* a){
    void* h=dlopen("libSourceSts.so",RTLD_NOW|RTLD_NOLOAD);
    jam("libSourceSts=%p",h);
    if(!h) return 0;
    int(*f)(void*,int,int)=(int(*)(void*,int,int))dlsym(h,"_ZN12MediaLibrary12LibSourceSts16setUsb1SourceStsENS_16SOURCE_ON_STATUSENS_30SOURCE_STS_USB1_CONNECT_DEVICEENS_20SOURCE_STS_PLAY_PARTE");
    jam("setUsb1SourceSts=%p",f);
    if(!f) return 0;
    int devs[9]={1,2,3,4,5,6,7,8,9};
    for(int i=0;i<9;i++){
        jam("call setUsb1(on=1,dev=%d,play=1)",devs[i]);
        f(0,1,devs[i]<<8|1);  /* pack: dev<<8 | play? unknown packing; try raw combos next */
        usleep(800000);
    }
    jam("sweep done");
    return 0;
}
__attribute__((constructor)) void init(void){ jam("=== srcsts97 loaded pid=%d",getpid()); pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t); }
