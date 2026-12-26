#include <dlfcn.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>
#define TAG "Act41"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
struct W{void* mgr; int(*setCard)(void*,int,int); int(*start)(void*,int,int,int,int); volatile int done; volatile int r1; volatile int s1; volatile int r2; volatile int s2;};
static void* w(void*a){struct W*c=a;
    say("W setAlsaCardNo(0,0)..."); if(c->setCard){c->r1=c->setCard(c->mgr,0,0);} c->s1=1; say("W setAlsaCardNo -> %d",c->r1);
    say("W start(0,0,1,1)..."); if(c->start){c->r2=c->start(c->mgr,0,0,1,1);} c->s2=1; say("W start -> %d",c->r2);
    c->done=1; return 0;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("act41 loaded pid=%d uid=%d",getpid(),getuid());
    void* io=dlopen("libiosmgr.so",RTLD_NOW|RTLD_NOLOAD); if(!io) io=dlopen("/system/lib/libiosmgr.so",RTLD_NOW);
    if(!io){say("no libiosmgr");goto out;}
    typedef void*(*S)(void);
    S am=(S)dlsym(io,"_ZN7android16iPodAudioManager4selfEv"); void* mgr=am?am():0; say("mgr=%p",mgr);
    pthread_t t; struct W c; memset(&c,0,sizeof(c)); c.mgr=mgr;
    c.setCard=(int(*)(void*,int,int))dlsym(io,"_ZN7android16iPodAudioManager13setAlsaCardNoEii");
    c.start=(int(*)(void*,int,int,int,int))dlsym(io,"_ZN7android16iPodAudioManager5startEiibb");
    say("setCard=%p start=%p",c.setCard,c.start);
    if(mgr&&c.start){ pthread_create(&t,0,w,&c); pthread_setname_np(t,"w-only"); say("W started"); }
    for(int i=0;i<50;i++){ usleep(100000); if(c.done) break; }
    say("after: done=%d setCard_done=%d setCardRet=%d start_done=%d startRet=%d", c.done,c.s1,c.r1,c.s2,c.r2);
    say("act41 done");
out: if(rf){fclose(rf);rf=NULL;}
}
