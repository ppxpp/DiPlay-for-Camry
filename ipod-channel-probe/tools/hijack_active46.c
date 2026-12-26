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
#define TAG "Act46"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
static uint32_t rdu(uint32_t a){uint32_t v=0xdead; if(sigsetjmp(g_jmp,1)==0){g_guard=1;v=*(volatile uint32_t*)a;g_guard=0;} return v;}
static uint32_t rwlo[256],rwhi[256]; static int nrw=0;
static int inrw(uint32_t a){for(int i=0;i<nrw;i++) if(a>=rwlo[i]&&a<rwhi[i]) return 1; return 0;}
struct A{void* player; int arg1; int(*active)(void*,int,int); volatile int done; volatile int ret;};
static void* wa(void*a){struct A*c=a; say("active(player,%d,0)...",c->arg1); c->ret=c->active(c->player,c->arg1,0); c->done=1; say("active -> %d",c->ret); return 0;}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("act46 loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0; sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    void* ip=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD); if(!ip){say("no libipod");goto out;}
    typedef void*(*S)(void);
    S dim=(S)dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager11getInstanceEv"); void* dm=dim?dim():0;
    int(*oc)(void*,int)=(int(*)(void*,int))dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager17onDeviceConnectedEh");
    int(*oa)(void*,int)=(int(*)(void*,int))dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager20onDeviceAuthCompleteEi");
    if(dm&&oc) say("onDeviceConnected -> %d", oc(dm,0));
    if(dm&&oa) say("onDeviceAuthComplete -> %d", oa(dm,0));
    uint32_t vtCtrl=(uint32_t)dlsym(ip,"_ZTVN7android20IPODSourceControllerE");
    int(*active)(void*,int,int)=(int(*)(void*,int,int))dlsym(ip,"_ZN7android17IPODPlayerService6activeEiNS_10ScreenTypeE");
    say("vtCtrl=%08x active=%p dm=%p",vtCtrl,active,dm);
    /* collect rw-p ranges */
    FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(fgets(line,sizeof(line),m)){unsigned lo,hi;char p[8];if(sscanf(line,"%x-%x %7s",&lo,&hi,p)!=3)continue;if(p[0]=='r'&&p[1]=='w'&&nrw<256){rwlo[nrw]=lo;rwhi[nrw]=hi;nrw++;}}
    fclose(m); say("rw ranges=%d",nrw);
    uint32_t player=0,ctrl=0,arg1=0;
    m=fopen("/proc/self/maps","r");
    while(fgets(line,sizeof(line),m)&&!player){unsigned lo,hi;char p[8];if(sscanf(line,"%x-%x %7s",&lo,&hi,p)!=3)continue;if(p[0]!='r'||p[1]!='w')continue;if(hi-lo>0x2000000)continue;uint32_t*pp=(uint32_t*)lo;uint32_t*ee=(uint32_t*)hi;for(;pp<ee;pp++){if(*pp==vtCtrl){uint32_t o=(uint32_t)pp;uint32_t f8=rdu(o+8); say("  cand ctrl=%08x +8=%08x inrw=%d",o,f8,inrw(f8)); if(inrw(f8)&&f8>0x1000){ ctrl=o; player=f8; arg1=rdu(o+20); break; }}}}
    fclose(m); say("PICK ctrl=%08x player=%08x arg1=%u",ctrl,player,arg1);
    if(!player){say("no heap player candidate"); goto out;}
    if(active){ struct A c; memset(&c,0,sizeof(c)); c.player=(void*)player; c.arg1=(int)arg1; c.active=active; pthread_t t; pthread_create(&t,0,wa,&c); pthread_setname_np(t,"w-active3"); say("W started"); for(int i=0;i<35;i++){usleep(100000); if(c.done)break;} say("after: done=%d ret=%d",c.done,c.ret);} 
    say("act46 done");
out: if(rf){fclose(rf);rf=NULL;}
}
