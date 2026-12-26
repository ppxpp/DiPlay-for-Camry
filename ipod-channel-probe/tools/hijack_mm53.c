#include <dlfcn.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>
#define TAG "MM53"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
static uint32_t rdu(uint32_t a){uint32_t v=0xdead; if(sigsetjmp(g_jmp,1)==0){g_guard=1;v=*(volatile uint32_t*)a;g_guard=0;} return v;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("mm53 loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0; sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    /* mediamanager binary text base */
    FILE* m=fopen("/proc/self/maps","r"); char line[512]; uint32_t mmbase=0;
    while(fgets(line,sizeof(line),m)){unsigned lo,hi;char p[8],path[256];path[0]=0; if(sscanf(line,"%x-%x %7s %*s %*s %*s %255s",&lo,&hi,p,path)>=3){ if(strstr(line,"/system/bin/mediamanager")&&p[0]=='r'&&p[1]=='x'){ mmbase=lo; break; } }}
    fclose(m); say("mmbin_text_base=%08x",mmbase);
    void* mm=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD); if(!mm) mm=dlopen("/system/lib/libmediamanager.so",RTLD_NOW); if(!mm){say("no mm");goto out;}
    typedef void(*createFn)(void*,const void*); createFn create=(createFn)dlsym(mm,"_ZN7android12MediaManager6createERKNS_2spINS_21IMediaManagerListenerEEE");
    say("create=%p",create);
    if(!create){goto out;}
    uint32_t MM=0,nul=0; create(&MM,&nul); say("MediaManager*=%08x",MM); if(!MM)goto out;
    uint32_t f=rdu(MM+16); say("*(MM+16)=%08x",f);
    uint32_t vt=rdu(f); say("f.vtbl=%08x",vt);
    uint32_t v4=rdu(vt+16); say("f.vt[4]=%08x  file_off=%08x",v4, mmbase?v4-mmbase:0);
    uint32_t v8=rdu(vt+32), v11=rdu(vt+44), v13=rdu(vt+52);
    say("f.vt[8]=%08x off=%08x | vt[11]=%08x off=%08x | vt[13]=%08x off=%08x", v8,mmbase?v8-mmbase:0, v11,mmbase?v11-mmbase:0, v13,mmbase?v13-mmbase:0);
    say("mm53 done");
out: if(rf){fclose(rf);rf=NULL;}
}
