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
#define TAG "Renotify50"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
struct W{int(*ren)(void*); int(*ntf)(void*,int); volatile int done; volatile int n; volatile int r[8]; volatile int t[8];};
static void* w(void*a){struct W*c=a; uint32_t vt=0;
    void* ip=(void*)0; (void)ip;
    c->done=0; return 0;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("renotify50 loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0; sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    void* ip=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD); if(!ip){say("no libipod");goto out;}
    uint32_t vt=(uint32_t)dlsym(ip,"_ZTVN7android20IPODSourceControllerE");
    int(*ren)(void*)=(int(*)(void*))dlsym(ip,"_ZN7android20IPODSourceController14renotifyStatusEv");
    int(*ntf)(void*,int)=(int(*)(void*,int))dlsym(ip,"_ZN7android20IPODSourceController12notifyStatusENS_15IPODMediaStatusE");
    say("vt=%08x renotifyStatus=%p notifyStatus=%p",vt,ren,ntf);
    if(!vt||!ren){say("no sym");goto out;}
    /* find controllers */
    uint32_t cs[16]; int nc=0;
    FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(fgets(line,sizeof(line),m)){unsigned lo,hi;char p[8];if(sscanf(line,"%x-%x %7s",&lo,&hi,p)!=3)continue;if(p[0]!='r'||p[1]!='w')continue;if(hi-lo>0x2000000)continue;uint32_t*pp=(uint32_t*)lo;uint32_t*ee=(uint32_t*)hi;for(;pp<ee;pp++){if(*pp==vt&&nc<16)cs[nc++]=(uint32_t)pp;}}
    fclose(m); say("controllers=%d",nc);
    for(int i=0;i<nc;i++){ int r=0xdead; if(sigsetjmp(g_jmp,1)==0){g_guard=1;r=ren((void*)(intptr_t)cs[i]);g_guard=0;} say("ctrl[%d]=%08x renotifyStatus -> %d",i,cs[i],r);
        if(ntf){int t=0xdead; if(sigsetjmp(g_jmp,1)==0){g_guard=1;t=ntf((void*)(intptr_t)cs[i],3);g_guard=0;} say("   notifyStatus(3) -> %d",t);} }
    say("renotify50 done");
out: if(rf){fclose(rf);rf=NULL;}
}
