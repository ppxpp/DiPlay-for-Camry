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
#define TAG "TestMode"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
static uint32_t g_vtable;
struct C1{void* self; int(*fn)(void*,int); int arg; volatile int done; volatile int ret;};
static void* w1(void*a){struct C1*c=a;c->ret=c->fn(c->self,c->arg);c->done=1;say("w1 audioOpenForTestMode -> %d",c->ret);return 0;}
struct C2{void* obj; int(*fn)(void*,int,int); volatile int done; volatile int ret;};
static void* w2(void*a){struct C2*c=a;c->ret=c->fn(c->obj,1,203);c->done=1;say("w2 onRequestActivation -> %d",c->ret);return 0;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("testmode loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0;
    sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    void* ip=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD); if(!ip){say("no libipod");goto out;}
    void* gi=dlsym(ip,"_ZN14media_lib_ipod7IpodLib11getInstanceEv");
    void* aot=dlsym(ip,"_ZN14media_lib_ipod7IpodLib20audioOpenForTestModeEi");
    void* act=dlsym(ip,"_ZN7android20IPODSourceController19onRequestActivationEii");
    void* vt=dlsym(ip,"_ZTVN7android20IPODSourceControllerE");
    say("getInstance=%p audioOpenForTestMode=%p onAct=%p vtable=%p",gi,aot,act,vt);
    if(!vt)goto out; g_vtable=(uint32_t)vt;
    /* 1) call audioOpenForTestMode(0) on IpodLib instance in worker */
    if(gi&&aot){
        void* lib=0; if(sigsetjmp(g_jmp,1)==0){g_guard=1;lib=((void*(*)(void))gi)();g_guard=0;}else lib=0;
        say("IpodLib instance=%p",lib);
        if(lib){ struct C1 c; memset(&c,0,sizeof(c)); c.self=lib;c.fn=(int(*)(void*,int))aot;c.arg=0; pthread_t t; pthread_create(&t,0,w1,&c); say("w1 started"); for(int i=0;i<20&&!c.done;i++)usleep(100000); if(c.done)say("w1 RESULT ret=%d",c.ret); else say("w1 TIMEOUT"); }
    }
    /* 2) find IPODSourceController and try activation in worker */
    FILE* m=fopen("/proc/self/maps","r"); char line[512]; uint32_t target=0;
    while(fgets(line,sizeof(line),m)){unsigned lo,hi;char p[8];if(sscanf(line,"%x-%x %7s",&lo,&hi,p)!=3)continue;if(p[0]!='r'||p[1]!='w')continue;if(hi-lo>0x2000000)continue;uint32_t*pp=(uint32_t*)lo;uint32_t*ee=(uint32_t*)hi;for(;pp<ee;pp++){if(*pp==g_vtable){uint32_t o=(uint32_t)pp;uint32_t f8=0;if(sigsetjmp(g_jmp,1)==0){g_guard=1;f8=((uint32_t*)o)[2];g_guard=0;}else f8=0; if(!target&&f8!=g_vtable&&f8>0x1000&&f8<0xc0000000)target=o;}}}
    fclose(m); say("controller=%08x",target);
    if(target&&act){ struct C2 c; memset(&c,0,sizeof(c)); c.obj=(void*)target;c.fn=(int(*)(void*,int,int))act; pthread_t t; pthread_create(&t,0,w2,&c); say("w2 started"); for(int i=0;i<25&&!c.done;i++)usleep(100000); if(c.done)say("w2 RESULT ret=%d",c.ret); else say("w2 TIMEOUT"); }
    say("testmode done");
out: if(rf){fclose(rf);rf=NULL;}
}
