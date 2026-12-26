#include <dlfcn.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>
#define TAG "Chain51"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
static uint32_t rdu(uint32_t a){uint32_t v=0xdead; if(sigsetjmp(g_jmp,1)==0){g_guard=1;v=*(volatile uint32_t*)a;g_guard=0;} return v;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("chain51 loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0; sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    void* mm=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD); if(!mm) mm=dlopen("/system/lib/libmediamanager.so",RTLD_NOW); if(!mm){say("no mm");goto out;}
    typedef void(*createFn)(void*,const void*); createFn create=(createFn)dlsym(mm,"_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    typedef int(*ifi)(void*,int); ifi getCur=(ifi)dlsym(mm,"_ZN7android6Source12getCurSourceEi");
    uint32_t src=0,nul=0; if(create) create(&src,&nul); say("SRC=%08x",src); if(!src)goto out;
    if(getCur) say("getCurSource(1)=%d",getCur((void*)src,1));
    uint32_t f16=rdu(src+16); say("*(SRC+16)=%08x",f16);
    uint32_t m=rdu(f16+36); say("*(f16+36)=%08x",m);
    uint32_t sop=rdu(m+40); say("*(m+40)=%08x (源操作对象)",sop);
    if(sop){ say("sop+120=%08x sop+124=%08x sop+128=%08x", rdu(sop+120),rdu(sop+124),rdu(sop+128)); }
    /* 再看 f16 vtable 前若干项确认 vt[11] */
    uint32_t vt=rdu(f16); say("f16.vtbl=%08x vt[4]=%08x vt[8]=%08x vt[11]=%08x vt[13]=%08x", vt, rdu(vt+16),rdu(vt+32),rdu(vt+44),rdu(vt+52));
    say("chain51 done");
out: if(rf){fclose(rf);rf=NULL;}
}
