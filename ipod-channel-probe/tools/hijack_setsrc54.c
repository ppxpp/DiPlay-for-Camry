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
#define TAG "SetSrc54"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
static uint32_t rdu(uint32_t a){uint32_t v=0xdead; if(sigsetjmp(g_jmp,1)==0){g_guard=1;v=*(volatile uint32_t*)a;g_guard=0;} return v;}
static int wdu(uint32_t a,uint32_t v){if(sigsetjmp(g_jmp,1)==0){g_guard=1;*(volatile uint32_t*)a=v;g_guard=0;return 0;}return -1;}
struct W{void* mgr; int(*setter)(void*,int,int); volatile int done; volatile int ret;};
static void* w(void*a){struct W*c=a; say("setCurSource(mgr,1,203)..."); c->ret=c->setter(c->mgr,1,203); c->done=1; say("setter -> %d",c->ret); return 0;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("setsrc54 loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0; sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    uint32_t base=0; FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(fgets(line,sizeof(line),m)){ if(strstr(line,"/system/bin/mediamanager")&&strstr(line,"r-xp")){ sscanf(line,"%x",&base); break; } }
    fclose(m); say("mmbase=%08x",base); if(!base){say("no base");goto out;}
    typedef void*(*GF)(void); GF mgrFn=(GF)(base+0x1958c);
    int(*setter)(void*,int,int)=(int(*)(void*,int,int))(base+0x1a0f0);
    void* mgr=0; if(sigsetjmp(g_jmp,1)==0){g_guard=1;mgr=mgrFn();g_guard=0;}else mgr=0;
    say("sourceMgr=%p",mgr); if(!mgr){say("no mgr");goto out;}
    say("cur[+128]=%08x (before)", rdu((uint32_t)mgr+128));
    /* also just-direct write as fallback */
    struct W c; memset(&c,0,sizeof(c)); c.mgr=mgr; c.setter=setter;
    pthread_t t; pthread_create(&t,0,w,&c); pthread_setname_np(t,"w-setsrc"); say("W started");
    for(int i=0;i<30;i++){usleep(100000); if(c.done)break;}
    say("after setter: done=%d ret=%d cur[+128]=%08x", c.done,c.ret, rdu((uint32_t)mgr+128));
    if(!c.done){ say("setter blocked; try direct write +128=203"); int r=wdu((uint32_t)mgr+128,203); say("direct write ret=%d cur[+128]=%08x",r,rdu((uint32_t)mgr+128)); }
    say("setsrc54 done");
out: if(rf){fclose(rf);rf=NULL;}
}
