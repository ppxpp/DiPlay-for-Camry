#include <dlfcn.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>
#define TAG "DevReady43"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
struct W{void* devMgr; int(*onConn)(void*,int); int(*onAuth)(void*,int); volatile int done; volatile int r1; volatile int r2;};
static void* w(void*a){struct W*c=a;
    if(c->onConn){ say("call onDeviceConnected(0)..."); c->r1=c->onConn(c->devMgr,0); say("onDeviceConnected -> %d",c->r1);} else say("no onConn");
    if(c->onAuth){ say("call onDeviceAuthComplete(0)..."); c->r2=c->onAuth(c->devMgr,0); say("onDeviceAuthComplete -> %d",c->r2);} else say("no onAuth");
    c->done=1; return 0;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("devready43 loaded pid=%d uid=%d",getpid(),getuid());
    void* ip=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD); if(!ip) ip=dlopen("/system/lib/libipod.so",RTLD_NOW);
    void* io=dlopen("libiosmgr.so",RTLD_NOW|RTLD_NOLOAD);
    say("libipod=%p libiosmgr=%p",ip,io);
    if(!ip){say("no libipod");goto out;}
    typedef void*(*S)(void);
    S dim=(S)dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager11getInstanceEv");
    void* mgr = dim? dim():0; say("IpodDeviceManager* = %p",mgr);
    void* ios=0; if(io){ S ss=(S)dlsym(io,"_ZN7android6IOSMgr4selfEv"); ios=ss?ss():0; } say("IOSMgr* = %p",ios);
    void* pconn=(void*)dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager17onDeviceConnectedEh");
    void* pauth=(void*)dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager20onDeviceAuthCompleteEi");
    void* pset = io?(void*)dlsym(io,"_ZN7android6IOSMgr15setDeviceStatusENS_8DEV_MODEENS_10DEV_STATUSEP16_iap_device_info"):0;
    say("onDeviceConnected=%p onDeviceAuthComplete=%p setDeviceStatus=%p",pconn,pauth,pset);
    pthread_t t; struct W c; memset(&c,0,sizeof(c));
    c.devMgr=mgr; c.onConn=(int(*)(void*,int))pconn; c.onAuth=(int(*)(void*,int))pauth;
    if(mgr && (c.onConn||c.onAuth)){ pthread_create(&t,0,w,&c); pthread_setname_np(t,"w-devready"); say("W started"); }
    else say("skip W (mgr or callbacks null)");
    for(int i=0;i<25;i++){ usleep(100000); if(c.done) break; }
    say("after: done=%d onConnRet=%d onAuthRet=%d", c.done,c.r1,c.r2);
    say("devready43 done");
out: if(rf){fclose(rf);rf=NULL;}
}
