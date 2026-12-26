#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <sys/mman.h>
#include <errno.h>
#include <android/log.h>
#include <dlfcn.h>
#define TAG "VtHook84"
#define RESULT "/data/native_switch84.txt"
static FILE* rf;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static uint32_t g_base; static uint32_t g_orig_vt4;
typedef void*(*GetMMFn)(void);
typedef int(*Int2Fn)(void*,int);
typedef int(*Int3Fn)(void*,int,int);
static GetMMFn g_getMM; static Int2Fn g_getStatus,g_getCur; static Int3Fn g_setStatus;


typedef void*(*IPCSelfFn)(void);
typedef int(*IPCGetFn)(void*);
static IPCSelfFn g_ipcSelf; static IPCGetFn g_getPid; static IPCGetFn g_getUid;
static void logCaller(const char* what){
    if(!g_ipcSelf){ void* h=dlopen("libbinder.so",RTLD_NOW|RTLD_NOLOAD);
        if(h){ g_ipcSelf=(IPCSelfFn)dlsym(h,"_ZN7android14IPCThreadState4selfEv");
               g_getPid=(IPCGetFn)dlsym(h,"_ZNK7android14IPCThreadState13getCallingPidEv");
               g_getUid=(IPCGetFn)dlsym(h,"_ZNK7android14IPCThreadState13getCallingUidEv"); } }
    int pid=-1,uid=-1;
    if(g_ipcSelf&&g_getPid){ void* s=g_ipcSelf(); if(s) pid=g_getPid(s); }
    if(g_ipcSelf&&g_getUid){ void* s=g_ipcSelf(); if(s) uid=g_getUid(s); }
    say("CALLER %s pid=%d uid=%d",what,pid,uid);
}


static unsigned char* g_tramp;
static volatile int g_sup;
typedef void (*CurChangedFn)(void*,int);
__attribute__((noinline)) static void my_cur_changed(void* self,int src){
    if(src==203){ int n=++g_sup; if(n<=10||n%50==0) say("SUPPRESS onCurSourceChanged(203) #%d",n); return; }
    ((CurChangedFn)(uintptr_t)g_tramp)(self,src);
}
static void install_cur_hook(uint32_t base){
    uint32_t fn=base+0xF7A4u;
    g_tramp=(unsigned char*)mmap(0,64,PROT_READ|PROT_WRITE|PROT_EXEC,MAP_PRIVATE|MAP_ANONYMOUS,-1,0);
    if(g_tramp==MAP_FAILED){ g_tramp=0; say("tramp mmap failed"); return; }
    memcpy(g_tramp,(void*)(uintptr_t)fn,8);
    unsigned char jmp[8]={0xDF,0xF8,0x00,0xF0,0,0,0,0};
    uint32_t back=(fn+8)|1u;
    memcpy(g_tramp+8,jmp,4); memcpy(g_tramp+12,&back,4);
    __builtin___clear_cache((char*)g_tramp,(char*)g_tramp+16);
    uintptr_t pg=(uintptr_t)fn&~0xFFFu;
    int pr=mprotect((void*)pg,0x1000,PROT_READ|PROT_WRITE|PROT_EXEC);
    if(pr){ say("cur mprotect fail %d",pr); return; }
    unsigned char p[8]={0xDF,0xF8,0x00,0xF0,0,0,0,0};
    uint32_t stub=(uint32_t)(uintptr_t)&my_cur_changed|1u;
    memcpy(p+4,&stub,4);
    memcpy((void*)(uintptr_t)fn,p,8);
    __builtin___clear_cache((char*)(uintptr_t)fn,(char*)(uintptr_t)fn+8);
    mprotect((void*)pg,0x1000,PROT_READ|PROT_EXEC);
    say("HOOK onCurSourceChanged @%08x tramp=%p stub=%08x",fn,g_tramp,stub);
}

__attribute__((noinline)) static int my_stub(void* self,int display,int sourceId){
    say("STUB hit self=%p disp=%d src=%d",self,display,sourceId);
    logCaller("change2Source");
    if(sourceId!=203){ if(g_orig_vt4) return ((Int3Fn)(uintptr_t)g_orig_vt4)(self,display,sourceId); return -1; }
    void* svc=*(void**)((char*)self+0x10);
    void* sw=svc?*(void**)((char*)svc+0x28):0;
    void* mm=g_getMM?g_getMM():0;
    void* proxy=sw?*(void**)((char*)sw+0x7c):0;
    say("svc=%p sw=%p mm=%p proxy=%p",svc,sw,mm,proxy);
    if(mm) say("pre status203=%d cur=%d",g_getStatus?g_getStatus(mm,203):-2,g_getCur?g_getCur(mm,1):-2);
    if(sw && g_setStatus){ int sr=g_setStatus(sw,203,3); say("setMediaStatus(203,3)->%d",sr); }
    if(sw){
        void (*uiResumed)(void*)=(void(*)(void*))(uintptr_t)((g_base+0x16600)|1u);
        uiResumed(sw);
        say("onUIResumed called f96=%d",(int)*(unsigned char*)((char*)sw+0x96));
    }
    if(proxy){
        uint32_t list=*(volatile uint32_t*)(uintptr_t)(g_base+0x5C9E0);
        unsigned char* b=(unsigned char*)(uintptr_t)list;
        say("E7 list=%08x bytes %02x %02x %02x %02x %02x %02x",list,b[0],b[1],b[2],b[3],b[4],b[5]);
        void (*setList)(void*,int,uint32_t,int)=(void(*)(void*,int,uint32_t,int))(uintptr_t)((g_base+0x18aec)|1u);
        setList(proxy,0,list,6);
        say("setSourceList(E7) sent");
    }
    int r=-999;
    if(g_orig_vt4){ r=((Int3Fn)(uintptr_t)g_orig_vt4)(self,display,203); say("orig change2Source -> %d (NO fake ack)",r); }
    if(mm) say("after orig cur=%d status=%d",g_getCur?g_getCur(mm,1):-2,g_getStatus?g_getStatus(mm,203):-2);
    if(proxy){
        void (*reqTpd2)(void*)=(void(*)(void*))(uintptr_t)((g_base+0x18b28)|1u);
        reqTpd2(proxy);
        say("sendCommandToRequestTPD2(D2) sent");
    }
    if(mm) say("final cur=%d status=%d",g_getCur?g_getCur(mm,1):-2,g_getStatus?g_getStatus(mm,203):-2);
    return r;
}

__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("vthook84 loaded pid=%d uid=%d",getpid(),getuid());
    uint32_t base=0; FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(m&&fgets(line,sizeof(line),m)){ if(strstr(line,"/system/bin/mediamanager")&&strstr(line,"r-xp")){ sscanf(line,"%x",&base); break; } }
    if(m)fclose(m); g_base=base; say("mmbase=%08x",base); if(!base)return;
    uint32_t vt4=base+0x58FC0; uint32_t orig=base+0xFFC1u;
    say("vt4slot=%08x cur=%08x use_real=%08x",vt4,*(volatile uint32_t*)vt4,orig);
    g_orig_vt4=orig;
    g_getMM=(GetMMFn)((base+0x1958c)|1u);
    g_getStatus=(Int2Fn)((base+0x19ae4)|1u);
    g_getCur=(Int2Fn)((base+0x1971c)|1u);
    g_setStatus=(Int3Fn)((base+0x15afc)|1u);
    uintptr_t pg=((uintptr_t)vt4)&~0xFFFu;
    int pr=mprotect((void*)pg,0x2000,PROT_READ|PROT_WRITE|PROT_EXEC); say("mprotect=%d errno=%d",pr,pr?errno:0);
    if(pr)return;
    *(volatile uint32_t*)vt4=(uint32_t)(uintptr_t)&my_stub;
    say("patched vt4=%08x readback=%08x",(uint32_t)(uintptr_t)&my_stub,*(volatile uint32_t*)vt4);
    mprotect((void*)pg,0x2000,PROT_READ);
    say("HOOK84 INSTALLED (clean + suppress onCurSourceChanged(203))");
    install_cur_hook(base);
}
