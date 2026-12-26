#include <dlfcn.h>
#include <pthread.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>
#define TAG "Soon49"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
struct W{void* lib; int(*soon)(void*,const int*,int,int); volatile int done; volatile int ret;};
static void* w(void*a){struct W*c=a; int d=0; say("IpodLib::sourceOnOff(&0,1,0)..."); c->ret=c->soon(c->lib,&d,1,0); c->done=1; say("sourceOnOff -> %d",c->ret); return 0;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("soon49 loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0; sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    void* ip=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD); if(!ip){say("no libipod");goto out;}
    typedef void*(*S)(void);
    S gi=(S)dlsym(ip,"_ZN14media_lib_ipod7IpodLib11getInstanceEv");
    void* lib=gi?gi():0; say("IpodLib*=%p",lib);
    int(*soon)(void*,const int*,int,int)=(int(*)(void*,const int*,int,int))dlsym(ip,"_ZN14media_lib_ipod7IpodLib11sourceOnOffERKibNS_20LIB_IPOD_SCREEN_TypeE");
    say("sourceOnOff=%p",soon);
    if(lib&&soon){ struct W c; memset(&c,0,sizeof(c)); c.lib=lib; c.soon=soon; pthread_t t; pthread_create(&t,0,w,&c); pthread_setname_np(t,"w-soon"); say("W started"); for(int i=0;i<35;i++){usleep(100000); if(c.done)break;} say("after: done=%d ret=%d",c.done,c.ret);} else say("skip");
    say("soon49 done");
out: if(rf){fclose(rf);rf=NULL;}
}
