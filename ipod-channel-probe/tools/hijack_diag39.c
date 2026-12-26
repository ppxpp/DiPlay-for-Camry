#include <dlfcn.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>
#define TAG "Diag39"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
#define RD(lbl,expr) do{if(sigsetjmp(g_jmp,1)==0){g_guard=1;uint32_t _v=(uint32_t)(expr);g_guard=0;say("%s = %08x (%u)",lbl,_v,_v);}else say("%s = FAULT",lbl);}while(0)
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("diag39 loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0;
    sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    void* io=dlopen("libiosmgr.so",RTLD_NOW|RTLD_NOLOAD); if(!io) io=dlopen("/system/lib/libiosmgr.so",RTLD_NOW);
    void* ip=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD);
    void* sp=dlopen("libSmartPhoneDeviceService.so",RTLD_NOW|RTLD_NOLOAD);
    say("libs io=%p ip=%p sp=%p",io,ip,sp);
    if(io){
        typedef void*(*SelfFn)(void);
        SelfFn am=(SelfFn)dlsym(io,"_ZN7android16iPodAudioManager4selfEv");
        void* st=(void*)dlsym(io,"_ZN7android16iPodAudioManager5startEiibb");
        void* sac=(void*)dlsym(io,"_ZN7android16iPodAudioManager13setAlsaCardNoEii");
        void* dio=(void*)dlsym(io,"_ZN7android16iPodAudioManager19setDioSessionStatusEb");
        void* rec=(void*)dlsym(io,"_ZN7android16iPodAudioManager17sampleRateChangedEii");
        say("self=%p start=%p setAlsaCardNo=%p setDioSession=%p sampleRateChanged=%p",am,st,sac,dio,rec);
        if(am){ void* mgr=0; if(sigsetjmp(g_jmp,1)==0){g_guard=1;mgr=am();g_guard=0;}else mgr=0;
            say("iPodAudioManager* = %p",mgr);
            if(mgr){
                RD("mgr+16",&((uint32_t*)mgr)[4]);
                RD("mgr+20(flag)",&((uint32_t*)mgr)[5]);
                RD("mgr+24",&((uint32_t*)mgr)[6]);
                RD("mgr+28",&((uint32_t*)mgr)[7]);
                RD("mgr+36(AudioRecord*)",&((uint32_t*)mgr)[9]);
                RD("mgr+40(len)",&((uint32_t*)mgr)[10]);
            }
        }
    }
    if(ip){ say("IpodDevice::start=%p IpodDevice::onStart=%p IpodDevice::reset=%p",
        (void*)dlsym(ip,"_ZN14media_lib_ipod10IpodDevice5startEv"),
        (void*)dlsym(ip,"_ZN14media_lib_ipod10IpodDevice7onStartEv"),
        (void*)dlsym(ip,"_ZN14media_lib_ipod10IpodDevice5resetEv"));
        say("IPODPlayerService::active=%p IPODPlayer::trackUpDown=%p",
        (void*)dlsym(ip,"_ZN7android17IPODPlayerService6activeEiNS_10ScreenTypeE"),
        (void*)dlsym(ip,"_ZN7android17IPODPlayerService10IPODPlayer11trackUpDownEii"));
    }
    if(sp){ typedef void*(*S)(void); S s=(S)dlsym(sp,"_ZN7android23SmartPhoneDeviceService4selfEv"); void* u=(void*)dlsym(sp,"_ZN7android23SmartPhoneDeviceService16usb_connect4iPodEiiPKcb"); say("SPDself=%p usb_connect4iPod=%p",s,u); }
    say("diag39 done");
    if(rf){fclose(rf);rf=NULL;}
}
