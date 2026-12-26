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
#define TAG "Act40"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
struct W1{void* spd; int(*usb)(void*,int,int,const char*,int); volatile int done; volatile int ret;};
static void* w1(void*a){struct W1*c=a; say("W1 usb_connect4iPod..."); c->ret=c->usb(c->spd,0,0,"",1); c->done=1; say("W1 usb_connect4iPod -> %d",c->ret); return 0;}
struct W2{void* mgr; int(*setCard)(void*,int,int); int(*start)(void*,int,int,int,int); volatile int done; volatile int r1,r2;};
static void* w2(void*a){struct W2*c=a; say("W2 setAlsaCardNo..."); c->r1=c->setCard?c->setCard(c->mgr,0,0):-999; say("W2 setAlsaCardNo -> %d",c->r1);
    say("W2 start(0,0,1,1)..."); c->r2=c->start?c->start(c->mgr,0,0,1,1):-999; c->done=1; say("W2 start -> %d",c->r2); return 0;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("act40 loaded pid=%d uid=%d",getpid(),getuid());
    void* io=dlopen("libiosmgr.so",RTLD_NOW|RTLD_NOLOAD); if(!io) io=dlopen("/system/lib/libiosmgr.so",RTLD_NOW);
    void* sp=dlopen("libSmartPhoneDeviceService.so",RTLD_NOW|RTLD_NOLOAD);
    if(!io){say("no libiosmgr");goto out;}
    typedef void*(*S)(void);
    S am=(S)dlsym(io,"_ZN7android16iPodAudioManager4selfEv");
    void* mgr=am?am():0; say("mgr=%p",mgr);
    void* spd=0; int(*usb)(void*,int,int,const char*,int)=0; void* Sd=0;
    if(sp){ Sd=(void*)dlsym(sp,"_ZN7android23SmartPhoneDeviceService4selfEv"); usb=(int(*)(void*,int,int,const char*,int))dlsym(sp,"_ZN7android23SmartPhoneDeviceService16usb_connect4iPodEiiPKcb"); if(Sd) spd=((S)Sd)(); }
    say("spd=%p usb=%p",spd,usb);
    pthread_t t1=0,t2=0;
    struct W1 c1; memset(&c1,0,sizeof(c1)); c1.spd=spd; c1.usb=usb;
    if(spd&&usb){ pthread_create(&t1,0,w1,&c1); pthread_setname_np(t1,"w-usb"); say("W1 started"); }
    struct W2 c2; memset(&c2,0,sizeof(c2)); c2.mgr=mgr;
    c2.setCard=(int(*)(void*,int,int))dlsym(io,"_ZN7android16iPodAudioManager13setAlsaCardNoEii");
    c2.start=(int(*)(void*,int,int,int,int))dlsym(io,"_ZN7android16iPodAudioManager5startEiibb");
    if(mgr&&c2.start){ pthread_create(&t2,0,w2,&c2); pthread_setname_np(t2,"w-start"); say("W2 started"); }
    for(int i=0;i<40;i++){ usleep(100000); if(c1.done&&c2.done) break; }
    say("after wait: usbDone=%d usbRet=%d startDone=%d setCardRet=%d startRet=%d", c1.done,c1.ret,c2.done,c2.r1,c2.r2);
    say("act40 done");
out: if(rf){fclose(rf);rf=NULL;}
}
