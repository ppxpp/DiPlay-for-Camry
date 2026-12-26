#include <dlfcn.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <sys/mman.h>
#include <errno.h>
#include <android/log.h>
#define TAG "VtHook63"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static uint32_t g_base; static uint32_t g_orig_vt4;

typedef void*(*GetMMFn)(void);
typedef int(*Int2Fn)(void*,int);
typedef int(*Int3Fn)(void*,int,int);
typedef void(*TokFn)(void*,void*,int);

static GetMMFn g_getMM;
static Int2Fn  g_getStatus, g_getCur;
static Int3Fn  g_setStatus, g_sourceAck;
static TokFn   g_getTok;

static int call_map203(uint32_t fn){ int(*f)(void*,int)=(int(*)(void*,int))(uintptr_t)fn; return f(0,203); }

__attribute__((noinline)) static int my_stub(void* self,int display,int sourceId){
    say("STUB hit self=%p disp=%d src=%d", self, display, sourceId);
    if(sourceId!=203){
        if(g_orig_vt4){ say("pass-through non-203"); return ((Int3Fn)(uintptr_t)g_orig_vt4)(self,display,sourceId); }
        return -1;
    }
    void* svc = *(void**)((char*)self+0x10);
    void* sw  = svc ? *(void**)((char*)svc+0x28) : 0;
    void* mm  = g_getMM ? g_getMM() : 0;
    say("svc=%p sw=%p mm=%p", svc, sw, mm);
    if(sw){
        say("sw+78=%p f95=%d f96=%d f97=%d f90=%d",
            *(void**)((char*)sw+0x78),
            (int)*(unsigned char*)((char*)sw+0x95),
            (int)*(unsigned char*)((char*)sw+0x96),
            (int)*(unsigned char*)((char*)sw+0x97),
            (int)*(signed char*)((char*)sw+0x90));
    }
    int st=-1,cur=-1;
    if(mm){ st=g_getStatus? g_getStatus(mm,203):-2; cur=g_getCur? g_getCur(mm,1):-2; }
    int mapv=-999; if(g_base) mapv=call_map203((g_base+0x190f8)|1u);
    say("pre status203=%d cur=%d map203=%d", st, cur, mapv);
    if(mm && g_getTok){
        uint32_t buf[8]; memset(buf,0xEE,sizeof(buf));
        g_getTok(buf, mm, 203);
        char* p=(char*)buf[0];
        say("token words=%08x %08x %08x | str='%s'", buf[0],buf[1],buf[2],
            (p && (uintptr_t)p>0x1000)? p : "(null)");
    }
    if(sw && g_setStatus){
        int sr=g_setStatus(sw,203,3);
        say("setMediaStatus(203,3) -> %d", sr);
    }
    if(sw){ *(unsigned char*)((char*)sw+0x96)=1; say("force f96=1 read=%d",(int)*(unsigned char*)((char*)sw+0x96)); }
    if(mm && g_getStatus) say("post-set status203=%d", g_getStatus(mm,203));
    int r=-999;
    if(g_orig_vt4){ r=((Int3Fn)(uintptr_t)g_orig_vt4)(self,display,203); say("orig change2Source -> %d", r); }
    if(mm) say("after orig cur=%d status=%d", g_getCur?g_getCur(mm,1):-2, g_getStatus?g_getStatus(mm,203):-2);
    if(r==0 && mapv>0 && sw && g_sourceAck){
        int ar=g_sourceAck(sw,display,203);
        say("onSourceAck -> %d", ar);
        if(mm) say("after ack cur=%d", g_getCur?g_getCur(mm,1):-2);
    } else {
        say("ack skipped (r=%d map=%d)", r, mapv);
    }
    return r;
}

__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("vthook63 loaded pid=%d uid=%d",getpid(),getuid());
    uint32_t base=0; FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(m&&fgets(line,sizeof(line),m)){ if(strstr(line,"/system/bin/mediamanager")&&strstr(line,"r-xp")){ sscanf(line,"%x",&base); break; } }
    if(m)fclose(m); g_base=base; say("mmbase=%08x",base); if(!base)goto out;
    uint32_t vt4slot=base+0x58FC0; uint32_t orig=*(volatile uint32_t*)vt4slot;
    say("vt[4]@%08x = %08x", vt4slot, orig);
    if(!orig){ say("vt[4]==0 abort"); goto out; }
    g_orig_vt4=orig;
    g_getMM=(GetMMFn)((base+0x1958c)|1u);
    g_getStatus=(Int2Fn)((base+0x19ae4)|1u);
    g_getCur=(Int2Fn)((base+0x1971c)|1u);
    g_setStatus=(Int3Fn)((base+0x15afc)|1u);
    g_sourceAck=(Int3Fn)((base+0x16860)|1u);
    g_getTok=(TokFn)((base+0x19c54)|1u);
    uintptr_t page=((uintptr_t)vt4slot)&~0xFFFu; size_t len=0x2000;
    int pr=mprotect((void*)page,len,PROT_READ|PROT_WRITE|PROT_EXEC); say("mprotect=%d errno=%d",pr,pr?errno:0);
    if(pr!=0){say("mprotect failed");goto out;}
    uint32_t stubaddr=(uint32_t)(uintptr_t)&my_stub;
    *(volatile uint32_t*)vt4slot=stubaddr;
    say("patched vt[4]=%08x readback=%08x saved_orig=%08x",stubaddr,*(volatile uint32_t*)vt4slot,g_orig_vt4);
    mprotect((void*)page,len,PROT_READ);
    say("HOOK63 INSTALLED");
out: if(rf){/* keep open */ }
}
