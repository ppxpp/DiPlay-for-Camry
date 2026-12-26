#include <dlfcn.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>
#define TAG "FindIpod"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf; static sigjmp_buf g_jmp; static volatile sig_atomic_t g_guard;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static void segv(int s){(void)s;if(g_guard){g_guard=0;siglongjmp(g_jmp,1);}}
#define RD(lbl,addr) do{if(sigsetjmp(g_jmp,1)==0){g_guard=1;uint32_t _v=*(volatile uint32_t*)(addr);g_guard=0;say("%s = %08x",lbl,_v);}else say("%s = FAULT",lbl);}while(0)
#define CALLI(lbl,expr) do{if(sigsetjmp(g_jmp,1)==0){g_guard=1;int _v=(int)(expr);g_guard=0;say("%s -> %d",lbl,_v);}else say("%s -> FAULT",lbl);}while(0)
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("findipod loaded pid=%d uid=%d",getpid(),getuid());
    struct sigaction sa; memset(&sa,0,sizeof(sa)); sa.sa_handler=segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0;
    sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);
    void* ip=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD); if(!ip){say("libipod not loaded");goto out;}
    void* vt=dlsym(ip,"_ZTVN7android20IPODSourceControllerE");
    void* act=dlsym(ip,"_ZN7android20IPODSourceController19onRequestActivationEii");
    say("libipod=%p vtable=%p onAct=%p",ip,vt,act);
    if(!vt){say("no vtable sym");goto out;}
    uint32_t vtable=(uint32_t)vt;
    /* scan rw regions */
    FILE* m=fopen("/proc/self/maps","r"); char line[512];
    uint32_t found[8]; int nf=0; unsigned long scanned=0;
    while(fgets(line,sizeof(line),m)){
        unsigned lo,hi; char perms[8];
        if(sscanf(line,"%x-%x %7s",&lo,&hi,perms)!=3) continue;
        if(perms[0]!='r'||perms[1]!='w') continue;
        if(hi-lo > 0x2000000) continue; /* skip >32MB */
        uint32_t* p=(uint32_t*)lo; uint32_t* e=(uint32_t*)hi;
        for(; p<e; p++){ scanned+=4; if(*p==vtable){ if(nf<8){found[nf++]=(uint32_t)p;} } }
    }
    fclose(m);
    say("scanned=%lu bytes, candidates=%d",scanned,nf);
    for(int i=0;i<nf;i++){
        uint32_t obj=found[i]; say("candidate[%d]=%08x",i,obj);
        RD(" obj+8(player)",&((uint32_t*)obj)[2]);
        RD(" obj+16",&((uint32_t*)obj)[4]);
        RD(" obj+20",&((uint32_t*)obj)[5]);
        RD(" obj+24",&((uint32_t*)obj)[6]);
    }
    /* attempt onRequestActivation(1,203) on candidate with player!=0 */
    if(act){
        for(int i=0;i<nf;i++){
            uint32_t obj=found[i]; uint32_t player=0;
            if(sigsetjmp(g_jmp,1)==0){g_guard=1;player=((uint32_t*)obj)[2];g_guard=0;}else player=0;
            if(player){ say("try activate on %08x",obj); CALLI("onRequestActivation(1,203)",((int(*)(void*,int,int))act)((void*)obj,1,203)); break; }
        }
    }
    say("findipod done");
out: if(rf){fclose(rf);rf=NULL;}
}
