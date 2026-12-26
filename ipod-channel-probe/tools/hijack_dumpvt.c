#include <dlfcn.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <unistd.h>
#include <string.h>
#include <android/log.h>

#define TAG "MmDumpVt"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"

static FILE* rf;
static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt, ...) {
    char b[400]; va_list ap; va_start(ap,fmt); vsnprintf(b,sizeof(b),fmt,ap); va_end(ap);
    __android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);
    if(rf){fprintf(rf,"%s\n",b);fflush(rf);}
}
static void segv(int s){(void)s; if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
#define RD(lbl, expr) do{ if(sigsetjmp(g_jmp,1)==0){ g_guard=1; uint32_t _v=(uint32_t)(expr); g_guard=0; say("%s = %08x",lbl,_v);} else say("%s = FAULT",lbl);}while(0)
#define CALLI(lbl, expr) do{ if(sigsetjmp(g_jmp,1)==0){ g_guard=1; int _v=(int)(expr); g_guard=0; say("%s -> %d",lbl,_v);} else say("%s -> FAULT",lbl);}while(0)

__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w");
    say("dumpvt loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0;
    sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);

    void* mm=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD);
    if(!mm) mm=dlopen("/system/lib/libmediamanager.so",RTLD_NOW);
    if(!mm){say("no libmediamanager");goto out;}
    typedef void(*createFn)(void* outSp,const void* listenerRef);
    typedef int(*getCurSourceFn)(void*,int);
    typedef int(*changeSourceOnFn)(void*,int,int);
    typedef int(*setMediaStatusFn)(void*,int,int);
    createFn create=(createFn)dlsym(mm,"_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    getCurSourceFn getCurSource=(getCurSourceFn)dlsym(mm,"_ZN7android6Source12getCurSourceEi");
    changeSourceOnFn changeSourceOn=(changeSourceOnFn)dlsym(mm,"_ZN7android6Source14changeSourceOnEii");
    setMediaStatusFn setMediaStatus=(setMediaStatusFn)dlsym(mm,"_ZN7android6Source14setMediaStatusEii");

    uint32_t src=0, nul=0;
    if(create){ create(&src,&nul); }
    say("SRC=%08x",src);
    if(!src){goto out;}
    uint32_t s_vt=0; RD("src.vtbl", (s_vt=*(uint32_t*)src, s_vt));
    if(s_vt){ RD("src.vt[4]",*(uint32_t*)(s_vt+16)); RD("src.vt[8]",*(uint32_t*)(s_vt+32)); RD("src.vt[11]",*(uint32_t*)(s_vt+44)); }
    uint32_t f16=0; RD("src+16",(f16=*(uint32_t*)(src+16),f16));
    if(f16){ uint32_t v=0; RD("f16.vtbl",(v=*(uint32_t*)f16,v));
        if(v){ RD("f16.vt[4]",*(uint32_t*)(v+16)); RD("f16.vt[8]",*(uint32_t*)(v+32)); RD("f16.vt[11]",*(uint32_t*)(v+44)); RD("f16.vt[16]",*(uint32_t*)(v+64)); } }

    /* baseline read */
    if(getCurSource) CALLI("getCurSource(1)",getCurSource((void*)src,1));
    /* attempt switch via lower-level changeSourceOn and read after */
    if(changeSourceOn) CALLI("changeSourceOn(1,203)",changeSourceOn((void*)src,1,203));
    usleep(400000);
    if(getCurSource) CALLI("getCurSource(1) after",getCurSource((void*)src,1));
    if(setMediaStatus) CALLI("setMediaStatus(203,3)",setMediaStatus((void*)src,203,3));
    usleep(200000);
    if(getCurSource) CALLI("getCurSource(1) after set",getCurSource((void*)src,1));
    say("dumpvt done");
out:
    if(rf){fclose(rf);rf=NULL;}
}
