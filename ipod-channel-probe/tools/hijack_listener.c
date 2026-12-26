#include <dlfcn.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>
#define TAG "SmmLst"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
#define RDINT(lbl,addr) do{if(sigsetjmp(g_jmp,1)==0){g_guard=1;uint32_t _v=*(volatile uint32_t*)(addr);g_guard=0;say("%s = %08x (%u)",lbl,_v,_v);}else say("%s = FAULT",lbl);}while(0)
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("listener-probe loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0;
    sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    void*h=dlopen("/system/lib/libSmartPhoneDeviceService.so",RTLD_NOW);
    if(!h){say("no spd");goto out;}
    typedef void*(*S)(void); S self=(S)dlsym(h,"_ZN7android23SmartPhoneDeviceService4selfEv");
    void* spd=self?self():0; say("SPD=%p",spd); if(!spd)goto out;
    RDINT("+28",&((uint32_t*)spd)[7]);
    RDINT("+32(data)",&((uint32_t*)spd)[8]);
    RDINT("+36(size)",&((uint32_t*)spd)[9]);
    RDINT("+40",&((uint32_t*)spd)[10]);
    RDINT("+100..",&((uint32_t*)spd)[25]);
    uint32_t data=((uint32_t*)spd)[8], size=((uint32_t*)spd)[9];
    if(data>0x1000 && size>0 && size<32){
        for(uint32_t i=0;i<size;i++){
            uint32_t obj=0,vt=0;
            if(sigsetjmp(g_jmp,1)==0){g_guard=1;obj=((uint32_t*)data)[i];g_guard=0;}else{obj=0xdead;}
            if(sigsetjmp(g_jmp,1)==0){g_guard=1;vt=obj?*(uint32_t*)obj:0;g_guard=0;}else{vt=0xdead;}
            say("listener[%u] obj=%08x vt=%08x",i,obj,vt);
            if(vt>0x1000){
                uint32_t v9=0,v4=0;
                if(sigsetjmp(g_jmp,1)==0){g_guard=1;v9=((uint32_t*)vt)[9];v4=((uint32_t*)vt)[4];g_guard=0;}else{v9=0xdead;}
                say("  vt[4]=%08x vt[9]=%08x",v4,v9);
            }
        }
    } else { say("listener array not plausible: data=%08x size=%u",data,size); }
    say("listener-probe done");
out: if(rf){fclose(rf);rf=NULL;}
}
