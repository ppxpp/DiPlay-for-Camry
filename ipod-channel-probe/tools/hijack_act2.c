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
#define TAG "Act2"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
#define RD(lbl,addr) do{if(sigsetjmp(g_jmp,1)==0){g_guard=1;uint32_t _v=*(volatile uint32_t*)(addr);g_guard=0;say("%s = %08x",lbl,_v);}else say("%s = FAULT",lbl);}while(0)
struct Ctx{void* obj; int(*fn)(void*,int,int); volatile int done; volatile int ret;};
static void* w(void* a){struct Ctx*c=(struct Ctx*)a; c->ret=c->fn(c->obj,1,203); c->done=1; say("worker: onRequestActivation -> %d",c->ret); return 0;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("act2 loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0;
    sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    void* ip=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD); if(!ip){say("no libipod");goto out;}
    void* vt=dlsym(ip,"_ZTVN7android20IPODSourceControllerE");
    void* act=dlsym(ip,"_ZN7android20IPODSourceController19onRequestActivationEii");
    say("vtable=%p act=%p",vt,act); if(!vt||!act)goto out;
    uint32_t vtable=(uint32_t)vt;
    FILE* m=fopen("/proc/self/maps","r"); char line[512]; uint32_t found[16]; int nf=0;
    while(fgets(line,sizeof(line),m)){unsigned lo,hi;char p[8];if(sscanf(line,"%x-%x %7s",&lo,&hi,p)!=3)continue;if(p[0]!='r'||p[1]!='w')continue;if(hi-lo>0x2000000)continue;uint32_t*pp=(uint32_t*)lo;uint32_t*ee=(uint32_t*)hi;for(;pp<ee;pp++){if(*pp==vtable&&nf<16)found[nf++]=(uint32_t)pp;}}
    fclose(m); say("candidates=%d",nf);
    uint32_t target=0;
    for(int i=0;i<nf;i++){uint32_t obj=found[i];uint32_t f8=0;if(sigsetjmp(g_jmp,1)==0){g_guard=1;f8=((uint32_t*)obj)[2];g_guard=0;}else f8=0;say("cand[%d]=%08x +8=%08x",i,obj,f8);if(!target&&f8!=vtable&&f8>0x1000&&f8<0xc0000000){target=obj;}}
    say("target=%08x",target); if(!target)goto out;
    RD("t+8",&((uint32_t*)target)[2]); RD("t+16",&((uint32_t*)target)[4]); RD("t+24",&((uint32_t*)target)[6]);
    struct Ctx c; memset(&c,0,sizeof(c)); c.obj=(void*)target; c.fn=(int(*)(void*,int,int))act;
    pthread_t t; pthread_create(&t,0,w,&c); say("worker started");
    for(int i=0;i<30&&!c.done;i++) usleep(100000);
    if(c.done) say("RESULT done ret=%d",c.ret); else say("RESULT TIMEOUT (worker still running)");
    say("act2 done");
out: if(rf){fclose(rf);rf=NULL;}
}
