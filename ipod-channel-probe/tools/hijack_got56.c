#include <dlfcn.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>
#define TAG "Got56"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
static uint32_t rdu(uint32_t a){uint32_t v=0xdeadbeef; if(sigsetjmp(g_jmp,1)==0){g_guard=1;v=*(volatile uint32_t*)a;g_guard=0;} return v;}
static int wdu(uint32_t a,uint32_t v){if(sigsetjmp(g_jmp,1)==0){g_guard=1;*(volatile uint32_t*)a=v;g_guard=0;return 0;}return -1;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("got56 loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0; sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    uint32_t base=0; FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(fgets(line,sizeof(line),m)){ if(strstr(line,"/system/bin/mediamanager")&&strstr(line,"r-xp")){ sscanf(line,"%x",&base); break; } }
    fclose(m); say("mmbase=%08x",base); if(!base)goto out;
    uint32_t addrA=base+0x5c9fa;
    uint32_t valB=rdu(addrA); say("*(base+5c9fa)=%08x (&singleton?)",valB);
    uint32_t sing=rdu(valB); say("singleton=%08x",sing);
    if(sing>0x1000){ say("singleton+128(curSrc)=%08x (expect 0x12c=300)", rdu(sing+128)); }
    /* also try reading a couple candidate globals if valB invalid */
    say("got56 done");
out: if(rf){fclose(rf);rf=NULL;}
}
