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
#define TAG "Add48"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
struct W{void* mgr; int(*add)(void*,int); void*(*find)(void*,int); int(*setDb)(void*,int); volatile int done; volatile int ret; volatile int dev; volatile int data; volatile int dbret;};
static void* w(void*a){struct W*c=a;
    say("add(0)..."); c->ret=c->add(c->mgr,0); say("add -> %08x",c->ret);
    void* d=c->find?c->find(c->mgr,0):0; c->dev=(int)(intptr_t)d; say("findByDeviceIndex(0) -> %p",d);
    if(d){ uint32_t data=0; if(sigsetjmp(g_jmp,1)==0){g_guard=1;data=((uint32_t*)d)[2];g_guard=0;} c->data=data; say("dev+8(IpodData)=%08x",data);
        if(data&&c->setDb){ c->dbret=c->setDb((void*)(intptr_t)data,1); say("setIpodDBReady(true) -> %d",c->dbret);} }
    c->done=1; return 0;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("add48 loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0; sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    void* ip=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD); if(!ip){say("no libipod");goto out;}
    typedef void*(*S)(void);
    S dim=(S)dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager11getInstanceEv");
    void* mgr=dim?dim():0; say("devMgr=%p",mgr);
    int(*oc)(void*,int)=(int(*)(void*,int))dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager17onDeviceConnectedEh");
    int(*oa)(void*,int)=(int(*)(void*,int))dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager20onDeviceAuthCompleteEi");
    if(mgr&&oc) say("onDeviceConnected -> %d", oc(mgr,0));
    if(mgr&&oa) say("onDeviceAuthComplete -> %d", oa(mgr,0));
    struct W c; memset(&c,0,sizeof(c)); c.mgr=mgr;
    c.add=(int(*)(void*,int))dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager3addEi");
    c.find=(void*(*)(void*,int))dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager17findByDeviceIndexEi");
    c.setDb=(int(*)(void*,int))dlsym(ip,"_ZN14media_lib_ipod8IpodData14setIpodDBReadyEb");
    say("add=%p find=%p setDb=%p",c.add,c.find,c.setDb);
    if(mgr&&c.add){ pthread_t t; pthread_create(&t,0,w,&c); pthread_setname_np(t,"w-add"); say("W started"); for(int i=0;i<30;i++){usleep(100000); if(c.done)break;} say("after: done=%d addRet=%d dev=%08x data=%08x dbret=%d",c.done,c.ret,c.dev,c.data,c.dbret);} else say("skip add");
    say("add48 done");
out: if(rf){fclose(rf);rf=NULL;}
}
