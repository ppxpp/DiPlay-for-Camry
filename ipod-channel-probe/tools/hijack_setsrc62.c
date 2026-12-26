#include <dlfcn.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf;
static void say(const char* fmt,...){char b[256];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("setsrc62 pid=%d",getpid());
    void* mm=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD); if(!mm) mm=dlopen("/system/lib/libmediamanager.so",RTLD_NOW);
    if(!mm){say("no libmm");goto out;}
    typedef void(*createFn)(void*,const void*); createFn create=(createFn)dlsym(mm,"_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    typedef int(*smsFn)(void*,int,int); smsFn sms=(smsFn)dlsym(mm,"_ZN7android6Source14setMediaStatusEii");
    say("create=%p setMediaStatus=%p",create,sms);
    uint32_t src=0,nul=0; if(create) create(&src,&nul); say("SRC=%08x",src); if(!src)goto out;
    if(sms){ int r=sms((void*)src,203,3); say("setMediaStatus(203,3) -> %d",r); }
    say("setsrc62 done");
out: if(rf){fclose(rf);rf=NULL;}
}
