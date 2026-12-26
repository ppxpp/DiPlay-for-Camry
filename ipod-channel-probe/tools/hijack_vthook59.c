#include <dlfcn.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <sys/mman.h>
#include <errno.h>
#include <android/log.h>
#define TAG "VtHook58"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static uint32_t g_base; static uint32_t g_orig_vt4;
typedef void*(*MgrFn)(void); static MgrFn g_mgrFn;
typedef int(*SetterFn)(void*,int,int); static SetterFn g_setter;
__attribute__((noinline)) static int my_stub(void* self,int display,int sourceId){
    say("STUB hit self=%p disp=%d src=%d", self, display, sourceId);
    if(sourceId==203){
        void* mgr = g_mgrFn? g_mgrFn():0;
        say("STUB mgr=%p", mgr);
        int r=-999; if(mgr&&g_setter) r=g_setter(mgr,display,203);
        say("STUB setCurSource(mgr,%d,203) -> %d ; return 0", display, r);
        return 0;
    }
    if(g_orig_vt4) return ((int(*)(void*,int,int))g_orig_vt4)(self,display,sourceId);
    return -1;
}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("vthook58 loaded pid=%d uid=%d",getpid(),getuid());
    uint32_t base=0; FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(fgets(line,sizeof(line),m)){ if(strstr(line,"/system/bin/mediamanager")&&strstr(line,"r-xp")){ sscanf(line,"%x",&base); break; } }
    fclose(m); g_base=base; say("mmbase=%08x",base); if(!base)goto out;
    uint32_t vt4slot=base+0x58FC0; uint32_t orig=*(volatile uint32_t*)vt4slot;
    uint32_t expect=base+0xEFC0; say("vt[4]@%08x = %08x (expect change2Source ~ %08x thumb)",vt4slot,orig,expect+1);
    /* verify orig points into mediamanager text */
    if(orig < base || orig > base+0x57004){ say("vt[4] not in binary text -> ABORT patch"); goto out; }
    g_orig_vt4=orig; g_mgrFn=(MgrFn)((base+0x1958c)|1u); g_setter=(SetterFn)((base+0x1a0f0)|1u);
    uintptr_t page=((uintptr_t)vt4slot)&~0xFFFu; size_t len=0x2000;
    int pr=mprotect((void*)page,len,PROT_READ|PROT_WRITE|PROT_EXEC); say("mprotect=%d errno=%d",pr,pr?errno:0);
    if(pr!=0){say("mprotect failed");goto out;}
    uint32_t stubaddr=(uint32_t)(uintptr_t)&my_stub;
    *(volatile uint32_t*)vt4slot=stubaddr;
    uint32_t rb=*(volatile uint32_t*)vt4slot; say("patched vt[4]=%08x readback=%08x (stub thumb=%d) saved_orig=%08x",stubaddr,rb,stubaddr&1,g_orig_vt4);
    mprotect((void*)page,len,PROT_READ);
    say("HOOK INSTALLED; mgrFn=%p setter=%p", g_mgrFn,g_setter);
out: if(rf){/* keep open for stub */ }
}
