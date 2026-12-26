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
#define TAG "Act44"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
static uint32_t g_vt;
struct A{void* player; int(*active)(void*,int,int); volatile int done; volatile int ret;};
static void* wa(void*a){struct A*c=a; say("active()..."); c->ret=c->active(c->player,0,0); c->done=1; say("active -> %d",c->ret); return 0;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("act44 loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0; sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    void* ip=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD); if(!ip){say("no libipod");goto out;}
    /* 1) forge device-ready */
    typedef void*(*S)(void);
    S dim=(S)dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager11getInstanceEv");
    void* dm=dim?dim():0; say("devMgr=%p",dm);
    int(*oc)(void*,int)=(int(*)(void*,int))dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager17onDeviceConnectedEh");
    int(*oa)(void*,int)=(int(*)(void*,int))dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager20onDeviceAuthCompleteEi");
    if(dm&&oc){ say("onDeviceConnected -> %d", oc(dm,0)); }
    if(dm&&oa){ say("onDeviceAuthComplete -> %d", oa(dm,0)); }
    /* 2) find IPODSourceController via vtable */
    void* vt=dlsym(ip,"_ZTVN7android20IPODSourceControllerE"); if(!vt){say("no vtable");goto out;} g_vt=(uint32_t)vt;
    int(*active)(void*,int,int)=(int(*)(void*,int,int))dlsym(ip,"_ZN7android17IPODPlayerService6activeEiNS_10ScreenTypeE");
    say("vtable=%08x active=%p", g_vt, active);
    uint32_t ctrl=0;
    FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(fgets(line,sizeof(line),m)){unsigned lo,hi;char p[8];if(sscanf(line,"%x-%x %7s",&lo,&hi,p)!=3)continue;if(p[0]!='r'||p[1]!='w')continue;if(hi-lo>0x2000000)continue;uint32_t*pp=(uint32_t*)lo;uint32_t*ee=(uint32_t*)hi;for(;pp<ee;pp++){if(*pp==g_vt){uint32_t o=(uint32_t)pp;uint32_t f8=0;if(sigsetjmp(g_jmp,1)==0){g_guard=1;f8=((uint32_t*)o)[2];g_guard=0;}else f8=0; if(!ctrl&&f8!=g_vt&&f8>0x1000&&f8<0xc0000000)ctrl=o;}}}
    fclose(m); say("ctrl=%08x",ctrl);
    if(!ctrl){ say("no ctrl"); goto out; }
    uint32_t player=0; if(sigsetjmp(g_jmp,1)==0){g_guard=1;player=((uint32_t*)ctrl)[2];g_guard=0;}else player=0;
    say("player=%08x",player);
    if(player&&active){ struct A c; memset(&c,0,sizeof(c)); c.player=(void*)player; c.active=active; pthread_t t; pthread_create(&t,0,wa,&c); pthread_setname_np(t,"w-active"); say("W started"); for(int i=0;i<30;i++){usleep(100000); if(c.done)break;} say("after: done=%d ret=%d",c.done,c.ret);} else say("skip active");
    say("act44 done");
out: if(rf){fclose(rf);rf=NULL;}
}
