#include <dlfcn.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <unistd.h>
#include <string.h>
#include <android/log.h>
#define TAG "MmActivate"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
#define CALLI(lbl,expr) do{if(sigsetjmp(g_jmp,1)==0){g_guard=1;int _v=(int)(expr);g_guard=0;say("%s -> %d",lbl,_v);}else say("%s -> FAULT",lbl);}while(0)
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("activate loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0;
    sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    void* mm=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD); if(!mm) mm=dlopen("/system/lib/libmediamanager.so",RTLD_NOW);
    if(!mm){say("no mm");goto out;}
    typedef void(*createFn)(void*,const void*); typedef int(*ifi)(void*,int); typedef int(*ifii)(void*,int,int);
    createFn create=(createFn)dlsym(mm,"_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    ifi getCurSource=(ifi)dlsym(mm,"_ZN7android6Source12getCurSourceEi");
    ifii setMediaStatus=(ifii)dlsym(mm,"_ZN7android6Source14setMediaStatusEii");
    ifii onAct=(ifii)dlsym(mm,"_ZN7android6Source19onRequestActivationEii");
    ifii onPlay=(ifii)dlsym(mm,"_ZN7android6Source19onRequestSourcePlayEii");
    ifii change2=(ifii)dlsym(mm,"_ZN7android6Source14changeSourceOnEii");
    say("create=%p setStatus=%p onAct=%p onPlay=%p changeOn=%p",create,setMediaStatus,onAct,onPlay,change2);
    uint32_t src=0,nul=0; if(create) create(&src,&nul); say("SRC=%08x",src); if(!src) goto out;
    if(getCurSource) CALLI("getCurSource pre",getCurSource((void*)src,1));
    if(setMediaStatus) CALLI("setMediaStatus(203,3)",setMediaStatus((void*)src,203,3));
    usleep(150000);
    if(onAct) CALLI("onRequestActivation(1,203)",onAct((void*)src,1,203));
    usleep(150000);
    if(onPlay) CALLI("onRequestSourcePlay(1,203)",onPlay((void*)src,1,203));
    usleep(300000);
    if(getCurSource) CALLI("getCurSource after",getCurSource((void*)src,1));
    if(change2) CALLI("changeSourceOn(1,203)",change2((void*)src,1,203));
    usleep(400000);
    if(getCurSource) CALLI("getCurSource after on",getCurSource((void*)src,1));
    say("activate done");
out: if(rf){fclose(rf);rf=NULL;}
}
