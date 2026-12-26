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
#define TAG "SetSrc55"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
static uint32_t rdu(uint32_t a){uint32_t v=0xdead; if(sigsetjmp(g_jmp,1)==0){g_guard=1;v=*(volatile uint32_t*)a;g_guard=0;} return v;}
struct J{uint32_t base;};
static void* worker(void*arg){
    uint32_t base=((struct J*)arg)->base;
    usleep(700000);  /* wait ctor returns / linker lock released */
    typedef void*(*GF)(void); GF mgrFn=(GF)(base+0x1958c);
    int(*setter)(void*,int,int)=(int(*)(void*,int,int))(base+0x1a0f0);
    int(*getter)(void*,int)=(int(*)(void*,int))(base+0x1a0a8);
    say("worker: mgrFn()...");
    void* mgr=0; if(sigsetjmp(g_jmp,1)==0){g_guard=1;mgr=mgrFn();g_guard=0;}else mgr=0;
    say("sourceMgr=%p",mgr); if(!mgr){say("mgr null");return 0;}
    uint32_t cur0=rdu((uint32_t)mgr+128); say("cur[+128]=%08x (expect 0x12c=300)",cur0);
    if(getter){int g=0xdead; if(sigsetjmp(g_jmp,1)==0){g_guard=1;g=getter(mgr,1);g_guard=0;} say("getter(mgr,1)=%d",g);}
    say("setSrc setter(mgr,1,203)...");
    int ret=0xdead; if(sigsetjmp(g_jmp,1)==0){g_guard=1;ret=setter(mgr,1,203);g_guard=0;}else ret=0xdead; say("setter -> %d",ret);
    say("cur[+128]=%08x (after)", rdu((uint32_t)mgr+128));
    say("worker done"); return 0;
}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("setsrc55 loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0; sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    uint32_t base=0; FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(fgets(line,sizeof(line),m)){ if(strstr(line,"/system/bin/mediamanager")&&strstr(line,"r-xp")){ sscanf(line,"%x",&base); break; } }
    fclose(m); say("mmbase=%08x",base); if(!base){if(rf)fclose(rf);return;}
    static struct J j; j.base=base;
    pthread_t t; pthread_create(&t,0,worker,&j); pthread_setname_np(t,"w-setsrc55"); say("worker spawned, ctor returning");
    /* do NOT fclose rf; worker uses it */
}
